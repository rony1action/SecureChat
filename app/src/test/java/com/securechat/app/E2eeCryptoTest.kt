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
    fun keyVaultWrapAndUnwrapRecoversIdentityAcrossDevicesAndDecryptsHistory() {
        val aliceDevice1 = E2eeCrypto.generateIdentityKeyPair()
        val bob = E2eeCrypto.generateIdentityKeyPair()
        val alicePub = E2eeCrypto.encodePublicKey(aliceDevice1.public)
        val bobPub = E2eeCrypto.encodePublicKey(bob.public)
        val vaultCtx = "test-client-context"

        // Bob encrypts a message to Alice's Device 1 public key
        val bobKey = E2eeCrypto.deriveConversationKey(bob.private, alicePub, "uid_bob", "uid_alice")!!
        val aad = E2eeCrypto.buildAad("chat_ab", "msg_hist_1", "uid_bob")
        val cipher = E2eeCrypto.encrypt("Historic message readable on Device 2", bobKey, aad)

        // Alice logs into Device 2 and recovers her KeyPair from keyVault
        val wrapped = E2eeCrypto.wrapKeyPairForVault(aliceDevice1, "uid_alice", vaultCtx)
        assertTrue(wrapped.startsWith(E2eeCrypto.VAULT_PREFIX))

        val aliceDevice2 = E2eeCrypto.unwrapKeyPairFromVault(alicePub, wrapped, "uid_alice", vaultCtx)
        assertNotNull(aliceDevice2)
        assertEquals(alicePub, E2eeCrypto.encodePublicKey(aliceDevice2!!.public))

        val device2Key = E2eeCrypto.deriveConversationKey(aliceDevice2.private, bobPub, "uid_alice", "uid_bob")!!
        assertEquals("Historic message readable on Device 2", E2eeCrypto.decrypt(cipher, device2Key, aad))
    }

    @Test
    fun vaultUnwrapRejectsWrongUid() {
        val alice = E2eeCrypto.generateIdentityKeyPair()
        val alicePub = E2eeCrypto.encodePublicKey(alice.public)
        val wrapped = E2eeCrypto.wrapKeyPairForVault(alice, "uid_alice", "test-client-context")

        assertNull(E2eeCrypto.unwrapKeyPairFromVault(alicePub, wrapped, "uid_attacker", "test-client-context"))
    }

    @Test
    fun clearDataAndReloginRecoverVaultAndDecryptBothDirections() {
        val aliceOriginal = E2eeCrypto.generateIdentityKeyPair()
        val bobOriginal = E2eeCrypto.generateIdentityKeyPair()
        val alicePub = E2eeCrypto.encodePublicKey(aliceOriginal.public)
        val bobPub = E2eeCrypto.encodePublicKey(bobOriginal.public)
        val vaultCtx = "test-client-context"

        val aliceVault = E2eeCrypto.wrapKeyPairForVault(aliceOriginal, "uid_alice", vaultCtx)
        val initialAliceKey = E2eeCrypto.deriveConversationKey(
            aliceOriginal.private, bobPub, "uid_alice", "uid_bob"
        )!!
        val initialBobKey = E2eeCrypto.deriveConversationKey(
            bobOriginal.private, alicePub, "uid_bob", "uid_alice"
        )!!

        val sentAad = E2eeCrypto.buildAad("chat_ab", "msg_out_1", "uid_alice")
        val recvAad = E2eeCrypto.buildAad("chat_ab", "msg_in_1", "uid_bob")
        val sentCipher = E2eeCrypto.encrypt("My own old message", initialAliceKey, sentAad)
        val recvCipher = E2eeCrypto.encrypt("Peer old message", initialBobKey, recvAad)

        // Simulate clearing app data / logging out on device and logging back in with zero local prefs:
        // Only uid + Firestore publicKey + keyVault are available after login.
        val aliceAfterRelogin = E2eeCrypto.unwrapKeyPairFromVault(alicePub, aliceVault, "uid_alice", vaultCtx)!!
        val recoveredKey = E2eeCrypto.deriveConversationKey(
            aliceAfterRelogin.private, bobPub, "uid_alice", "uid_bob"
        )!!

        assertEquals("My own old message", E2eeCrypto.decrypt(sentCipher, recoveredKey, sentAad))
        assertEquals("Peer old message", E2eeCrypto.decrypt(recvCipher, recoveredKey, recvAad))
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
