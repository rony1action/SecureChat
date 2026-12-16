package com.securechat.app.crypto

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.KeyPair
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Manages per-user EC P-256 identity keys wrapped with an Android Keystore AES-256-GCM
 * master key (compatible with API 23+, including minSdk 29), plus in-memory derived
 * session key caching for fast conversation decryption.
 */
object KeyManager {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "securechat_e2ee_master_v1"
    private const val PREFS_NAME = "securechat_e2ee_keys"
    private const val PREF_PUBLIC_PREFIX = "pub_"
    private const val PREF_PRIV_CT_PREFIX = "priv_ct_"
    private const val PREF_PRIV_IV_PREFIX = "priv_iv_"

    @Volatile
    private var appContext: Context? = null
    private val keyMutex = Mutex()
    private val identityCache = ConcurrentHashMap<String, KeyPair>()
    private val publicKeyB64Cache = ConcurrentHashMap<String, String>()
    private val derivedKeyCache = ConcurrentHashMap<String, SecretKey>()

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    suspend fun getOrCreateIdentityKeyPair(uid: String): KeyPair? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        identityCache[uid]?.let { return@withContext it }

        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            identityCache[uid]?.let { return@withLock it }

            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            loadStoredKeyPair(prefs, uid)?.let { existing ->
                identityCache[uid] = existing
                publicKeyB64Cache[uid] = E2eeCrypto.encodePublicKey(existing.public)
                return@withLock existing
            }

            val generated = E2eeCrypto.generateIdentityKeyPair()
            saveWrappedKeyPair(prefs, uid, generated)
            identityCache[uid] = generated
            publicKeyB64Cache[uid] = E2eeCrypto.encodePublicKey(generated.public)
            generated
        }
    }

    fun getCachedPublicKeyBase64(uid: String): String? {
        if (uid.isBlank()) return null
        publicKeyB64Cache[uid]?.let { return it }
        val prefs = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return null
        return prefs.getString("$PREF_PUBLIC_PREFIX$uid", null)?.also {
            publicKeyB64Cache[uid] = it
        }
    }

    suspend fun getOrDeriveConversationKey(
        myUid: String,
        otherUid: String,
        peerPublicKeyB64: String
    ): SecretKey? {
        if (myUid.isBlank() || otherUid.isBlank() || peerPublicKeyB64.isBlank()) return null
        val cacheKey = "$myUid|$otherUid|$peerPublicKeyB64"
        derivedKeyCache[cacheKey]?.let { return it }

        val identity = getOrCreateIdentityKeyPair(myUid) ?: return null
        val derived = E2eeCrypto.deriveConversationKey(
            myPrivateKey = identity.private,
            peerPublicKeyBase64 = peerPublicKeyB64,
            uidA = myUid,
            uidB = otherUid
        ) ?: return null

        derivedKeyCache[cacheKey] = derived
        return derived
    }

    fun clearMemoryKeys() {
        identityCache.clear()
        publicKeyB64Cache.clear()
        derivedKeyCache.clear()
    }

    private fun loadStoredKeyPair(prefs: SharedPreferences, uid: String): KeyPair? {
        val pubB64 = prefs.getString("$PREF_PUBLIC_PREFIX$uid", null) ?: return null
        val ctB64 = prefs.getString("$PREF_PRIV_CT_PREFIX$uid", null) ?: return null
        val ivB64 = prefs.getString("$PREF_PRIV_IV_PREFIX$uid", null) ?: return null

        return runCatching {
            val masterKey = getOrCreateMasterKey()
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            val privBytes = cipher.doFinal(ct)

            val pubKey = E2eeCrypto.decodePublicKey(pubB64) ?: return@runCatching null
            val privKey = E2eeCrypto.decodePrivateKey(privBytes) ?: return@runCatching null
            privBytes.fill(0)
            KeyPair(pubKey, privKey)
        }.getOrNull()
    }

    private fun saveWrappedKeyPair(prefs: SharedPreferences, uid: String, keyPair: KeyPair) {
        val masterKey = getOrCreateMasterKey()
        val privBytes = E2eeCrypto.encodePrivateKey(keyPair.private)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val encryptedPriv = cipher.doFinal(privBytes)
        privBytes.fill(0)

        val pubB64 = E2eeCrypto.encodePublicKey(keyPair.public)
        val ctB64 = Base64.encodeToString(encryptedPriv, Base64.NO_WRAP)
        val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)

        prefs.edit()
            .putString("$PREF_PUBLIC_PREFIX$uid", pubB64)
            .putString("$PREF_PRIV_CT_PREFIX$uid", ctB64)
            .putString("$PREF_PRIV_IV_PREFIX$uid", ivB64)
            .apply()
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
