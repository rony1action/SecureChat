package com.securechat.app.ui.screen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.firebase.auth.FirebaseAuth
import com.securechat.app.R
import com.securechat.app.data.model.CallRecord
import com.securechat.app.data.model.UserProfile
import com.securechat.app.data.repository.ChatRepository
import com.securechat.app.service.CallService
import com.securechat.app.ui.components.EmptyState
import com.securechat.app.ui.components.ErrorState
import com.securechat.app.ui.components.LoadingState
import com.securechat.app.ui.components.UserAvatarWithPresence
import com.securechat.app.ui.components.isPeerOnlineForViewer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Composable
fun CallsScreen(bottomContentPadding: Dp = 0.dp) {
    val context = LocalContext.current
    val repository = remember { ChatRepository.instance }
    val currentUserId = FirebaseAuth.getInstance().currentUser?.uid ?: ""
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var calls by remember(currentUserId) { mutableStateOf<List<CallRecord>>(emptyList()) }
    var isLoading by remember(currentUserId) { mutableStateOf(true) }
    var hasError by remember(currentUserId) { mutableStateOf(false) }
    var retryKey by remember { mutableIntStateOf(0) }
    var viewerProfile by remember(currentUserId) {
        mutableStateOf(
            if (currentUserId.isNotBlank()) repository.getCachedUserProfile(currentUserId) else null
        )
    }
    var directoryUsers by remember(currentUserId) {
        mutableStateOf(repository.getCachedDirectoryUsers().orEmpty())
    }
    var showNewCallPicker by rememberSaveable { mutableStateOf(false) }
    var contactSearchQuery by rememberSaveable { mutableStateOf("") }
    val peerProfiles = remember(currentUserId) { mutableStateMapOf<String, UserProfile>() }

    var pendingTargetId by remember { mutableStateOf("") }
    var pendingTargetName by remember { mutableStateOf("") }
    var pendingVideoCall by remember { mutableStateOf(false) }

    val callUnavailableText = stringResource(R.string.label_call_unavailable)
    val callFailedText = stringResource(R.string.error_call_failed)
    val callPermissionText = stringResource(R.string.error_call_permission)

    LaunchedEffect(currentUserId) {
        if (currentUserId.isNotBlank()) {
            repository.getUserProfile(currentUserId).collectLatest { viewerProfile = it }
        }
    }

    LaunchedEffect(currentUserId) {
        if (currentUserId.isNotBlank()) {
            repository.observeDirectoryUsers()
                .catch {}
                .collectLatest { users ->
                    directoryUsers = users.filter { it.uid != currentUserId }
                    users.forEach { profile ->
                        if (profile.uid != currentUserId) {
                            peerProfiles[profile.uid] = profile
                        }
                    }
                }
        }
    }

    LaunchedEffect(currentUserId, retryKey) {
        if (currentUserId.isBlank()) {
            calls = emptyList()
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = calls.isEmpty()
        hasError = false
        repository.observeCalls()
            .catch {
                hasError = calls.isEmpty()
                isLoading = false
            }
            .collectLatest { loaded ->
                calls = loaded
                isLoading = false
                hasError = false
            }
    }

    val peerIds = remember(calls, currentUserId) {
        calls.mapNotNull { record ->
            record.participants.firstOrNull { it != currentUserId }
                ?: record.calleeId.takeIf { it != currentUserId }
                ?: record.callerId.takeIf { it != currentUserId }
        }.distinct()
    }

    LaunchedEffect(peerIds) {
        peerIds.forEach { uid ->
            if (!peerProfiles.containsKey(uid)) {
                repository.getCachedUserProfile(uid)?.let { peerProfiles[uid] = it }
                launch {
                    repository.getUserProfile(uid).collectLatest { profile ->
                        if (profile != null) {
                            peerProfiles[uid] = profile
                        }
                    }
                }
            }
        }
    }

    fun startCall(targetId: String, targetName: String, isVideoCall: Boolean) {
        CallService.startOutgoingCall(
            context = context,
            targetUserId = targetId,
            targetUserName = targetName,
            isVideoCall = isVideoCall,
            onError = { msg ->
                scope.launch { snackbarHostState.showSnackbar(msg.ifBlank { callFailedText }) }
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camGranted = !pendingVideoCall ||
            grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (micGranted && camGranted && pendingTargetId.isNotBlank()) {
            startCall(pendingTargetId, pendingTargetName, pendingVideoCall)
        } else if (pendingTargetId.isNotBlank()) {
            scope.launch { snackbarHostState.showSnackbar(callPermissionText) }
        }
    }

    fun requestAndStartCall(targetId: String, targetName: String, isVideoCall: Boolean) {
        if (targetId.isBlank()) return
        val needed = buildList {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (isVideoCall && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.CAMERA)
            }
        }
        if (needed.isEmpty()) {
            startCall(targetId, targetName, isVideoCall)
        } else {
            pendingTargetId = targetId
            pendingTargetName = targetName
            pendingVideoCall = isVideoCall
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    val filteredDirectoryContacts = remember(directoryUsers, contactSearchQuery) {
        if (contactSearchQuery.isBlank()) {
            directoryUsers
        } else {
            ChatRepository.rankAndFilterUsers(directoryUsers, contactSearchQuery)
        }
    }

    if (showNewCallPicker) {
        AlertDialog(
            onDismissRequest = { showNewCallPicker = false },
            title = {
                Text(
                    text = stringResource(R.string.calls_pick_contact_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = contactSearchQuery,
                        onValueChange = { contactSearchQuery = it },
                        placeholder = { Text(stringResource(R.string.search_people_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (filteredDirectoryContacts.isEmpty()) {
                        Text(
                            text = stringResource(R.string.calls_no_contacts),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                        ) {
                            items(
                                items = filteredDirectoryContacts,
                                key = { it.uid }
                            ) { user ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .sizeIn(minHeight = 56.dp)
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    UserAvatarWithPresence(
                                        photoUrl = user.photoURL,
                                        email = user.email,
                                        displayName = user.displayName,
                                        isOnline = false,
                                        size = 40.dp,
                                        showPresenceDot = false
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = user.displayName.ifBlank { stringResource(R.string.label_unknown_user) },
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (user.email.isNotBlank()) {
                                            Text(
                                                text = user.email,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            showNewCallPicker = false
                                            requestAndStartCall(user.uid, user.displayName, isVideoCall = false)
                                        },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Call,
                                            contentDescription = stringResource(R.string.cd_audio_call),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            showNewCallPicker = false
                                            requestAndStartCall(user.uid, user.displayName, isVideoCall = true)
                                        },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Videocam,
                                            contentDescription = stringResource(R.string.cd_video_call),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showNewCallPicker = false },
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    CallsScreenContent(
        currentUserId = currentUserId,
        viewerCanSeePresence = viewerProfile?.showOnlineStatus != false,
        calls = calls,
        peerProfiles = peerProfiles,
        isLoading = isLoading,
        hasError = hasError,
        snackbarHostState = snackbarHostState,
        bottomContentPadding = bottomContentPadding,
        onRetry = { retryKey++ },
        onNewCallClick = {
            contactSearchQuery = ""
            showNewCallPicker = true
        },
        onAudioCallClick = { uid, name -> requestAndStartCall(uid, name, isVideoCall = false) },
        onVideoCallClick = { uid, name -> requestAndStartCall(uid, name, isVideoCall = true) }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallsScreenContent(
    currentUserId: String,
    viewerCanSeePresence: Boolean = true,
    calls: List<CallRecord>,
    peerProfiles: Map<String, UserProfile>,
    isLoading: Boolean,
    hasError: Boolean,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    bottomContentPadding: Dp = 0.dp,
    onRetry: () -> Unit = {},
    onNewCallClick: (() -> Unit)? = null,
    onAudioCallClick: (String, String) -> Unit = { _, _ -> },
    onVideoCallClick: (String, String) -> Unit = { _, _ -> }
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (onNewCallClick != null) {
                FloatingActionButton(
                    onClick = onNewCallClick,
                    modifier = Modifier.padding(bottom = bottomContentPadding),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(
                        imageVector = Icons.Filled.Call,
                        contentDescription = stringResource(R.string.calls_new_call)
                    )
                }
            }
        },
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column {
                    TopAppBar(
                        title = {
                            Text(
                                text = stringResource(R.string.calls_title),
                                style = MaterialTheme.typography.titleLarge
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(
                    top = innerPadding.calculateTopPadding(),
                    bottom = innerPadding.calculateBottomPadding() + bottomContentPadding
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
            ) {
                when {
                    isLoading && calls.isEmpty() -> {
                        LoadingState(message = stringResource(R.string.label_loading))
                    }
                    hasError && calls.isEmpty() -> {
                        ErrorState(
                            message = stringResource(R.string.error_loading_calls),
                            onRetry = onRetry
                        )
                    }
                    calls.isEmpty() -> {
                        EmptyState(
                            icon = Icons.Outlined.Call,
                            title = stringResource(R.string.empty_calls_title),
                            subtitle = stringResource(R.string.empty_calls_subtitle)
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            items(
                                items = calls,
                                key = { it.id }
                            ) { record ->
                                val otherUserId = record.participants.firstOrNull { it != currentUserId }
                                    ?: if (record.callerId == currentUserId) record.calleeId else record.callerId
                                val peer = peerProfiles[otherUserId]
                                val displayName = peer?.displayName?.ifBlank { null }
                                    ?: stringResource(R.string.label_unknown_user)
                                val isOutgoing = record.callerId == currentUserId
                                val isVideo = record.type == "video"
                                val directionLabel = stringResource(
                                    if (isOutgoing) R.string.call_direction_outgoing else R.string.call_direction_incoming
                                )
                                val typeLabel = stringResource(
                                    if (isVideo) R.string.call_type_video else R.string.call_type_voice
                                )
                                val timeLabel = formatTimestampShort(record.timestamp)

                                CallRecordRow(
                                    displayName = displayName,
                                    photoUrl = peer?.photoURL,
                                    email = peer?.email,
                                    isOnline = isPeerOnlineForViewer(viewerCanSeePresence, peer),
                                    isOutgoing = isOutgoing,
                                    subtitle = "$directionLabel · $typeLabel · $timeLabel",
                                    onAudioCallClick = { onAudioCallClick(otherUserId, displayName) },
                                    onVideoCallClick = { onVideoCallClick(otherUserId, displayName) }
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
private fun CallRecordRow(
    displayName: String,
    photoUrl: String?,
    email: String?,
    isOnline: Boolean,
    isOutgoing: Boolean,
    subtitle: String,
    onAudioCallClick: () -> Unit,
    onVideoCallClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 68.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        UserAvatarWithPresence(
            photoUrl = photoUrl,
            email = email,
            displayName = displayName,
            isOnline = isOnline,
            size = 48.dp,
            showPresenceDot = isOnline,
            contentDescriptionText = stringResource(R.string.cd_user_avatar, displayName)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isOutgoing) {
                        Icons.AutoMirrored.Filled.CallMade
                    } else {
                        Icons.AutoMirrored.Filled.CallReceived
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(
            onClick = onAudioCallClick,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Call,
                contentDescription = stringResource(R.string.cd_audio_call),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        IconButton(
            onClick = onVideoCallClick,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Videocam,
                contentDescription = stringResource(R.string.cd_video_call),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

private tailrec fun Context.findActivityFromCalls(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityFromCalls()
    else -> null
}
