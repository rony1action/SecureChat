package com.securechat.app.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.securechat.app.R
import com.securechat.app.data.model.Chat
import com.securechat.app.data.model.UserProfile
import com.securechat.app.data.repository.ChatRepository
import com.securechat.app.ui.components.ChatListRow
import com.securechat.app.ui.components.EmptyState
import com.securechat.app.ui.components.ErrorState
import com.securechat.app.ui.components.LoadingState
import com.securechat.app.ui.components.UserAvatarWithPresence
import com.securechat.app.ui.theme.SecureChatTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private sealed interface ChatListUiState {
    data object Loading : ChatListUiState
    data class Loaded(val chats: List<Chat>) : ChatListUiState
    data object Error : ChatListUiState
}

@Composable
fun ChatListScreen(onChatClick: (Chat) -> Unit, onSettingsClick: () -> Unit) {
    val repository = remember { ChatRepository.instance }
    var currentUser by remember { mutableStateOf(FirebaseAuth.getInstance().currentUser) }
    var currentUserProfile by remember(currentUser?.uid) {
        mutableStateOf(currentUser?.uid?.let { repository.getCachedUserProfile(it) })
    }
    var chatListState by remember(currentUser?.uid) {
        val cached = currentUser?.uid?.let { repository.getCachedChats(it) }
        mutableStateOf<ChatListUiState>(
            if (cached != null) ChatListUiState.Loaded(cached) else ChatListUiState.Loading
        )
    }
    var chatsRetryKey by remember { mutableIntStateOf(0) }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchFocused by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var suggestedUsers by remember {
        mutableStateOf(repository.getCachedSuggestedUsers().orEmpty())
    }
    var isSearching by remember { mutableStateOf(false) }
    var searchHasError by remember { mutableStateOf(false) }
    var searchPermissionDenied by remember { mutableStateOf(false) }
    var searchRetryKey by remember { mutableIntStateOf(0) }
    var isOpeningChat by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val openChatErrorText = stringResource(R.string.error_opening_chat)

    BackHandler(enabled = searchQuery.isNotBlank() || isSearchFocused) {
        searchQuery = ""
        focusManager.clearFocus()
    }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        FirebaseAuth.getInstance().addAuthStateListener(listener)
        onDispose {
            FirebaseAuth.getInstance().removeAuthStateListener(listener)
        }
    }

    LaunchedEffect(currentUser?.uid) {
        val uid = currentUser?.uid
        if (uid != null) {
            repository.getUserProfile(uid).collectLatest { profile ->
                currentUserProfile = profile
            }
        } else {
            currentUserProfile = null
        }
    }

    LaunchedEffect(currentUser?.uid, chatsRetryKey) {
        val uid = currentUser?.uid
        if (uid != null) {
            if (chatListState !is ChatListUiState.Loaded) {
                chatListState = ChatListUiState.Loading
            }
            repository.getChats()
                .catch {
                    if (chatListState !is ChatListUiState.Loaded) {
                        chatListState = ChatListUiState.Error
                    }
                }
                .collectLatest { loadedChats ->
                    chatListState = ChatListUiState.Loaded(loadedChats)
                }
        } else {
            chatListState = ChatListUiState.Loaded(emptyList())
        }
    }

    LaunchedEffect(searchQuery, isSearchFocused, searchRetryKey) {
        if (searchQuery.isNotBlank()) {
            isSearching = true
            searchHasError = false
            searchPermissionDenied = false
            delay(200)
            try {
                searchResults = repository.searchUsersOrThrow(searchQuery)
                searchHasError = false
                searchPermissionDenied = false
            } catch (e: Exception) {
                searchResults = emptyList()
                searchHasError = true
                searchPermissionDenied =
                    (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
            } finally {
                isSearching = false
            }
            } else if (isSearchFocused) {
            if (suggestedUsers.isEmpty()) {
                isSearching = true
            }
            searchHasError = false
            searchPermissionDenied = false
            try {
                suggestedUsers = repository.getSuggestedUsers()
                searchHasError = false
                searchPermissionDenied = false
            } catch (e: Exception) {
                suggestedUsers = emptyList()
                searchHasError = true
                searchPermissionDenied =
                    (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
            } finally {
                isSearching = false
            }
        } else {
            isSearching = false
            searchHasError = false
            searchPermissionDenied = false
            searchResults = emptyList()
        }
    }

    val currentUid = currentUser?.uid ?: ""
    val displayedDirectoryUsers = remember(searchQuery, searchResults, suggestedUsers, currentUid) {
        val raw = if (searchQuery.isNotBlank()) searchResults else suggestedUsers
        raw.filter { it.uid != currentUid }
    }

    val profileName = currentUserProfile?.displayName?.ifBlank { null }
        ?: currentUser?.displayName
        ?: stringResource(R.string.label_my_profile)
    val isVisible = currentUserProfile?.showOnlineStatus != false
    val isOnline = (currentUserProfile?.status == "online") && isVisible

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 720.dp)
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    UserAvatarWithPresence(
                                        photoUrl = currentUserProfile?.photoURL ?: currentUser?.photoUrl?.toString(),
                                        email = currentUser?.email,
                                        displayName = profileName,
                                        isOnline = isOnline,
                                        size = 48.dp,
                                        showPresenceDot = true,
                                        contentDescriptionText = stringResource(R.string.cd_user_avatar, profileName)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = profileName,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = when {
                                                isOnline -> stringResource(R.string.status_online)
                                                !isVisible -> stringResource(R.string.status_invisible)
                                                else -> stringResource(R.string.status_offline)
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (isOnline) {
                                                SecureChatTheme.colors.online
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = onSettingsClick,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Settings,
                                        contentDescription = stringResource(R.string.cd_settings),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            val searchFieldCd = stringResource(R.string.search_people_placeholder)
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        modifier = Modifier
                                            .weight(1f)
                                            .onFocusChanged { isSearchFocused = it.isFocused }
                                            .padding(vertical = 10.dp)
                                            .semantics { contentDescription = searchFieldCd },
                                        singleLine = true,
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                            color = MaterialTheme.colorScheme.onSurface
                                        ),
                                        keyboardOptions = KeyboardOptions(
                                            imeAction = ImeAction.Search
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onSearch = { focusManager.clearFocus() }
                                        ),
                                        decorationBox = { innerTextField ->
                                            if (searchQuery.isEmpty()) {
                                                Text(
                                                    text = stringResource(R.string.search_people_placeholder),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            innerTextField()
                                        }
                                    )
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(
                                            onClick = { searchQuery = "" },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = stringResource(R.string.cd_clear_search),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
            ) {
                AnimatedContent(
                    targetState = searchQuery.isNotBlank() || isSearchFocused,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                    label = "chat_list_search_switch"
                ) { inSearchMode ->
                    if (inSearchMode) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .consumeWindowInsets(innerPadding)
                                .imePadding(),
                            contentPadding = PaddingValues(
                                top = innerPadding.calculateTopPadding() + 8.dp,
                                bottom = innerPadding.calculateBottomPadding() + 16.dp
                            )
                        ) {
                            item(key = "search_header", contentType = "section_header") {
                                SectionHeader(
                                    stringResource(
                                        when {
                                            isSearching -> R.string.section_searching
                                            searchQuery.isNotBlank() -> R.string.section_search_results
                                            else -> R.string.section_suggested_people
                                        }
                                    )
                                )
                            }

                            when {
                                isSearching -> {
                                    item(key = "searching_indicator", contentType = "loading") {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 32.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(24.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                                searchHasError -> {
                                    item(key = "search_error", contentType = "error") {
                                        ErrorState(
                                            message = stringResource(
                                                if (searchPermissionDenied) {
                                                    R.string.error_searching_users_permission
                                                } else {
                                                    R.string.error_searching_users
                                                }
                                            ),
                                            fillMaxSize = false,
                                            onRetry = { searchRetryKey++ },
                                            modifier = Modifier.padding(top = 24.dp)
                                        )
                                    }
                                }
                                displayedDirectoryUsers.isEmpty() -> {
                                    item(key = "search_empty", contentType = "empty") {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 32.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = stringResource(R.string.empty_search_results),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    items(
                                        items = displayedDirectoryUsers,
                                        key = { it.uid },
                                        contentType = { "user_row" }
                                    ) { user ->
                                        UserListItem(
                                            user = user,
                                            enabled = !isOpeningChat,
                                            onClick = {
                                                if (!isOpeningChat) {
                                                    focusManager.clearFocus()
                                                    isOpeningChat = true
                                                    scope.launch {
                                                        try {
                                                            val chatId = repository.createChat(user.uid)
                                                            onChatClick(
                                                                Chat(
                                                                    id = chatId,
                                                                    participants = listOf(currentUid, user.uid)
                                                                )
                                                            )
                                                        } catch (_: Exception) {
                                                            snackbarHostState.showSnackbar(openChatErrorText)
                                                        } finally {
                                                            isOpeningChat = false
                                                        }
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        AnimatedContent(
                            targetState = chatListState,
                            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                            contentKey = { state ->
                                when (state) {
                                    ChatListUiState.Loading -> "loading"
                                    ChatListUiState.Error -> "error"
                                    is ChatListUiState.Loaded -> if (state.chats.isEmpty()) "empty" else "list"
                                }
                            },
                            label = "chat_list_state_transition"
                        ) { state ->
                            when (state) {
                                ChatListUiState.Loading -> {
                                    LoadingState(
                                        message = stringResource(R.string.label_loading),
                                        modifier = Modifier.padding(innerPadding)
                                    )
                                }
                                ChatListUiState.Error -> {
                                    ErrorState(
                                        message = stringResource(R.string.error_loading_chats),
                                        onRetry = { chatsRetryKey++ },
                                        modifier = Modifier.padding(innerPadding)
                                    )
                                }
                                is ChatListUiState.Loaded -> {
                                    if (state.chats.isEmpty()) {
                                        EmptyState(
                                            icon = Icons.AutoMirrored.Filled.Message,
                                            title = stringResource(R.string.empty_chats_title),
                                            subtitle = stringResource(R.string.empty_chats_subtitle),
                                            modifier = Modifier.padding(innerPadding)
                                        )
                                    } else {
                                        LazyColumn(
                                            state = listState,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .consumeWindowInsets(innerPadding),
                                            contentPadding = PaddingValues(
                                                top = innerPadding.calculateTopPadding() + 4.dp,
                                                bottom = innerPadding.calculateBottomPadding() + 16.dp
                                            )
                                        ) {
                                            items(
                                                items = state.chats,
                                                key = { it.id },
                                                contentType = { "chat_row" }
                                            ) { chat ->
                                                ChatListItem(
                                                    chat = chat,
                                                    currentUserId = currentUid,
                                                    repository = repository,
                                                    onClick = { onChatClick(chat) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
    )
}

@Composable
fun UserListItem(
    user: UserProfile,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val isOnline = user.status == "online" && user.showOnlineStatus
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(MaterialTheme.shapes.medium)
            .sizeIn(minHeight = 64.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        UserAvatarWithPresence(
            photoUrl = user.photoURL,
            email = user.email,
            displayName = user.displayName,
            isOnline = isOnline,
            size = 48.dp,
            showPresenceDot = isOnline
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = user.displayName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = user.email,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun ChatListItem(
    chat: Chat,
    currentUserId: String,
    repository: ChatRepository,
    onClick: () -> Unit
) {
    val unknownLabel = stringResource(R.string.label_unknown_user)
    val otherUserId = chat.participants.find { it != currentUserId } ?: unknownLabel
    var otherUser by remember(otherUserId) {
        mutableStateOf(
            if (otherUserId != unknownLabel) repository.getCachedUserProfile(otherUserId) else null
        )
    }
    var isTyping by remember(chat.id, otherUserId) { mutableStateOf(false) }
    val unreadCount = (chat.unreadCount[currentUserId] ?: 0L).coerceAtLeast(0L)

    LaunchedEffect(otherUserId) {
        if (otherUserId != unknownLabel) {
            repository.getUserProfile(otherUserId).collectLatest { otherUser = it }
        }
    }

    LaunchedEffect(chat.id, otherUserId) {
        if (otherUserId != unknownLabel) {
            repository.getTypingStatus(chat.id, otherUserId).collectLatest { isTyping = it }
        }
    }

    val isOnline = otherUser?.status == "online" && otherUser?.showOnlineStatus != false
    val displayName = otherUser?.displayName?.ifBlank { null } ?: otherUserId
    val lastMsg = chat.lastMessage

    ChatListRow(
        displayName = displayName,
        photoUrl = otherUser?.photoURL,
        email = otherUser?.email,
        isOnline = isOnline,
        timestampText = formatTimestampShort(chat.updatedAt),
        lastMessageText = lastMsg?.text ?: stringResource(R.string.label_no_messages_yet),
        isLastMessageFromMe = lastMsg?.senderId == currentUserId,
        isLastMessageSeen = lastMsg?.status == "seen",
        isTyping = isTyping,
        unreadCount = unreadCount,
        onClick = onClick
    )
}

@Composable
fun formatTimestampShort(timestamp: Timestamp): String {
    val locale = Locale.getDefault()
    val date = timestamp.toDate()
    val nowMs = System.currentTimeMillis()
    val diff = (nowMs - date.time).coerceAtLeast(0L)

    val msgCal = Calendar.getInstance().apply { time = date }
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val yesterdayCal = Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(Calendar.DAY_OF_YEAR, -1)
    }

    val sameDay = msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
        msgCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
    val isYesterday = msgCal.get(Calendar.YEAR) == yesterdayCal.get(Calendar.YEAR) &&
        msgCal.get(Calendar.DAY_OF_YEAR) == yesterdayCal.get(Calendar.DAY_OF_YEAR)
    val sameYear = msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)

    return when {
        diff < 60_000L -> stringResource(R.string.time_now)
        diff < 3_600_000L -> stringResource(R.string.time_minutes_short, (diff / 60_000L).toInt())
        sameDay -> stringResource(R.string.time_hours_short, (diff / 3_600_000L).toInt().coerceAtLeast(1))
        isYesterday -> stringResource(R.string.time_yesterday)
        sameYear -> remember(date.time, locale) {
            SimpleDateFormat("MMM d", locale).format(date)
        }
        else -> remember(date.time, locale) {
            SimpleDateFormat("MMM d, yyyy", locale).format(date)
        }
    }
}
