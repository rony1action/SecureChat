package com.securechat.app.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.securechat.app.R
import com.securechat.app.data.model.Chat

enum class HomeTab(
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    CHATS(Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    CALLS(Icons.Filled.Call, Icons.Outlined.Call),
    SETTINGS(Icons.Filled.Settings, Icons.Outlined.Settings)
}

@Composable
fun HomeScreen(
    onChatClick: (Chat) -> Unit,
    onLogoutClick: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableStateOf(HomeTab.CHATS) }

    HomeScreenScaffold(
        selectedTab = selectedTab,
        onSelectTab = { selectedTab = it },
        chatsContent = { bottomPadding ->
            ChatListScreen(
                onChatClick = onChatClick,
                onSettingsClick = { selectedTab = HomeTab.SETTINGS },
                showSettingsButton = false,
                bottomContentPadding = bottomPadding
            )
        },
        callsContent = { bottomPadding ->
            CallsScreen(bottomContentPadding = bottomPadding)
        },
        settingsContent = { bottomPadding ->
            SettingsScreen(
                onBackClick = { selectedTab = HomeTab.CHATS },
                onLogoutClick = onLogoutClick,
                showBackButton = false,
                bottomContentPadding = bottomPadding
            )
        }
    )
}

@Composable
fun HomeScreenScaffold(
    selectedTab: HomeTab,
    onSelectTab: (HomeTab) -> Unit,
    chatsContent: @Composable (androidx.compose.ui.unit.Dp) -> Unit,
    callsContent: @Composable (androidx.compose.ui.unit.Dp) -> Unit,
    settingsContent: @Composable (androidx.compose.ui.unit.Dp) -> Unit
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    HomeTab.entries.forEach { tab ->
                        val isSelected = selectedTab == tab
                        val label = stringResource(
                            when (tab) {
                                HomeTab.CHATS -> R.string.tab_chats
                                HomeTab.CALLS -> R.string.tab_calls
                                HomeTab.SETTINGS -> R.string.tab_settings
                            }
                        )
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = { onSelectTab(tab) },
                            icon = {
                                Icon(
                                    imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = label
                                )
                            },
                            label = {
                                Text(
                                    text = label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            alwaysShowLabel = true
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        val bottomPadding = innerPadding.calculateBottomPadding()
        Box(modifier = Modifier.fillMaxSize()) {
            when (selectedTab) {
                HomeTab.CHATS -> chatsContent(bottomPadding)
                HomeTab.CALLS -> callsContent(bottomPadding)
                HomeTab.SETTINGS -> settingsContent(bottomPadding)
            }
        }
    }
}
