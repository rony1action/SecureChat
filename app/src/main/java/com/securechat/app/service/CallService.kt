package com.securechat.app.service

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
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
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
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
    private var appContext: Context? = null

    private var currentIncomingOfferSdp: String = ""
    @Volatile
    private var remoteDescriptionApplied = false
    private var appliedAnswerSdp: String = ""
    private val iceLock = Any()
    private val pendingLocalIce = mutableListOf<IceCandidate>()
    private val pendingRemoteIce = mutableListOf<IceCandidate>()
    private val signalingJobs = mutableListOf<Job>()
    private var connectingHintJob: Job? = null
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

        ensurePeerConnectionFactory(appCtx)
        configureAudioSession(appCtx, speakerOn = isVideoCall)
        remoteDescriptionApplied = false
        appliedAnswerSdp = ""
        currentIncomingOfferSdp = ""
        synchronized(iceLock) {
            pendingLocalIce.clear()
            pendingRemoteIce.clear()
        }

        val cachedPeer = repository.getCachedUserProfile(targetUserId)
        val resolvedName = targetUserName.ifBlank { cachedPeer?.displayName.orEmpty() }.ifBlank { targetUserId }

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
            isSpeakerOn = isVideoCall,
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

        val pc = createConfiguredPeerConnection(appCtx, isCaller = true, isVideoCall = isVideoCall)
        if (pc == null) {
            cleanupResources()
            activeCallFlow.value = null
            onError("Could not initialize WebRTC audio/video hardware.")
            return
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
        ensurePeerConnectionFactory(appCtx)
        configureAudioSession(appCtx, speakerOn = state.isVideoCall)
        remoteDescriptionApplied = false
        synchronized(iceLock) {
            pendingLocalIce.clear()
            pendingRemoteIce.clear()
        }

        activeCallFlow.value = state.copy(phase = CallPhase.CONNECTING, errorMessage = null, isFrontCamera = true)
        CallForegroundService.syncCallState(appCtx)
        startConnectingHintTimer(state.callId)

        val pc = createConfiguredPeerConnection(appCtx, isCaller = false, isVideoCall = state.isVideoCall)
        if (pc == null) {
            scope.launch {
                ChatRepository.instance.updateCallStatus(state.callId, "declined")
                seenFinalizedCallIds.add(state.callId)
                cleanupResources()
                activeCallFlow.value = null
                onError("Could not start WebRTC media.")
            }
            return
        }
        peerConnection = pc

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
                            pc.setLocalDescription(object : SimpleSdpObserver() {
                                override fun onSetSuccess() {
                                    Log.i(TAG, "Callee setLocalDescription(answer) succeeded for ${state.callId}")
                                    scope.launch {
                                        ChatRepository.instance.updateCallAnswer(state.callId, answer.description)
                                        Log.i(TAG, "Callee uploaded answer to Firestore for ${state.callId}")
                                        flushLocalIceCandidates(state.callId, isCaller = false)
                                        observeCallSignaling(
                                            callId = state.callId,
                                            expectAnswer = false,
                                            expectCallerCandidates = true,
                                            observeCandidatesNow = true
                                        )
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
            scope.launch { ChatRepository.instance.updateCallStatus(state.callId, statusToWrite) }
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
        activeCallFlow.value = state.copy(isCameraEnabled = nextEnabled)
    }

    fun switchCamera() {
        val state = activeCallFlow.value ?: return
        if (!state.isVideoCall) return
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
                val hasCustomTurn = appContext?.let { loadIceRelayConfig(it).turnUrl.isNotBlank() } == true
                val hint = if (hasCustomTurn) {
                    "Still connecting — verify both devices have internet and your TURN relay credentials."
                } else {
                    "Still connecting — carrier/Wi-Fi NAT may block direct P2P. Try adding a TURN relay in Settings."
                }
                Log.w(TAG, "ICE still CONNECTING after ${ICE_CONNECTING_HINT_MS}ms for $callId (hasCustomTurn=$hasCustomTurn)")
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
            val eglCtx = eglBase!!.eglBaseContext
            peerConnectionFactory = PeerConnectionFactory.builder()
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglCtx))
                // Prioritize broad VP8/Baseline hardware & software compatibility across MediaTek/Qualcomm devices.
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglCtx, true, false))
                .createPeerConnectionFactory()
        }
    }

    private fun createConfiguredPeerConnection(
        context: Context,
        isCaller: Boolean,
        isVideoCall: Boolean
    ): PeerConnection? {
        val factory = peerConnectionFactory ?: return null
        val relay = loadIceRelayConfig(context)
        val iceServers = buildList {
            defaultStunServers.forEach { stun ->
                add(PeerConnection.IceServer.builder(stun).createIceServer())
            }
            relay.turnUrl
                .split(',')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .forEach { turnUrl ->
                    val builder = PeerConnection.IceServer.builder(turnUrl)
                    if (relay.turnUsername.isNotBlank()) builder.setUsername(relay.turnUsername)
                    if (relay.turnPassword.isNotBlank()) builder.setPassword(relay.turnPassword)
                    add(builder.createIceServer())
                }
        }

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            iceCandidatePoolSize = 2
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
                        PeerConnection.PeerConnectionState.FAILED -> endActiveCall()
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
                pc.addTrack(vTrack, listOf("ARDAMS"))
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
        val enumerator = Camera2Enumerator(context)
        val devices = enumerator.deviceNames
        val chosenDevice = devices.firstOrNull { enumerator.isFrontFacing(it) }
            ?: devices.firstOrNull()
            ?: return null
        val capturer = enumerator.createCapturer(chosenDevice, null) ?: return null
        val formats = enumerator.getSupportedFormats(chosenDevice).orEmpty()
        val chosenFormat = formats
            .filter { it.width in 320..1280 && it.height in 240..720 }
            .minByOrNull { kotlin.math.abs(it.width - 640) + kotlin.math.abs(it.height - 480) }
            ?: formats.firstOrNull()
        val width = chosenFormat?.width ?: 640
        val height = chosenFormat?.height ?: 480
        val maxFps = ((chosenFormat?.framerate?.max ?: 30_000) / 1000).coerceIn(15, 30)
        return CaptureSetup(capturer, width, height, maxFps)
    }

    private fun configureAudioSession(context: Context, speakerOn: Boolean) {
        (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.apply {
            mode = AudioManager.MODE_IN_COMMUNICATION
            isMicrophoneMute = false
            applySpeakerRouting(context, speakerOn)
        }
    }

    private fun applySpeakerRouting(context: Context, speakerOn: Boolean) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (speakerOn) {
                val speaker = audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) {
                    audioManager.setCommunicationDevice(speaker)
                }
            } else {
                val earpiece = audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                if (earpiece != null) {
                    audioManager.setCommunicationDevice(earpiece)
                } else {
                    audioManager.clearCommunicationDevice()
                }
            }
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = speakerOn
        }
    }

    private fun handleIceStateUpdate(state: PeerConnection.IceConnectionState?) {
        scope.launch {
            when (state) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> markCallConnected()
                PeerConnection.IceConnectionState.FAILED -> endActiveCall()
                else -> {}
            }
        }
    }

    private fun markCallConnected() {
        connectingHintJob?.cancel()
        connectingHintJob = null
        val current = activeCallFlow.value ?: return
        if (current.phase != CallPhase.CONNECTED || current.errorMessage != null) {
            Log.i(TAG, "PeerConnection CONNECTED for ${current.callId}")
            activeCallFlow.value = current.copy(
                phase = CallPhase.CONNECTED,
                connectedAtMillis = current.connectedAtMillis ?: System.currentTimeMillis(),
                errorMessage = null
            )
        }
    }

    private fun cancelSignalingJobs() {
        connectingHintJob?.cancel()
        connectingHintJob = null
        signalingJobs.forEach { it.cancel() }
        signalingJobs.clear()
    }

    fun cleanupResources() {
        cancelSignalingJobs()
        remoteDescriptionApplied = false
        appliedAnswerSdp = ""
        currentIncomingOfferSdp = ""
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
                isMicrophoneMute = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    clearCommunicationDevice()
                } else {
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
