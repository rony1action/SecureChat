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
import java.security.MessageDigest
import java.security.PrivateKey
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Manages per-user EC P-256 identity keys wrapped locally with Android Keystore AES-256-GCM
 * (API 23+ / minSdk 29+), supports encrypted multi-device key vault recovery & archived
 * historical keys, and caches derived conversation keys in memory.
 */
object KeyManager {
    data class RemoteKeyVault(
        val publicKey: String = "",
        val keyVault: String = "",
        val keyVaults: Map<String, String> = emptyMap()
    )

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "securechat_e2ee_master_v1"
    private const val PREFS_NAME = "securechat_e2ee_keys"
    private const val PREF_PUBLIC_PREFIX = "pub_"
    private const val PREF_PRIV_CT_PREFIX = "priv_ct_"
    private const val PREF_PRIV_IV_PREFIX = "priv_iv_"
    private const val PREF_HIST_CT_PREFIX = "hist_ct_"
    private const val PREF_HIST_IV_PREFIX = "hist_iv_"

    @Volatile
    private var appContext: Context? = null
    private val keyMutex = Mutex()
    private val identityCache = ConcurrentHashMap<String, KeyPair>()
    private val publicKeyB64Cache = ConcurrentHashMap<String, String>()
    private val privateKeyByPubCache = ConcurrentHashMap<String, PrivateKey>()
    private val derivedKeyCache = ConcurrentHashMap<String, SecretKey>()

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    suspend fun getOrCreateIdentityKeyPair(
        uid: String,
        vaultContext: String = "",
        remoteVaultSupplier: (suspend () -> RemoteKeyVault?)? = null
    ): KeyPair? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        identityCache[uid]?.let { return@withContext it }

        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            identityCache[uid]?.let { return@withLock it }

            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val localExisting = loadStoredKeyPair(prefs, uid)
            if (localExisting != null) {
                val localPub = E2eeCrypto.encodePublicKey(localExisting.public)
                identityCache[uid] = localExisting
                publicKeyB64Cache[uid] = localPub
                privateKeyByPubCache["$uid|$localPub"] = localExisting.private
                saveHistoricalKey(prefs, uid, localPub, localExisting.private)
                return@withLock localExisting
            }

            // Try recovering from remote encrypted vault before generating a brand-new keypair.
            val remote = if (vaultContext.isNotBlank()) remoteVaultSupplier?.invoke() else null
            val activeRemoteVault = remote?.let {
                it.keyVaults[it.publicKey]?.takeIf { v -> v.isNotBlank() } ?: it.keyVault
            }.orEmpty()
            if (remote != null && remote.publicKey.isNotBlank() && activeRemoteVault.isNotBlank()) {
                val recovered = E2eeCrypto.unwrapKeyPairFromVault(
                    publicKeyB64 = remote.publicKey,
                    vaultPayload = activeRemoteVault,
                    uid = uid,
                    vaultContext = vaultContext
                )
                if (recovered != null) {
                    saveWrappedKeyPair(prefs, uid, recovered)
                    saveHistoricalKey(prefs, uid, remote.publicKey, recovered.private)
                    importRemoteKeyHistory(prefs, uid, remote, vaultContext)
                    identityCache[uid] = recovered
                    publicKeyB64Cache[uid] = remote.publicKey
                    privateKeyByPubCache["$uid|${remote.publicKey}"] = recovered.private
                    return@withLock recovered
                }
            }

