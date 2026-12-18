package com.securechat.app.ui.screen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.emoji2.emojipicker.EmojiPickerView
import coil.compose.SubcomposeAsyncImage
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import com.securechat.app.R
import com.securechat.app.data.model.Message
import com.securechat.app.data.model.MessageReaction
import com.securechat.app.data.model.UserProfile
import com.securechat.app.data.repository.ChatRepository
import com.securechat.app.service.CallForegroundService
import com.securechat.app.service.CallService
import com.securechat.app.ui.components.AnimatedFeelingEmoji
import com.securechat.app.ui.components.EmptyState
import com.securechat.app.ui.components.ErrorState
import com.securechat.app.ui.components.LoadingState
import com.securechat.app.ui.components.MessageBubble
import com.securechat.app.ui.components.MessageComposer
import com.securechat.app.ui.components.MessageDeliveryState
import com.securechat.app.ui.components.UserAvatarWithPresence
import com.securechat.app.ui.components.canSeePeerPresence
import com.securechat.app.ui.components.formatLastSeenText
import com.securechat.app.ui.components.isPeerOnlineForViewer
import com.securechat.app.ui.theme.SecureChatTheme
import com.securechat.app.ui.theme.TelegramSystemStatusBar
import com.securechat.app.util.ImageUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

internal data class PendingOutgoingMessage(
    val localId: String,
    val message: Message,
    val state: MessageDeliveryState
)

internal sealed interface ChatTimelineItem {
    val key: String
    val contentType: String

    data class DateSeparator(
        override val key: String,
        val timestamp: Timestamp
    ) : ChatTimelineItem {
        override val contentType: String = "date_separator"
    }

    data class MessageEntry(
        override val key: String,
        val message: Message,
        val isMe: Boolean,
        val deliveryState: MessageDeliveryState,
        val isFirstInGroup: Boolean,
        val isLastInGroup: Boolean,
        val showAvatar: Boolean,
        val topSpacingDp: Int,
        val localId: String? = null
    ) : ChatTimelineItem {
        override val contentType: String = if (isMe) "msg_me" else "msg_other"
    }
}

