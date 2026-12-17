package com.securechat.app

import com.securechat.app.data.model.getOptimizedGooglePhotoUrl
import com.securechat.app.service.CallService
import com.securechat.app.service.NotificationPayloadFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallServiceAndProfileTest {

    @Test
    fun releaseBuildNeverUsesAppSignAndRequiresTokenAuth() {
        assertEquals(
            CallService.AuthMode.DISABLED,
            CallService.resolveAuthMode(
                isDebugBuild = false,
                appId = 123456L,
                debugAppSign = "should-not-be-used-in-release",
                tokenEndpoint = ""
            )
        )
        assertEquals(
            CallService.AuthMode.TOKEN_AUTH,
            CallService.resolveAuthMode(
                isDebugBuild = false,
                appId = 123456L,
                debugAppSign = "",
                tokenEndpoint = "https://example.com/zego/token"
            )
        )
    }

    @Test
    fun debugBuildSupportsTokenAuthAndDebugAppSignOrDisabled() {
        assertEquals(
            CallService.AuthMode.TOKEN_AUTH,
            CallService.resolveAuthMode(
                isDebugBuild = true,
                appId = 123456L,
                debugAppSign = "debug-sign",
                tokenEndpoint = "https://example.com/zego/token"
            )
        )
        assertEquals(
            CallService.AuthMode.DEBUG_APP_SIGN,
            CallService.resolveAuthMode(
                isDebugBuild = true,
                appId = 123456L,
                debugAppSign = "debug-sign",
                tokenEndpoint = ""
            )
        )
        assertEquals(
            CallService.AuthMode.DISABLED,
            CallService.resolveAuthMode(
                isDebugBuild = true,
                appId = 0L,
                debugAppSign = "debug-sign",
                tokenEndpoint = "https://example.com/zego/token"
            )
        )
    }

    @Test
    fun parseTokenResponseExtractsTopLevelAndNestedTokens() {
        assertEquals("tok_abc", CallService.parseTokenResponse("""{"token":"tok_abc"}"""))
        assertEquals("tok_nested", CallService.parseTokenResponse("""{"data":{"token":"tok_nested"}}"""))
        assertNull(CallService.parseTokenResponse("""{"token":""}"""))
        assertNull(CallService.parseTokenResponse("""not json"""))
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
    fun startCallInvitationReportsUnavailableWhenServiceNotInitialized() {
        assertFalse(CallService.isCallServiceReady())
        var errorInvoked = false
        var receivedMessage: String? = "initial"
        CallService.startCallInvitation(
            activity = null,
            targetUserId = "uid_bob",
            targetUserName = "Bob",
            isVideoCall = true,
            onError = { msg ->
                errorInvoked = true
                receivedMessage = msg
            }
        )
        assertTrue(errorInvoked)
        assertNull(receivedMessage)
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
}
