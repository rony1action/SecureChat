package com.securechat.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.securechat.app.R
import com.securechat.app.data.model.Message
import com.securechat.app.ui.theme.SecureChatTheme
import com.securechat.app.ui.theme.TelegramDarkSeenTick

enum class MessageDeliveryState {
    SENDING,
    SENT,
    SEEN,
    FAILED
}

@Composable
fun MessageBubble(
    message: Message,
    isMe: Boolean,
    formattedTime: String,
    deliveryState: MessageDeliveryState,
    showAvatar: Boolean = false,
    isFirstInGroup: Boolean = true,
    isLastInGroup: Boolean = true,
    avatarUrl: String? = null,
    email: String? = null,
    senderName: String = "",
    onImageClick: (String) -> Unit = {},
    onRetryClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val deletedLabel = stringResource(R.string.label_message_deleted)
    val isDeleted = message.text == deletedLabel
    val isDecryptionError = message.isDecryptionFailed
    val isImageOnly = message.imageUrl != null && message.text.isBlank() && !isDeleted && !isDecryptionError
    val colors = SecureChatTheme.colors

    val bubbleShape = RoundedCornerShape(
        topStart = if (!isMe && !isFirstInGroup) 6.dp else 16.dp,
        topEnd = if (isMe && !isFirstInGroup) 6.dp else 16.dp,
        bottomStart = if (!isMe && isLastInGroup) 4.dp else if (!isMe) 6.dp else 16.dp,
        bottomEnd = if (isMe && isLastInGroup) 4.dp else if (isMe) 6.dp else 16.dp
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

    Row(
        modifier = modifier.fillMaxWidth(),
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
                        if (deliveryState == MessageDeliveryState.FAILED && onRetryClick != null) {
                            base
                                .sizeIn(minHeight = 48.dp)
                                .clickable(
                                    onClickLabel = stringResource(R.string.action_retry),
                                    onClick = onRetryClick
                                )
                        } else {
                            base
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
                                .clip(RoundedCornerShape(13.dp))
                                .clickable { onImageClick(imageUrl) },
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
                                    .clickable { onImageClick(imageUrl) },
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
