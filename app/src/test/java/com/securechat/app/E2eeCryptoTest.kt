package com.securechat.app

import com.securechat.app.crypto.E2eeCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class E2eeCryptoTest {

    @Test
    fun deriveSharedSecretAndRoundTripTextAndEmojiMessage() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val alicePub = E2eeCrypto.encodePublicKey(alice.public)
        val bobPub = E2eeCrypto.encodePublicKey(bob.public)

        val aliceKey = E2eeCrypto.deriveConversationKey(alice.private, bobPub, "uid_alice", "uid_bob")
        val bobKey = E2eeCrypto.deriveConversationKey(bob.private, alicePub, "uid_bob", "uid_alice")
        assertNotNull(aliceKey)
        assertNotNull(bobKey)
        assertEquals(aliceKey!!.encoded.toList(), bobKey!!.encoded.toList())

        val aad = E2eeCrypto.buildAad(chatId = "chat_1", messageId = "msg_1", senderId = "uid_alice")
        val plaintext = "Hello Bob! 🔐 Let's meet at 5pm 😀🚀"
        val ciphertext = E2eeCrypto.encrypt(plaintext, aliceKey, aad)

        assertTrue(E2eeCrypto.isCiphertext(ciphertext))
        assertFalse(ciphertext.contains("Hello Bob"))
        assertEquals(plaintext, E2eeCrypto.decrypt(ciphertext, bobKey, aad))
        assertEquals(plaintext, E2eeCrypto.decrypt(ciphertext, aliceKey, aad))
    }

    @Test
    fun encryptAndDecryptImageDataUri() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val aliceKey = E2eeCrypto.deriveConversationKey(
            alice.private,
            E2eeCrypto.encodePublicKey(bob.public),
            "uid_a",
            "uid_b"
        )!!
        val bobKey = E2eeCrypto.deriveConversationKey(
            bob.private,
            E2eeCrypto.encodePublicKey(alice.public),
            "uid_b",
            "uid_a"
        )!!

        val sampleImage = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAA=="
        val aad = E2eeCrypto.buildAad("chat_9", "msg_99", "uid_a")
        val encrypted = E2eeCrypto.encrypt(sampleImage, aliceKey, aad)

        assertTrue(E2eeCrypto.isCiphertext(encrypted))
        assertFalse(encrypted.contains("data:image/jpeg"))
        assertEquals(sampleImage, E2eeCrypto.decrypt(encrypted, bobKey, aad))
    }

    @Test
    fun tamperedAadOrCiphertextFailsAuthentication() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val aliceKey = E2eeCrypto.deriveConversationKey(
            alice.private,
            E2eeCrypto.encodePublicKey(bob.public),
            "uid_a",
            "uid_b"
        )!!
        val bobKey = E2eeCrypto.deriveConversationKey(
            bob.private,
            E2eeCrypto.encodePublicKey(alice.public),
            "uid_b",
            "uid_a"
        )!!

        val aad = E2eeCrypto.buildAad("chat_1", "msg_1", "uid_a")
        val encrypted = E2eeCrypto.encrypt("Sensitive text", aliceKey, aad)

        val wrongChatAad = E2eeCrypto.buildAad("chat_2", "msg_1", "uid_a")
        assertNull(E2eeCrypto.decrypt(encrypted, bobKey, wrongChatAad))

        val tamperedPayload = encrypted.dropLast(2) + if (encrypted.endsWith("AA")) "BB" else "AA"
        assertNull(E2eeCrypto.decrypt(tamperedPayload, bobKey, aad))
    }

    @Test
    fun wrongPeerCannotDecryptMessage() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val eve = E2eeCrypto.generateIdentityKeyPair()

        val aliceBobKey = E2eeCrypto.deriveConversationKey(
            alice.private,
            E2eeCrypto.encodePublicKey(bob.public),
            "uid_alice",
            "uid_bob"
        )!!
        val eveAliceKey = E2eeCrypto.deriveConversationKey(
            eve.private,
            E2eeCrypto.encodePublicKey(alice.public),
            "uid_alice",
            "uid_eve"
        )!!

        val aad = E2eeCrypto.buildAad("chat_ab", "msg_1", "uid_alice")
        val encrypted = E2eeCrypto.encrypt("Secret note", aliceBobKey, aad)
        assertNull(E2eeCrypto.decrypt(encrypted, eveAliceKey, aad))
    }

    @Test
    fun safetyNumberIsSymmetricAndDeterministic() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val aPub = E2eeCrypto.encodePublicKey(alice.public)
        val bPub = E2eeCrypto.encodePublicKey(bob.public)

        val numAB = E2eeCrypto.computeSafetyNumber(aPub, bPub)
        val numBA = E2eeCrypto.computeSafetyNumber(bPub, aPub)
        assertNotNull(numAB)
        assertEquals(numAB, numBA)
        assertNotEquals(aPub, numAB)

        val fp = E2eeCrypto.computeKeyFingerprint(aPub)
        assertNotNull(fp)
        assertEquals(fp, E2eeCrypto.computeKeyFingerprint(aPub))
    }

    @Test
    fun recoveryCodeHasHighEntropyAndNormalizesCleanly() {
        val code1 = E2eeCrypto.generateRecoveryCode()
        val code2 = E2eeCrypto.generateRecoveryCode()
        assertNotEquals(code1, code2)
        // 8 groups of 4 = 32 chars + 7 hyphens = 39 chars (160 bits of entropy)
        assertEquals(39, code1.length)
        assertEquals(8, code1.split('-').size)

        val normalizedFromMessy = E2eeCrypto.normalizeRecoveryCode(
            code1.lowercase().replace("-", " ").replace('0', 'o')
        )
        assertNotNull(normalizedFromMessy)
        assertEquals(code1, E2eeCrypto.formatRecoveryCode(normalizedFromMessy!!))
        assertNull(E2eeCrypto.normalizeRecoveryCode("SHORT-CODE"))
    }

    @Test
    fun recoveryBackupWrapAndUnwrapRecoversIdentityAcrossDevices() {
        val aliceDevice1 = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val alicePub = E2eeCrypto.encodePublicKey(aliceDevice1.public)
        val bobPub = E2eeCrypto.encodePublicKey(bob.public)
        val recoveryCode = E2eeCrypto.generateRecoveryCode()

        // Bob encrypts a message to Alice's rotated public key
        val bobKey = E2eeCrypto.deriveConversationKey(bob.private, alicePub, "uid_bob", "uid_alice")!!
        val aad = E2eeCrypto.buildAad("chat_ab", "msg_post_rot_1", "uid_bob")
        val cipher = E2eeCrypto.encrypt("Message readable after recovery restore", bobKey, aad)

        // Alice backs up her keypair wrapped solely by her high-entropy recovery code
        val wrapped = E2eeCrypto.wrapKeyPairWithRecoveryCode(aliceDevice1, "uid_alice", recoveryCode)
        assertTrue(wrapped.startsWith(E2eeCrypto.VAULT_V2_PREFIX))
        assertFalse(wrapped.contains(recoveryCode))

        val aliceDevice2 = E2eeCrypto.unwrapKeyPairWithRecoveryCode(
            publicKeyB64 = alicePub,
            vaultPayload = wrapped,
            uid = "uid_alice",
            recoveryCode = recoveryCode.lowercase().replace("-", "")
        )
        assertNotNull(aliceDevice2)
        assertEquals(alicePub, E2eeCrypto.encodePublicKey(aliceDevice2!!.public))

        val device2Key = E2eeCrypto.deriveConversationKey(aliceDevice2.private, bobPub, "uid_alice", "uid_bob")!!
        assertEquals("Message readable after recovery restore", E2eeCrypto.decrypt(cipher, device2Key, aad))
    }

    @Test
    fun recoveryBackupRejectsWrongCodeWrongUidTamperedPayloadAndLegacyVault() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val alicePub = E2eeCrypto.encodePublicKey(alice.public)
        val recoveryCode = E2eeCrypto.generateRecoveryCode()
        val wrongCode = E2eeCrypto.generateRecoveryCode()
        val wrapped = E2eeCrypto.wrapKeyPairWithRecoveryCode(alice, "uid_alice", recoveryCode)

        assertNull(E2eeCrypto.unwrapKeyPairWithRecoveryCode(alicePub, wrapped, "uid_alice", wrongCode))
        assertNull(E2eeCrypto.unwrapKeyPairWithRecoveryCode(alicePub, wrapped, "uid_attacker", recoveryCode))
        assertNull(E2eeCrypto.unwrapKeyPairWithRecoveryCode(alicePub, "vlt:v1:ivpart:cipherpart", "uid_alice", recoveryCode))

        val tampered = wrapped.dropLast(2) + if (wrapped.endsWith("AA")) "BB" else "AA"
        assertNull(E2eeCrypto.unwrapKeyPairWithRecoveryCode(alicePub, tampered, "uid_alice", recoveryCode))
    }

    @Test
    fun keyRotationRetiresOldKeyAndSeparatesPreAndPostRotationMessages() {
        val aliceOldCompromised = E2eeCrypto.generateIdentityKeyPair()
        val aliceRotated = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val oldPub = E2eeCrypto.encodePublicKey(aliceOldCompromised.public)
        val newPub = E2eeCrypto.encodePublicKey(aliceRotated.public)
        val bobPub = E2eeCrypto.encodePublicKey(bob.public)
        assertNotEquals(oldPub, newPub)

        val recoveryCode = E2eeCrypto.generateRecoveryCode()
        val newBackup = E2eeCrypto.wrapKeyPairWithRecoveryCode(aliceRotated, "uid_alice", recoveryCode)

        val bobOldKey = E2eeCrypto.deriveConversationKey(bob.private, oldPub, "uid_bob", "uid_alice")!!
        val bobNewKey = E2eeCrypto.deriveConversationKey(bob.private, newPub, "uid_bob", "uid_alice")!!

        val preRotationAad = E2eeCrypto.buildAad("chat_ab", "msg_old", "uid_bob")
        val postRotationAad = E2eeCrypto.buildAad("chat_ab", "msg_new", "uid_bob")
        val preRotationCipher = E2eeCrypto.encrypt("Old pre-rotation message", bobOldKey, preRotationAad)
        val postRotationCipher = E2eeCrypto.encrypt("New post-rotation message", bobNewKey, postRotationAad)

        // Fresh device restores only the new rotated keypair with the recovery code:
        val aliceDevice2 = E2eeCrypto.unwrapKeyPairWithRecoveryCode(newPub, newBackup, "uid_alice", recoveryCode)!!
        val device2NewKey = E2eeCrypto.deriveConversationKey(aliceDevice2.private, bobPub, "uid_alice", "uid_bob")!!

        // Post-rotation messages decrypt; pre-rotation messages encrypted under retired key cannot be decrypted.
        assertEquals("New post-rotation message", E2eeCrypto.decrypt(postRotationCipher, device2NewKey, postRotationAad))
        assertNull(E2eeCrypto.decrypt(preRotationCipher, device2NewKey, preRotationAad))

        // Attacker holding compromised old key cannot decrypt post-rotation messages.
        val oldDerivedKey = E2eeCrypto.deriveConversationKey(aliceOldCompromised.private, bobPub, "uid_alice", "uid_bob")!!
        assertNull(E2eeCrypto.decrypt(postRotationCipher, oldDerivedKey, postRotationAad))
    }

    @Test
    fun encryptsAndDecryptsEmojisAndReactionsWithStrictAad() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val aliceKey = E2eeCrypto.deriveConversationKey(
            alice.private,
            E2eeCrypto.encodePublicKey(bob.public),
            "uid_alice",
            "uid_bob"
        )!!
        val bobKey = E2eeCrypto.deriveConversationKey(
            bob.private,
            E2eeCrypto.encodePublicKey(alice.public),
            "uid_bob",
            "uid_alice"
        )!!

        // Single emojis / Unicode sequences are encrypted end-to-end
        val msgAad = E2eeCrypto.buildAad("chat_ab", "msg_emoji_1", "uid_alice")
        val emojiPlain = "😢"
        val emojiCipher = E2eeCrypto.encrypt(emojiPlain, aliceKey, msgAad)
        assertTrue(E2eeCrypto.isCiphertext(emojiCipher))
        assertFalse(emojiCipher.contains(emojiPlain))
        assertEquals(emojiPlain, E2eeCrypto.decrypt(emojiCipher, bobKey, msgAad))

        // Reactions use distinct reaction AAD domain and hide reaction keys in ciphertext
        val bobReactAad = E2eeCrypto.buildReactionAad("chat_ab", "msg_emoji_1", "uid_bob")
        val reactCipher = E2eeCrypto.encrypt("sad", bobKey, bobReactAad)
        assertTrue(E2eeCrypto.isCiphertext(reactCipher))
        assertFalse(reactCipher.contains("sad"))
        assertEquals("sad", E2eeCrypto.decrypt(reactCipher, aliceKey, bobReactAad))

        // Cross-message and cross-user AAD tampering must fail
        val wrongUserAad = E2eeCrypto.buildReactionAad("chat_ab", "msg_emoji_1", "uid_alice")
        val wrongMsgAad = E2eeCrypto.buildReactionAad("chat_ab", "msg_other", "uid_bob")
        assertNull(E2eeCrypto.decrypt(reactCipher, aliceKey, wrongUserAad))
        assertNull(E2eeCrypto.decrypt(reactCipher, aliceKey, wrongMsgAad))
        assertNull(E2eeCrypto.decrypt(reactCipher, aliceKey, msgAad))
    }
}
