package com.securechat.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.securechat.app.data.model.getOptimizedGooglePhotoUrl
import com.securechat.app.ui.theme.SecureChatTheme

@Composable
fun UserAvatarWithPresence(
    photoUrl: String?,
    email: String?,
    displayName: String,
    isOnline: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    showPresenceDot: Boolean = true,
    presenceDotColor: androidx.compose.ui.graphics.Color? = null,
    contentDescriptionText: String? = null
) {
    val resolvedUrl = getOptimizedGooglePhotoUrl(photoUrl, email)
    val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString()
    val dotSize = (size * 0.28f).coerceIn(10.dp, 16.dp)

    val semanticsModifier = if (contentDescriptionText != null) {
        modifier.semantics { contentDescription = contentDescriptionText }
    } else {
        modifier
    }

    Box(modifier = semanticsModifier.size(size)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            if (initial != null) {
                Text(
                    text = initial,
                    style = if (size >= 80.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(size * 0.5f)
                )
            }

            if (resolvedUrl.isNotBlank()) {
                val context = LocalContext.current
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(resolvedUrl)
                        .crossfade(true)
                        .build(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
        }

        val targetDotColor = presenceDotColor ?: if (isOnline) {
            SecureChatTheme.colors.online
        } else {
            SecureChatTheme.colors.offline
        }
        val animatedDotColor by animateColorAsState(
            targetValue = targetDotColor,
            animationSpec = tween(200),
            label = "presence_dot_color"
        )

        AnimatedVisibility(
            visible = showPresenceDot,
            enter = scaleIn(tween(160)) + fadeIn(tween(160)),
            exit = scaleOut(tween(120)) + fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.BottomEnd)
        ) {
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(2.dp)
                    .background(animatedDotColor, CircleShape)
            )
        }
    }
}
