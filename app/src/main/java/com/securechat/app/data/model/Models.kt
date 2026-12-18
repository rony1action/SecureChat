package com.securechat.app.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.Exclude
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName
import com.securechat.app.crypto.E2eeCrypto

@IgnoreExtraProperties
data class UserProfile(
    val uid: String = "",
    val displayName: String = "",
    val email: String = "",
    @get:PropertyName("photoURL")
    @set:PropertyName("photoURL")
    var photoURL: String = "",
    val publicKey: String = "",
    val status: String = "offline",
    val lastSeen: Timestamp = Timestamp.now(),
    val showOnlineStatus: Boolean = true,
    val createdAt: Timestamp = Timestamp.now()
)

@IgnoreExtraProperties
data class Chat(
    val id: String = "",
    val participants: List<String> = emptyList(),
    val lastMessage: LastMessage? = null,
    val unreadCount: Map<String, Long> = emptyMap(),
    val createdAt: Timestamp = Timestamp.now()
) {
    @get:Exclude
    val lastActivityAt: Timestamp
        get() = lastMessage?.timestamp ?: createdAt
}

@IgnoreExtraProperties
data class CallRecord(
    val id: String = "",
    val participants: List<String> = emptyList(),
    val callerId: String = "",
    val calleeId: String = "",
    val type: String = "voice",
    val status: String = "ringing",
    val durationSeconds: Long = 0L,
    val timestamp: Timestamp = Timestamp.now(),
    val offerSdp: String = "",
    val answerSdp: String = ""
)

data class IceCandidateSignal(
    val sdp: String = "",
    val sdpMid: String = "",
    val sdpMLineIndex: Int = 0
)

@IgnoreExtraProperties
data class LastMessage(
    val id: String = "",
    val text: String = "",
    val senderId: String = "",
    val timestamp: Timestamp = Timestamp.now(),
    val status: String = "sent",
    val senderPublicKey: String = "",
    val recipientPublicKey: String = "",
    @get:Exclude val isDecryptionFailed: Boolean = false
)

enum class MessageReaction(val key: String, val emoji: String) {
    LOVE("love", "❤️"),
    WOW("wow", "😮"),
    LIKE("like", "👍"),
    DISLIKE("dislike", "👎"),
    ANGRY("angry", "😠"),
    SAD("sad", "😢");

    companion object {
        fun fromKey(key: String?): MessageReaction? =
            entries.firstOrNull { it.key == key }
    }
}

@IgnoreExtraProperties
data class Message(
    val id: String = "",
    val text: String = "",
    val senderId: String = "",
    val timestamp: Timestamp = Timestamp.now(),
    val status: String = "sent",
    val imageUrl: String? = null,
    val senderPublicKey: String = "",
    val recipientPublicKey: String = "",
    val reactions: Map<String, String> = emptyMap(),
    val replyToMessageId: String? = null,
    val replyToSenderId: String? = null,
    val replyToText: String? = null,
    val replyToHasImage: Boolean = false,
    @get:Exclude val isDecryptionFailed: Boolean = false
) {
    @get:Exclude
    val isEncrypted: Boolean
        get() = E2eeCrypto.isCiphertext(text) || E2eeCrypto.isCiphertext(imageUrl) || E2eeCrypto.isCiphertext(replyToText)
}

data class TypingStatus(
    @get:PropertyName("isTyping")
    @set:PropertyName("isTyping")
    var isTyping: Boolean = false,
    val updatedAt: Timestamp = Timestamp.now()
)

fun getOptimizedGooglePhotoUrl(
    url: String?,
    @Suppress("UNUSED_PARAMETER") email: String? = null,
    size: Int = 256
): String {
    val raw = url?.trim().orEmpty()
    if (raw.isBlank()) return ""

    val qIdx = raw.indexOf('?')
    val base = if (qIdx >= 0) raw.substring(0, qIdx) else raw
    val query = if (qIdx >= 0) raw.substring(qIdx) else ""

    return if (base.contains("googleusercontent.com", ignoreCase = true)) {
        val sizedBase = when {
            Regex("=s\\d+(-c)?$").containsMatchIn(base) ->
                base.replace(Regex("=s\\d+(-c)?$"), "=s$size-c")
            base.contains("=s") ->
                base.replace(Regex("=s\\d+(-c)?"), "=s$size-c")
            query.isEmpty() ->
                "$base=s$size-c"
            else ->
                base
        }
        "$sizedBase$query"
    } else {
        raw
    }
}
