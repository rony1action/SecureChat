package com.securechat.app.ui.components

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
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
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (initial != null) {
                Text(
                    text = initial,
                    style = if (size >= 80.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(size * 0.5f)
                )
            }

            if (resolvedUrl.isNotBlank()) {
                AsyncImage(
                    model = resolvedUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
        }

        if (showPresenceDot) {
            val resolvedDotColor = presenceDotColor ?: if (isOnline) {
                SecureChatTheme.colors.online
            } else {
                SecureChatTheme.colors.offline
            }

            Box(
                modifier = Modifier
                    .size(dotSize)
                    .align(Alignment.BottomEnd)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(2.dp)
                    .background(resolvedDotColor, CircleShape)
            )
        }
    }
}
