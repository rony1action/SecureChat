package com.securechat.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.securechat.app.data.repository.ChatRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles inline RemoteInput direct-reply actions from message notifications,
 * sending E2EE-encrypted replies without opening the app.
 */
class NotificationReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val chatId = intent.getStringExtra(SecureChatMessagingService.EXTRA_CHAT_ID).orEmpty()
        val otherUserId = intent.getStringExtra(SecureChatMessagingService.EXTRA_OTHER_USER_ID).orEmpty()
        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_TEXT_REPLY)
            ?.toString()
            ?.trim()
            .orEmpty()

        if (chatId.isBlank() || replyText.isBlank()) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                ChatRepository.instance.sendMessageOrThrow(
                    chatId = chatId,
                    otherUserIdHint = otherUserId,
                    text = replyText
                )
                ChatRepository.instance.markMessagesAsSeen(chatId)
                NotificationManagerCompat.from(appContext).cancel(chatId.hashCode())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send inline notification reply", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "NotificationReplyRx"
        const val KEY_TEXT_REPLY = "key_text_reply"
    }
}
