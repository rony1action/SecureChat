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
    val keyVaults: Map<String, String> = emptyMap(),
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
    @get:Exclude val isDecryptionFailed: Boolean = false
) {
    @get:Exclude
    val isEncrypted: Boolean
        get() = E2eeCrypto.isCiphertext(text) || E2eeCrypto.isCiphertext(imageUrl)
}

data class TypingStatus(
    @get:PropertyName("isTyping")
    @set:PropertyName("isTyping")
    var isTyping: Boolean = false,
    val updatedAt: Timestamp = Timestamp.now()
)

fun getOptimizedGooglePhotoUrl(url: String?, email: String? = null, size: Int = 256): String {
    if (url.isNullOrBlank() && email.isNullOrBlank()) return ""

    val photoUrl = if (!url.isNullOrBlank()) url else "https://www.google.com/s2/photos/profile/$email?sz=$size"

    return when {
        photoUrl.contains("googleusercontent.com") -> {
            if (photoUrl.contains("=s")) {
                photoUrl.replace(Regex("=s\\d+(-c)?"), "=s$size-c")
            } else {
                "$photoUrl=s$size-c"
            }
        }
        photoUrl.contains("google.com/s2/photos") -> {
            if (photoUrl.contains("sz=")) {
                photoUrl.replace(Regex("sz=\\d+"), "sz=$size")
            } else {
                val separator = if (photoUrl.contains("?")) "&" else "?"
                "$photoUrl${separator}sz=$size"
            }
        }
        else -> photoUrl
    }
}
