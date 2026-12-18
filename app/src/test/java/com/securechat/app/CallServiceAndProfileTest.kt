package com.securechat.app

import com.google.firebase.Timestamp
import com.securechat.app.data.model.CallRecord
import com.securechat.app.data.model.getOptimizedGooglePhotoUrl
import com.securechat.app.service.CallService
import com.securechat.app.service.NotificationPayloadFormatter
import com.securechat.app.ui.screen.CallRelativeTimeBucket
import com.securechat.app.ui.screen.classifyCallRelativeTime
import com.securechat.app.ui.screen.formatCallDurationPlain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Date

class CallServiceAndProfileTest {

    @Test
    fun buildIceServerUrlsIncludesFreeGoogleAndCloudflareStunAndOptionalTurnRelay() {
        val defaultUrls = CallService.buildIceServerUrls()
        assertTrue(defaultUrls.any { it.startsWith("stun:stun.l.google.com:") })
        assertTrue(defaultUrls.any { it.startsWith("stun:stun.cloudflare.com:") })
        assertEquals(5, defaultUrls.size)

        val withTurn = CallService.buildIceServerUrls(
            CallService.IceRelayConfig(
                turnUrl = "  turn:relay.example.org:3478 , turns:relay.example.org:443  ",
                turnUsername = "user",
                turnPassword = "secret"
            )
        )
        assertEquals(7, withTurn.size)
        assertEquals("turn:relay.example.org:3478", withTurn[5])
        assertEquals("turns:relay.example.org:443", withTurn[6])
    }

    @Test
    fun expandStaticTurnUrlsAddsTcpFallbackAndValidatesRelayInputs() {
        val expanded = CallService.expandStaticTurnUrls(
            "free.expressturn.com:3478, turns:relay.example.org:443, turn:explicit.example.org:3478?transport=udp"
        )
        assertEquals(
            listOf(
                "turn:free.expressturn.com:3478",
                "turn:free.expressturn.com:3478?transport=tcp",
                "turns:relay.example.org:443",
                "turn:explicit.example.org:3478?transport=udp"
            ),
            expanded
        )

        assertTrue(CallService.isValidRelayInput(""))
        assertTrue(CallService.isValidRelayInput("free.expressturn.com:3478"))
        assertTrue(CallService.isValidRelayInput("turn:free.expressturn.com:3478"))
        assertTrue(CallService.isValidRelayInput("turns:relay.example.org:443, turn:relay.example.org:80"))
        assertTrue(CallService.isValidRelayInput("https://myapp.metered.live/api/v1/turn/credentials?apiKey=abc123"))
        assertFalse(CallService.isValidRelayInput("http://insecure.example.com/turn"))
        assertFalse(CallService.isValidRelayInput("not-a-turn-url"))

        val builtIn = CallService.IceRelayConfig("turn:builtin.example.com:3478", "u1", "p1")
        assertEquals(builtIn, CallService.effectiveIceRelayConfig(CallService.IceRelayConfig(), builtIn))
        val custom = CallService.IceRelayConfig("turn:custom.example.com:3478", "u2", "p2")
        assertEquals(custom, CallService.effectiveIceRelayConfig(custom, builtIn))
    }

    @Test
    fun parseDynamicIceServersJsonParsesMeteredArrayAndFiltersUnsupportedSchemes() {
        val rawJson = """
            [
              {"urls": "stun:stun.relay.metered.ca:80"},
              {
                "urls": ["turn:global.relay.metered.ca:80", "turn:global.relay.metered.ca:443?transport=tcp"],
                "username": "ephemeralUser",
                "credential": "ephemeralPass"
              },
              {"urls": "http://ignore.invalid"}
            ]
        """.trimIndent()

        val parsed = CallService.parseDynamicIceServersJson(rawJson)
        assertEquals(2, parsed.size)
        assertEquals(listOf("stun:stun.relay.metered.ca:80"), parsed[0].urls)
        assertEquals(
            listOf("turn:global.relay.metered.ca:80", "turn:global.relay.metered.ca:443?transport=tcp"),
            parsed[1].urls
        )
        assertEquals("ephemeralUser", parsed[1].username)
        assertEquals("ephemeralPass", parsed[1].credential)
    }

    @Test
    fun shouldSurfaceIncomingCallFiltersValidRingingOffersOnly() {
        val now = 1_700_000_100_000L
        val freshOffer = CallRecord(
            id = "call_1",
            participants = listOf("alice", "bob"),
            callerId = "alice",
            calleeId = "bob",
            type = "video",
            status = "ringing",
            timestamp = Timestamp(Date(now - 5_000L)),
            offerSdp = "v=0\r\no=- 123 2 IN IP4 127.0.0.1\r\n"
        )

        assertTrue(
            CallService.shouldSurfaceIncomingCall(
                record = freshOffer,
                currentUserId = "bob",
                nowMillis = now,
                currentActiveCallId = null,
                alreadyFinalizedIds = emptySet()
            )
        )
        // Caller must not receive own ringing overlay
        assertFalse(
            CallService.shouldSurfaceIncomingCall(freshOffer, "alice", now, null, emptySet())
        )
        // Requires non-empty offer SDP
        assertFalse(
            CallService.shouldSurfaceIncomingCall(freshOffer.copy(offerSdp = ""), "bob", now, null, emptySet())
        )
        // Rejects non-ringing status
        assertFalse(
            CallService.shouldSurfaceIncomingCall(freshOffer.copy(status = "ended"), "bob", now, null, emptySet())
        )
        // Rejects stale offer older than window
        assertFalse(
            CallService.shouldSurfaceIncomingCall(
                freshOffer.copy(timestamp = Timestamp(Date(now - 120_000L))),
                "bob",
                now,
                null,
                emptySet()
            )
        )
        // Rejects while another call is active or if finalized
        assertFalse(
            CallService.shouldSurfaceIncomingCall(freshOffer, "bob", now, "other_call", emptySet())
        )
        assertFalse(
            CallService.shouldSurfaceIncomingCall(freshOffer, "bob", now, null, setOf("call_1"))
        )
    }