@Composable
fun ChatWindowScreen(chatId: String, otherUserId: String, onBackClick: () -> Unit) {
    val context = LocalContext.current
    val repository = remember { ChatRepository.instance }

    var activeChatId by rememberSaveable(chatId, otherUserId) { mutableStateOf(chatId) }
    val initialMessages = remember(chatId) {
        if (chatId == ChatRepository.NEW_CHAT_ID) emptyList() else repository.getCachedMessages(chatId)
    }
    var messages by remember(chatId) { mutableStateOf(initialMessages.orEmpty()) }
    var olderMessages by remember(chatId) { mutableStateOf<List<Message>>(emptyList()) }
    var hasMoreOlder by remember(chatId) {
        mutableStateOf((initialMessages?.size ?: 0) >= ChatRepository.DEFAULT_MESSAGE_PAGE_SIZE)
    }
    var isLoadingOlder by remember(chatId) { mutableStateOf(false) }
    var isLoadingMessages by remember(chatId) { mutableStateOf(initialMessages == null) }
    var messagesError by remember { mutableStateOf(false) }
    var messagesRetryKey by remember { mutableIntStateOf(0) }

    var pendingMessages by remember { mutableStateOf<List<PendingOutgoingMessage>>(emptyList()) }
    val sendGate = remember(chatId) { AtomicBoolean(false) }
    var isSending by remember { mutableStateOf(false) }
    var isCompressingImage by remember { mutableStateOf(false) }

    var text by rememberSaveable(chatId) { mutableStateOf("") }
    var selectedImageBase64 by remember { mutableStateOf<String?>(null) }
    var replyTargetMessage by remember(chatId) { mutableStateOf<Message?>(null) }
    var showEmojiPicker by rememberSaveable(chatId) { mutableStateOf(false) }
    var viewingImage by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val imageErrorText = stringResource(R.string.error_image_processing)
    val sendErrorText = stringResource(R.string.error_sending_message)
    val sendPermissionErrorText = stringResource(R.string.error_sending_permission)
    val callUnavailableText = stringResource(R.string.label_call_unavailable)
    val callFailedText = stringResource(R.string.error_call_failed)
    val callPermissionText = stringResource(R.string.error_call_permission)

    val currentUser = repository.getCurrentUser()
    val currentUserId = currentUser?.uid ?: ""

    DisposableEffect(chatId) {
        CallForegroundService.setActiveChatId(chatId)
        onDispose { CallForegroundService.setActiveChatId(null) }
    }
    var myUserProfile by remember(currentUserId) {
        mutableStateOf(
            if (currentUserId.isNotEmpty()) repository.getCachedUserProfile(currentUserId) else null
        )
    }
    var otherUser by remember(otherUserId) {
        mutableStateOf(
            if (otherUserId.isNotEmpty()) repository.getCachedUserProfile(otherUserId) else null
        )
    }
    var isOtherTyping by remember(chatId, otherUserId) { mutableStateOf(false) }
    var hasTypedRecently by remember(chatId) { mutableStateOf(false) }

    var pendingVideoCall by remember { mutableStateOf(false) }

    fun initiateWebRtcCall(isVideoCall: Boolean) {
        CallService.startOutgoingCall(
            context = context,
            targetUserId = otherUserId,
            targetUserName = otherUser?.displayName.orEmpty(),
            isVideoCall = isVideoCall,
            onError = { msg ->
                scope.launch { snackbarHostState.showSnackbar(msg.ifBlank { callFailedText }) }
            }
        )
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camGranted = !pendingVideoCall ||
            grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (micGranted && camGranted) {
            initiateWebRtcCall(pendingVideoCall)
        } else {
            scope.launch { snackbarHostState.showSnackbar(callPermissionText) }
        }
    }

    fun requestAndStartCall(isVideoCall: Boolean) {
        if (otherUserId.isBlank()) return
        val needed = buildList {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (isVideoCall && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.CAMERA)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        if (needed.isEmpty()) {
            initiateWebRtcCall(isVideoCall)
        } else {
            pendingVideoCall = isVideoCall
            callPermissionLauncher.launch(needed.toTypedArray())
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            scope.launch {
                isCompressingImage = true
                val base64 = ImageUtils.compressImageToBase64(context, it)
                isCompressingImage = false
                if (base64 != null) {
                    selectedImageBase64 = base64
                } else {
                    snackbarHostState.showSnackbar(imageErrorText)
                }
            }
        }
    }

    LaunchedEffect(currentUserId) {
        if (currentUserId.isNotEmpty()) {
            repository.getUserProfile(currentUserId).collectLatest { myUserProfile = it }
        }
    }

    LaunchedEffect(otherUserId) {
        if (otherUserId.isNotEmpty()) {
            repository.getUserProfile(otherUserId).collectLatest { otherUser = it }
        }
    }

    LaunchedEffect(activeChatId, otherUserId) {
        if (otherUserId.isNotEmpty() && activeChatId != ChatRepository.NEW_CHAT_ID) {
            repository.getTypingStatus(activeChatId, otherUserId).collectLatest {
                isOtherTyping = it
            }
        } else {
            isOtherTyping = false
        }
    }

    LaunchedEffect(activeChatId, text) {
        if (activeChatId == ChatRepository.NEW_CHAT_ID) return@LaunchedEffect
        if (text.isNotBlank()) {
            hasTypedRecently = true
            repository.setTypingStatus(activeChatId, true)
            delay(3000)
            repository.setTypingStatus(activeChatId, false)
            hasTypedRecently = false
        } else if (hasTypedRecently) {
            repository.setTypingStatus(activeChatId, false)
            hasTypedRecently = false
        }
    }

    DisposableEffect(activeChatId) {
        onDispose {
            if (hasTypedRecently && activeChatId != ChatRepository.NEW_CHAT_ID) {
                CoroutineScope(Dispatchers.IO + NonCancellable).launch {
                    repository.setTypingStatus(activeChatId, false)
                }
            }
        }
    }

    LaunchedEffect(activeChatId, messagesRetryKey) {
        if (activeChatId == ChatRepository.NEW_CHAT_ID) {
            messages = emptyList()
            isLoadingMessages = false
            messagesError = false
            return@LaunchedEffect
        }
        if (messages.isEmpty()) {
            isLoadingMessages = true
        }
        messagesError = false
        var checkedInitialSeen = false
        repository.getMessages(activeChatId, otherUserIdHint = otherUserId)
            .catch {
                messagesError = true
                isLoadingMessages = false
            }
            .collectLatest { loaded ->
                messages = loaded
                if (olderMessages.isEmpty()) {
                    hasMoreOlder = loaded.size >= ChatRepository.DEFAULT_MESSAGE_PAGE_SIZE
                }
                if (pendingMessages.isNotEmpty()) {
                    val loadedIds = loaded.mapTo(HashSet(loaded.size)) { it.id }
                    pendingMessages = pendingMessages.filterNot { loadedIds.contains(it.localId) }
                }
                isLoadingMessages = false
                messagesError = false
                if (!checkedInitialSeen || loaded.any { it.senderId != currentUserId && it.status != "seen" }) {
                    checkedInitialSeen = true
                    repository.markMessagesAsSeen(activeChatId)
                }
            }
    }

    fun sendDraft(
        draftText: String,
        draftImage: String?,
        existingLocalId: String? = null,
        replyTarget: Message? = null
    ) {
        if (!sendGate.compareAndSet(false, true)) return
        val localId = existingLocalId ?: repository.newMessageId(activeChatId)
        val replySnippet = replyTarget?.let { target ->
            when {
                target.isDecryptionFailed -> ""
                target.text.isNotBlank() -> target.text.trim().take(240)
                else -> ""
            }
        }
        val pendingMsg = Message(
            id = localId,
            text = draftText,
            senderId = currentUserId,
            timestamp = Timestamp.now(),
            status = "sending",
            imageUrl = draftImage,
            replyToMessageId = replyTarget?.id?.takeIf { it.isNotBlank() },
            replyToSenderId = replyTarget?.senderId?.takeIf { it.isNotBlank() },
            replyToText = replySnippet?.takeIf { it.isNotBlank() },
            replyToHasImage = (replyTarget?.imageUrl != null)
        )

        pendingMessages = if (existingLocalId != null) {
            pendingMessages.map {
                if (it.localId == existingLocalId) it.copy(state = MessageDeliveryState.SENDING) else it
            }
        } else {
            pendingMessages + PendingOutgoingMessage(
                localId = localId,
                message = pendingMsg,
                state = MessageDeliveryState.SENDING
            )
        }

        isSending = true
        scope.launch {
            try {
                val createdOrExistingId = repository.sendMessageOrThrow(
                    chatId = activeChatId,
                    otherUserIdHint = otherUserId,
                    text = draftText,
                    imageUrl = draftImage,
                    messageId = localId,
                    replyToMessage = replyTarget
                )
                if (activeChatId != createdOrExistingId) {
                    activeChatId = createdOrExistingId
                }
                pendingMessages = pendingMessages.map {
                    if (it.localId == localId) it.copy(state = MessageDeliveryState.SENT) else it
                }
            } catch (e: Exception) {
                Log.e("ChatWindowScreen", "Failed to send message", e)
                pendingMessages = pendingMessages.map {
                    if (it.localId == localId) it.copy(state = MessageDeliveryState.FAILED) else it
                }
                val isPermissionDenied =
                    (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
                scope.launch {
                    snackbarHostState.showSnackbar(
                        if (isPermissionDenied) sendPermissionErrorText else sendErrorText
                    )
                }
            } finally {
                isSending = false
                sendGate.set(false)
            }
        }
    }

    val mergedMessages = remember(olderMessages, messages) {
        ChatRepository.mergePaginatedMessages(olderMessages, messages)
    }

    val viewerShowOnline = myUserProfile?.showOnlineStatus != false

    ChatWindowContent(
        chatId = activeChatId,
        otherUserId = otherUserId,
        currentUserId = currentUserId,
        otherUser = otherUser,
        isOtherTyping = isOtherTyping,
        viewerShowOnline = viewerShowOnline,
        messages = mergedMessages,
        pendingMessages = pendingMessages,
        hasMoreOlder = hasMoreOlder,
        isLoadingOlder = isLoadingOlder,
        onLoadOlderMessages = {
            val oldest = mergedMessages.firstOrNull()
            if (!isLoadingOlder && hasMoreOlder && oldest != null && activeChatId != ChatRepository.NEW_CHAT_ID) {
                isLoadingOlder = true
                scope.launch {
                    runCatching {
                        repository.loadOlderMessagesBefore(
                            chatId = activeChatId,
                            beforeTimestamp = oldest.timestamp,
                            otherUserIdHint = otherUserId
                        )
                    }.onSuccess { (olderPage, moreAvailable) ->
                        olderMessages = ChatRepository.mergePaginatedMessages(olderPage, olderMessages)
                        hasMoreOlder = moreAvailable && olderPage.isNotEmpty()
                    }.onFailure {
                        hasMoreOlder = false
                    }
                    isLoadingOlder = false
                }
            }
        },
        isLoadingMessages = isLoadingMessages,
        messagesError = messagesError,
        text = text,
        onTextChange = { text = it },
        selectedImageModel = selectedImageBase64,
        onRemoveImage = { selectedImageBase64 = null },
        replyTarget = replyTargetMessage,
        onReplyTargetChange = { replyTargetMessage = it },
        showEmojiPicker = showEmojiPicker,
        onShowEmojiPickerChange = { showEmojiPicker = it },
        viewingImage = viewingImage,
        onViewingImageChange = { viewingImage = it },
        isSending = isSending,
        isCompressingImage = isCompressingImage,
        snackbarHostState = snackbarHostState,
        onBackClick = onBackClick,
        onRetryLoadMessages = { messagesRetryKey++ },
        onAudioCallClick = if (otherUserId.isNotBlank()) ({ requestAndStartCall(false) }) else null,
        onVideoCallClick = if (otherUserId.isNotBlank()) ({ requestAndStartCall(true) }) else null,
        onPickImageClick = { imagePickerLauncher.launch("image/*") },
        onSendMessage = {
            val trimmed = text.trim()
            val imageDraft = selectedImageBase64
            val replyDraft = replyTargetMessage
            if ((trimmed.isNotEmpty() || imageDraft != null) && !isSending && !isCompressingImage) {
                text = ""
                selectedImageBase64 = null
                replyTargetMessage = null
                showEmojiPicker = false
                sendDraft(trimmed, imageDraft, replyTarget = replyDraft)
            }
        },
        onRetryFailedMessage = { entry ->
            if (entry.localId != null) {
                val retryReply = entry.message.replyToMessageId?.let { targetId ->
                    Message(
                        id = targetId,
                        text = entry.message.replyToText.orEmpty(),
                        senderId = entry.message.replyToSenderId.orEmpty(),
                        imageUrl = if (entry.message.replyToHasImage) "image" else null
                    )
                }
                sendDraft(entry.message.text, entry.message.imageUrl, entry.localId, replyTarget = retryReply)
            }
        },
        onToggleReaction = { message, reaction ->
            if (activeChatId != ChatRepository.NEW_CHAT_ID && message.id.isNotBlank()) {
                scope.launch {
                    repository.toggleMessageReaction(
                        chatId = activeChatId,
                        messageId = message.id,
                        reactionKey = reaction.key,
                        otherUserIdHint = otherUserId,
                        currentDecryptedReactionKey = message.reactions[currentUserId],
                        senderIdHint = message.senderId,
                        senderPublicKeyHint = message.senderPublicKey,
                        recipientPublicKeyHint = message.recipientPublicKey
                    )
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ChatWindowContent(
    chatId: String,
    otherUserId: String,
    currentUserId: String,
    otherUser: UserProfile?,
    isOtherTyping: Boolean,
    viewerShowOnline: Boolean = true,
    messages: List<Message>,
    pendingMessages: List<PendingOutgoingMessage>,
    hasMoreOlder: Boolean = false,
    isLoadingOlder: Boolean = false,
    onLoadOlderMessages: () -> Unit = {},
    isLoadingMessages: Boolean,
    messagesError: Boolean,
    text: String,
    onTextChange: (String) -> Unit,
    selectedImageModel: Any?,
    onRemoveImage: () -> Unit,
    replyTarget: Message? = null,
    onReplyTargetChange: (Message?) -> Unit = {},
    showEmojiPicker: Boolean,
    onShowEmojiPickerChange: (Boolean) -> Unit,
    viewingImage: String?,
    onViewingImageChange: (String?) -> Unit,
    isSending: Boolean,
    isCompressingImage: Boolean,
    snackbarHostState: SnackbarHostState,
    onBackClick: () -> Unit,
    onRetryLoadMessages: () -> Unit,
    onAudioCallClick: (() -> Unit)? = null,
    onVideoCallClick: (() -> Unit)? = null,
    onPickImageClick: () -> Unit,
    onSendMessage: () -> Unit,
    onRetryFailedMessage: (ChatTimelineItem.MessageEntry) -> Unit,
    onToggleReaction: (Message, MessageReaction) -> Unit = { _, _ -> }
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    val listState = rememberLazyListState()
    var hasInitiallyScrolled by rememberSaveable(chatId) { mutableStateOf(false) }
    var lastObservedTailKey by remember { mutableStateOf<String?>(null) }
    var activeReactionMessageId by remember { mutableStateOf<String?>(null) }
    var activeReactionBarBounds by remember { mutableStateOf<Rect?>(null) }
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val imeVisible = WindowInsets.isImeVisible

    LaunchedEffect(imeVisible) {
        if (imeVisible && showEmojiPicker) {
            onShowEmojiPickerChange(false)
        }
    }
    LaunchedEffect(viewingImage) {
        if (viewingImage != null) {
            keyboardController?.hide()
        }
    }

    BackHandler(enabled = activeReactionMessageId != null) {
        activeReactionMessageId = null
    }
    BackHandler(enabled = activeReactionMessageId == null && viewingImage != null) {
        onViewingImageChange(null)
    }
    BackHandler(enabled = activeReactionMessageId == null && viewingImage == null && showEmojiPicker) {
        onShowEmojiPickerChange(false)
    }

    val timelineItems = remember(messages, pendingMessages, currentUserId) {
        buildChatTimelineItems(
            serverMessages = messages,
            pendingMessages = pendingMessages,
            currentUserId = currentUserId
        )
    }

    val isAtBottom by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) {
                true
            } else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    LaunchedEffect(timelineItems) {
        if (timelineItems.isEmpty()) return@LaunchedEffect
        val tailItem = timelineItems.lastOrNull()
        val tailKey = tailItem?.key
        val isNewTailMessage = tailKey != null && tailKey != lastObservedTailKey

        if (!hasInitiallyScrolled) {
            listState.scrollToItem(timelineItems.lastIndex)
            hasInitiallyScrolled = true
            lastObservedTailKey = tailKey
        } else if (isNewTailMessage) {
            val tailSentByMe = (tailItem as? ChatTimelineItem.MessageEntry)?.isMe == true
            if (isAtBottom || tailSentByMe) {
                listState.animateScrollToItem(timelineItems.lastIndex)
            }
            lastObservedTailKey = tailKey
        }
    }

    LaunchedEffect(activeReactionMessageId) {
        val targetId = activeReactionMessageId
        if (targetId == null) {
            activeReactionBarBounds = null
            return@LaunchedEffect
        }
        val idx = timelineItems.indexOfFirst {
            (it as? ChatTimelineItem.MessageEntry)?.message?.id == targetId
        }
        if (idx >= 0 && idx >= timelineItems.lastIndex - 1) {
            delay(80)
            listState.animateScrollToItem(idx)
        }
    }

    val locale = Locale.getDefault()
    val timeFormatter = remember(locale) { SimpleDateFormat("h:mm a", locale) }
    val dateHeaderFormatter = remember(locale) { SimpleDateFormat("MMM d", locale) }
    val dateYearHeaderFormatter = remember(locale) { SimpleDateFormat("MMM d, yyyy", locale) }

    val otherDisplayName = otherUser?.displayName?.ifBlank { null }
        ?: if (otherUser == null && otherUserId.isNotEmpty()) {
            stringResource(R.string.label_loading)
        } else {
            stringResource(R.string.label_unknown_user)
        }
    val canSeePeerStatus = canSeePeerPresence(viewerShowOnline, otherUser)
    val otherOnline = isPeerOnlineForViewer(viewerShowOnline, otherUser)
    val colors = SecureChatTheme.colors

    TelegramSystemStatusBar(lightIcons = true)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> rootCoords = coords }
            .pointerInput(activeReactionMessageId) {
                if (activeReactionMessageId == null) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val down = event.changes.firstOrNull { it.pressed && !it.previousPressed }
                        if (down != null) {
                            val rootPos = rootCoords?.takeIf { it.isAttached }?.localToRoot(down.position)
                                ?: down.position
                            val insideReactionBar = activeReactionBarBounds?.contains(rootPos) == true
                            if (!insideReactionBar) {
                                activeReactionMessageId = null
                            }
                        }
                    }
                }
            }
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .let { if (viewingImage != null) it.clearAndSetSemantics {} else it },
            containerColor = colors.chatWallpaper,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                Surface(
                    color = colors.telegramHeader,
                    shadowElevation = 2.dp
                ) {
                    TopAppBar(
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                UserAvatarWithPresence(
                                    photoUrl = otherUser?.photoURL,
                                    email = otherUser?.email,
                                    displayName = otherUser?.displayName ?: "",
                                    isOnline = otherOnline,
                                    size = 40.dp,
                                    showPresenceDot = otherOnline
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = otherDisplayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = colors.onTelegramHeader
                                    )
                                    val statusKey = when {
                                        !canSeePeerStatus -> -1
                                        isOtherTyping -> 0
                                        otherOnline -> 1
                                        otherUser != null && otherUser.lastSeen.seconds > 0L -> 2
                                        else -> 3
                                    }
                                    AnimatedVisibility(
                                        visible = statusKey >= 0,
                                        enter = expandVertically(tween(150)) + fadeIn(tween(150)),
                                        exit = shrinkVertically(tween(120)) + fadeOut(tween(120))
                                    ) {
                                        AnimatedContent(
                                            targetState = statusKey.coerceAtLeast(0),
                                            transitionSpec = {
                                                fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                                            },
                                            label = "chat_header_status"
                                        ) { stateKey ->
                                            if (stateKey == 0) {
                                                AnimatedTypingStatusText(color = colors.onTelegramHeader)
                                            } else {
                                                val statusText = when (stateKey) {
                                                    1 -> stringResource(R.string.status_online)
                                                    2 -> formatLastSeenText(otherUser!!.lastSeen)
                                                    else -> stringResource(R.string.status_offline)
                                                }
                                                Text(
                                                    text = statusText,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = when (stateKey) {
                                                        1 -> colors.onTelegramHeader
                                                        else -> colors.onTelegramHeaderMuted
                                                    },
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = onBackClick,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                    tint = colors.onTelegramHeader
                                )
                            }
                        },
                        actions = {
                            if (otherUserId.isNotBlank()) {
                                IconButton(
                                    onClick = { onAudioCallClick?.invoke() },
                                    enabled = onAudioCallClick != null,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Call,
                                        contentDescription = stringResource(R.string.cd_audio_call),
                                        tint = colors.onTelegramHeader
                                    )
                                }
                                IconButton(
                                    onClick = { onVideoCallClick?.invoke() },
                                    enabled = onVideoCallClick != null,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Videocam,
                                        contentDescription = stringResource(R.string.cd_video_call),
                                        tint = colors.onTelegramHeader
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = colors.onTelegramHeader
                        )
                    )
                }
            },
            bottomBar = {
                if (viewingImage == null) {
                    val replyAuthorName = when (replyTarget?.senderId) {
                        null, "" -> ""
                        currentUserId -> stringResource(R.string.reply_sender_you)
                        else -> otherDisplayName
                    }
                    Column(
                        modifier = Modifier
                            .background(if (colors.isDark) colors.telegramHeader else MaterialTheme.colorScheme.surface)
                            .navigationBarsPadding()
                            .imePadding()
                    ) {
                        MessageComposer(
                            text = text,
                            onTextChange = onTextChange,
                            selectedImageModel = selectedImageModel,
                            onRemoveImage = onRemoveImage,
                            replyTarget = replyTarget,
                            replyAuthorName = replyAuthorName,
                            onClearReply = { onReplyTargetChange(null) },
                            showEmojiPicker = showEmojiPicker,
                            onToggleEmojiPicker = {
                                if (!showEmojiPicker) {
                                    keyboardController?.hide()
                                    onShowEmojiPickerChange(true)
                                } else {
                                    onShowEmojiPickerChange(false)
                                }
                            },
                            onPickImageClick = onPickImageClick,
                            isSending = isSending,
                            isCompressingImage = isCompressingImage,
                            onSendClick = onSendMessage
                        )

                        AnimatedVisibility(
                            visible = showEmojiPicker,
                            enter = expandVertically(expandFrom = Alignment.Bottom, animationSpec = tween(180)) +
                                fadeIn(tween(180)),
                            exit = shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = tween(140)) +
                                fadeOut(tween(140))
                        ) {
                            EmojiPicker(onEmojiSelected = { emoji ->
                                onTextChange(text + emoji)
                            })
                        }
                    }
                }
            }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.chatWallpaper)
                .chatBackgroundPattern(colors.patternTint),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
            ) {
                when {
                    isLoadingMessages -> {
                        LoadingState(
                            message = stringResource(R.string.label_loading),
                            modifier = Modifier.padding(innerPadding)
                        )
                    }
                    messagesError && timelineItems.isEmpty() -> {
                        ErrorState(
                            message = stringResource(R.string.error_loading_messages),
                            onRetry = onRetryLoadMessages,
                            modifier = Modifier.padding(innerPadding)
                        )
                    }
                    timelineItems.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp, vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Surface(
                                modifier = Modifier.widthIn(max = 320.dp),
                                shape = RoundedCornerShape(20.dp),
                                color = if (colors.isDark) {
                                    colors.telegramHeader.copy(alpha = 0.92f)
                                } else {
                                    MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
                                },
                                border = BorderStroke(
                                    width = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant
                                ),
                                shadowElevation = if (colors.isDark) 0.dp else 2.dp
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Surface(
                                        modifier = Modifier.size(56.dp),
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.Message,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(26.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Text(
                                        text = stringResource(R.string.empty_thread_title),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.empty_thread_subtitle),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .consumeWindowInsets(innerPadding),
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = innerPadding.calculateTopPadding() + 12.dp,
                                bottom = innerPadding.calculateBottomPadding() + 12.dp
                            )
                        ) {
                            if (hasMoreOlder || isLoadingOlder) {
                                item(key = "load_older_header", contentType = "load_older") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isLoadingOlder) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(24.dp),
                                                strokeWidth = 2.dp
                                            )
                                        } else {
                                            TextButton(
                                                onClick = onLoadOlderMessages,
                                                modifier = Modifier.sizeIn(minHeight = 48.dp)
                                            ) {
                                                Text(stringResource(R.string.action_load_older_messages))
                                            }
                                        }
                                    }
                                }
                            }
                            items(
                                items = timelineItems,
                                key = { it.key },
                                contentType = { it.contentType }
                            ) { item ->
                                when (item) {
                                    is ChatTimelineItem.DateSeparator -> {
                                        DateSeparatorChip(
                                            label = formatDateHeader(
                                                timestamp = item.timestamp,
                                                sameYearFormatter = dateHeaderFormatter,
                                                otherYearFormatter = dateYearHeaderFormatter
                                            )
                                        )
                                    }
                                    is ChatTimelineItem.MessageEntry -> {
                                        val formattedTime = remember(item.message.timestamp.seconds, timeFormatter) {
                                            timeFormatter.format(item.message.timestamp.toDate())
                                        }
                                        MessageBubble(
                                            message = item.message,
                                            isMe = item.isMe,
                                            formattedTime = formattedTime,
                                            deliveryState = item.deliveryState,
                                            currentUserId = currentUserId,
                                            showAvatar = item.showAvatar,
                                            isFirstInGroup = item.isFirstInGroup,
                                            isLastInGroup = item.isLastInGroup,
                                            avatarUrl = otherUser?.photoURL,
                                            email = otherUser?.email,
                                            senderName = otherUser?.displayName ?: "",
                                            showReactionPicker = activeReactionMessageId == item.message.id,
                                            onReactionBarBoundsChanged = { bounds ->
                                                if (activeReactionMessageId == item.message.id) {
                                                    activeReactionBarBounds = bounds
                                                }
                                            },
                                            onLongPress = {
                                                activeReactionMessageId =
                                                    if (activeReactionMessageId == item.message.id) {
                                                        null
                                                    } else {
                                                        item.message.id
                                                    }
                                            },
                                            onDismissReactionPicker = {
                                                activeReactionMessageId = null
                                            },
                                            onSelectReaction = { reaction ->
                                                onToggleReaction(item.message, reaction)
                                                activeReactionMessageId = null
                                            },
                                            onReplySwipe = {
                                                activeReactionMessageId = null
                                                onReplyTargetChange(item.message)
                                            },
                                            onReplyQuoteClick = { quotedId ->
                                                val targetIdx = timelineItems.indexOfFirst {
                                                    (it as? ChatTimelineItem.MessageEntry)?.message?.id == quotedId
                                                }
                                                if (targetIdx >= 0) {
                                                    scope.launch {
                                                        listState.animateScrollToItem(targetIdx)
                                                    }
                                                }
                                            },
                                            onImageClick = {
                                                activeReactionMessageId = null
                                                onViewingImageChange(it)
                                            },
                                            onRetryClick = if (item.deliveryState == MessageDeliveryState.FAILED && item.localId != null) {
                                                { onRetryFailedMessage(item) }
                                            } else {
                                                null
                                            },
                                            modifier = Modifier.padding(top = item.topSpacingDp.dp)
                                        )
                                    }
                                }
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = !isAtBottom,
                            enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.85f),
                            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.85f),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(
                                    end = 16.dp,
                                    bottom = innerPadding.calculateBottomPadding() + 12.dp
                                )
                        ) {
                            SmallFloatingActionButton(
                                onClick = {
                                    scope.launch {
                                        if (timelineItems.isNotEmpty()) {
                                            listState.animateScrollToItem(timelineItems.lastIndex)
                                        }
                                    }
                                },
                                shape = CircleShape,
                                containerColor = if (colors.isDark) colors.telegramHeader else MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = stringResource(R.string.cd_scroll_to_bottom)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    var lastViewingImage by remember { mutableStateOf(viewingImage) }
    if (viewingImage != null) {
        lastViewingImage = viewingImage
    }
    val viewingMessage = remember(lastViewingImage, messages, pendingMessages) {
        if (lastViewingImage == null) {
            null
        } else {
            (messages + pendingMessages.map { it.message })
                .lastOrNull { it.imageUrl == lastViewingImage }
        }
    }

    AnimatedVisibility(
        visible = viewingImage != null,
        enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.92f),
        exit = fadeOut(tween(160)) + scaleOut(targetScale = 0.95f)
    ) {
        var targetZoomScale by remember(lastViewingImage) { mutableFloatStateOf(1f) }
        val zoomScale by animateFloatAsState(
            targetValue = targetZoomScale,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "image_preview_zoom"
        )
        var zoomOffset by remember(lastViewingImage) { mutableStateOf(Offset.Zero) }
        var showViewerChrome by remember(lastViewingImage) { mutableStateOf(true) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(lastViewingImage) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (targetZoomScale > 1.2f) {
                                targetZoomScale = 1f
                                zoomOffset = Offset.Zero
                            } else {
                                targetZoomScale = 2.5f
                            }
                        },
                        onTap = {
                            if (targetZoomScale <= 1.05f) {
                                showViewerChrome = !showViewerChrome
                            }
                        }
                    )
                }
                .pointerInput(lastViewingImage) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val newScale = (targetZoomScale * zoom).coerceIn(1f, 4f)
                        targetZoomScale = newScale
                        if (newScale > 1.05f) {
                            val maxX = size.width * (newScale - 1f) / 2f
                            val maxY = size.height * (newScale - 1f) / 2f
                            zoomOffset = Offset(
                                x = (zoomOffset.x + pan.x).coerceIn(-maxX, maxX),
                                y = (zoomOffset.y + pan.y).coerceIn(-maxY, maxY)
                            )
                        } else {
                            zoomOffset = Offset.Zero
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            SubcomposeAsyncImage(
                model = lastViewingImage,
                contentDescription = stringResource(R.string.cd_fullscreen_image),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = zoomScale,
                        scaleY = zoomScale,
                        translationX = zoomOffset.x,
                        translationY = zoomOffset.y
                    ),
                contentScale = ContentScale.Fit,
                loading = {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = Color.White)
                    }
                }
            )

            AnimatedVisibility(
                visible = showViewerChrome,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xB8000000), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        val senderLabel = when {
                            viewingMessage == null -> otherDisplayName
                            viewingMessage.senderId == currentUserId -> stringResource(R.string.label_my_profile)
                            else -> otherDisplayName
                        }
                        Text(
                            text = senderLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (viewingMessage != null) {
                            Text(
                                text = timeFormatter.format(viewingMessage.timestamp.toDate()),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xCCFFFFFF)
                            )
                        }
                    }

                    IconButton(
                        onClick = { onViewingImageChange(null) },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color(0x66000000), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun AnimatedTypingStatusText(color: Color) {
    val transition = rememberInfiniteTransition(label = "typing_dots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "typing_dots_phase"
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.label_typing).trimEnd('…', '.'),
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
        Spacer(modifier = Modifier.width(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(3) { idx ->
                val wave = ((sin((phase - idx * 0.9f).toDouble()) + 1.0) * 0.5).toFloat()
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .graphicsLayer {
                            alpha = 0.35f + wave * 0.65f
                            translationY = -wave * 3f
                        }
                        .background(color, CircleShape)
                )
            }
        }
    }
}

