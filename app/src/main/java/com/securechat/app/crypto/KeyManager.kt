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
 * Manages per-user EC P-256 identity keys and local-only recovery codes wrapped with
 * Android Keystore AES-256-GCM (minSdk 29+), and caches derived conversation keys in memory.
 * No weak server-derivable vaults are used; remote key backup restoration requires the user's
 * high-entropy recovery code.
 */
object KeyManager {
    data class RecoveryRotationResult(
        val keyPair: KeyPair,
        val publicKeyB64: String,
        val recoveryCode: String
    )

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "securechat_e2ee_master_v1"
    private const val PREFS_NAME = "securechat_e2ee_keys"
    private const val PREF_PUBLIC_PREFIX = "pub_"
    private const val PREF_PRIV_CT_PREFIX = "priv_ct_"
    private const val PREF_PRIV_IV_PREFIX = "priv_iv_"
    private const val PREF_HIST_CT_PREFIX = "hist_ct_"
    private const val PREF_HIST_IV_PREFIX = "hist_iv_"
    private const val PREF_HIST_PUB_PREFIX = "hist_pub_"
    private const val PREF_ROTATED_V2_PREFIX = "rot_v2_"
    private const val PREF_RECOVERY_CT_PREFIX = "rec_ct_"
    private const val PREF_RECOVERY_IV_PREFIX = "rec_iv_"
    private const val PREF_NEEDS_RESTORE_PREFIX = "needs_restore_"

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

    fun hasRotatedV2Identity(uid: String): Boolean {
        if (uid.isBlank()) return false
        val prefs = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return false
        return prefs.getBoolean("$PREF_ROTATED_V2_PREFIX$uid", false) &&
            loadStoredKeyPair(prefs, uid) != null
    }

    fun hasLegacyLocalIdentity(uid: String): Boolean {
        if (uid.isBlank()) return false
        val prefs = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return false
        return !prefs.getBoolean("$PREF_ROTATED_V2_PREFIX$uid", false) &&
            loadStoredKeyPair(prefs, uid) != null
    }

    fun needsRecoveryRestore(uid: String): Boolean {
        if (uid.isBlank()) return false
        val prefs = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return false
        return prefs.getBoolean("$PREF_NEEDS_RESTORE_PREFIX$uid", false) && !hasRotatedV2Identity(uid)
    }

    fun setNeedsRecoveryRestore(uid: String, needed: Boolean) {
        if (uid.isBlank()) return
        val prefs = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return
        prefs.edit().putBoolean("$PREF_NEEDS_RESTORE_PREFIX$uid", needed).apply()
    }

