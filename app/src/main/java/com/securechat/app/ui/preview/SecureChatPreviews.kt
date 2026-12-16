package com.securechat.app.ui.preview

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.google.firebase.Timestamp
import com.securechat.app.R
import com.securechat.app.data.model.Message
import com.securechat.app.ui.components.ChatListRow
import com.securechat.app.ui.components.MessageBubble
import com.securechat.app.ui.components.MessageComposer
import com.securechat.app.ui.components.MessageDeliveryState
import com.securechat.app.ui.components.UserAvatarWithPresence
import com.securechat.app.ui.screen.LoginScreen
import com.securechat.app.ui.screen.SettingsScreenContent
import com.securechat.app.ui.screen.chatBackgroundPattern
import com.securechat.app.ui.theme.SecureChatTheme
import com.securechat.app.ui.theme.ThemeSelection

@Preview(
    name = "Small Light",
    widthDp = 360,
    heightDp = 640,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Preview(
    name = "Small Dark",
    widthDp = 360,
    heightDp = 640,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Large Light",
    widthDp = 840,
    heightDp = 1280,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Preview(
    name = "Large Dark",
    widthDp = 840,
    heightDp = 1280,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
annotation class MatrixPreviews

@Preview(
    name = "Small Light 200% Font",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Preview(
    name = "Small Dark 200% Font",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
annotation class AccessibilityFontPreviews

@MatrixPreviews
@AccessibilityFontPreviews
@Composable
fun LoginScreenPreview() {
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    SecureChatTheme(forcedSelection = if (isDark) ThemeSelection.DARK else ThemeSelection.LIGHT) {
        LoginScreen(
            onSignInClick = {},
            isLoading = false,
            errorMessage = null
        )
    }
}

@MatrixPreviews
@AccessibilityFontPreviews
@Composable
fun ChatListScreenPreview() {
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    SecureChatTheme(forcedSelection = if (isDark) ThemeSelection.DARK else ThemeSelection.LIGHT) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 720.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        UserAvatarWithPresence(
                                            photoUrl = null,
                                            email = "alex@example.com",
                                            displayName = "Alex Morgan",
                                            isOnline = true,
                                            size = 48.dp
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column {
                                            Text("Alex Morgan", style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                text = stringResource(R.string.status_online),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = SecureChatTheme.colors.online
                                            )
                                        }
                                    }
                                    IconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.cd_settings))
                                    }
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Search,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = stringResource(R.string.search_people_placeholder),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                    contentPadding = innerPadding
                ) {
                    item {
                        ChatListRow(
                            displayName = "Samira Rahman",
                            photoUrl = null,
                            email = "samira@example.com",
                            isOnline = true,
                            timestampText = "5 min",
                            lastMessageText = "Are we still on for the review?",
                            isLastMessageFromMe = false,
                            isLastMessageSeen = false,
                            isTyping = false,
                            unreadCount = 2L,
                            onClick = {}
                        )
                    }
                    item {
                        ChatListRow(
                            displayName = "David Chen",
                            photoUrl = null,
                            email = "david@example.com",
                            isOnline = false,
                            timestampText = "Yesterday",
                            lastMessageText = "Sent the updated notes.",
                            isLastMessageFromMe = true,
                            isLastMessageSeen = true,
                            isTyping = false,
                            unreadCount = 0L,
                            onClick = {}
                        )
                    }
                }
            }
        }
    }
}

@MatrixPreviews
@AccessibilityFontPreviews
@Composable
fun ChatWindowScreenPreview() {
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    SecureChatTheme(forcedSelection = if (isDark) ThemeSelection.DARK else ThemeSelection.LIGHT) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column {
                        @OptIn(ExperimentalMaterial3Api::class)
                        TopAppBar(
                            title = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    UserAvatarWithPresence(
                                        photoUrl = null,
                                        email = "samira@example.com",
                                        displayName = "Samira Rahman",
                                        isOnline = true,
                                        size = 40.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text("Samira Rahman", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            text = stringResource(R.string.status_online),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SecureChatTheme.colors.online
                                        )
                                    }
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            },
            bottomBar = {
                MessageComposer(
                    text = "",
                    onTextChange = {},
                    selectedImageModel = null,
                    onRemoveImage = {},
                    showEmojiPicker = false,
                    onToggleEmojiPicker = {},
                    onPickImageClick = {},
                    onSendClick = {}
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .chatBackgroundPattern(SecureChatTheme.colors.patternTint),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 720.dp)
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = stringResource(R.string.label_today),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                    MessageBubble(
                        message = Message(id = "1", text = "Hey! Ready for the UI check?", senderId = "other", timestamp = Timestamp.now()),
                        isMe = false,
                        formattedTime = "9:40 AM",
                        deliveryState = MessageDeliveryState.SENT,
                        showAvatar = true,
                        isFirstInGroup = true,
                        isLastInGroup = true,
                        senderName = "Samira Rahman"
                    )
                    MessageBubble(
                        message = Message(id = "2", text = "Almost! Contrast and insets look solid.", senderId = "me", timestamp = Timestamp.now()),
                        isMe = true,
                        formattedTime = "9:41 AM",
                        deliveryState = MessageDeliveryState.SEEN,
                        isFirstInGroup = true,
                        isLastInGroup = false
                    )
                    MessageBubble(
                        message = Message(id = "3", text = "Testing retry state too.", senderId = "me", timestamp = Timestamp.now()),
                        isMe = true,
                        formattedTime = "9:42 AM",
                        deliveryState = MessageDeliveryState.FAILED,
                        isFirstInGroup = false,
                        isLastInGroup = true,
                        onRetryClick = {}
                    )
                }
            }
        }
    }
}

@MatrixPreviews
@AccessibilityFontPreviews
@Composable
fun SettingsScreenPreview() {
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    val selection = if (isDark) ThemeSelection.DARK else ThemeSelection.LIGHT
    SecureChatTheme(forcedSelection = selection) {
        SettingsScreenContent(
            displayName = "Alex Morgan",
            email = "alex.morgan@example.com",
            photoUrl = null,
            showOnline = true,
            themeSelection = selection,
            onThemeSelect = {},
            onToggleOnlineStatus = {},
            showLogoutDialog = false,
            onShowLogoutDialogChange = {},
            onBackClick = {},
            onLogoutConfirm = {}
        )
    }
}