@Composable
private fun DateSeparatorChip(label: String) {
    val colors = SecureChatTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.datePillBg
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.datePillText,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun formatDateHeader(
    timestamp: Timestamp,
    sameYearFormatter: SimpleDateFormat,
    otherYearFormatter: SimpleDateFormat
): String {
    val date = timestamp.toDate()
    val nowMs = System.currentTimeMillis()
    val msgCal = Calendar.getInstance().apply { time = date }
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val yesterdayCal = Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(Calendar.DAY_OF_YEAR, -1)
    }

    return when {
        msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
            msgCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR) ->
            stringResource(R.string.label_today)
        msgCal.get(Calendar.YEAR) == yesterdayCal.get(Calendar.YEAR) &&
            msgCal.get(Calendar.DAY_OF_YEAR) == yesterdayCal.get(Calendar.DAY_OF_YEAR) ->
            stringResource(R.string.time_yesterday)
        msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) ->
            sameYearFormatter.format(date)
        else ->
            otherYearFormatter.format(date)
    }
}

internal fun buildChatTimelineItems(
    serverMessages: List<Message>,
    pendingMessages: List<PendingOutgoingMessage>,
    currentUserId: String
): List<ChatTimelineItem> {
    data class RawEntry(
        val key: String,
        val message: Message,
        val state: MessageDeliveryState,
        val localId: String?
    )

    val serverIds = serverMessages.mapTo(HashSet(serverMessages.size)) { it.id }
    val combined = ArrayList<RawEntry>(serverMessages.size + pendingMessages.size)
    serverMessages.forEach { msg ->
        val state = if (msg.status == "seen") MessageDeliveryState.SEEN else MessageDeliveryState.SENT
        combined.add(RawEntry(key = msg.id, message = msg, state = state, localId = null))
    }
    pendingMessages.forEach { pending ->
        if (!serverIds.contains(pending.localId)) {
            combined.add(
                RawEntry(
                    key = pending.localId,
                    message = pending.message,
                    state = pending.state,
                    localId = pending.localId
                )
            )
        }
    }

    if (combined.isEmpty()) return emptyList()

    val result = ArrayList<ChatTimelineItem>(combined.size + 4)
    val cal = Calendar.getInstance()
    var lastDayKey = ""

    fun dayKeyFor(ts: Timestamp): String {
        cal.time = ts.toDate()
        return "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}"
    }

    val groupThresholdMs = 5 * 60 * 1000L

    combined.forEachIndexed { index, entry ->
        val currentDayKey = dayKeyFor(entry.message.timestamp)
        val isNewDay = currentDayKey != lastDayKey
        if (isNewDay) {
            result.add(
                ChatTimelineItem.DateSeparator(
                    key = "date_$currentDayKey",
                    timestamp = entry.message.timestamp
                )
            )
            lastDayKey = currentDayKey
        }

        val prev = combined.getOrNull(index - 1)
        val next = combined.getOrNull(index + 1)

        val prevSameGroup = prev != null &&
            dayKeyFor(prev.message.timestamp) == currentDayKey &&
            prev.message.senderId == entry.message.senderId &&
            (entry.message.timestamp.toDate().time - prev.message.timestamp.toDate().time) <= groupThresholdMs

        val nextSameGroup = next != null &&
            dayKeyFor(next.message.timestamp) == currentDayKey &&
            next.message.senderId == entry.message.senderId &&
            (next.message.timestamp.toDate().time - entry.message.timestamp.toDate().time) <= groupThresholdMs

        val isMe = entry.message.senderId == currentUserId
        val isFirstInGroup = !prevSameGroup
        val isLastInGroup = !nextSameGroup
        val topSpacingDp = when {
            isNewDay -> 0
            isFirstInGroup -> 12
            else -> 4
        }

        result.add(
            ChatTimelineItem.MessageEntry(
                key = entry.key,
                message = entry.message,
                isMe = isMe,
                deliveryState = entry.state,
                isFirstInGroup = isFirstInGroup,
                isLastInGroup = isLastInGroup,
                showAvatar = !isMe && isLastInGroup,
                topSpacingDp = topSpacingDp,
                localId = entry.localId
            )
        )
    }

    return result
}

