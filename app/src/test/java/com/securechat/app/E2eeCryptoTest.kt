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
}
