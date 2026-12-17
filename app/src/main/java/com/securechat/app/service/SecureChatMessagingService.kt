package com.securechat.app.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.securechat.app.MainActivity
import com.securechat.app.R
import com.securechat.app.data.repository.ChatRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Pure helper that derives privacy-preserving notification text strictly from safe metadata
 * (`type`, `senderName`, `chatId`, `senderId`). Any message body/text/preview/image payload
 * keys (`text`, `body`, `message`, `preview`, `imageUrl`) are intentionally ignored so
 * notification content never exposes message text or ciphertext.
 */
object NotificationPayloadFormatter {
    enum class EventType {
        NEW_MESSAGE,
        INCOMING_CALL
    }

    data class SafeNotificationContent(
        val eventType: EventType,
        val title: String,
        val isIncomingCall: Boolean,
        val chatId: String,
        val senderId: String
    )

    fun format(
        data: Map<String, String>,
        fallbackAppTitle: String = "SecureChat"
    ): SafeNotificationContent {
        val rawType = data["type"]?.trim()?.lowercase().orEmpty()
        val eventType = when (rawType) {
            "incoming_call", "call" -> EventType.INCOMING_CALL
            else -> EventType.NEW_MESSAGE
        }
        val safeSenderName = data["senderName"]
            ?.trim()
            ?.take(80)
            ?.takeIf { it.isNotBlank() }
        val title = safeSenderName ?: fallbackAppTitle
        return SafeNotificationContent(
            eventType = eventType,
            title = title,
            isIncomingCall = eventType == EventType.INCOMING_CALL,
            chatId = data["chatId"]?.trim().orEmpty(),
            senderId = data["senderId"]?.trim().orEmpty()
        )
    }
}

class SecureChatMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        if (token.isBlank()) return
        serviceScope.launch {
            ChatRepository.instance.registerFcmToken(token)
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        // Intentionally inspect ONLY safe metadata in remoteMessage.data; never display
        // remoteMessage.notification?.body or message text fields to protect message privacy.
        val formatted = NotificationPayloadFormatter.format(
            data = remoteMessage.data,
            fallbackAppTitle = getString(R.string.app_name)
        )
        showPrivacySafeNotification(formatted)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun showPrivacySafeNotification(content: NotificationPayloadFormatter.SafeNotificationContent) {
        ensureNotificationChannel(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.d(TAG, "Skipping notification display: POST_NOTIFICATIONS not granted")
            return
        }

        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (content.chatId.isNotBlank() && content.senderId.isNotBlank()) {
                putExtra(EXTRA_CHAT_ID, content.chatId)
                putExtra(EXTRA_OTHER_USER_ID, content.senderId)
            }
        }
        val requestCode = (content.chatId.ifBlank { content.senderId }).hashCode()
        val pendingIntent = PendingIntent.getActivity(
            this,
            requestCode,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bodyText = if (content.isIncomingCall) {
            getString(R.string.notification_incoming_call)
        } else {
            getString(R.string.notification_new_message)
        }

        val publicVersion = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_public_body))
            .build()

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(content.title)
            .setContentText(bodyText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(
                if (content.isIncomingCall) {
                    NotificationCompat.CATEGORY_CALL
                } else {
                    NotificationCompat.CATEGORY_MESSAGE
                }
            )
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notificationId = if (content.chatId.isNotBlank()) {
            content.chatId.hashCode()
        } else {
            System.currentTimeMillis().toInt()
        }
        NotificationManagerCompat.from(this).notify(notificationId, notification)
    }

    companion object {
        private const val TAG = "SecureChatFcmService"
        const val CHANNEL_ID = "securechat_messages"
        const val EXTRA_CHAT_ID = "extra_chat_id"
        const val EXTRA_OTHER_USER_ID = "extra_other_user_id"

        fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_messages),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        }
    }
}