@Composable
fun EmojiPicker(onEmojiSelected: (String) -> Unit) {
    val quickEmojis = remember {
        listOf("😀", "❤️", "😂", "😮", "😢", "👍", "🔥", "🎉")
    }
    val reducedMotion = com.securechat.app.ui.components.rememberPrefersReducedMotion()
    val sharedPhase = if (reducedMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "emoji_picker_feelings")
        val phase by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "emoji_picker_phase"
        )
        phase
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(312.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                quickEmojis.forEachIndexed { idx, emoji ->
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onEmojiSelected(emoji) },
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedFeelingEmoji(
                            emoji = emoji,
                            fontSize = 22.sp,
                            externalPhaseRad = sharedPhase + idx * 0.38f,
                            intensity = 0.45f,
                            enableNotoLottie = false
                        )
                    }
                }
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            )
            AndroidView(
                factory = { ctx ->
                    EmojiPickerView(ctx).apply {
                        setOnEmojiPickedListener { picked ->
                            onEmojiSelected(picked.emoji)
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}

fun Modifier.chatBackgroundPattern(color: Color) = this.drawWithCache {
    val step = 56.dp.toPx()
    val arm = 4.5.dp.toPx()
    val ringRadius = 4.dp.toPx()
    val dotRadius = 1.6.dp.toPx()
    val strokeWidth = 1.dp.toPx()
    val ringStyle = Stroke(width = strokeWidth)
    val cols = (size.width / step).toInt() + 2
    val rows = (size.height / step).toInt() + 2

    onDrawBehind {
        for (x in 0..cols) {
            for (y in 0..rows) {
                val px = x * step + if (y % 2 == 1) step * 0.5f else 0f
                val py = y * step
                when ((x + y) % 3) {
                    0 -> {
                        drawCircle(
                            color = color,
                            radius = ringRadius,
                            center = Offset(px, py),
                            style = ringStyle
                        )
                    }
                    1 -> {
                        drawLine(
                            color = color,
                            start = Offset(px - arm, py - arm),
                            end = Offset(px + arm, py + arm),
                            strokeWidth = strokeWidth
                        )
                        drawLine(
                            color = color,
                            start = Offset(px + arm, py - arm),
                            end = Offset(px - arm, py + arm),
                            strokeWidth = strokeWidth
                        )
                    }
                    else -> {
                        drawCircle(
                            color = color,
                            radius = dotRadius,
                            center = Offset(px, py)
                        )
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
