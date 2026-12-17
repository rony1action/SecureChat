package com.securechat.app

import com.google.firebase.Timestamp
import com.securechat.app.data.model.Chat
import com.securechat.app.data.model.LastMessage
import com.securechat.app.data.repository.ChatRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Date

class ChatRepositoryLogicTest {

    @Test
    fun parseLastMessageUsesEmbeddedIdAndFallsBackToLegacyId() {
        val ts = Timestamp(Date(1_700_000_000_000L))
        val embedded = ChatRepository.parseLastMessage(
            raw = mapOf(
                "id" to "msg_new",
                "text" to "Hello",
                "senderId" to "uid_a",
                "timestamp" to ts,
                "status" to "seen"
            ),
            fallbackId = "msg_legacy"
        )
        assertNotNull(embedded)
        assertEquals("msg_new", embedded!!.id)
        assertEquals("Hello", embedded.text)

        val legacy = ChatRepository.parseLastMessage(
            raw = mapOf(
                "text" to "Legacy message",
                "senderId" to "uid_b",
                "timestamp" to ts
            ),
            fallbackId = "msg_legacy"
        )
        assertNotNull(legacy)
        assertEquals("msg_legacy", legacy!!.id)
    }

    @Test
    fun parseLastMessageReturnsNullForEmptyPayload() {
        assertNull(ChatRepository.parseLastMessage(null))
        assertNull(ChatRepository.parseLastMessage(emptyMap<String, Any>()))
    }

    @Test
    fun pickPreferredChatIdPrefersPopulatedPreviousConversationOverEmptyGhostChat() {
        val chosen = ChatRepository.pickPreferredChatId(
            listOf(
                ChatRepository.Companion.ChatCandidate(id = "empty_newer", hasLastMessage = false, activityMillis = 2_000L),
                ChatRepository.Companion.ChatCandidate(id = "real_older", hasLastMessage = true, activityMillis = 1_000L),
                ChatRepository.Companion.ChatCandidate(id = "real_latest", hasLastMessage = true, activityMillis = 1_500L)
            )
        )
        assertEquals("real_latest", chosen)
    }

    @Test
    fun chatLastActivityAtUsesLastMessageTimestampWhenPresent() {
        val created = Timestamp(Date(1_000_000L))
        val lastMsgTime = Timestamp(Date(5_000_000L))

        val withMsg = Chat(
            id = "c1",
            participants = listOf("u1", "u2"),
            lastMessage = LastMessage(id = "m1", text = "Hi", senderId = "u1", timestamp = lastMsgTime),
            createdAt = created
        )
        val withoutMsg = Chat(
            id = "c2",
            participants = listOf("u1", "u2"),
            lastMessage = null,
            createdAt = created
        )

        assertEquals(lastMsgTime, withMsg.lastActivityAt)
        assertEquals(created, withoutMsg.lastActivityAt)
    }

    @Test
    fun parseMessageFromFieldsHandlesEmbeddedIdAndFlexibleTimestamps() {
        val msg = ChatRepository.parseMessageFromFields(
            id = "doc_msg_1",
            data = mapOf(
                "id" to "doc_msg_1",
                "text" to "Hello from history",
                "senderId" to "uid_alice",
                "timestamp" to 1_700_000_000_000L,
                "status" to "seen",
                "encrypted" to true,
                "encryptionVersion" to 1,
                "reactions" to mapOf(
                    "uid_alice" to "love",
                    "uid_bob" to "e2ee:v1:iv_part:cipher_part",
                    "uid_bad" to "invalid_key"
                )
            )
        )
        assertNotNull(msg)
        assertEquals("doc_msg_1", msg!!.id)
        assertEquals("Hello from history", msg.text)
        assertEquals("uid_alice", msg.senderId)
        assertEquals("seen", msg.status)
        assertEquals(
            mapOf("uid_alice" to "love", "uid_bob" to "e2ee:v1:iv_part:cipher_part"),
            msg.reactions
        )
    }

    @Test
    fun parseUserProfileFromFieldsIgnoresTopLevelBackupFields() {
        val profile = ChatRepository.parseUserProfileFromFields(
            uid = "uid_123",
            data = mapOf(
                "uid" to "uid_123",
                "displayName" to "Rony",
                "email" to "rony@example.com",
                "photoUrl" to "https://lh3.googleusercontent.com/a/test=s96-c",
                "publicKey" to "pub_abc",
                "keyVault" to "vlt:v1:legacy",
                "keyVaults" to mapOf("pub_abc" to "vlt:v1:legacy"),
                "recoveryKeyBackup" to "vlt:v2:salt:iv:cipher",
                "status" to "online",
                "showOnlineStatus" to false
            )
        )
        assertNotNull(profile)
        assertEquals("uid_123", profile!!.uid)
        assertEquals("https://lh3.googleusercontent.com/a/test=s96-c", profile.photoURL)
        assertEquals("pub_abc", profile.publicKey)
        assertEquals(false, profile.showOnlineStatus)
    }

    @Test
    fun parseCallRecordFromFieldsParsesParticipantsTypeAndDirection() {
        val call = ChatRepository.parseCallRecordFromFields(
            id = "call_1",
            data = mapOf(
                "participants" to listOf("uid_alice", "uid_bob"),
                "callerId" to "uid_alice",
                "calleeId" to "uid_bob",
                "type" to "video",
                "status" to "initiated",
                "timestamp" to 1_700_000_000_000L
            )
        )
        assertNotNull(call)
        assertEquals("call_1", call!!.id)
        assertEquals(listOf("uid_alice", "uid_bob"), call.participants)
        assertEquals("uid_alice", call.callerId)
        assertEquals("video", call.type)
    }

    @Test
    fun parseMessageFromFieldsParsesEncryptedAndPlainReplyMetadata() {
        val msg = ChatRepository.parseMessageFromFields(
            id = "msg_reply_1",
            data = mapOf(
                "id" to "msg_reply_1",
                "text" to "Sounds good!",
                "senderId" to "uid_alice",
                "timestamp" to 1_700_000_000_000L,
                "status" to "sent",
                "replyToMessageId" to "msg_orig_1",
                "replyToSenderId" to "uid_bob",
                "replyToText" to "e2ee:v1:iv_part:reply_cipher",
                "replyToHasImage" to true
            )
        )
        assertNotNull(msg)
        assertEquals("msg_orig_1", msg!!.replyToMessageId)
        assertEquals("uid_bob", msg.replyToSenderId)
        assertEquals("e2ee:v1:iv_part:reply_cipher", msg.replyToText)
        assertEquals(true, msg.replyToHasImage)
        assertEquals(true, msg.isEncrypted)
    }
}