    @Test
    fun getOptimizedGooglePhotoUrlAvoidsBrokenFallbackAndHandlesQueryParams() {
        assertEquals("", getOptimizedGooglePhotoUrl(null, "user@example.com"))
        assertEquals("", getOptimizedGooglePhotoUrl("", "user@example.com"))
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8ocL=s256-c",
            getOptimizedGooglePhotoUrl("https://lh3.googleusercontent.com/a/ACg8ocL=s96-c")
        )
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8ocL=s256-c",
            getOptimizedGooglePhotoUrl("https://lh3.googleusercontent.com/a/ACg8ocL")
        )
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8ocL?sz=50",
            getOptimizedGooglePhotoUrl("https://lh3.googleusercontent.com/a/ACg8ocL?sz=50")
        )
    }

    @Test
    fun notificationPayloadFormatterNeverExposesMessageTextOrCiphertext() {
        val secretText = "Meet me at 9pm secret code 4421"
        val encryptedText = "e2ee:v1:iv_part:cipher_payload"

        val msgResult = NotificationPayloadFormatter.format(
            mapOf(
                "type" to "new_message",
                "senderName" to "Bob",
                "chatId" to "chat_1",
                "senderId" to "uid_bob",
                "text" to secretText,
                "body" to encryptedText,
                "message" to secretText,
                "preview" to secretText
            )
        )
        assertEquals(NotificationPayloadFormatter.EventType.NEW_MESSAGE, msgResult.eventType)
        assertEquals("Bob", msgResult.title)
        assertFalse(msgResult.isIncomingCall)
        assertFalse(msgResult.title.contains(secretText))
        assertFalse(msgResult.title.contains(encryptedText))
        assertEquals("chat_1", msgResult.chatId)
        assertEquals("uid_bob", msgResult.senderId)

        val callResult = NotificationPayloadFormatter.format(
            mapOf(
                "type" to "incoming_call",
                "senderName" to "   ",
                "chatId" to "chat_1",
                "senderId" to "uid_bob"
            )
        )
        assertEquals(NotificationPayloadFormatter.EventType.INCOMING_CALL, callResult.eventType)
        assertEquals("SecureChat", callResult.title)
        assertTrue(callResult.isIncomingCall)
    }

    @Test
    fun formatCallDurationAndRelativeTimeCoverExpectedBuckets() {
        assertNull(formatCallDurationPlain(0L))
        assertNull(formatCallDurationPlain(-5L))
        assertEquals("42s", formatCallDurationPlain(42L))
        assertEquals("2m", formatCallDurationPlain(120L))
        assertEquals("2m 15s", formatCallDurationPlain(135L))
        assertEquals("1h 5m", formatCallDurationPlain(3900L))

        val nowCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 18, 15, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val now = nowCal.timeInMillis

        val justNow = classifyCallRelativeTime(now - 25_000L, now)
        assertEquals(CallRelativeTimeBucket.JUST_NOW, justNow.bucket)

        val fiveMin = classifyCallRelativeTime(now - 5 * 60_000L, now)
        assertEquals(CallRelativeTimeBucket.MINUTES_AGO, fiveMin.bucket)
        assertEquals(5, fiveMin.value)

        val twoHours = classifyCallRelativeTime(now - 2 * 3_600_000L, now)
        assertEquals(CallRelativeTimeBucket.HOURS_AGO, twoHours.bucket)
        assertEquals(2, twoHours.value)

        val yesterday = classifyCallRelativeTime(now - 24 * 3_600_000L, now)
        assertEquals(CallRelativeTimeBucket.YESTERDAY, yesterday.bucket)

        val threeDays = classifyCallRelativeTime(now - 3L * 86_400_000L, now)
        assertEquals(CallRelativeTimeBucket.DAYS_AGO, threeDays.bucket)
        assertEquals(3, threeDays.value)

        val sameYearOlder = Calendar.getInstance().apply {
            set(2026, Calendar.OCTOBER, 5, 12, 0, 0)
        }.timeInMillis
        assertEquals(
            CallRelativeTimeBucket.DATE_SAME_YEAR,
            classifyCallRelativeTime(sameYearOlder, now).bucket
        )

        val previousYear = Calendar.getInstance().apply {
            set(2025, Calendar.DECEMBER, 20, 12, 0, 0)
        }.timeInMillis
        assertEquals(
            CallRelativeTimeBucket.DATE_OTHER_YEAR,
            classifyCallRelativeTime(previousYear, now).bucket
        )
    }
}
