package com.securechat.app.crypto

import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End Encryption engine using ECDH (P-256 / secp256r1), RFC 5869 HKDF-SHA256,
 * and AES-256-GCM authenticated encryption with Associated Authenticated Data (AAD).
 */
object E2eeCrypto {
    const val E2EE_PREFIX = "e2ee:v1:"
    const val VAULT_V2_PREFIX = "vlt:v2:"
    private const val CURVE_NAME = "secp256r1"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val VAULT_SALT_BYTES = 16
    private const val RECOVERY_CODE_CHARS = 32
    private const val RECOVERY_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val AES_KEY_BYTES = 32
    private val HKDF_SALT = "SecureChat-E2EE-v1-salt".toByteArray(StandardCharsets.UTF_8)
    private val secureRandom = SecureRandom()

    fun generateIdentityKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec(CURVE_NAME), secureRandom)
        return generator.generateKeyPair()
    }

    fun encodePublicKey(publicKey: PublicKey): String =
        Base64.getEncoder().withoutPadding().encodeToString(publicKey.encoded)

    fun encodePrivateKey(privateKey: PrivateKey): ByteArray = privateKey.encoded

    fun decodePublicKey(base64Key: String): PublicKey? = runCatching {
        val trimmed = base64Key.trim()
        if (trimmed.isEmpty()) return@runCatching null
        val bytes = decodeFlexibleBase64(trimmed)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }.getOrNull()

    fun decodePrivateKey(pkcs8Bytes: ByteArray): PrivateKey? = runCatching {
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8Bytes))
    }.getOrNull()

    fun deriveConversationKey(
        myPrivateKey: PrivateKey,
        peerPublicKeyBase64: String,
        uidA: String,
        uidB: String
    ): SecretKey? = runCatching {
        val peerPublicKey = decodePublicKey(peerPublicKeyBase64) ?: return@runCatching null
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(myPrivateKey)
        agreement.doPhase(peerPublicKey, true)
        val sharedSecret = agreement.generateSecret()

        val sortedIds = listOf(uidA, uidB).sorted().joinToString(":")
        val info = "SecureChat-AES256GCM|$sortedIds".toByteArray(StandardCharsets.UTF_8)
        val aesKeyBytes = hkdfSha256(
            ikm = sharedSecret,
            salt = HKDF_SALT,
            info = info,
            length = AES_KEY_BYTES
        )
        sharedSecret.fill(0)
        SecretKeySpec(aesKeyBytes, "AES")
    }.getOrNull()

    fun buildAad(chatId: String, messageId: String, senderId: String): ByteArray =
        "$chatId|$messageId|$senderId".toByteArray(StandardCharsets.UTF_8)

    fun buildReactionAad(chatId: String, messageId: String, reactorUid: String): ByteArray =
        "react|$chatId|$messageId|$reactorUid".toByteArray(StandardCharsets.UTF_8)

    fun isCiphertext(value: String?): Boolean =
        value != null && value.startsWith(E2EE_PREFIX)

    fun encrypt(plaintext: String, key: SecretKey, aad: ByteArray): String {
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))

        val encoder = Base64.getUrlEncoder().withoutPadding()
        return E2EE_PREFIX + encoder.encodeToString(iv) + ":" + encoder.encodeToString(ciphertext)
    }

    fun decrypt(payload: String, key: SecretKey, aad: ByteArray): String? = runCatching {
        if (!payload.startsWith(E2EE_PREFIX)) return@runCatching null
        val body = payload.removePrefix(E2EE_PREFIX)
        val sep = body.indexOf(':')
        if (sep <= 0 || sep >= body.length - 1) return@runCatching null

        val iv = decodeFlexibleBase64(body.substring(0, sep))
        val ciphertext = decodeFlexibleBase64(body.substring(sep + 1))
        if (iv.size != GCM_IV_BYTES) return@runCatching null

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val plaintextBytes = cipher.doFinal(ciphertext)
        String(plaintextBytes, StandardCharsets.UTF_8)
    }.getOrNull()

    /**
     * Produces a symmetric, human-comparable 32-digit numeric safety number (grouped in 4s)
     * from two identity public keys.
     */
    fun computeSafetyNumber(publicKeyA: String?, publicKeyB: String?): String? {
        val a = publicKeyA?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val b = publicKeyB?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val ordered = listOf(a, b).sorted()
        val digest = MessageDigest.getInstance("SHA-256").digest(
            (ordered[0] + "|" + ordered[1]).toByteArray(StandardCharsets.UTF_8)
        )
        return formatNumericDigest(digest, groups = 8)
    }

    /**
     * Produces a short 16-digit identity key fingerprint for display if needed.
     */
    fun computeKeyFingerprint(publicKey: String?): String? {
        val trimmed = publicKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(trimmed.toByteArray(StandardCharsets.UTF_8))
        return formatNumericDigest(digest, groups = 4)
    }

    /**
     * Encrypts an EC identity KeyPair into a portable UID-bound AES-256-GCM vault envelope
     * so additional devices or app reinstalls for the same user can recover their identity key.
     */
    /**
     * Generates a 160-bit random recovery code (32 Crockford Base32 characters in 8 groups of 4).
     * This secret is held only by the user and never stored on the server.
     */
    fun generateRecoveryCode(): String {
        val raw = ByteArray(20)
        secureRandom.nextBytes(raw)
        return try {
            val sb = StringBuilder(RECOVERY_CODE_CHARS + 7)
            var buffer = 0
            var bitsLeft = 0
            for (b in raw) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bitsLeft += 8
                while (bitsLeft >= 5) {
                    val idx = (buffer ushr (bitsLeft - 5)) and 0x1F
                    bitsLeft -= 5
                    if (sb.length % 5 == 4) sb.append('-')
                    sb.append(RECOVERY_ALPHABET[idx])
                }
            }
            sb.toString()
        } finally {
            raw.fill(0)
        }
    }

    /**
     * Normalizes a user-entered recovery code (strips hyphens/whitespace, uppercases, maps O->0, I/L->1)
     * and returns null if it does not contain exactly 32 valid Crockford Base32 characters (160 bits).
     */
    fun normalizeRecoveryCode(input: String): String? {
        val normalized = StringBuilder(RECOVERY_CODE_CHARS)
        for (ch in input) {
            if (ch == '-' || ch.isWhitespace()) continue
            val mapped = when (val upper = ch.uppercaseChar()) {
                'O' -> '0'
                'I', 'L' -> '1'
                else -> upper
            }
            if (mapped !in RECOVERY_ALPHABET) return null
            normalized.append(mapped)
        }
        return if (normalized.length == RECOVERY_CODE_CHARS) normalized.toString() else null
    }

    fun formatRecoveryCode(normalizedOrFormatted: String): String? {
        val normalized = normalizeRecoveryCode(normalizedOrFormatted) ?: return null
        return normalized.chunked(4).joinToString("-")
    }

    fun wrapKeyPairWithRecoveryCode(keyPair: KeyPair, uid: String, recoveryCode: String): String {
        val normalizedCode = normalizeRecoveryCode(recoveryCode)
            ?: throw IllegalArgumentException("Invalid recovery code format")
        val pubB64 = encodePublicKey(keyPair.public)
        val salt = ByteArray(VAULT_SALT_BYTES).also { secureRandom.nextBytes(it) }
        val wrappingKey = deriveRecoveryWrappingKey(uid, normalizedCode, salt)
        val aad = "vault:v2|$uid|$pubB64".toByteArray(StandardCharsets.UTF_8)
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val privBytes = encodePrivateKey(keyPair.private)
        val ciphertext = cipher.doFinal(privBytes)
        privBytes.fill(0)

        val encoder = Base64.getUrlEncoder().withoutPadding()
        return VAULT_V2_PREFIX +
            encoder.encodeToString(salt) + ":" +
            encoder.encodeToString(iv) + ":" +
            encoder.encodeToString(ciphertext)
    }

    fun unwrapKeyPairWithRecoveryCode(
        publicKeyB64: String,
        vaultPayload: String,
        uid: String,
        recoveryCode: String
    ): KeyPair? = runCatching {
        if (publicKeyB64.isBlank() || !vaultPayload.startsWith(VAULT_V2_PREFIX)) return@runCatching null
        val normalizedCode = normalizeRecoveryCode(recoveryCode) ?: return@runCatching null
        val parts = vaultPayload.removePrefix(VAULT_V2_PREFIX).split(':')
        if (parts.size != 3 || parts.any { it.isBlank() }) return@runCatching null

        val salt = decodeFlexibleBase64(parts[0])
        val iv = decodeFlexibleBase64(parts[1])
        val ciphertext = decodeFlexibleBase64(parts[2])
        if (salt.size != VAULT_SALT_BYTES || iv.size != GCM_IV_BYTES) return@runCatching null

        val wrappingKey = deriveRecoveryWrappingKey(uid, normalizedCode, salt)
        val aad = "vault:v2|$uid|$publicKeyB64".toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val privBytes = cipher.doFinal(ciphertext)

        val pubKey = decodePublicKey(publicKeyB64) ?: return@runCatching null
        val privKey = decodePrivateKey(privBytes) ?: return@runCatching null
        privBytes.fill(0)
        KeyPair(pubKey, privKey)
    }.getOrNull()

    private fun deriveRecoveryWrappingKey(uid: String, normalizedCode: String, salt: ByteArray): SecretKey {
        val ikm = normalizedCode.toByteArray(StandardCharsets.UTF_8)
        val info = "SecureChat-RecoveryVault-v2|$uid".toByteArray(StandardCharsets.UTF_8)
        val keyBytes = hkdfSha256(ikm = ikm, salt = salt, info = info, length = AES_KEY_BYTES)
        ikm.fill(0)
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun formatNumericDigest(digest: ByteArray, groups: Int): String {
        val blocks = ArrayList<String>(groups)
        for (i in 0 until groups) {
            val idx = i * 2
            val value = ((digest[idx].toInt() and 0xFF) shl 8) or (digest[idx + 1].toInt() and 0xFF)
            blocks.add("%04d".format(value % 10_000))
        }
        return blocks.joinToString(" ")
    }

    private fun decodeFlexibleBase64(input: String): ByteArray {
        return try {
            Base64.getUrlDecoder().decode(input)
        } catch (_: IllegalArgumentException) {
            Base64.getDecoder().decode(input)
        }
    }

    /**
     * RFC 5869 HKDF-SHA256 Extract + Expand (valid up to 255 * 32 bytes).
     */
    private fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int
    ): ByteArray {
        val macExtract = Mac.getInstance("HmacSHA256")
        macExtract.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = macExtract.doFinal(ikm)

        val macExpand = Mac.getInstance("HmacSHA256")
        macExpand.init(SecretKeySpec(prk, "HmacSHA256"))

        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1

        while (offset < length) {
            macExpand.reset()
            macExpand.update(t)
            macExpand.update(info)
            macExpand.update(counter.toByte())
            t = macExpand.doFinal()
            val copyLen = minOf(t.size, length - offset)
            System.arraycopy(t, 0, result, offset, copyLen)
            offset += copyLen
            counter++
        }
        prk.fill(0)
        t.fill(0)
        return result
    }
}
