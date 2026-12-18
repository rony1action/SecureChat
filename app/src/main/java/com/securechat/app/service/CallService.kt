package com.securechat.app.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.securechat.app.BuildConfig
import com.securechat.app.data.model.CallRecord
import com.securechat.app.data.repository.ChatRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SoftwareVideoDecoderFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/**
 * Pure Peer-to-Peer WebRTC call manager using Cloud Firestore signaling (`/calls/{callId}`)
 * and free public STUN servers (plus an optional user-provided TURN relay).
 * Zero paid SaaS keys or third-party cloud calling tokens are required.
 */
object CallService {
    enum class CallPhase {
        DIALING,
        RINGING_INCOMING,
        CONNECTING,
        CONNECTED
    }

    data class IceRelayConfig(
        val turnUrl: String = "",
        val turnUsername: String = "",
        val turnPassword: String = ""
    )

    data class IceServerEntry(
        val urls: List<String>,
        val username: String = "",
        val credential: String = ""
    )

    data class ActiveCallState(
        val callId: String = "",
        val peerId: String = "",
        val peerName: String = "",
        val peerPhotoUrl: String? = null,
        val peerEmail: String = "",
        val isVideoCall: Boolean = false,
        val isOutgoing: Boolean = true,
        val phase: CallPhase = CallPhase.DIALING,
        val isMuted: Boolean = false,
        val isSpeakerOn: Boolean = false,
        val isCameraEnabled: Boolean = false,
        val isFrontCamera: Boolean = true,
        val connectedAtMillis: Long? = null,
        val errorMessage: String? = null
    )

    private const val TAG = "WebRtcCallService"
    private const val PREFS_ICE_RELAY = "securechat_webrtc_ice"
    private const val KEY_TURN_URL = "turn_url"
    private const val KEY_TURN_USER = "turn_user"
    private const val KEY_TURN_PASS = "turn_pass"
    private const val INCOMING_RING_WINDOW_MS = 45_000L
    private const val OUTGOING_RING_TIMEOUT_MS = 45_000L
    private const val ICE_CONNECTING_HINT_MS = 15_000L

    private val defaultStunServers = listOf(
        "stun:stun.l.google.com:19302",
        "stun:stun1.l.google.com:19302",
        "stun:stun2.l.google.com:19302",
        "stun:stun3.l.google.com:19302",
        "stun:stun.cloudflare.com:3478"
    )

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val activeCallFlow = MutableStateFlow<ActiveCallState?>(null)
    private val localVideoTrackFlow = MutableStateFlow<VideoTrack?>(null)
    private val remoteVideoTrackFlow = MutableStateFlow<VideoTrack?>(null)

    val activeCall: StateFlow<ActiveCallState?> = activeCallFlow.asStateFlow()
    val localVideoTrack: StateFlow<VideoTrack?> = localVideoTrackFlow.asStateFlow()
    val remoteVideoTrack: StateFlow<VideoTrack?> = remoteVideoTrackFlow.asStateFlow()

    @Volatile
    private var factoryInitialized = false
    private var eglBase: EglBase? = null
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoCapturer: VideoCapturer? = null
    private var captureWidth: Int = 640
    private var captureHeight: Int = 480
    private var captureFps: Int = 24
    private var audioFocusRequest: AudioFocusRequest? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var appContext: Context? = null

    private var currentIncomingOfferSdp: String = ""
    private var appliedOfferSdp: String = ""
    @Volatile
    private var remoteDescriptionApplied = false
    private var appliedAnswerSdp: String = ""
    @Volatile
    private var iceRestartAttempted = false
    private val iceLock = Any()
    private val pendingLocalIce = mutableListOf<IceCandidate>()
    private val pendingRemoteIce = mutableListOf<IceCandidate>()
    private val signalingJobs = mutableListOf<Job>()
    private var connectingHintJob: Job? = null
    private var statsJob: Job? = null
    private val seenFinalizedCallIds = LinkedHashSet<String>()

    fun getEglContext(): EglBase.Context? = runCatching {
        if (eglBase == null) {
            eglBase = EglBase.create()
        }
        eglBase?.eglBaseContext
    }.getOrNull()

    fun buildIceServerUrls(turnConfig: IceRelayConfig = IceRelayConfig()): List<String> = buildList {
        addAll(defaultStunServers)
        turnConfig.turnUrl
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .forEach { add(it) }
    }

    fun defaultBuiltInTurnConfig(): IceRelayConfig = IceRelayConfig(
        turnUrl = BuildConfig.DEFAULT_TURN_URL.trim(),
        turnUsername = BuildConfig.DEFAULT_TURN_USERNAME.trim(),
        turnPassword = BuildConfig.DEFAULT_TURN_PASSWORD
    )

    fun effectiveIceRelayConfig(
        customConfig: IceRelayConfig,
        builtInConfig: IceRelayConfig = defaultBuiltInTurnConfig()
    ): IceRelayConfig = if (customConfig.turnUrl.isNotBlank()) customConfig else builtInConfig

