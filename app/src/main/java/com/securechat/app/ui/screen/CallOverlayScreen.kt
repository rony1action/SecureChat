package com.securechat.app.ui.screen

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Outline
import android.os.Build
import android.view.View
import android.view.ViewOutlineProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.securechat.app.R
import com.securechat.app.service.CallService
import com.securechat.app.ui.components.UserAvatarWithPresence
import com.securechat.app.ui.components.rememberPrefersReducedMotion
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * Full-screen overlay shown whenever an incoming or active P2P WebRTC call exists.
 */
@Composable
fun CallOverlayScreen(
    callState: CallService.ActiveCallState,
    localVideoTrack: VideoTrack?,
    remoteVideoTrack: VideoTrack?
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    var permissionError by remember(callState.callId) { mutableStateOf<String?>(null) }
    var remoteFirstFrameRendered by remember(callState.callId, remoteVideoTrack) { mutableStateOf(false) }
    var useFitScaling by remember(callState.callId) { mutableStateOf(true) }
    val permissionText = stringResource(R.string.error_call_permission)

    // Keep screen awake while call screen is displayed so calls do not drop on screen sleep.
    DisposableEffect(hostView) {
        val prev = hostView.keepScreenOn
        hostView.keepScreenOn = true
        onDispose { hostView.keepScreenOn = prev }
    }

    val acceptPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camGranted = !callState.isVideoCall ||
            grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (micGranted && camGranted) {
            permissionError = null
            CallService.acceptIncomingCall(context) { err -> permissionError = err }
        } else {
            permissionError = permissionText
        }
    }

    CallOverlayContent(
        callState = callState,
        permissionError = permissionError,
        hasRemoteVideo = remoteVideoTrack != null,
        hasFirstRemoteFrame = remoteFirstFrameRendered,
        onToggleFitScaling = { useFitScaling = !useFitScaling },
        onAccept = {
            val needed = buildList {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.RECORD_AUDIO)
                }
                if (callState.isVideoCall && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.CAMERA)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
            if (needed.isEmpty()) {
                permissionError = null
                CallService.acceptIncomingCall(context) { err -> permissionError = err }
            } else {
                acceptPermissionLauncher.launch(needed.toTypedArray())
            }
        },
        onDecline = { CallService.declineIncomingCall() },
        onEnd = { CallService.endActiveCall() },
        onToggleMute = { CallService.toggleMute() },
        onToggleSpeaker = { CallService.toggleSpeaker() },
        onToggleCamera = { CallService.toggleCamera() },
        onSwitchCamera = { CallService.switchCamera() },
        primaryVideoContent = { swapped ->
            val egl = CallService.getEglContext()
            if (egl != null) {
                val track = if (swapped) {
                    if (callState.isCameraEnabled) localVideoTrack else null
                } else {
                    remoteVideoTrack
                }
                val mirror = if (swapped) callState.isFrontCamera else false
                val scale = if (useFitScaling) {
                    RendererCommon.ScalingType.SCALE_ASPECT_FIT
                } else {
                    RendererCommon.ScalingType.SCALE_ASPECT_FILL
                }
                if (track != null) {
                    key("primary") {
                        WebRtcVideoSurface(
                            track = track,
                            eglContext = egl,
                            mirror = mirror,
                            scalingType = scale,
                            zOrderMediaOverlay = false,
                            cornerRadiusDp = 0f,
                            onFirstFrameRendered = {
                                if (!swapped) remoteFirstFrameRendered = true
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        },
        pipVideoContent = { swapped ->
            val egl = CallService.getEglContext()
            if (egl != null) {
                val track = if (swapped) {
                    remoteVideoTrack
                } else {
                    if (callState.isCameraEnabled) localVideoTrack else null
                }
                val mirror = if (swapped) false else callState.isFrontCamera
                if (track != null) {
                    key("pip") {
                        WebRtcVideoSurface(
                            track = track,
                            eglContext = egl,
                            mirror = mirror,
                            scalingType = RendererCommon.ScalingType.SCALE_ASPECT_FILL,
                            zOrderMediaOverlay = true,
                            cornerRadiusDp = 16f,
                            onFirstFrameRendered = {
                                if (swapped) remoteFirstFrameRendered = true
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    )
}

/**
 * Pure stateless presentation of incoming and in-progress call controls so UI tests can render it directly.
 */
@Composable
fun CallOverlayContent(
    callState: CallService.ActiveCallState,
    permissionError: String? = null,
    hasRemoteVideo: Boolean = false,
    hasFirstRemoteFrame: Boolean = hasRemoteVideo,
    onToggleFitScaling: (() -> Unit)? = null,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onEnd: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCamera: () -> Unit,
    primaryVideoContent: (@Composable BoxScope.(swapped: Boolean) -> Unit)? = null,
    pipVideoContent: (@Composable BoxScope.(swapped: Boolean) -> Unit)? = null
) {
    val displayName = callState.peerName.ifBlank { stringResource(R.string.label_unknown_user) }
    var elapsedSeconds by remember(callState.callId, callState.connectedAtMillis) { mutableStateOf(0L) }
    var swappedVideo by remember(callState.callId) { mutableStateOf(false) }
    var showControls by remember(callState.callId) { mutableStateOf(true) }
    val animationsEnabled = !rememberPrefersReducedMotion()

    LaunchedEffect(callState.phase, callState.connectedAtMillis) {
        val connectedAt = callState.connectedAtMillis
        if (callState.phase == CallService.CallPhase.CONNECTED && connectedAt != null) {
            while (true) {
                elapsedSeconds = ((System.currentTimeMillis() - connectedAt) / 1000L).coerceAtLeast(0L)
                delay(1000L)
            }
        } else {
            elapsedSeconds = 0L
        }
    }

    // Keep controls always shown when not actively connected in full-screen video mode
    LaunchedEffect(callState.phase, hasRemoteVideo) {
        if (!callState.isVideoCall || !hasRemoteVideo || callState.phase != CallService.CallPhase.CONNECTED) {
            showControls = true
        }
    }

    val statusText = when (callState.phase) {
        CallService.CallPhase.RINGING_INCOMING -> stringResource(
            if (callState.isVideoCall) R.string.call_incoming_video_subtitle else R.string.call_incoming_voice_subtitle
        )
        CallService.CallPhase.DIALING -> stringResource(R.string.call_status_dialing)
        CallService.CallPhase.CONNECTING -> stringResource(R.string.call_status_connecting)
        CallService.CallPhase.CONNECTED -> "%02d:%02d".format(elapsedSeconds / 60L, elapsedSeconds % 60L)
    }

    val isVideoLive = callState.isVideoCall && callState.phase != CallService.CallPhase.RINGING_INCOMING
    val showRemoteFullScreen = isVideoLive && (hasRemoteVideo || swappedVideo)
    val shouldPulseAvatar = animationsEnabled &&
        !showRemoteFullScreen &&
        callState.phase != CallService.CallPhase.CONNECTED

    val pulseTransition = rememberInfiniteTransition(label = "callPulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseScale"
    )
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.36f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseAlpha"
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF091220),
        contentColor = Color.White
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (callState.isVideoCall && callState.phase == CallService.CallPhase.CONNECTED && hasRemoteVideo) {
                        showControls = !showControls
                    }
                }
        ) {
            // Subtle dark gradient backdrop (hidden once full-screen video renders)
            if (!showRemoteFullScreen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFF13294B), Color(0xFF0A1424), Color(0xFF070E1A))
                            )
                        )
                )
            }

            // Primary full-screen video track rendered immediately at full size so SurfaceView surface activates.
            if (isVideoLive && primaryVideoContent != null && showRemoteFullScreen) {
                Box(modifier = Modifier.fillMaxSize()) {
                    primaryVideoContent(swappedVideo)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(172.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xBB000000), Color.Transparent)
                            )
                        )
                )
            }

            // Corner PiP video preview (tappable to swap main/PiP streams)
            if (isVideoLive && pipVideoContent != null && (callState.isCameraEnabled || swappedVideo)) {
                val swapDesc = stringResource(R.string.cd_call_swap_video)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 16.dp, end = 16.dp)
                        .width(104.dp)
                        .height(146.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF182438))
                        .border(1.dp, Color(0x4DFFFFFF), RoundedCornerShape(16.dp))
                        .semantics { contentDescription = swapDesc }
                        .clickable(role = Role.Button) { swappedVideo = !swappedVideo }
                ) {
                    pipVideoContent(swappedVideo)
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(0x88000000)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // Caller identity & status header:
            // Top-start compact overlay during live full-screen video; centered avatar card otherwise.
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(if (showRemoteFullScreen) Alignment.TopStart else Alignment.TopCenter)
            ) {
                if (showRemoteFullScreen) {
                    Row(
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(start = 16.dp, top = 20.dp, end = 136.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (callState.isVideoCall && callState.phase == CallService.CallPhase.CONNECTED && !hasFirstRemoteFrame) {
                                    "$statusText · ${stringResource(R.string.call_connecting_video_waiting)}"
                                } else {
                                    statusText
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFD6E4F7)
                            )
                        }
                        if (onToggleFitScaling != null) {
                            IconButton(
                                onClick = onToggleFitScaling,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x55000000))
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AspectRatio,
                                    contentDescription = stringResource(R.string.cd_call_fit_toggle),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(
                                horizontal = 24.dp,
                                vertical = if (isVideoLive && (callState.isCameraEnabled || swappedVideo)) 124.dp else 72.dp
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Surface(
                            color = Color(0x26FFFFFF),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, Color(0x24FFFFFF))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = Color(0xFF93C5FD),
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = stringResource(
                                        if (callState.isVideoCall) R.string.call_badge_video else R.string.call_badge_voice
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFDCEAFE)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(28.dp))

                        Box(contentAlignment = Alignment.Center) {
                            if (shouldPulseAvatar) {
                                Box(
                                    modifier = Modifier
                                        .size(104.dp)
                                        .scale(pulseScale)
                                        .alpha(pulseAlpha)
                                        .clip(CircleShape)
                                        .background(Color(0xFF3B82F6))
                                )
                            }
                            UserAvatarWithPresence(
                                photoUrl = callState.peerPhotoUrl,
                                email = callState.peerEmail,
                                displayName = displayName,
                                isOnline = false,
                                size = 104.dp,
                                showPresenceDot = false,
                                contentDescriptionText = stringResource(R.string.cd_user_avatar, displayName)
                            )
                        }

                        Spacer(modifier = Modifier.height(22.dp))
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color(0xFFBBD0EB)
                        )
                        if (callState.isVideoCall && callState.phase == CallService.CallPhase.CONNECTED && !hasRemoteVideo) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.call_connecting_video_waiting),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        val errorText = permissionError ?: callState.errorMessage
                        if (!errorText.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = errorText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Bottom action bar
            AnimatedVisibility(
                visible = showControls || callState.phase == CallService.CallPhase.RINGING_INCOMING,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 28.dp)
                    .fillMaxWidth()
            ) {
                if (callState.phase == CallService.CallPhase.RINGING_INCOMING) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LabeledCallButton(
                            icon = Icons.Filled.CallEnd,
                            label = stringResource(R.string.call_action_decline),
                            containerColor = Color(0xFFDC2626),
                            contentColor = Color.White,
                            onClick = onDecline
                        )
                        LabeledCallButton(
                            icon = if (callState.isVideoCall) Icons.Filled.Videocam else Icons.Filled.Call,
                            label = stringResource(R.string.call_action_accept),
                            containerColor = Color(0xFF16A34A),
                            contentColor = Color.White,
                            onClick = onAccept
                        )
                    }
                } else {
                    Surface(
                        color = Color(0xCC111A2B),
                        shape = RoundedCornerShape(28.dp),
                        border = BorderStroke(1.dp, Color(0x22FFFFFF)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CallRoundIconButton(
                                    icon = if (callState.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                                    contentDescription = stringResource(
                                        if (callState.isMuted) R.string.cd_call_unmute else R.string.cd_call_mute
                                    ),
                                    selected = callState.isMuted,
                                    onClick = onToggleMute
                                )
                                CallRoundIconButton(
                                    icon = if (callState.isSpeakerOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Outlined.VolumeUp,
                                    contentDescription = stringResource(R.string.cd_call_speaker),
                                    selected = callState.isSpeakerOn,
                                    onClick = onToggleSpeaker
                                )
                                if (callState.isVideoCall) {
                                    CallRoundIconButton(
                                        icon = if (callState.isCameraEnabled) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                                        contentDescription = stringResource(R.string.cd_call_camera_toggle),
                                        selected = !callState.isCameraEnabled,
                                        onClick = onToggleCamera
                                    )
                                    CallRoundIconButton(
                                        icon = Icons.Filled.Cameraswitch,
                                        contentDescription = stringResource(R.string.cd_call_camera_switch),
                                        selected = false,
                                        enabled = callState.isCameraEnabled,
                                        onClick = onSwitchCamera
                                    )
                                }
                            }

                            FilledIconButton(
                                onClick = onEnd,
                                modifier = Modifier.size(62.dp),
                                shape = CircleShape,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color(0xFFDC2626),
                                    contentColor = Color.White
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CallEnd,
                                    contentDescription = stringResource(R.string.call_action_end),
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LabeledCallButton(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(64.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = containerColor,
                contentColor = contentColor
            )
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(28.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White
        )
    }
}

@Composable
private fun CallRoundIconButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(52.dp),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = if (selected) Color.White else Color(0x33FFFFFF),
            contentColor = if (selected) Color(0xFF0B1424) else Color.White,
            disabledContainerColor = Color(0x1AFFFFFF),
            disabledContentColor = Color(0x66FFFFFF)
        )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(24.dp)
        )
    }
}