    suspend fun getLocalIdentityKeyPair(uid: String): KeyPair? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        identityCache[uid]?.let { return@withContext it }

        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            identityCache[uid]?.let { return@withLock it }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.getBoolean("$PREF_ROTATED_V2_PREFIX$uid", false)) return@withLock null
            val existing = loadStoredKeyPair(prefs, uid) ?: return@withLock null
            val pubB64 = E2eeCrypto.encodePublicKey(existing.public)
            identityCache[uid] = existing
            publicKeyB64Cache[uid] = pubB64
            privateKeyByPubCache["$uid|$pubB64"] = existing.private
            saveHistoricalKey(prefs, uid, pubB64, existing.private)
            existing
        }
    }

    suspend fun getOrCreateIdentityKeyPair(uid: String): KeyPair? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        identityCache[uid]?.let { return@withContext it }

        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            identityCache[uid]?.let { return@withLock it }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val rotatedV2 = prefs.getBoolean("$PREF_ROTATED_V2_PREFIX$uid", false)
            if (rotatedV2) {
                loadStoredKeyPair(prefs, uid)?.let { existing ->
                    val pubB64 = E2eeCrypto.encodePublicKey(existing.public)
                    identityCache[uid] = existing
                    publicKeyB64Cache[uid] = pubB64
                    privateKeyByPubCache["$uid|$pubB64"] = existing.private
                    saveHistoricalKey(prefs, uid, pubB64, existing.private)
                    return@withLock existing
                }
            }
            if (prefs.getBoolean("$PREF_NEEDS_RESTORE_PREFIX$uid", false)) {
                return@withLock null
            }
            rotateIdentityKeyPairLocked(prefs, uid).keyPair
        }
    }

    suspend fun rotateIdentityKeyPair(uid: String): RecoveryRotationResult? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            rotateIdentityKeyPairLocked(prefs, uid)
        }
    }

    private fun rotateIdentityKeyPairLocked(
        prefs: SharedPreferences,
        uid: String
    ): RecoveryRotationResult {
        // Keep any existing local key archived solely inside Android Keystore on this device
        // so pre-rotation local history remains readable here, while retiring it from use.
        loadStoredKeyPair(prefs, uid)?.let { oldPair ->
            val oldPub = E2eeCrypto.encodePublicKey(oldPair.public)
            saveHistoricalKey(prefs, uid, oldPub, oldPair.private)
            privateKeyByPubCache["$uid|$oldPub"] = oldPair.private
        }

        val generated = E2eeCrypto.generateIdentityKeyPair()
        val genPub = E2eeCrypto.encodePublicKey(generated.public)
        val recoveryCode = E2eeCrypto.generateRecoveryCode()

        saveWrappedKeyPair(prefs, uid, generated)
        saveHistoricalKey(prefs, uid, genPub, generated.private)
        saveRecoveryCodeLocked(prefs, uid, recoveryCode)
        prefs.edit()
            .putBoolean("$PREF_ROTATED_V2_PREFIX$uid", true)
            .putBoolean("$PREF_NEEDS_RESTORE_PREFIX$uid", false)
            .apply()

        identityCache[uid] = generated
        publicKeyB64Cache[uid] = genPub
        privateKeyByPubCache["$uid|$genPub"] = generated.private
        invalidateDerivedKeyCache(uid)
        return RecoveryRotationResult(generated, genPub, recoveryCode)
    }

    suspend fun getLocalRecoveryCode(uid: String): String? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.getBoolean("$PREF_ROTATED_V2_PREFIX$uid", false)) return@withLock null
            loadRecoveryCodeLocked(prefs, uid)
        }
    }

    suspend fun getOrCreateLocalRecoveryCode(uid: String): String? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            loadRecoveryCodeLocked(prefs, uid) ?: E2eeCrypto.generateRecoveryCode().also { code ->
                saveRecoveryCodeLocked(prefs, uid, code)
            }
        }
    }

    suspend fun wrapAllLocalKeysWithRecoveryCode(uid: String, recoveryCode: String): Map<String, String> =
        withContext(Dispatchers.IO) {
            if (uid.isBlank()) return@withContext emptyMap()
            val formatted = E2eeCrypto.formatRecoveryCode(recoveryCode) ?: return@withContext emptyMap()
            val ctx = appContext ?: return@withContext emptyMap()
            keyMutex.withLock {
                val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val pairs = collectAllLocalKeyPairsLocked(prefs, uid)
                pairs.mapValues { (_, pair) ->
                    E2eeCrypto.wrapKeyPairWithRecoveryCode(pair, uid, formatted)
                }
            }
        }

    suspend fun getAllCandidatePrivateKeys(uid: String): List<PrivateKey> = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext emptyList()
        val ctx = appContext ?: return@withContext emptyList()
        keyMutex.withLock {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            collectAllLocalKeyPairsLocked(prefs, uid).values.map { it.private }.distinct()
        }
    }

    suspend fun restoreIdentityFromRecoveryCode(
        uid: String,
        remotePublicKeyB64: String,
        remoteVaultPayload: String,
        recoveryCode: String,
        remoteBackups: Map<String, String> = emptyMap()
    ): Boolean = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext false
        val formattedCode = E2eeCrypto.formatRecoveryCode(recoveryCode) ?: return@withContext false

        val candidateMap = LinkedHashMap<String, String>()
        if (remotePublicKeyB64.isNotBlank() && remoteVaultPayload.isNotBlank()) {
            candidateMap[remotePublicKeyB64] = remoteVaultPayload
        }
        remoteBackups.forEach { (pub, payload) ->
            if (pub.isNotBlank() && payload.isNotBlank() && !candidateMap.containsKey(pub)) {
                candidateMap[pub] = payload
            }
        }
        if (candidateMap.isEmpty()) return@withContext false

        val recoveredMap = LinkedHashMap<String, KeyPair>()
        for ((pubB64, payload) in candidateMap) {
            val pair = E2eeCrypto.unwrapKeyPairWithRecoveryCode(
                publicKeyB64 = pubB64,
                vaultPayload = payload,
                uid = uid,
                recoveryCode = formattedCode
            )
            if (pair != null) {
                recoveredMap[pubB64] = pair
            }
        }
        val activePub = when {
            remotePublicKeyB64.isNotBlank() && recoveredMap.containsKey(remotePublicKeyB64) -> remotePublicKeyB64
            else -> recoveredMap.keys.lastOrNull() ?: return@withContext false
        }
        val activePair = recoveredMap[activePub] ?: return@withContext false

        val ctx = appContext ?: return@withContext false
        keyMutex.withLock {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            saveWrappedKeyPair(prefs, uid, activePair)
            recoveredMap.forEach { (pubB64, pair) ->
                saveHistoricalKey(prefs, uid, pubB64, pair.private)
                privateKeyByPubCache["$uid|$pubB64"] = pair.private
            }
            saveRecoveryCodeLocked(prefs, uid, formattedCode)
            prefs.edit()
                .putBoolean("$PREF_ROTATED_V2_PREFIX$uid", true)
                .putBoolean("$PREF_NEEDS_RESTORE_PREFIX$uid", false)
                .apply()

            identityCache[uid] = activePair
            publicKeyB64Cache[uid] = activePub
            invalidateDerivedKeyCache(uid)
            true
        }
    }

    suspend fun getPrivateKeyForPublicKey(
        uid: String,
        expectedPublicKeyB64: String
    ): PrivateKey? = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext null
        if (expectedPublicKeyB64.isBlank()) {
            return@withContext getLocalIdentityKeyPair(uid)?.private
        }

        privateKeyByPubCache["$uid|$expectedPublicKeyB64"]?.let { return@withContext it }

        val active = getLocalIdentityKeyPair(uid)
        if (active != null && E2eeCrypto.encodePublicKey(active.public) == expectedPublicKeyB64) {
            return@withContext active.private
        }

        val ctx = appContext ?: return@withContext null
        keyMutex.withLock {
            privateKeyByPubCache["$uid|$expectedPublicKeyB64"]?.let { return@withLock it }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            loadHistoricalKey(prefs, uid, expectedPublicKeyB64)?.let { archivedPriv ->
                privateKeyByPubCache["$uid|$expectedPublicKeyB64"] = archivedPriv
                return@withLock archivedPriv
            }
            null
        }
    }

    fun getCachedPublicKeyBase64(uid: String): String? {
        if (uid.isBlank()) return null
        publicKeyB64Cache[uid]?.let { return it }
        val prefs = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return null
        if (!prefs.getBoolean("$PREF_ROTATED_V2_PREFIX$uid", false)) return null
        return prefs.getString("$PREF_PUBLIC_PREFIX$uid", null)?.also {
            publicKeyB64Cache[uid] = it
        }
    }

    suspend fun getOrDeriveConversationKey(
        myUid: String,
        otherUid: String,
        peerPublicKeyB64: String,
        expectedMyPublicKeyB64: String = ""
    ): SecretKey? {
        if (myUid.isBlank() || otherUid.isBlank() || peerPublicKeyB64.isBlank()) return null
        val cacheKey = "$myUid|$otherUid|$expectedMyPublicKeyB64|$peerPublicKeyB64"
        derivedKeyCache[cacheKey]?.let { return it }

        val myPrivateKey = getPrivateKeyForPublicKey(
            uid = myUid,
            expectedPublicKeyB64 = expectedMyPublicKeyB64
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

    private fun saveRecoveryCodeLocked(prefs: SharedPreferences, uid: String, recoveryCode: String) {
        encryptWithMasterKeyRetry { masterKey ->
            val plain = recoveryCode.toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val encrypted = cipher.doFinal(plain)
            plain.fill(0)

            prefs.edit()
                .putString("$PREF_RECOVERY_CT_PREFIX$uid", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString("$PREF_RECOVERY_IV_PREFIX$uid", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        }
    }

    private fun loadRecoveryCodeLocked(prefs: SharedPreferences, uid: String): String? {
        val ctB64 = prefs.getString("$PREF_RECOVERY_CT_PREFIX$uid", null) ?: return null
        val ivB64 = prefs.getString("$PREF_RECOVERY_IV_PREFIX$uid", null) ?: return null
        return runCatching {
            val masterKey = getOrCreateMasterKey()
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(ct)
            val code = String(plain, Charsets.UTF_8)
            plain.fill(0)
            E2eeCrypto.formatRecoveryCode(code)
        }.getOrNull()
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
        val pubKeyPref = "$PREF_HIST_PUB_PREFIX${uid}_$keyHash"
        if (prefs.contains(ctKey) && prefs.contains(ivKey)) {
            if (!prefs.contains(pubKeyPref)) {
                prefs.edit().putString(pubKeyPref, pubB64).apply()
            }
            return
        }

        encryptWithMasterKeyRetry { masterKey ->
            val privBytes = E2eeCrypto.encodePrivateKey(privateKey)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val encryptedPriv = cipher.doFinal(privBytes)
            privBytes.fill(0)

            prefs.edit()
                .putString(ctKey, Base64.encodeToString(encryptedPriv, Base64.NO_WRAP))
                .putString(ivKey, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(pubKeyPref, pubB64)
                .apply()
        }
    }

    private fun collectAllLocalKeyPairsLocked(
        prefs: SharedPreferences,
        uid: String
    ): Map<String, KeyPair> {
        val result = LinkedHashMap<String, KeyPair>()
        loadStoredKeyPair(prefs, uid)?.let { active ->
            val pubB64 = E2eeCrypto.encodePublicKey(active.public)
            result[pubB64] = active
        }
        val histPubPrefix = "$PREF_HIST_PUB_PREFIX${uid}_"
        val histCtPrefix = "$PREF_HIST_CT_PREFIX${uid}_"
        val allEntries = prefs.all
        allEntries.forEach { (key, value) ->
            if (key.startsWith(histPubPrefix)) {
                val pubB64 = value as? String ?: return@forEach
                if (!result.containsKey(pubB64)) {
                    val pubKey = E2eeCrypto.decodePublicKey(pubB64) ?: return@forEach
                    val privKey = loadHistoricalKey(prefs, uid, pubB64) ?: return@forEach
                    result[pubB64] = KeyPair(pubKey, privKey)
                }
            }
        }
        // Also ensure in-memory cached historical keys are included if present
        privateKeyByPubCache.forEach { (compositeKey, privKey) ->
            if (compositeKey.startsWith("$uid|")) {
                val pubB64 = compositeKey.removePrefix("$uid|")
                if (pubB64.isNotBlank() && !result.containsKey(pubB64)) {
                    val pubKey = E2eeCrypto.decodePublicKey(pubB64) ?: return@forEach
                    result[pubB64] = KeyPair(pubKey, privKey)
                }
            }
        }
        // Also load any hash-indexed keys directly by reading their public key if missing
        allEntries.keys.filter { it.startsWith(histCtPrefix) }.forEach { ctKey ->
            val hash = ctKey.removePrefix(histCtPrefix)
            val pubKeyPref = "$PREF_HIST_PUB_PREFIX${uid}_$hash"
            val pubB64 = prefs.getString(pubKeyPref, null)
            if (!pubB64.isNullOrBlank() && !result.containsKey(pubB64)) {
                val pubKey = E2eeCrypto.decodePublicKey(pubB64) ?: return@forEach
                val privKey = loadHistoricalKey(prefs, uid, pubB64) ?: return@forEach
                result[pubB64] = KeyPair(pubKey, privKey)
            }
        }
        return result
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