    private fun normalizeStaticTurnToken(rawToken: String): String? {
        val token = rawToken.trim()
        if (token.isBlank()) return null
        if (token.startsWith("turn:", ignoreCase = true) || token.startsWith("turns:", ignoreCase = true)) {
            return token
        }
        // Accept bare host:port entries like "free.expressturn.com:3478" copied from dashboards.
        if ("://" !in token && !token.startsWith("http", ignoreCase = true) && !token.startsWith("stun", ignoreCase = true)) {
            val parts = token.substringBefore('?').split(':')
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].toIntOrNull() != null && !token.contains(' ')) {
                return "turn:$token"
            }
        }
        return null
    }

    /**
     * Expands comma-separated static TURN URIs (including bare `host:port`) and ensures
     * `turn:` endpoints include a `?transport=tcp` fallback so networks blocking UDP still connect.
     */
    fun expandStaticTurnUrls(rawTurnUrl: String): List<String> {
        val result = LinkedHashSet<String>()
        rawTurnUrl
            .split(',')
            .mapNotNull { normalizeStaticTurnToken(it) }
            .forEach { url ->
                result.add(url)
                if (url.startsWith("turn:", ignoreCase = true) && !url.contains("transport=", ignoreCase = true)) {
                    val separator = if ('?' in url) '&' else '?'
                    result.add("${url}${separator}transport=tcp")
                }
            }
        return result.toList()
    }

    fun isValidRelayInput(rawUrl: String): Boolean {
        val clean = rawUrl.trim()
        if (clean.isBlank()) return true
        if (clean.startsWith("https://", ignoreCase = true)) {
            return clean.length > "https://".length && !clean.contains(' ')
        }
        val tokens = clean.split(',').map { it.trim() }.filter { it.isNotBlank() }
        return tokens.isNotEmpty() && tokens.all { normalizeStaticTurnToken(it) != null }
    }

    fun parseDynamicIceServersJson(rawJson: String): List<IceServerEntry> {
        val trimmed = rawJson.trim()
        if (trimmed.isBlank()) return emptyList()
        val array = runCatching {
            if (trimmed.startsWith("{")) {
                JSONObject(trimmed).optJSONArray("iceServers") ?: JSONArray()
            } else {
                JSONArray(trimmed)
            }
        }.getOrNull() ?: return emptyList()

        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val rawUrls = item.opt("urls") ?: item.opt("url")
                val urlList = when (rawUrls) {
                    is JSONArray -> (0 until rawUrls.length()).mapNotNull { idx ->
                        rawUrls.optString(idx).trim().takeIf { isIceScheme(it) }
                    }
                    is String -> rawUrls.split(',').map { it.trim() }.filter { isIceScheme(it) }
                    else -> emptyList()
                }
                if (urlList.isNotEmpty()) {
                    add(
                        IceServerEntry(
                            urls = urlList,
                            username = item.optString("username", "").trim(),
                            credential = item.optString("credential", "")
                        )
                    )
                }
            }
        }
    }

    private fun isIceScheme(url: String): Boolean =
        url.startsWith("stun:", ignoreCase = true) ||
            url.startsWith("stuns:", ignoreCase = true) ||
            url.startsWith("turn:", ignoreCase = true) ||
            url.startsWith("turns:", ignoreCase = true)

    private suspend fun resolveIceServers(context: Context): List<PeerConnection.IceServer> {
        val relay = effectiveIceRelayConfig(loadIceRelayConfig(context))
        val dynamicEntries = if (relay.turnUrl.startsWith("https://", ignoreCase = true)) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL(relay.turnUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3_000
                        readTimeout = 3_000
                        requestMethod = "GET"
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            val body = conn.inputStream.bufferedReader().use { it.readText() }
                            parseDynamicIceServersJson(body)
                        } else {
                            Log.w(TAG, "Dynamic TURN endpoint returned HTTP ${conn.responseCode}")
                            emptyList()
                        }
                    } finally {
                        conn.disconnect()
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Failed fetching dynamic ICE servers", err)
                }.getOrDefault(emptyList())
            }
        } else {
            emptyList()
        }

        return buildList {
            defaultStunServers.forEach { stun ->
                add(PeerConnection.IceServer.builder(stun).createIceServer())
            }
            expandStaticTurnUrls(relay.turnUrl).forEach { turnUrl ->
                val builder = PeerConnection.IceServer.builder(turnUrl)
                if (relay.turnUsername.isNotBlank()) builder.setUsername(relay.turnUsername)
                if (relay.turnPassword.isNotBlank()) builder.setPassword(relay.turnPassword)
                add(builder.createIceServer())
            }
            dynamicEntries.forEach { entry ->
                val builder = PeerConnection.IceServer.builder(entry.urls)
                if (entry.username.isNotBlank()) builder.setUsername(entry.username)
                if (entry.credential.isNotEmpty()) builder.setPassword(entry.credential)
                add(builder.createIceServer())
            }
        }
    }

    fun shouldSurfaceIncomingCall(
        record: CallRecord,
        currentUserId: String,
        nowMillis: Long,
        currentActiveCallId: String?,
        alreadyFinalizedIds: Set<String> = seenFinalizedCallIds
    ): Boolean {
        if (currentUserId.isBlank() || currentActiveCallId != null) return false
        if (record.id.isBlank() || record.id in alreadyFinalizedIds) return false
        if (record.calleeId != currentUserId || record.status != "ringing") return false
        if (record.offerSdp.isBlank()) return false
        val ageMs = nowMillis - record.timestamp.toDate().time
        return ageMs in -10_000L..INCOMING_RING_WINDOW_MS
    }

    fun saveIceRelayConfig(context: Context, config: IceRelayConfig) {
        context.applicationContext
            .getSharedPreferences(PREFS_ICE_RELAY, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TURN_URL, config.turnUrl.trim())
            .putString(KEY_TURN_USER, config.turnUsername.trim())
            .putString(KEY_TURN_PASS, config.turnPassword)
            .apply()
    }

    fun loadIceRelayConfig(context: Context): IceRelayConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_ICE_RELAY, Context.MODE_PRIVATE)
        return IceRelayConfig(
            turnUrl = prefs.getString(KEY_TURN_URL, "").orEmpty(),
            turnUsername = prefs.getString(KEY_TURN_USER, "").orEmpty(),
            turnPassword = prefs.getString(KEY_TURN_PASS, "").orEmpty()
        )
    }

    fun startOutgoingCall(
        context: Context,
        targetUserId: String,
        targetUserName: String,
        isVideoCall: Boolean,
        onError: (String) -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (targetUserId.isBlank() || activeCallFlow.value != null) return

        val repository = ChatRepository.instance
        if (repository.getCurrentUser() == null) {
            onError("Sign in required to start a call.")
            return
        }

        val startOnSpeaker = isVideoCall && !hasExternalAudioDevice(appCtx)
        ensurePeerConnectionFactory(appCtx)
        configureAudioSession(appCtx, speakerOn = startOnSpeaker)
        remoteDescriptionApplied = false
        appliedOfferSdp = ""
        appliedAnswerSdp = ""
        currentIncomingOfferSdp = ""
        iceRestartAttempted = false
        synchronized(iceLock) {
            pendingLocalIce.clear()
            pendingRemoteIce.clear()
        }

        val cachedPeer = repository.getCachedUserProfile(targetUserId)
        val resolvedName = targetUserName.ifBlank { cachedPeer?.displayName.orEmpty() }.ifBlank { targetUserId }
        appliedOfferSdp = ""
        iceRestartAttempted = false

        activeCallFlow.value = ActiveCallState(
            callId = "",
            peerId = targetUserId,
            peerName = resolvedName,
            peerPhotoUrl = cachedPeer?.photoURL?.ifBlank { null },
            peerEmail = cachedPeer?.email.orEmpty(),
            isVideoCall = isVideoCall,
            isOutgoing = true,
            phase = CallPhase.DIALING,
            isMuted = false,
            isSpeakerOn = startOnSpeaker,
            isCameraEnabled = isVideoCall,
            isFrontCamera = true
        )
        CallForegroundService.syncCallState(appCtx)

        if (cachedPeer == null || cachedPeer.photoURL.isBlank()) {
            scope.launch {
                val remotePeer = runCatching {
                    repository.getUserProfile(targetUserId).firstOrNull()
                }.getOrNull() ?: return@launch
                val current = activeCallFlow.value ?: return@launch
                if (current.peerId == targetUserId) {
                    activeCallFlow.value = current.copy(
                        peerName = remotePeer.displayName.ifBlank { current.peerName },
                        peerPhotoUrl = remotePeer.photoURL.ifBlank { null } ?: current.peerPhotoUrl,
                        peerEmail = remotePeer.email.ifBlank { current.peerEmail }
                    )
                }
            }
        }

        scope.launch {
            val iceServers = resolveIceServers(appCtx)
            val current = activeCallFlow.value
            if (current == null || !current.isOutgoing || current.peerId != targetUserId) return@launch

            val pc = createConfiguredPeerConnection(
                context = appCtx,
                isCaller = true,
                isVideoCall = isVideoCall,
                iceServers = iceServers
            )
            if (pc == null) {
                cleanupResources()
                activeCallFlow.value = null
                onError("Could not initialize WebRTC audio/video hardware.")
                return@launch
            }
            peerConnection = pc

            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", isVideoCall.toString()))
            }

            pc.createOffer(object : SimpleSdpObserver() {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    val offer = desc ?: run {
                        scope.launch {
                            cleanupResources()
                            activeCallFlow.value = null
                            onError("Could not create WebRTC offer.")
                        }
                        return
                    }
                    appliedOfferSdp = offer.description
                    val videoSummary = offer.description.lines().filter {
                        it.startsWith("m=video") || it.startsWith("a=send") || it.startsWith("a=recv") || it.startsWith("a=inactive")
                    }.joinToString(" | ")
                    Log.i(TAG, "Caller offer SDP summary: $videoSummary")
                    pc.setLocalDescription(object : SimpleSdpObserver() {
                        override fun onSetSuccess() {
                            Log.i(TAG, "Caller setLocalDescription(offer) succeeded")
                            scope.launch {
                                val result = repository.createOutgoingCall(targetUserId, isVideoCall, offer.description)
                                result.onSuccess { callId ->
                                    Log.i(TAG, "Created Firestore call offer: $callId")
                                    activeCallFlow.value = activeCallFlow.value?.copy(callId = callId)
                                    flushLocalIceCandidates(callId, isCaller = true)
                                    observeCallSignaling(callId, expectAnswer = true, expectCallerCandidates = false)
                                    startOutgoingRingTimeout(callId)
                                }.onFailure { e ->
                                    Log.e(TAG, "Failed to create Firestore call offer", e)
                                    cleanupResources()
                                    activeCallFlow.value = null
                                    onError(e.message ?: "Could not start call.")
                                }
                            }
                        }

                        override fun onSetFailure(error: String?) {
                            scope.launch {
                                cleanupResources()
                                activeCallFlow.value = null
                                onError(error ?: "Failed to set local offer.")
                            }
                        }
                    }, offer)
                }

                override fun onCreateFailure(error: String?) {
                    scope.launch {
                        cleanupResources()
                        activeCallFlow.value = null
                        onError(error ?: "Failed to create call offer.")
                    }
                }
            }, constraints)
        }
    }

    fun onIncomingCallRecord(
        record: CallRecord,
        peerName: String,
        peerPhotoUrl: String? = null,
        peerEmail: String = ""
    ) {
        val currentUid = ChatRepository.instance.getCurrentUser()?.uid ?: return
        val currentCallId = activeCallFlow.value?.callId
        if (!shouldSurfaceIncomingCall(record, currentUid, System.currentTimeMillis(), currentCallId)) {
            return
        }
        currentIncomingOfferSdp = record.offerSdp
        appliedOfferSdp = record.offerSdp
        iceRestartAttempted = false
        activeCallFlow.value = ActiveCallState(
            callId = record.id,
            peerId = record.callerId,
            peerName = peerName.ifBlank { record.callerId },
            peerPhotoUrl = peerPhotoUrl?.ifBlank { null },
            peerEmail = peerEmail,
            isVideoCall = record.type == "video",
            isOutgoing = false,
            phase = CallPhase.RINGING_INCOMING,
            isMuted = false,
            isSpeakerOn = record.type == "video",
            isCameraEnabled = record.type == "video",
            isFrontCamera = true
        )
        appContext?.let { CallForegroundService.syncCallState(it) }
        observeCallSignaling(record.id, expectAnswer = false, expectCallerCandidates = false, observeCandidatesNow = false)
        startIncomingRingTimeout(record.id)
    }

    fun acceptIncomingCall(context: Context, onError: (String) -> Unit = {}) {
        val state = activeCallFlow.value ?: return
        if (state.isOutgoing || state.phase != CallPhase.RINGING_INCOMING) return
        val offerSdp = currentIncomingOfferSdp
        if (state.callId.isBlank() || offerSdp.isBlank()) {
            declineIncomingCall()
            return
        }

        val appCtx = context.applicationContext
        appContext = appCtx
        val startOnSpeaker = state.isVideoCall && !hasExternalAudioDevice(appCtx)
        ensurePeerConnectionFactory(appCtx)
        configureAudioSession(appCtx, speakerOn = startOnSpeaker)
        remoteDescriptionApplied = false
        synchronized(iceLock) {
            pendingLocalIce.clear()
            pendingRemoteIce.clear()
        }

        activeCallFlow.value = state.copy(
            phase = CallPhase.CONNECTING,
            errorMessage = null,
            isSpeakerOn = startOnSpeaker,
            isFrontCamera = true
        )
        CallForegroundService.syncCallState(appCtx)
        startConnectingHintTimer(state.callId)

        scope.launch {
            val iceServers = resolveIceServers(appCtx)
            val current = activeCallFlow.value
            if (current == null || current.callId != state.callId) return@launch

            val pc = createConfiguredPeerConnection(
                context = appCtx,
                isCaller = false,
                isVideoCall = state.isVideoCall,
                iceServers = iceServers
            )
            if (pc == null) {
                ChatRepository.instance.updateCallStatus(state.callId, "declined")
                seenFinalizedCallIds.add(state.callId)
                cleanupResources()
                activeCallFlow.value = null
                onError("Could not start WebRTC media.")
                return@launch
            }
            peerConnection = pc

            // Begin streaming caller ICE candidates immediately so they queue until remote offer is set.
            observeCallSignaling(
                callId = state.callId,
                expectAnswer = false,
                expectCallerCandidates = true,
                observeCandidatesNow = true
            )

            val remoteOffer = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
            pc.setRemoteDescription(object : SimpleSdpObserver() {
                override fun onSetSuccess() {
                    Log.i(TAG, "Callee setRemoteDescription(offer) succeeded for ${state.callId}")
                    scope.launch {
                        remoteDescriptionApplied = true
                        flushRemoteIceCandidates()
                        val answerConstraints = MediaConstraints().apply {
                            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", state.isVideoCall.toString()))
                        }
                        pc.createAnswer(object : SimpleSdpObserver() {
                            override fun onCreateSuccess(desc: SessionDescription?) {
                                val answer = desc ?: return
                                val videoSummary = answer.description.lines().filter {
                                    it.startsWith("m=video") || it.startsWith("a=send") || it.startsWith("a=recv") || it.startsWith("a=inactive")
                                }.joinToString(" | ")
                                Log.i(TAG, "Callee answer SDP summary: $videoSummary")
                                pc.setLocalDescription(object : SimpleSdpObserver() {
                                    override fun onSetSuccess() {
                                        Log.i(TAG, "Callee setLocalDescription(answer) succeeded for ${state.callId}")
                                        scope.launch {
                                            ChatRepository.instance.updateCallAnswer(state.callId, answer.description)
                                            Log.i(TAG, "Callee uploaded answer to Firestore for ${state.callId}")
                                            flushLocalIceCandidates(state.callId, isCaller = false)
                                        }
                                    }

                                    override fun onSetFailure(error: String?) {
                                        Log.w(TAG, "Callee setLocalDescription(answer) failed: $error")
                                        scope.launch {
                                            declineIncomingCall()
                                            onError(error ?: "Failed to prepare answer.")
                                        }
                                    }
                                }, answer)
                            }

                            override fun onCreateFailure(error: String?) {
                                Log.w(TAG, "Callee createAnswer failed: $error")
                                scope.launch {
                                    declineIncomingCall()
                                    onError(error ?: "Failed to answer call.")
                                }
                            }
                        }, answerConstraints)
                    }
                }

                override fun onSetFailure(error: String?) {
                    Log.w(TAG, "Callee setRemoteDescription(offer) failed: $error")
                    scope.launch {
                        declineIncomingCall()
                        onError(error ?: "Failed to process incoming offer.")
                    }
                }
            }, remoteOffer)
        }
    }

    fun declineIncomingCall() {
        val state = activeCallFlow.value ?: return
        if (state.callId.isNotBlank()) {
            seenFinalizedCallIds.add(state.callId)
            scope.launch { ChatRepository.instance.updateCallStatus(state.callId, "declined") }
        }
        cleanupResources()
        activeCallFlow.value = null
    }

    fun endActiveCall(finalStatus: String = "ended") {
        val state = activeCallFlow.value ?: return
        if (state.callId.isNotBlank()) {
            seenFinalizedCallIds.add(state.callId)
            val statusToWrite = if (state.isOutgoing && state.phase == CallPhase.DIALING && finalStatus == "ended") {
                "missed"
            } else {
                finalStatus
            }
            val durationSeconds = if (
                statusToWrite == "ended" &&
                state.phase == CallPhase.CONNECTED &&
                state.connectedAtMillis != null
            ) {
                ((System.currentTimeMillis() - state.connectedAtMillis) / 1000L).coerceAtLeast(1L)
            } else {
                null
            }
            scope.launch { ChatRepository.instance.updateCallStatus(state.callId, statusToWrite, durationSeconds) }
        }
        cleanupResources()
        activeCallFlow.value = null
    }

    fun toggleMute() {
        val state = activeCallFlow.value ?: return
        val nextMuted = !state.isMuted
        localAudioTrack?.setEnabled(!nextMuted)
        appContext?.let { ctx ->
            (ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.isMicrophoneMute = nextMuted
        }
        activeCallFlow.value = state.copy(isMuted = nextMuted)
    }

    fun toggleSpeaker() {
        val state = activeCallFlow.value ?: return
        val nextSpeaker = !state.isSpeakerOn
        appContext?.let { ctx ->
            applySpeakerRouting(ctx, nextSpeaker)
        }
        activeCallFlow.value = state.copy(isSpeakerOn = nextSpeaker)
    }

    fun toggleCamera() {
        val state = activeCallFlow.value ?: return
        if (!state.isVideoCall) return
        val nextEnabled = !state.isCameraEnabled
        localVideoTrackFlow.value?.setEnabled(nextEnabled)
        runCatching {
            val capturer = videoCapturer
            if (capturer != null) {
                if (nextEnabled) {
                    capturer.startCapture(captureWidth, captureHeight, captureFps)
                } else {
                    capturer.stopCapture()
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to toggle camera capture state ($nextEnabled)", err)
        }
        activeCallFlow.value = state.copy(isCameraEnabled = nextEnabled)
    }

    fun switchCamera() {
        val state = activeCallFlow.value ?: return
        if (!state.isVideoCall || !state.isCameraEnabled) return
        val expectedFront = !state.isFrontCamera
        (videoCapturer as? CameraVideoCapturer)?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                scope.launch {
                    activeCallFlow.value = activeCallFlow.value?.copy(isFrontCamera = isFrontCamera)
                }
            }

            override fun onCameraSwitchError(errorDescription: String?) {
                Log.w(TAG, "Camera switch error ($expectedFront): $errorDescription")
            }
        })
    }

    private fun startOutgoingRingTimeout(callId: String) {
        val job = scope.launch {
            delay(OUTGOING_RING_TIMEOUT_MS)
            val current = activeCallFlow.value
            if (current != null && current.callId == callId && current.phase == CallPhase.DIALING) {
                endActiveCall(finalStatus = "missed")
            }
        }
        signalingJobs.add(job)
    }

    private fun startIncomingRingTimeout(callId: String) {
        val job = scope.launch {
            delay(INCOMING_RING_WINDOW_MS)
            val current = activeCallFlow.value
            if (current != null && current.callId == callId && current.phase == CallPhase.RINGING_INCOMING) {
                seenFinalizedCallIds.add(callId)
                cleanupResources()
                activeCallFlow.value = null
            }
        }
        signalingJobs.add(job)
    }

    private fun observeCallSignaling(
        callId: String,
        expectAnswer: Boolean,
        expectCallerCandidates: Boolean,
        observeCandidatesNow: Boolean = true
    ) {
        cancelSignalingJobs()
        val repository = ChatRepository.instance

        val callJob = scope.launch {
            repository.observeCall(callId).collectLatest { record ->
                if (record == null) return@collectLatest
                val isStillRingingOnCallee = activeCallFlow.value?.phase == CallPhase.RINGING_INCOMING && record.status != "ringing"
                if (record.status in setOf("declined", "ended", "missed") || isStillRingingOnCallee) {
                    seenFinalizedCallIds.add(callId)
                    cleanupResources()
                    activeCallFlow.value = null
                    return@collectLatest
                }
                if (expectAnswer && record.answerSdp.isNotBlank() && appliedAnswerSdp != record.answerSdp) {
                    Log.i(TAG, "Caller received answer SDP for $callId")
                    appliedAnswerSdp = record.answerSdp
                    activeCallFlow.value = activeCallFlow.value?.copy(
                        phase = CallPhase.CONNECTING,
                        errorMessage = null
                    )
                    startConnectingHintTimer(callId)
                    val remoteAnswer = SessionDescription(SessionDescription.Type.ANSWER, record.answerSdp)
                    peerConnection?.setRemoteDescription(object : SimpleSdpObserver() {
                        override fun onSetSuccess() {
                            Log.i(TAG, "Caller setRemoteDescription(answer) succeeded for $callId")
                            scope.launch {
                                remoteDescriptionApplied = true
                                flushRemoteIceCandidates()
                            }
                        }

                        override fun onSetFailure(error: String?) {
                            Log.w(TAG, "Caller setRemoteDescription(answer) failed: $error")
                            scope.launch {
                                activeCallFlow.value = activeCallFlow.value?.copy(
                                    errorMessage = error ?: "Failed to apply peer answer."
                                )
                            }
                        }
                    }, remoteAnswer)
                } else if (!expectAnswer &&
                    record.status == "answered" &&
                    record.offerSdp.isNotBlank() &&
                    record.offerSdp != appliedOfferSdp &&
                    activeCallFlow.value?.phase != CallPhase.RINGING_INCOMING
                ) {
                    Log.i(TAG, "Callee received restarted ICE offer for $callId")
                    appliedOfferSdp = record.offerSdp
                    remoteDescriptionApplied = false
                    val pc = peerConnection ?: return@collectLatest
                    val isVideoCall = activeCallFlow.value?.isVideoCall == true
                    pc.setRemoteDescription(object : SimpleSdpObserver() {
                        override fun onSetSuccess() {
                            scope.launch {
                                remoteDescriptionApplied = true
                                flushRemoteIceCandidates()
                                val answerConstraints = MediaConstraints().apply {
                                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", isVideoCall.toString()))
                                }
                                pc.createAnswer(object : SimpleSdpObserver() {
                                    override fun onCreateSuccess(desc: SessionDescription?) {
                                        val answer = desc ?: return
                                        pc.setLocalDescription(object : SimpleSdpObserver() {
                                            override fun onSetSuccess() {
                                                scope.launch {
                                                    ChatRepository.instance.updateCallAnswer(callId, answer.description)
                                                }
                                            }
                                        }, answer)
                                    }
                                }, answerConstraints)
                            }
                        }
                    }, SessionDescription(SessionDescription.Type.OFFER, record.offerSdp))
                }
            }
        }
        signalingJobs.add(callJob)

        if (observeCandidatesNow) {
            val iceJob = scope.launch {
                repository.observeIceCandidates(callId, fromCaller = expectCallerCandidates)
                    .collect { cand ->
                        val rtcCandidate = IceCandidate(cand.sdpMid, cand.sdpMLineIndex, cand.sdp)
                        val pc = peerConnection
                        val canAddNow = synchronized(iceLock) {
                            if (pc != null && remoteDescriptionApplied) {
                                true
                            } else {
                                pendingRemoteIce.add(rtcCandidate)
                                false
                            }
                        }
                        if (canAddNow && pc != null) {
                            val ok = pc.addIceCandidate(rtcCandidate)
                            Log.i(TAG, "Added remote ICE (fromCaller=$expectCallerCandidates, ok=$ok): ${summarizeIceSdp(cand.sdp)}")
                        } else {
                            Log.i(TAG, "Queued remote ICE until remoteDescriptionApplied: ${summarizeIceSdp(cand.sdp)}")
                        }
                    }
            }
            signalingJobs.add(iceJob)
        }
    }

    private fun startConnectingHintTimer(callId: String) {
        connectingHintJob?.cancel()
        connectingHintJob = scope.launch {
            delay(ICE_CONNECTING_HINT_MS)
            val current = activeCallFlow.value
            if (current != null && current.callId == callId && current.phase == CallPhase.CONNECTING) {
                val hasTurn = appContext?.let {
                    effectiveIceRelayConfig(loadIceRelayConfig(it)).turnUrl.isNotBlank()
                } == true
                val hint = if (hasTurn) {
                    "Still connecting — verify both devices have internet access."
                } else {
                    "Still connecting — mobile data / strict routers block direct P2P. Add a free TURN relay (ExpressTURN or Metered) in Settings."
                }
                Log.w(TAG, "ICE still CONNECTING after ${ICE_CONNECTING_HINT_MS}ms for $callId (hasTurn=$hasTurn)")
                activeCallFlow.value = current.copy(errorMessage = hint)
            }
        }
    }

    private fun flushLocalIceCandidates(callId: String, isCaller: Boolean) {
        if (callId.isBlank()) return
        val snapshot = synchronized(iceLock) {
            pendingLocalIce.toList().also { pendingLocalIce.clear() }
        }
        Log.i(TAG, "Flushing ${snapshot.size} queued local ICE candidates for $callId (isCaller=$isCaller)")
        snapshot.forEach { cand ->
            scope.launch {
                ChatRepository.instance.addIceCandidate(
                    callId = callId,
                    isCaller = isCaller,
                    sdp = cand.sdp,
                    sdpMid = cand.sdpMid,
                    sdpMLineIndex = cand.sdpMLineIndex
                )
            }
        }
    }

    private fun flushRemoteIceCandidates() {
        val pc = peerConnection ?: return
        val snapshot = synchronized(iceLock) {
            pendingRemoteIce.toList().also { pendingRemoteIce.clear() }
        }
        Log.i(TAG, "Flushing ${snapshot.size} queued remote ICE candidates")
        snapshot.forEach { cand ->
            val ok = pc.addIceCandidate(cand)
            Log.i(TAG, "Flushed remote ICE (ok=$ok): ${summarizeIceSdp(cand.sdp)}")
        }
    }

    private fun summarizeIceSdp(sdp: String): String {
        val tokens = sdp.split(" ")
        val typIdx = tokens.indexOf("typ")
        val type = if (typIdx >= 0 && typIdx + 1 < tokens.size) tokens[typIdx + 1] else "unknown"
        return "type=$type"
    }

    private fun ensurePeerConnectionFactory(context: Context) {
        if (!factoryInitialized) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            factoryInitialized = true
        }
        if (eglBase == null) {
            eglBase = EglBase.create()
        }
        if (peerConnectionFactory == null) {
            val eglContext = eglBase!!.eglBaseContext
            peerConnectionFactory = PeerConnectionFactory.builder()
                // Decode in software (VP8/VP9/AV1) to avoid MediaTek OMX decoder hangs while allowing HW/SW VP8 encode.
                .setVideoDecoderFactory(SoftwareVideoDecoderFactory())
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglContext, true, false))
                .createPeerConnectionFactory()
        }
    }

    private fun createConfiguredPeerConnection(
        context: Context,
        isCaller: Boolean,
        isVideoCall: Boolean,
        iceServers: List<PeerConnection.IceServer>
    ): PeerConnection? {
        val factory = peerConnectionFactory ?: return null

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            iceCandidatePoolSize = 4
        }

        val pc = factory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                Log.i(TAG, "Local ICE gathered (isCaller=$isCaller): ${summarizeIceSdp(candidate.sdp)}")
                scope.launch {
                    val activeId = activeCallFlow.value?.callId.orEmpty()
                    if (activeId.isNotBlank()) {
                        ChatRepository.instance.addIceCandidate(
                            callId = activeId,
                            isCaller = isCaller,
                            sdp = candidate.sdp,
                            sdpMid = candidate.sdpMid,
                            sdpMLineIndex = candidate.sdpMLineIndex
                        )
                    } else {
                        synchronized(iceLock) {
                            pendingLocalIce.add(candidate)
                        }
                    }
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                Log.i(TAG, "onTrack received kind=${track?.kind()} id=${track?.id()}")
                if (track is VideoTrack) {
                    track.setEnabled(true)
                    remoteVideoTrackFlow.value = track
                }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                Log.i(TAG, "onIceConnectionChange -> $state")
                handleIceStateUpdate(state)
            }

            override fun onStandardizedIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                Log.i(TAG, "onStandardizedIceConnectionChange -> $newState")
                handleIceStateUpdate(newState)
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                Log.i(TAG, "onConnectionChange -> $newState")
                scope.launch {
                    when (newState) {
                        PeerConnection.PeerConnectionState.CONNECTED -> markCallConnected()
                        PeerConnection.PeerConnectionState.FAILED -> handleIceFailure()
                        else -> {}
                    }
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {
                Log.i(TAG, "onSignalingChange -> $state")
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                Log.i(TAG, "onIceGatheringChange -> $state")
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {
                stream?.videoTracks?.firstOrNull()?.let { remoteVideoTrackFlow.value = it }
            }
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    track.setEnabled(true)
                    remoteVideoTrackFlow.value = track
                }
            }
        }) ?: return null

        val localAudioSrc = factory.createAudioSource(MediaConstraints())
        val audioTrack = factory.createAudioTrack("ARDAMSa0", localAudioSrc)
        audioTrack.setEnabled(true)
        audioSource = localAudioSrc
        localAudioTrack = audioTrack
        pc.addTrack(audioTrack, listOf("ARDAMS"))

        if (isVideoCall) {
            val captureSetup = createCameraCapturerAndFormat(context)
            if (captureSetup != null) {
                val (capturer, width, height, fps) = captureSetup
                captureWidth = width
                captureHeight = height
                captureFps = fps
                val texHelper = SurfaceTextureHelper.create("WebRtcCaptureThread", eglBase!!.eglBaseContext)
                val vSrc = factory.createVideoSource(capturer.isScreencast)
                capturer.initialize(texHelper, context, vSrc.capturerObserver)
                runCatching { capturer.startCapture(width, height, fps) }
                    .onFailure { err -> Log.w(TAG, "Camera startCapture failed (${width}x${height}@$fps)", err) }
                val vTrack = factory.createVideoTrack("ARDAMSv0", vSrc)
                vTrack.setEnabled(true)
                videoCapturer = capturer
                surfaceTextureHelper = texHelper
                videoSource = vSrc
                localVideoTrackFlow.value = vTrack
                val videoSender = pc.addTrack(vTrack, listOf("ARDAMS"))
                // Balance resolution/bitrate so cross-network free TURN & cellular links sustain keyframes smoothly.
                runCatching {
                    val params = videoSender.parameters
                    params.degradationPreference = RtpParameters.DegradationPreference.BALANCED
                    params.encodings.forEach { enc ->
                        enc.maxBitrateBps = 400_000
                        enc.minBitrateBps = 80_000
                        enc.maxFramerate = fps
                    }
                    val updated = videoSender.setParameters(params)
                    Log.i(TAG, "Configured videoSender parameters (updated=$updated, ${width}x${height}@${fps}fps)")
                }
            }
        }
        return pc
    }

    private data class CaptureSetup(
        val capturer: VideoCapturer,
        val width: Int,
        val height: Int,
        val fps: Int
    )

    private fun createCameraCapturerAndFormat(context: Context): CaptureSetup? {
        val enumerator: CameraEnumerator = if (Camera2Enumerator.isSupported(context)) {
            Camera2Enumerator(context)
        } else {
            Camera1Enumerator(false)
        }
        val devices = enumerator.deviceNames
        val chosenDevice = devices.firstOrNull { enumerator.isFrontFacing(it) }
            ?: devices.firstOrNull()
            ?: return null
        val capturer = enumerator.createCapturer(
            chosenDevice,
            object : CameraVideoCapturer.CameraEventsHandler {
                override fun onCameraError(errorDescription: String?) {
                    Log.e(TAG, "Camera error ($chosenDevice): $errorDescription")
                }

                override fun onCameraDisconnected() {
                    Log.w(TAG, "Camera disconnected ($chosenDevice)")
                }

                override fun onCameraFreezed(errorDescription: String?) {
                    Log.w(TAG, "Camera freezed ($chosenDevice): $errorDescription")
                }

                override fun onCameraOpening(cameraName: String?) {
                    Log.i(TAG, "Camera opening: $cameraName")
                }

                override fun onFirstFrameAvailable() {
                    Log.i(TAG, "Camera captured first local frame ($chosenDevice)")
                }

                override fun onCameraClosed() {
                    Log.i(TAG, "Camera closed ($chosenDevice)")
                }
            }
        ) ?: return null
        val formats = enumerator.getSupportedFormats(chosenDevice).orEmpty()
        val chosenFormat = formats
            .filter { it.width in 320..640 && it.height in 240..480 }
            .minByOrNull { kotlin.math.abs(it.width - 480) + kotlin.math.abs(it.height - 360) }
            ?: formats.minByOrNull { kotlin.math.abs(it.width - 640) + kotlin.math.abs(it.height - 480) }
        val width = chosenFormat?.width ?: 480
        val height = chosenFormat?.height ?: 360
        val maxFps = ((chosenFormat?.framerate?.max ?: 20_000) / 1000).coerceIn(15, 20)
        return CaptureSetup(capturer, width, height, maxFps)
    }

    private fun hasExternalAudioDevice(context: Context): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.availableCommunicationDevices.any { isBluetoothCommType(it.type) || isWiredCommType(it.type) }
        } else {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                isBluetoothCommType(it.type) || isWiredCommType(it.type)
            }
        }
    }

    private fun isBluetoothCommType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_HEARING_AID))

    private fun isWiredCommType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET

    private fun configureAudioSession(context: Context, speakerOn: Boolean) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val focusReq = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener {}
                .build()
                .also { audioFocusRequest = it }
            runCatching { audioManager.requestAudioFocus(focusReq) }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
            }
        }
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isMicrophoneMute = false
        registerAudioDeviceCallback(context, audioManager)
        applySpeakerRouting(context, speakerOn)
    }

    private fun registerAudioDeviceCallback(context: Context, audioManager: AudioManager) {
        if (audioDeviceCallback != null) return
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                val hasExternal = addedDevices.any { isBluetoothCommType(it.type) || isWiredCommType(it.type) }
                if (hasExternal) {
                    val current = activeCallFlow.value ?: return
                    activeCallFlow.value = current.copy(isSpeakerOn = false)
                    applySpeakerRouting(context, speakerOn = false)
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                val lostExternal = removedDevices.any { isBluetoothCommType(it.type) || isWiredCommType(it.type) }
                if (lostExternal) {
                    val current = activeCallFlow.value ?: return
                    val fallbackSpeaker = current.isVideoCall && !hasExternalAudioDevice(context)
                    activeCallFlow.value = current.copy(isSpeakerOn = fallbackSpeaker)
                    applySpeakerRouting(context, speakerOn = fallbackSpeaker)
                }
            }
        }
        audioDeviceCallback = callback
        runCatching { audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper())) }
    }

    private fun applySpeakerRouting(context: Context, speakerOn: Boolean) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audioManager.availableCommunicationDevices
            val targetDevice = if (speakerOn) {
                devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            } else {
                devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_HEARING_AID }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            }
            if (targetDevice != null) {
                val ok = runCatching { audioManager.setCommunicationDevice(targetDevice) }.getOrDefault(false)
                Log.i(TAG, "setCommunicationDevice(speakerOn=$speakerOn type=${targetDevice.type}) -> $ok")
            } else {
                runCatching { audioManager.clearCommunicationDevice() }
            }
        } else {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val hasWired = outputs.any { isWiredCommType(it.type) }
            val hasBt = outputs.any { isBluetoothCommType(it.type) }
            if (speakerOn) {
                runCatching {
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = false
                    @Suppress("DEPRECATION")
                    audioManager.stopBluetoothSco()
                }
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = true
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
                if (!hasWired && hasBt) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        audioManager.startBluetoothSco()
                        @Suppress("DEPRECATION")
                        audioManager.isBluetoothScoOn = true
                    }
                } else {
                    runCatching {
                        @Suppress("DEPRECATION")
                        audioManager.isBluetoothScoOn = false
                        @Suppress("DEPRECATION")
                        audioManager.stopBluetoothSco()
                    }
                }
            }
        }
    }

    private fun handleIceStateUpdate(state: PeerConnection.IceConnectionState?) {
        scope.launch {
            when (state) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> markCallConnected()
                PeerConnection.IceConnectionState.FAILED -> handleIceFailure()
                else -> {}
            }
        }
    }

    private fun handleIceFailure() {
        val current = activeCallFlow.value ?: return
        if (current.callId.isBlank()) return
        if (current.isOutgoing && !iceRestartAttempted) {
            val pc = peerConnection ?: return
            iceRestartAttempted = true
            Log.w(TAG, "ICE failed for ${current.callId}; attempting single ICE restart")
            activeCallFlow.value = current.copy(
                phase = CallPhase.CONNECTING,
                errorMessage = "Reconnecting across networks…"
            )
            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", current.isVideoCall.toString()))
            }
            pc.createOffer(object : SimpleSdpObserver() {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    val offer = desc ?: return
                    appliedOfferSdp = offer.description
                    val videoSummary = offer.description.lines().filter {
                        it.startsWith("m=video") || it.startsWith("a=send") || it.startsWith("a=recv") || it.startsWith("a=inactive")
                    }.joinToString(" | ")
                    Log.i(TAG, "Caller offer SDP summary: $videoSummary")
                    pc.setLocalDescription(object : SimpleSdpObserver() {
                        override fun onSetSuccess() {
                            scope.launch {
                                ChatRepository.instance.updateCallOffer(current.callId, offer.description)
                            }
                        }
                    }, offer)
                }
            }, constraints)
            return
        }

        val hasTurn = appContext?.let {
            effectiveIceRelayConfig(loadIceRelayConfig(it)).turnUrl.isNotBlank()
        } == true
        val failureMessage = if (hasTurn) {
            "Cross-network call failed. Verify internet connection and TURN relay credentials."
        } else {
            "Different-network call blocked by NAT. Add a free TURN relay (ExpressTURN / Metered) in Settings."
        }
        Log.e(TAG, "ICE connection failed permanently for ${current.callId} (hasTurn=$hasTurn)")
        activeCallFlow.value = current.copy(errorMessage = failureMessage)
    }

    private fun markCallConnected() {
        connectingHintJob?.cancel()
        connectingHintJob = null
        val current = activeCallFlow.value ?: return
        // Re-apply audio mode & speaker/earpiece routing once WebRTC media starts flowing.
        appContext?.let { ctx ->
            configureAudioSession(ctx, speakerOn = current.isSpeakerOn)
        }
        if (current.phase != CallPhase.CONNECTED || current.errorMessage != null) {
            Log.i(TAG, "PeerConnection CONNECTED for ${current.callId}")
            activeCallFlow.value = current.copy(
                phase = CallPhase.CONNECTED,
                connectedAtMillis = current.connectedAtMillis ?: System.currentTimeMillis(),
                errorMessage = null
            )
            startVideoStatsMonitor(current.callId)
        }
    }

    private fun startVideoStatsMonitor(callId: String) {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (true) {
                val current = activeCallFlow.value ?: break
                if (current.callId != callId) break
                val pc = peerConnection ?: break
                pc.getStats { report ->
                    val statsMap = report.statsMap
                    val nominatedPair = statsMap.values.firstOrNull {
                        it.type == "candidate-pair" && it.members["nominated"] == true
                    }
                    val localCand = nominatedPair?.members?.get("localCandidateId")?.let { statsMap[it] }
                    val remoteCand = nominatedPair?.members?.get("remoteCandidateId")?.let { statsMap[it] }
                    val outVideo = statsMap.values.firstOrNull {
                        it.type == "outbound-rtp" && it.members["kind"] == "video"
                    }
                    val inVideo = statsMap.values.firstOrNull {
                        it.type == "inbound-rtp" && it.members["kind"] == "video"
                    }
                    Log.i(
                        TAG,
                        "Stats[$callId] pair=${localCand?.members?.get("candidateType")}/${localCand?.members?.get("protocol")}->${remoteCand?.members?.get("candidateType")}/${remoteCand?.members?.get("protocol")} " +
                            "outVideo(enc=${outVideo?.members?.get("framesEncoded")},bytes=${outVideo?.members?.get("bytesSent")},impl=${outVideo?.members?.get("encoderImplementation")}) " +
                            "inVideo(recv=${inVideo?.members?.get("framesReceived")},dec=${inVideo?.members?.get("framesDecoded")},bytes=${inVideo?.members?.get("bytesReceived")},impl=${inVideo?.members?.get("decoderImplementation")}) " +
                            "tracks(local=${localVideoTrackFlow.value?.enabled()},remote=${remoteVideoTrackFlow.value?.enabled()})"
                    )
                }
                delay(4_000L)
            }
        }
    }

    private fun cancelSignalingJobs() {
        connectingHintJob?.cancel()
        connectingHintJob = null
        statsJob?.cancel()
        statsJob = null
        signalingJobs.forEach { it.cancel() }
        signalingJobs.clear()
    }

    fun cleanupResources() {
        cancelSignalingJobs()
        remoteDescriptionApplied = false
        appliedOfferSdp = ""
        appliedAnswerSdp = ""
        currentIncomingOfferSdp = ""
        iceRestartAttempted = false
        synchronized(iceLock) {
            pendingLocalIce.clear()
            pendingRemoteIce.clear()
        }

        localVideoTrackFlow.value = null
        remoteVideoTrackFlow.value = null

        runCatching { (videoCapturer as? CameraVideoCapturer)?.stopCapture() }
            .onFailure { runCatching { videoCapturer?.stopCapture() } }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null

        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null

        runCatching { videoSource?.dispose() }
        videoSource = null

        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null

        runCatching { audioSource?.dispose() }
        audioSource = null

        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null

        appContext?.let { ctx ->
            (ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.apply {
                audioDeviceCallback?.let { cb -> runCatching { unregisterAudioDeviceCallback(cb) } }
                audioDeviceCallback = null
                isMicrophoneMute = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    audioFocusRequest?.let { req -> runCatching { abandonAudioFocusRequest(req) } }
                } else {
                    @Suppress("DEPRECATION")
                    runCatching { abandonAudioFocus(null) }
                }
                audioFocusRequest = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    clearCommunicationDevice()
                } else {
                    runCatching {
                        @Suppress("DEPRECATION")
                        isBluetoothScoOn = false
                        @Suppress("DEPRECATION")
                        stopBluetoothSco()
                    }
                    @Suppress("DEPRECATION")
                    isSpeakerphoneOn = false
                }
                mode = AudioManager.MODE_NORMAL
            }
        }
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {
            Log.w(TAG, "SDP create failure: $error")
        }
        override fun onSetFailure(error: String?) {
            Log.w(TAG, "SDP set failure: $error")
        }
    }
}