@Composable
private fun WebRtcVideoSurface(
    track: VideoTrack,
    eglContext: EglBase.Context,
    mirror: Boolean,
    scalingType: RendererCommon.ScalingType = RendererCommon.ScalingType.SCALE_ASPECT_FIT,
    zOrderMediaOverlay: Boolean = false,
    cornerRadiusDp: Float = 0f,
    onFirstFrameRendered: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var rendererRef by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    val latestFirstFrameCallback by rememberUpdatedState(onFirstFrameRendered)

    DisposableEffect(track, rendererRef) {
        val renderer = rendererRef
        if (renderer != null) {
            android.util.Log.i(
                "WebRtcCallService",
                "Attaching WebRTC video sink track=${track.id()} enabled=${track.enabled()} state=${track.state()} pip=$zOrderMediaOverlay"
            )
            runCatching { track.addSink(renderer) }
        }
        onDispose {
            if (renderer != null) {
                runCatching { track.removeSink(renderer) }
                runCatching { renderer.clearImage() }
            }
        }
    }

    DisposableEffect(eglContext) {
        onDispose {
            rendererRef?.let { renderer ->
                runCatching { renderer.release() }
            }
            rendererRef = null
        }
    }

    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(
                    eglContext,
                    object : RendererCommon.RendererEvents {
                        override fun onFirstFrameRendered() {
                            android.util.Log.i("WebRtcCallService", "SurfaceView onFirstFrameRendered (pip=$zOrderMediaOverlay)")
                            post { latestFirstFrameCallback() }
                        }

                        override fun onFrameResolutionChanged(videoWidth: Int, videoHeight: Int, rotation: Int) {}
                    }
                )
                setScalingType(scalingType)
                setEnableHardwareScaler(false)
                setMirror(mirror)
                setZOrderMediaOverlay(zOrderMediaOverlay)
                if (cornerRadiusDp > 0f) {
                    val radiusPx = cornerRadiusDp * ctx.resources.displayMetrics.density
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                        }
                    }
                }
                rendererRef = this
            }
        },
        update = { view ->
            view.setMirror(mirror)
            view.setScalingType(scalingType)
        },
        modifier = modifier
    )
}
