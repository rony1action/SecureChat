package com.securechat.app

import com.google.firebase.Timestamp
import com.securechat.app.data.model.Message
import com.securechat.app.ui.components.MessageDeliveryState
import com.securechat.app.ui.screen.ChatTimelineItem
import com.securechat.app.ui.screen.PendingOutgoingMessage
import com.securechat.app.ui.screen.buildChatTimelineItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class ChatTimelineDedupTest {

    @Test
    fun deduplicatesPendingMessageOncePresentInServerMessages() {
        val ts = Timestamp(Date(1_700_000_000_000L))
        val msg = Message(
            id = "msg_101",
            text = "Hello 😀",
            senderId = "uid_me",
            timestamp = ts,
            status = "sent",
            imageUrl = "data:image/jpeg;base64,/9j/4AAQ"
        )
        val pending = PendingOutgoingMessage(
            localId = "msg_101",
            message = msg.copy(status = "sending"),
            state = MessageDeliveryState.SENDING
        )

        val items = buildChatTimelineItems(
            serverMessages = listOf(msg),
            pendingMessages = listOf(pending),
            currentUserId = "uid_me"
        )

        val messageEntries = items.filterIsInstance<ChatTimelineItem.MessageEntry>()
        assertEquals(1, messageEntries.size)
        assertEquals("msg_101", messageEntries.first().key)
        assertEquals(MessageDeliveryState.SENT, messageEntries.first().deliveryState)
    }

    @Test
    fun retainsPendingMessageWhenNotYetInServerMessagesWithConsistentKey() {
        val ts1 = Timestamp(Date(1_700_000_000_000L))
        val ts2 = Timestamp(Date(1_700_000_010_000L))
        val serverMsg = Message(
            id = "msg_1",
            text = "First",
            senderId = "uid_other",
            timestamp = ts1,
            status = "seen"
        )
        val pendingMsg = PendingOutgoingMessage(
            localId = "msg_2",
            message = Message(
                id = "msg_2",
                text = "Pending reply",
                senderId = "uid_me",
                timestamp = ts2,
                status = "sending"
            ),
            state = MessageDeliveryState.SENDING
        )

        val items = buildChatTimelineItems(
            serverMessages = listOf(serverMsg),
            pendingMessages = listOf(pendingMsg),
            currentUserId = "uid_me"
        )

        val entries = items.filterIsInstance<ChatTimelineItem.MessageEntry>()
        assertEquals(2, entries.size)
        assertEquals("msg_2", entries[1].key)
        assertTrue(entries[1].deliveryState == MessageDeliveryState.SENDING)
    }
}
