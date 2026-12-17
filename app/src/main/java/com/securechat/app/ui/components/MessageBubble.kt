package com.securechat.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.securechat.app.R
import com.securechat.app.data.model.Message
import com.securechat.app.data.model.MessageReaction
import com.securechat.app.ui.theme.SecureChatTheme
import com.securechat.app.ui.theme.TelegramDarkSeenTick
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

enum class MessageDeliveryState {
    SENDING,
    SENT,
    SEEN,
    FAILED
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: Message,
    isMe: Boolean,
    formattedTime: String,
    deliveryState: MessageDeliveryState,
    currentUserId: String = "",
    showAvatar: Boolean = false,
    isFirstInGroup: Boolean = true,
    isLastInGroup: Boolean = true,
    avatarUrl: String? = null,
    email: String? = null,
    senderName: String = "",
    showReactionPicker: Boolean = false,
    onReactionBarBoundsChanged: ((Rect) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onDismissReactionPicker: (() -> Unit)? = null,
    onSelectReaction: ((MessageReaction) -> Unit)? = null,
    onReplySwipe: (() -> Unit)? = null,
    onReplyQuoteClick: ((String) -> Unit)? = null,
    onImageClick: (String) -> Unit = {},
    onRetryClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val deletedLabel = stringResource(R.string.label_message_deleted)
    val isDeleted = message.text == deletedLabel
    val isDecryptionError = message.isDecryptionFailed
    val hasReplyQuote = !message.replyToMessageId.isNullOrBlank() || !message.replyToText.isNullOrBlank()
    val isImageOnly = message.imageUrl != null && message.text.isBlank() && !isDeleted && !isDecryptionError && !hasReplyQuote
    val isSingleEmojiOnly = !isDeleted &&
        !isDecryptionError &&
        message.imageUrl == null &&
        deliveryState != MessageDeliveryState.FAILED &&
        isSingleEmojiText(message.text)
    val colors = SecureChatTheme.colors
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val myReactionKey = message.reactions[currentUserId]
    val canReact = !isDeleted && !isDecryptionError && deliveryState != MessageDeliveryState.FAILED && onSelectReaction != null
    val canReply = !isDeleted && !isDecryptionError && deliveryState != MessageDeliveryState.FAILED && onReplySwipe != null
    val reducedMotion = rememberPrefersReducedMotion()
    var doubleTapHeartTrigger by remember(message.id) { mutableIntStateOf(0) }

    val replyThresholdPx = remember(density) { with(density) { 56.dp.toPx() } }
    val maxSwipePx = remember(density) { with(density) { 84.dp.toPx() } }
    val swipeOffsetPx = remember(message.id) { Animatable(0f) }
    val replyActionLabel = stringResource(R.string.cd_swipe_reply_action)

    val replySenderLabel = when (message.replyToSenderId) {
        null, "" -> stringResource(R.string.label_user_fallback)
        currentUserId -> stringResource(R.string.reply_sender_you)
        else -> senderName.ifBlank { stringResource(R.string.label_user_fallback) }
    }

    val bubbleShape = RoundedCornerShape(
        topStart = if (!isMe && !isFirstInGroup) 6.dp else 18.dp,
        topEnd = if (isMe && !isFirstInGroup) 6.dp else 18.dp,
        bottomStart = if (!isMe && isLastInGroup) 4.dp else if (!isMe) 6.dp else 18.dp,
        bottomEnd = if (isMe && isLastInGroup) 4.dp else if (isMe) 6.dp else 18.dp
    )

    val containerColor = when {
        deliveryState == MessageDeliveryState.FAILED && isMe -> MaterialTheme.colorScheme.errorContainer
        isDecryptionError -> MaterialTheme.colorScheme.surfaceVariant
        isMe -> colors.outgoingBubble
        isDeleted -> MaterialTheme.colorScheme.surfaceVariant
        else -> colors.incomingBubble
    }

    val contentColor = when {
        deliveryState == MessageDeliveryState.FAILED && isMe -> MaterialTheme.colorScheme.onErrorContainer
        isDecryptionError -> MaterialTheme.colorScheme.onSurfaceVariant
        isMe -> colors.onOutgoingBubble
        isDeleted -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> colors.onIncomingBubble
    }

    val metaColor = when {
        deliveryState == MessageDeliveryState.FAILED && isMe -> MaterialTheme.colorScheme.onErrorContainer
        isDecryptionError -> MaterialTheme.colorScheme.onSurfaceVariant
        isMe -> colors.outgoingBubbleMeta
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val triggerLongPress: () -> Unit = {
        if (canReact && onLongPress != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onLongPress()
        }
    }

    val triggerDoubleTapHeart: () -> Unit = {
        if (canReact && onSelectReaction != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            doubleTapHeartTrigger++
            onSelectReaction(MessageReaction.LOVE)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                if (canReply && onReplySwipe != null) {
                    customActions = listOf(
                        CustomAccessibilityAction(replyActionLabel) {
                            onReplySwipe()
                            true
                        }
                    )
                }
            },
        horizontalAlignment = if (isMe) Alignment.End else Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(message.id, isMe, canReply) {
                    if (!canReply || onReplySwipe == null) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val pointerId = down.id
                        var totalDx = 0f
                        var totalDy = 0f
                        var isHorizontalReplyDrag = false
                        var triggeredHaptic = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                break
                            }
                            val delta = change.positionChange()
                            if (!isHorizontalReplyDrag) {
                                totalDx += delta.x
                                totalDy += delta.y
                                val absDx = abs(totalDx)
                                val absDy = abs(totalDy)
                                if (absDy > touchSlop && absDy >= absDx) {
                                    // Vertical LazyColumn scroll wins cleanly.
                                    break
                                }
                                if (absDx > touchSlop && absDx > absDy * 1.15f) {
                                    // Own messages swipe right-to-left (totalDx < 0); other user messages swipe left-to-right (totalDx > 0).
                                    val validDirection = if (isMe) totalDx < 0f else totalDx > 0f
                                    if (!validDirection) {
                                        break
                                    }
                                    isHorizontalReplyDrag = true
                                    change.consume()
                                }
                            } else {
                                change.consume()
                                totalDx += delta.x
                                val clamped = if (isMe) {
                                    totalDx.coerceIn(-maxSwipePx, 0f)
                                } else {
                                    totalDx.coerceIn(0f, maxSwipePx)
                                }
                                scope.launch { swipeOffsetPx.snapTo(clamped) }
                                if (!triggeredHaptic && abs(clamped) >= replyThresholdPx) {
                                    triggeredHaptic = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                        }

                        if (isHorizontalReplyDrag) {
                            val shouldTrigger = abs(swipeOffsetPx.value) >= replyThresholdPx || triggeredHaptic
                            scope.launch {
                                swipeOffsetPx.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            }
                            if (shouldTrigger) {
                                onReplySwipe()
                            }
                        }
                    }
                }
        ) {
            val dragAbs = abs(swipeOffsetPx.value)
            if (dragAbs > 4f) {
                val progress = (dragAbs / replyThresholdPx).coerceIn(0f, 1f)
                val indicatorScale = 0.55f + (0.45f * progress)
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .align(if (isMe) Alignment.CenterEnd else Alignment.CenterStart)
                        .padding(horizontal = 12.dp)
                        .size(34.dp)
                        .graphicsLayer {
                            alpha = progress
                            scaleX = indicatorScale
                            scaleY = indicatorScale
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Reply,
                            contentDescription = null,
                            tint = if (progress >= 1f) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(swipeOffsetPx.value.roundToInt(), 0) },
                horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.Bottom
            ) {
            if (!isMe) {
                Box(modifier = Modifier.size(32.dp)) {
                    if (showAvatar) {
                        UserAvatarWithPresence(
                            photoUrl = avatarUrl,
                            email = email,
                            displayName = senderName,
                            isOnline = false,
                            size = 32.dp,
                            showPresenceDot = false
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
            }

            Column(
                horizontalAlignment = if (isMe) Alignment.End else Alignment.Start
            ) {
                Box(contentAlignment = Alignment.Center) {
                if (isSingleEmojiOnly) {
                    var burstReplayCount by remember(message.id) { mutableIntStateOf(0) }
                    Column(
                        horizontalAlignment = if (isMe) Alignment.End else Alignment.Start,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .combinedClickable(
                                onClick = { burstReplayCount++ },
                                onDoubleClick = if (canReact) triggerDoubleTapHeart else null,
                                onLongClick = if (canReact && onLongPress != null) triggerLongPress else null
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        if (hasReplyQuote) {
                            ReplyQuoteBlock(
                                authorName = replySenderLabel,
                                replyText = message.replyToText,
                                replyHasImage = message.replyToHasImage,
                                isMe = false,
                                accentColor = MaterialTheme.colorScheme.primary,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                                titleColor = MaterialTheme.colorScheme.primary,
                                bodyColor = MaterialTheme.colorScheme.onSurface,
                                onClick = message.replyToMessageId?.let { id -> { onReplyQuoteClick?.invoke(id) } },
                                modifier = Modifier
                                    .widthIn(min = 96.dp, max = 230.dp)
                                    .padding(bottom = 4.dp)
                            )
                        }
                        AnimatedFeelingEmoji(
                            emoji = message.text.trim(),
                            fontSize = 54.sp,
                            intensity = 1f,
                            popInKey = "${message.id}_$burstReplayCount",
                            playBurst = true
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.datePillBg
                        ) {
                            MessageMetaRow(
                                isMe = isMe,
                                deliveryState = deliveryState,
                                formattedTime = formattedTime,
                                metaColor = colors.datePillText,
                                seenTickColor = TelegramDarkSeenTick,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                } else {
                    Surface(
                        color = containerColor,
                        shape = bubbleShape,
                        shadowElevation = if (!colors.isDark && !isDeleted) 1.dp else 0.dp,
                        border = when {
                            deliveryState == MessageDeliveryState.FAILED && isMe -> BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                            !isMe && !colors.isDark -> BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                            else -> null
                        },
                        modifier = Modifier
                            .widthIn(min = 68.dp, max = 296.dp)
                            .clip(bubbleShape)
                            .let { base ->
                                when {
                                    deliveryState == MessageDeliveryState.FAILED && onRetryClick != null -> {
                                        base
                                            .sizeIn(minHeight = 48.dp)
                                            .combinedClickable(
                                                onClickLabel = stringResource(R.string.action_retry),
                                                onClick = onRetryClick,
                                                onLongClick = null
                                            )
                                    }
                                    canReact && onLongPress != null -> {
                                        base.combinedClickable(
                                            onClick = {},
                                            onDoubleClick = triggerDoubleTapHeart,
                                            onLongClick = triggerLongPress
                                        )
                                    }
                                    canReact -> {
                                        base.combinedClickable(
                                            onClick = {},
                                            onDoubleClick = triggerDoubleTapHeart
                                        )
                                    }
                                    else -> base
                                }
                            }
                            .semantics(mergeDescendants = true) {}
                    ) {
                        if (isImageOnly) {
                            val imageUrl = message.imageUrl.orEmpty()
                            Box(modifier = Modifier.padding(3.dp)) {
                                SubcomposeAsyncImage(
                                    model = imageUrl,
                                    contentDescription = stringResource(R.string.cd_message_image),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 140.dp, max = 260.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .combinedClickable(
                                            onClick = { onImageClick(imageUrl) },
                                            onDoubleClick = if (canReact) triggerDoubleTapHeart else null,
                                            onLongClick = if (canReact && onLongPress != null) triggerLongPress else null
                                        ),
                                    contentScale = ContentScale.Crop,
                                    loading = {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(170.dp)
                                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(24.dp),
                                                strokeWidth = 2.dp
                                            )
                                        }
                                    },
                                    error = {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(120.dp)
                                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.BrokenImage,
                                                contentDescription = stringResource(R.string.cd_message_image),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                )

                                Surface(
                                    color = Color(0x8A000000),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(6.dp)
                                ) {
                                    MessageMetaRow(
                                        isMe = isMe,
                                        deliveryState = deliveryState,
                                        formattedTime = formattedTime,
                                        metaColor = Color.White,
                                        seenTickColor = TelegramDarkSeenTick,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        } else {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
                                if (hasReplyQuote && !isDecryptionError && !isDeleted) {
                                    ReplyQuoteBlock(
                                        authorName = replySenderLabel,
                                        replyText = message.replyToText,
                                        replyHasImage = message.replyToHasImage,
                                        isMe = isMe,
                                        accentColor = if (isMe) colors.onOutgoingBubble else MaterialTheme.colorScheme.primary,
                                        containerColor = if (isMe) {
                                            colors.onOutgoingBubble.copy(alpha = 0.14f)
                                        } else {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
                                        },
                                        titleColor = if (isMe) colors.onOutgoingBubble else MaterialTheme.colorScheme.primary,
                                        bodyColor = contentColor.copy(alpha = 0.88f),
                                        onClick = message.replyToMessageId?.let { id -> { onReplyQuoteClick?.invoke(id) } },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 6.dp)
                                    )
                                }
                                if (isDecryptionError) {
                                    Text(
                                        text = stringResource(R.string.label_decryption_failed),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                                        color = contentColor
                                    )
                                } else if (message.imageUrl != null && !isDeleted) {
                                    val imageUrl = message.imageUrl
                                    SubcomposeAsyncImage(
                                        model = imageUrl,
                                        contentDescription = stringResource(R.string.cd_message_image),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 120.dp, max = 240.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .combinedClickable(
                                                onClick = { onImageClick(imageUrl) },
                                                onDoubleClick = if (canReact) triggerDoubleTapHeart else null,
                                                onLongClick = if (canReact && onLongPress != null) triggerLongPress else null
                                            ),
                                        contentScale = ContentScale.Crop,
                                        loading = {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(160.dp)
                                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(24.dp),
                                                    strokeWidth = 2.dp
                                                )
                                            }
                                        },
                                        error = {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(120.dp)
                                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.BrokenImage,
                                                    contentDescription = stringResource(R.string.cd_message_image),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    )
                                    if (message.text.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                }

                                if (!isDecryptionError && (message.text.isNotBlank() || isDeleted)) {
                                    Text(
                                        text = message.text,
                                        style = if (isDeleted) {
                                            MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic)
                                        } else {
                                            MaterialTheme.typography.bodyLarge
                                        },
                                        color = contentColor
                                    )
                                }

                                MessageMetaRow(
                                    isMe = isMe,
                                    deliveryState = deliveryState,
                                    formattedTime = formattedTime,
                                    metaColor = metaColor,
                                    seenTickColor = if (deliveryState == MessageDeliveryState.FAILED && isMe) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        colors.outgoingSeenTick
                                    },
                                    modifier = Modifier
                                        .align(Alignment.End)
                                        .padding(top = 3.dp)
                                )
                            }
                        }
                    }
                }
                if (doubleTapHeartTrigger > 0) {
                    DoubleTapHeartOverlay(
                        triggerCount = doubleTapHeartTrigger,
                        reducedMotion = reducedMotion
                    )
                }
                }

                if (message.reactions.isNotEmpty() && onSelectReaction != null) {
                    ReactionChipsRow(
                        reactions = message.reactions,
                        currentUserId = currentUserId,
                        isMe = isMe,
                        onToggleReaction = onSelectReaction,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
        }

        AnimatedVisibility(
            visible = showReactionPicker && canReact,
            enter = scaleIn(
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                transformOrigin = TransformOrigin(if (isMe) 0.9f else 0.1f, 0f)
            ) + fadeIn(),
            exit = scaleOut(
                transformOrigin = TransformOrigin(if (isMe) 0.9f else 0.1f, 0f)
            ) + fadeOut()
        ) {
            ReactionPickerBar(
                selectedReactionKey = myReactionKey,
                onSelectReaction = { reaction ->
                    onSelectReaction?.invoke(reaction)
                    onDismissReactionPicker?.invoke()
                },
                onBoundsInRootChanged = onReactionBarBoundsChanged,
                modifier = Modifier.padding(
                    start = if (isMe) 16.dp else 38.dp,
                    end = if (isMe) 4.dp else 16.dp,
                    top = 6.dp
                )
            )
        }
    }
}

@Composable
private fun MessageMetaRow(
    isMe: Boolean,
    deliveryState: MessageDeliveryState,
    formattedTime: String,
    metaColor: Color,
    seenTickColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (deliveryState == MessageDeliveryState.FAILED) {
                stringResource(R.string.status_failed)
            } else {
                formattedTime
            },
            style = MaterialTheme.typography.labelSmall,
            color = metaColor
        )
        if (isMe) {
            Spacer(modifier = Modifier.width(4.dp))
            val (statusIcon, statusDesc, statusTint) = when (deliveryState) {
                MessageDeliveryState.SENDING -> Triple(
                    Icons.Outlined.Schedule,
                    stringResource(R.string.cd_message_sending),
                    metaColor
                )
                MessageDeliveryState.SENT -> Triple(
                    Icons.Default.Done,
                    stringResource(R.string.cd_message_sent),
                    metaColor
                )
                MessageDeliveryState.SEEN -> Triple(
                    Icons.Default.DoneAll,
                    stringResource(R.string.cd_message_seen),
                    seenTickColor
                )
                MessageDeliveryState.FAILED -> Triple(
                    Icons.Outlined.ErrorOutline,
                    stringResource(R.string.cd_message_failed),
                    metaColor
                )
            }
            Icon(
                imageVector = statusIcon,
                contentDescription = statusDesc,
                tint = statusTint,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun ReplyQuoteBlock(
    authorName: String,
    replyText: String?,
    replyHasImage: Boolean,
    isMe: Boolean,
    accentColor: Color,
    containerColor: Color,
    titleColor: Color,
    bodyColor: Color,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val photoFallback = stringResource(R.string.reply_photo_label)
    val unavailableLabel = stringResource(R.string.label_decryption_failed)
    val displayText = when {
        !replyText.isNullOrBlank() -> replyText
        replyHasImage -> photoFallback
        else -> unavailableLabel
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(start = 0.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .heightIn(min = 28.dp)
                .background(accentColor)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = authorName,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (replyHasImage) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = bodyColor,
                        modifier = Modifier.size(14.dp)
                    )
                }
                Text(
                    text = displayText,
                    style = MaterialTheme.typography.bodySmall,
                    color = bodyColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DoubleTapHeartOverlay(
    triggerCount: Int,
    reducedMotion: Boolean
) {
    val scale = remember(triggerCount) { Animatable(if (reducedMotion) 1f else 0.3f) }
    val alpha = remember(triggerCount) { Animatable(if (reducedMotion) 0.9f else 1f) }

    androidx.compose.runtime.LaunchedEffect(triggerCount, reducedMotion) {
        if (reducedMotion) {
            kotlinx.coroutines.delay(450L)
            alpha.snapTo(0f)
        } else {
            launch {
                scale.animateTo(
                    targetValue = 1.25f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
                scale.animateTo(0.85f, tween(220))
            }
            kotlinx.coroutines.delay(320L)
            alpha.animateTo(0f, tween(260))
        }
    }

    if (alpha.value > 0.01f) {
        Icon(
            imageVector = Icons.Filled.Favorite,
            contentDescription = null,
            tint = Color(0xFFE11D48),
            modifier = Modifier
                .size(44.dp)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    this.alpha = alpha.value
                }
        )
    }
}