            val generated = E2eeCrypto.generateIdentityKeyPair()
            val genPub = E2eeCrypto.encodePublicKey(generated.public)
            saveWrappedKeyPair(prefs, uid, generated)
            saveHistoricalKey(prefs, uid, genPub, generated.private)
            if (remote != null && vaultContext.isNotBlank()) {
                importRemoteKeyHistory(prefs, uid, remote, vaultContext)
            }
            identityCache[uid] = generated
            publicKeyB64Cache[uid] = genPub
            privateKeyByPubCache["$uid|$genPub"] = generated.private
            generated
        }
    }

    suspend fun getPrivateKeyForPublicKey(
        uid: String,
        expectedPublicKeyB64: String,
        vaultContext: String = "",
        remoteVaultSupplier: (suspend () -> RemoteKeyVault?)? = null
    ): PrivateKey? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        if (expectedPublicKeyB64.isBlank()) {
            return@withContext getOrCreateIdentityKeyPair(uid, vaultContext, remoteVaultSupplier)?.private
        }

        privateKeyByPubCache["$uid|$expectedPublicKeyB64"]?.let { return@withContext it }

        val active = getOrCreateIdentityKeyPair(uid, vaultContext, remoteVaultSupplier)
        if (active != null && E2eeCrypto.encodePublicKey(active.public) == expectedPublicKeyB64) {
            return@withContext active.private
        }

        val ctx = appContext ?: return@withContext active?.private
        keyMutex.withLock {
            privateKeyByPubCache["$uid|$expectedPublicKeyB64"]?.let { return@withLock it }

            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            loadHistoricalKey(prefs, uid, expectedPublicKeyB64)?.let { archivedPriv ->
                privateKeyByPubCache["$uid|$expectedPublicKeyB64"] = archivedPriv
                return@withLock archivedPriv
            }

            if (vaultContext.isNotBlank() && remoteVaultSupplier != null) {
                val remote = remoteVaultSupplier.invoke()
                if (remote != null) {
                    val payload = remote.keyVaults[expectedPublicKeyB64]
                        ?: if (remote.publicKey == expectedPublicKeyB64) remote.keyVault else null
                    if (!payload.isNullOrBlank()) {
                        val recovered = E2eeCrypto.unwrapKeyPairFromVault(
                            publicKeyB64 = expectedPublicKeyB64,
                            vaultPayload = payload,
                            uid = uid,
                            vaultContext = vaultContext
                        )
                        if (recovered != null) {
                            saveHistoricalKey(prefs, uid, expectedPublicKeyB64, recovered.private)
                            privateKeyByPubCache["$uid|$expectedPublicKeyB64"] = recovered.private
                            return@withLock recovered.private
                        }
                    }
                }
            }

            active?.private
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
        peerPublicKeyB64: String,
        expectedMyPublicKeyB64: String = "",
        vaultContext: String = "",
        remoteVaultSupplier: (suspend () -> RemoteKeyVault?)? = null
    ): SecretKey? {
        if (myUid.isBlank() || otherUid.isBlank() || peerPublicKeyB64.isBlank()) return null
        val cacheKey = "$myUid|$otherUid|$expectedMyPublicKeyB64|$peerPublicKeyB64"
        derivedKeyCache[cacheKey]?.let { return it }

        val myPrivateKey = getPrivateKeyForPublicKey(
            uid = myUid,
            expectedPublicKeyB64 = expectedMyPublicKeyB64,
            vaultContext = vaultContext,
            remoteVaultSupplier = remoteVaultSupplier
        ) ?: return null

        val derived = E2eeCrypto.deriveConversationKey(
            myPrivateKey = myPrivateKey,
            peerPublicKeyBase64 = peerPublicKeyB64,
            uidA = myUid,
            uidB = otherUid
        ) ?: return null

        derivedKeyCache[cacheKey] = derived
        return derived
    }

    fun invalidateDerivedKeyCache(myUid: String) {
        derivedKeyCache.keys.removeIf { it.startsWith("$myUid|") }
    }

    fun clearMemoryKeys() {
        identityCache.clear()
        publicKeyB64Cache.clear()
        privateKeyByPubCache.clear()
        derivedKeyCache.clear()
    }

    private fun importRemoteKeyHistory(
        prefs: SharedPreferences,
        uid: String,
        remote: RemoteKeyVault,
        vaultContext: String
    ) {
        remote.keyVaults.forEach { (pubB64, payload) ->
            val recovered = E2eeCrypto.unwrapKeyPairFromVault(pubB64, payload, uid, vaultContext)
            if (recovered != null) {
                saveHistoricalKey(prefs, uid, pubB64, recovered.private)
                privateKeyByPubCache["$uid|$pubB64"] = recovered.private
            }
        }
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
        encryptWithMasterKeyRetry { masterKey ->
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
    }

    private fun saveHistoricalKey(
        prefs: SharedPreferences,
        uid: String,
        pubB64: String,
        privateKey: PrivateKey
    ) {
        val keyHash = shortKeyHash(pubB64)
        val ctKey = "$PREF_HIST_CT_PREFIX${uid}_$keyHash"
        val ivKey = "$PREF_HIST_IV_PREFIX${uid}_$keyHash"
        if (prefs.contains(ctKey) && prefs.contains(ivKey)) return

        encryptWithMasterKeyRetry { masterKey ->
            val privBytes = E2eeCrypto.encodePrivateKey(privateKey)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val encryptedPriv = cipher.doFinal(privBytes)
            privBytes.fill(0)

            prefs.edit()
                .putString(ctKey, Base64.encodeToString(encryptedPriv, Base64.NO_WRAP))
                .putString(ivKey, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        }
    }

    private fun encryptWithMasterKeyRetry(block: (SecretKey) -> Unit) {
        runCatching {
            block(getOrCreateMasterKey())
        }.onFailure {
            runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(MASTER_KEY_ALIAS)
                }
                block(getOrCreateMasterKey())
            }
        }
    }

    private fun loadHistoricalKey(
        prefs: SharedPreferences,
        uid: String,
        pubB64: String
    ): PrivateKey? {
        val keyHash = shortKeyHash(pubB64)
        val ctB64 = prefs.getString("$PREF_HIST_CT_PREFIX${uid}_$keyHash", null) ?: return null
        val ivB64 = prefs.getString("$PREF_HIST_IV_PREFIX${uid}_$keyHash", null) ?: return null

        return runCatching {
            val masterKey = getOrCreateMasterKey()
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            val privBytes = cipher.doFinal(ct)
            val privKey = E2eeCrypto.decodePrivateKey(privBytes)
            privBytes.fill(0)
            privKey
        }.getOrNull()
    }

    private fun shortKeyHash(pubB64: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(pubB64.toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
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
