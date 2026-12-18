package com.securechat.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.securechat.app.MainActivity
import com.securechat.app.R
import com.securechat.app.data.repository.ChatRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * Keeps Firestore call/message signaling reliable in the background and holds active
 * WebRTC audio/video foreground-service state (notification, ringtone, vibration, wake lock)
 * across screen-off and app-switch transitions.
 */
class CallForegroundService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var incomingCallsJob: Job? = null
    private var chatMonitorJob: Job? = null
    private var activeCallObserverJob: Job? = null

    private var seededChats = false
    private val lastSeenMessageIds = mutableMapOf<String, String>()
    private var currentRingingCallId: String? = null
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        CallService.activeCall.value?.let { startForegroundForState(it) }
        observeActiveCallState()
        startFirestoreListeners()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_MONITOR -> {
                stopCallAlerts()
                releaseWakeLock()
                cancelCallNotification()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                NotificationManagerCompat.from(this).cancel(FOREGROUND_NOTIFICATION_ID)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DECLINE_CALL -> {
                CallService.declineIncomingCall()
            }
            ACTION_END_CALL -> {
                CallService.endActiveCall()
            }
            else -> {
                startForegroundForState(CallService.activeCall.value)
                ensureListenersRunning()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopCallAlerts()
        releaseWakeLock()
        cancelCallNotification()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeActiveCallState() {
        activeCallObserverJob?.cancel()
        activeCallObserverJob = serviceScope.launch {
            CallService.activeCall.collectLatest { callState ->
                startForegroundForState(callState)
                if (callState == null) {
                    stopCallAlerts()
                    releaseWakeLock()
                    cancelCallNotification()
                } else {
                    acquireCallWakeLock()
                    if (callState.phase == CallService.CallPhase.RINGING_INCOMING) {
                        startCallAlerts(callState.callId)
                    } else {
                        stopCallAlerts()
                        cancelCallNotification()
                    }
                }
            }
        }
    }

    private fun ensureListenersRunning() {
        if (incomingCallsJob?.isActive != true || chatMonitorJob?.isActive != true) {
            startFirestoreListeners()
        }
    }

    private fun startFirestoreListeners() {
        val repository = ChatRepository.instance
        val uid = repository.getCurrentUser()?.uid ?: return

        incomingCallsJob?.cancel()
        incomingCallsJob = serviceScope.launch {
            repository.observeIncomingCalls().collectLatest { incomingList ->
                val currentUid = repository.getCurrentUser()?.uid ?: return@collectLatest
                val now = System.currentTimeMillis()
                val activeId = CallService.activeCall.value?.callId
                val newest = incomingList.firstOrNull { record ->
                    CallService.shouldSurfaceIncomingCall(record, currentUid, now, activeId)
                }
                if (newest != null) {
                    val cachedProfile = repository.getCachedUserProfile(newest.callerId)
                    val resolvedProfile = cachedProfile ?: runCatching {
                        repository.getUserProfile(newest.callerId).firstOrNull()
                    }.getOrNull()
                    CallService.onIncomingCallRecord(
                        record = newest,
                        peerName = resolvedProfile?.displayName.orEmpty(),
                        peerPhotoUrl = resolvedProfile?.photoURL?.ifBlank { null },
                        peerEmail = resolvedProfile?.email.orEmpty()
                    )
                }
            }
        }

        seededChats = false
        lastSeenMessageIds.clear()
        chatMonitorJob?.cancel()
        chatMonitorJob = serviceScope.launch {
            repository.getChats().collectLatest { chats ->
                val currentUid = repository.getCurrentUser()?.uid ?: return@collectLatest
                if (!seededChats) {
                    chats.forEach { chat ->
                        chat.lastMessage?.id?.takeIf { it.isNotBlank() }?.let { msgId ->
                            lastSeenMessageIds[chat.id] = msgId
                        }
                    }
                    seededChats = true
                    return@collectLatest
                }

                chats.forEach { chat ->
                    val lastMsg = chat.lastMessage ?: return@forEach
                    if (lastMsg.id.isBlank()) return@forEach
                    val prevMsgId = lastSeenMessageIds[chat.id]
                    if (prevMsgId == lastMsg.id) return@forEach
                    lastSeenMessageIds[chat.id] = lastMsg.id

                    val unread = chat.unreadCount[currentUid] ?: 0L
                    val isSameOpenChat = isAppInForeground && activeChatId == chat.id
                    if (lastMsg.senderId != currentUid && unread > 0L && !isAppInForeground && !isSameOpenChat) {
                        val otherUid = chat.participants.firstOrNull { it != currentUid }.orEmpty()
                        val peerProfile = if (otherUid.isNotBlank()) {
                            repository.getCachedUserProfile(otherUid)
                                ?: runCatching {
                                    repository.getUserProfile(otherUid).firstOrNull()
                                }.getOrNull()
                        } else {
                            null
                        }
                        val senderName = peerProfile?.displayName.orEmpty()
                            .ifBlank { getString(R.string.app_name) }
                        val previewText = when {
                            lastMsg.isDecryptionFailed -> getString(R.string.notification_new_message)
                            lastMsg.text.isNotBlank() -> lastMsg.text
                            else -> getString(R.string.notification_new_message)
                        }
                        postBackgroundMessageNotification(
                            chatId = chat.id,
                            otherUserId = otherUid,
                            senderName = senderName,
                            messageText = previewText,
                            timestampMillis = lastMsg.timestamp.toDate().time
                        )
                    }
                }
            }
        }
    }

    private fun startForegroundForState(callState: CallService.ActiveCallState?) {
        if (callState == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            runCatching {
                NotificationManagerCompat.from(this).cancel(FOREGROUND_NOTIFICATION_ID)
            }
            cancelCallNotification()
            return
        }

        if (callState.phase == CallService.CallPhase.RINGING_INCOMING) {
            val incomingNotification = buildIncomingCallNotification(callState)
            val fgsType = computeForegroundServiceType(callState)
            val promoted = runCatching {
                ServiceCompat.startForeground(this, FOREGROUND_NOTIFICATION_ID, incomingNotification, fgsType)
            }.isSuccess
            if (!promoted) {
                postIncomingCallNotification(callState, incomingNotification)
            }
            return
        }

        cancelCallNotification()
        val notification = buildOngoingCallNotification(callState)
        val fgsType = computeForegroundServiceType(callState)
        runCatching {
            ServiceCompat.startForeground(this, FOREGROUND_NOTIFICATION_ID, notification, fgsType)
        }.onFailure { err ->
            Log.w(TAG, "Fallback startForeground without full capability mask", err)
            runCatching {
                val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
                } else {
                    0
                }
                ServiceCompat.startForeground(this, FOREGROUND_NOTIFICATION_ID, notification, fallbackType)
            }.onFailure { nested ->
                Log.e(TAG, "Unable to enter foreground for call", nested)
            }
        }
    }

    private fun computeForegroundServiceType(callState: CallService.ActiveCallState?): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

        var mask = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        } else {
            0
        }
        val inMediaCall = callState != null && callState.phase != CallService.CallPhase.RINGING_INCOMING
        if (inMediaCall && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (hasMic) mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (callState?.isVideoCall == true && hasCamera) {
                mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
        }
        return mask
    }

    private fun buildOngoingCallNotification(callState: CallService.ActiveCallState): Notification {
        val openCallIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val endCallIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, CallForegroundService::class.java).apply { action = ACTION_END_CALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val peer = callState.peerName.ifBlank { getString(R.string.label_unknown_user) }
        val statusText = getString(
            if (callState.isVideoCall) R.string.notification_ongoing_video_call
            else R.string.notification_ongoing_voice_call
        )
        return NotificationCompat.Builder(this, CHANNEL_ONGOING_CALL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(peer)
            .setContentText(statusText)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setUsesChronometer(callState.phase == CallService.CallPhase.CONNECTED)
            .setWhen(callState.connectedAtMillis ?: System.currentTimeMillis())
            .setContentIntent(openCallIntent)
            .addAction(0, getString(R.string.call_action_end), endCallIntent)
            .build()
    }

    private fun buildIncomingCallNotification(callState: CallService.ActiveCallState): Notification {
        val fullScreenIntent = PendingIntent.getActivity(
            this,
            201,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val acceptIntent = PendingIntent.getActivity(
            this,
            202,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_CALL_ACTION, EXTRA_CALL_ACTION_ACCEPT)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declineIntent = PendingIntent.getService(
            this,
            203,
            Intent(this, CallForegroundService::class.java).apply { action = ACTION_DECLINE_CALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val peer = callState.peerName.ifBlank { getString(R.string.label_unknown_user) }
        val body = getString(
            if (callState.isVideoCall) R.string.notification_incoming_video_call
            else R.string.notification_incoming_voice_call
        )
        return NotificationCompat.Builder(this, CHANNEL_INCOMING_CALL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(peer)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenIntent, true)
            .setContentIntent(fullScreenIntent)
            .addAction(0, getString(R.string.call_action_decline), declineIntent)
            .addAction(0, getString(R.string.call_action_accept), acceptIntent)
            .build()
    }

    private fun postIncomingCallNotification(
        callState: CallService.ActiveCallState,
        preBuilt: Notification? = null
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = preBuilt ?: buildIncomingCallNotification(callState)
        runCatching {
            NotificationManagerCompat.from(this).notify(INCOMING_CALL_NOTIFICATION_ID, notification)
        }
    }

    private fun cancelCallNotification() {
        runCatching {
            NotificationManagerCompat.from(this).cancel(INCOMING_CALL_NOTIFICATION_ID)
        }
    }

    private fun postBackgroundMessageNotification(
        chatId: String,
        otherUserId: String,
        senderName: String,
        messageText: String,
        timestampMillis: Long
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        SecureChatMessagingService.ensureNotificationChannel(this)
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(SecureChatMessagingService.EXTRA_CHAT_ID, chatId)
            putExtra(SecureChatMessagingService.EXTRA_OTHER_USER_ID, otherUserId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            chatId.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val remoteInput = RemoteInput.Builder(NotificationReplyReceiver.KEY_TEXT_REPLY)
            .setLabel(getString(R.string.notification_reply_hint))
            .build()
        val replyIntent = Intent(this, NotificationReplyReceiver::class.java).apply {
            putExtra(SecureChatMessagingService.EXTRA_CHAT_ID, chatId)
            putExtra(SecureChatMessagingService.EXTRA_OTHER_USER_ID, otherUserId)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            this,
            chatId.hashCode() + 17,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val replyAction = NotificationCompat.Action.Builder(
            0,
            getString(R.string.notification_action_reply),
            replyPendingIntent
        ).addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val mePerson = Person.Builder()
            .setName(getString(R.string.reply_sender_you))
            .build()
        val senderPerson = Person.Builder()
            .setName(senderName)
            .build()
        val messagingStyle = NotificationCompat.MessagingStyle(mePerson)
            .addMessage(messageText, timestampMillis, senderPerson)

        val publicVersion = NotificationCompat.Builder(this, SecureChatMessagingService.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_public_body))
            .build()
        val notification = NotificationCompat.Builder(this, SecureChatMessagingService.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(senderName)
            .setContentText(messageText)
            .setStyle(messagingStyle)
            .addAction(replyAction)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        runCatching {
            NotificationManagerCompat.from(this).notify(chatId.hashCode(), notification)
        }
    }

    private fun startCallAlerts(callId: String) {
        if (currentRingingCallId == callId) return
        currentRingingCallId = callId
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val rt = RingtoneManager.getRingtone(applicationContext, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                rt?.isLooping = true
            }
            rt?.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            rt?.play()
            ringtone = rt
        }
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator = vib
            val pattern = longArrayOf(0L, 600L, 900L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib?.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vib?.vibrate(pattern, 0)
            }
        }
    }

    private fun stopCallAlerts() {
        currentRingingCallId = null
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun acquireCallWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SecureChat:ActiveCallWakeLock")
            wl.setReferenceCounted(false)
            wl.acquire(60L * 60L * 1000L)
            wakeLock = wl
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    companion object {
        private const val TAG = "CallForegroundService"
        private const val CHANNEL_BACKGROUND_ID = "securechat_background_monitor"
        private const val CHANNEL_INCOMING_CALL_ID = "securechat_incoming_calls"
        private const val CHANNEL_ONGOING_CALL_ID = "securechat_ongoing_calls"
        private const val FOREGROUND_NOTIFICATION_ID = 4101
        private const val INCOMING_CALL_NOTIFICATION_ID = 4102

        const val ACTION_START_MONITOR = "com.securechat.app.action.START_MONITOR"
        const val ACTION_STOP_MONITOR = "com.securechat.app.action.STOP_MONITOR"
        const val ACTION_SYNC_CALL = "com.securechat.app.action.SYNC_CALL"
        const val ACTION_DECLINE_CALL = "com.securechat.app.action.DECLINE_CALL"
        const val ACTION_END_CALL = "com.securechat.app.action.END_CALL"
        const val EXTRA_CALL_ACTION = "extra_call_action"
        const val EXTRA_CALL_ACTION_ACCEPT = "accept_call"

        @Volatile
        private var isAppInForeground: Boolean = false

        @Volatile
        private var activeChatId: String? = null

        fun setAppInForeground(inForeground: Boolean) {
            isAppInForeground = inForeground
        }

        fun setActiveChatId(chatId: String?) {
            activeChatId = chatId
        }

        fun startMonitoring(context: Context) {
            val intent = Intent(context.applicationContext, CallForegroundService::class.java).apply {
                action = ACTION_START_MONITOR
            }
            runCatching {
                if (CallService.activeCall.value != null) {
                    ContextCompat.startForegroundService(context.applicationContext, intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }.onFailure { err ->
                Log.w(TAG, "Unable to start signaling monitor service", err)
            }
        }

        fun syncCallState(context: Context) {
            val intent = Intent(context.applicationContext, CallForegroundService::class.java).apply {
                action = ACTION_SYNC_CALL
            }
            runCatching {
                if (CallService.activeCall.value != null) {
                    ContextCompat.startForegroundService(context.applicationContext, intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }.onFailure { err ->
                Log.w(TAG, "Unable to sync call foreground service", err)
            }
        }

        fun stopMonitoring(context: Context) {
            val intent = Intent(context.applicationContext, CallForegroundService::class.java).apply {
                action = ACTION_STOP_MONITOR
            }
            runCatching {
                context.applicationContext.startService(intent)
            }
        }

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            if (manager.getNotificationChannel(CHANNEL_BACKGROUND_ID) != null) {
                manager.deleteNotificationChannel(CHANNEL_BACKGROUND_ID)
            }

            if (manager.getNotificationChannel(CHANNEL_ONGOING_CALL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ONGOING_CALL_ID,
                        context.getString(R.string.notification_channel_ongoing_calls),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        setShowBadge(false)
                        setSound(null, null)
                    }
                )
            }

            if (manager.getNotificationChannel(CHANNEL_INCOMING_CALL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_INCOMING_CALL_ID,
                        context.getString(R.string.notification_channel_incoming_calls),
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        setSound(null, null)
                        enableVibration(false)
                    }
                )
            }
        }
    }
}
