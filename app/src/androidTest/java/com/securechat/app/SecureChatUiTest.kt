package com.securechat.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.Timestamp
import com.securechat.app.data.model.CallRecord
import com.securechat.app.data.model.Message
import com.securechat.app.data.model.MessageReaction
import com.securechat.app.data.model.UserProfile
import com.securechat.app.service.CallService
import com.securechat.app.ui.screen.CallOverlayContent
import com.securechat.app.ui.screen.CallsScreenContent
import com.securechat.app.ui.screen.ChatWindowContent
import com.securechat.app.ui.screen.HomeScreenScaffold
import com.securechat.app.ui.screen.HomeTab
import com.securechat.app.ui.screen.SettingsScreenContent
import com.securechat.app.ui.screen.UserListItem
import com.securechat.app.ui.theme.SecureChatTheme
import com.securechat.app.ui.theme.ThemeSelection
import com.securechat.app.util.ImageUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.Date

@RunWith(AndroidJUnit4::class)
class SecureChatUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sendTextAndEmojiProducesSingleBubbleWithoutDuplicatesAndDoubleTapGuard() {
        var sendCount = 0
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var text by remember { mutableStateOf("") }
                var messages by remember { mutableStateOf<List<Message>>(emptyList()) }
                var showEmoji by remember { mutableStateOf(false) }
                val snackbarHostState = remember { SnackbarHostState() }

                ChatWindowContent(
                    chatId = "chat_test",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = UserProfile(
                        uid = "uid_bob",
                        displayName = "Bob",
                        status = "online",
                        showOnlineStatus = true
                    ),
                    isOtherTyping = false,
                    messages = messages,
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = text,
                    onTextChange = { text = it },
                    selectedImageModel = null,
                    onRemoveImage = {},
                    showEmojiPicker = showEmoji,
                    onShowEmojiPickerChange = { showEmoji = it },
                    viewingImage = null,
                    onViewingImageChange = {},
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onPickImageClick = {},
                    onSendMessage = {
                        val trimmed = text.trim()
                        if (trimmed.isNotEmpty()) {
                            sendCount++
                            text = ""
                            showEmoji = false
                            messages = messages + Message(
                                id = "msg_$sendCount",
                                text = trimmed,
                                senderId = "uid_alice",
                                timestamp = Timestamp(Date()),
                                status = "sent"
                            )
                        }
                    },
                    onRetryFailedMessage = {}
                )
            }
        }

        composeRule.onNodeWithContentDescription("Toggle emoji panel").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithText("😀").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("😀").performClick()
        composeRule.onNodeWithContentDescription("Send message").performClick()
        composeRule.onNodeWithContentDescription("Send message").performClick()

        composeRule.onAllNodesWithText("😀").assertCountEquals(1)
        assertEquals(1, sendCount)
    }

    @Test
    fun pressingOrLongPressingMessageHasNoCopyAction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeRule.runOnUiThread {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "UNCHANGED_CLIP"))
        }

        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                val snackbarHostState = remember { SnackbarHostState() }
                ChatWindowContent(
                    chatId = "chat_no_press",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = UserProfile(uid = "uid_bob", displayName = "Bob", status = "online"),
                    isOtherTyping = false,
                    messages = listOf(
                        Message(
                            id = "msg_no_copy_1",
                            text = "Plain bubble text",
                            senderId = "uid_bob",
                            timestamp = Timestamp(Date()),
                            status = "seen"
                        )
                    ),
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = "",
                    onTextChange = {},
                    selectedImageModel = null,
                    onRemoveImage = {},
                    showEmojiPicker = false,
                    onShowEmojiPickerChange = {},
                    viewingImage = null,
                    onViewingImageChange = {},
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onPickImageClick = {},
                    onSendMessage = {},
                    onRetryFailedMessage = {}
                )
            }
        }

        composeRule.onNodeWithText("Plain bubble text").performClick()
        composeRule.onNodeWithText("Plain bubble text").performTouchInput { longClick() }
        composeRule.onNodeWithText("Message copied").assertDoesNotExist()

        composeRule.runOnIdle {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            assertEquals("UNCHANGED_CLIP", clipText)
        }
    }

    @Test
    fun typingIndicatorImageSendAndViewerWorkWithNoVisibleEncryptionUi() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tempFile = File(context.cacheDir, "ui_test_photo.jpg")
        val bmp = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.BLUE)
        FileOutputStream(tempFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()

        val compressedBase64 = runBlocking {
            ImageUtils.compressImageToBase64(context, Uri.fromFile(tempFile))
        }
        assertNotNull(compressedBase64)
        assertTrue(compressedBase64!!.startsWith("data:image/jpeg;base64,"))

        val typingState = mutableStateOf(false)

        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.DARK) {
                var selectedImage by remember { mutableStateOf<String?>(compressedBase64) }
                var messages by remember { mutableStateOf<List<Message>>(emptyList()) }
                var viewingImage by remember { mutableStateOf<String?>(null) }
                val snackbarHostState = remember { SnackbarHostState() }

                ChatWindowContent(
                    chatId = "chat_sync",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = UserProfile(uid = "uid_bob", displayName = "Bob", status = "online"),
                    isOtherTyping = typingState.value,
                    messages = messages,
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = "",
                    onTextChange = {},
                    selectedImageModel = selectedImage,
                    onRemoveImage = { selectedImage = null },
                    showEmojiPicker = false,
                    onShowEmojiPickerChange = {},
                    viewingImage = viewingImage,
                    onViewingImageChange = { viewingImage = it },
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onPickImageClick = {},
                    onSendMessage = {
                        val img = selectedImage
                        if (img != null) {
                            selectedImage = null
                            messages = messages + Message(
                                id = "img_msg_1",
                                text = "",
                                senderId = "uid_alice",
                                timestamp = Timestamp(Date()),
                                status = "sent",
                                imageUrl = img
                            )
                        }
                    },
                    onRetryFailedMessage = {}
                )
            }
        }

        composeRule.onNodeWithText("Image attached").assertIsDisplayed()
        composeRule.onNodeWithText("Online").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Verify safety number").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("End-to-end encrypted").assertDoesNotExist()

        composeRule.runOnUiThread { typingState.value = true }
        composeRule.onNodeWithText("Typing").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Send message").performClick()
        composeRule.onNodeWithContentDescription("End-to-end encrypted").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Message image").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithContentDescription("Fullscreen message image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Fullscreen message image").assertIsDisplayed()
        // Message composer bar must be hidden while previewing an image
        composeRule.onNodeWithContentDescription("Send message").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.onNodeWithContentDescription("Send message").assertIsDisplayed()

        tempFile.delete()
    }

    @Test
    fun settingsShowsRecoveryCodeDialogHidesE2eeClaimAndShowsLogoutConfirmation() {
        val sampleRecoveryCode = "A1B2-C3D4-E5F6-G7H8-J9K0-M1N2-P3Q4-R5S6"
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var theme by remember { mutableStateOf(ThemeSelection.LIGHT) }
                var showLogout by remember { mutableStateOf(false) }
                var showRecovery by remember { mutableStateOf(false) }
                SettingsScreenContent(
                    displayName = "Alice",
                    email = "alice@example.com",
                    photoUrl = null,
                    showOnline = true,
                    themeSelection = theme,
                    onThemeSelect = { theme = it },
                    onToggleOnlineStatus = {},
                    recoveryCode = sampleRecoveryCode,
                    needsRecoveryRestore = false,
                    showRecoveryDialog = showRecovery,
                    onShowRecoveryDialogChange = { showRecovery = it },
                    showLogoutDialog = showLogout,
                    onShowLogoutDialogChange = { showLogout = it },
                    onBackClick = {},
                    onLogoutConfirm = {}
                )
            }
        }

        composeRule.onNodeWithText("End-to-End Encryption").assertDoesNotExist()
        composeRule.onNodeWithText("End-to-end encrypted").assertDoesNotExist()
        composeRule.onNodeWithText("Recovery code").performScrollTo().performClick()
        composeRule.onNodeWithText("Your recovery code").assertIsDisplayed()
        composeRule.onNodeWithText(sampleRecoveryCode).assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        composeRule.onNodeWithText("Log out").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            runCatching {
                composeRule.onNodeWithText("Log out of SecureChat?").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Log out of SecureChat?").assertIsDisplayed()
    }

    @Test
    fun settingsShowsRecoveryRestorePromptWhenBackupRestoreIsNeeded() {
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var showRecovery by remember { mutableStateOf(false) }
                var input by remember { mutableStateOf("") }
                SettingsScreenContent(
                    displayName = "Alice",
                    email = "alice@example.com",
                    photoUrl = null,
                    showOnline = true,
                    themeSelection = ThemeSelection.LIGHT,
                    onThemeSelect = {},
                    onToggleOnlineStatus = {},
                    recoveryCode = null,
                    needsRecoveryRestore = true,
                    showRecoveryDialog = showRecovery,
                    onShowRecoveryDialogChange = { showRecovery = it },
                    recoveryRestoreInput = input,
                    onRecoveryRestoreInputChange = { input = it },
                    showLogoutDialog = false,
                    onShowLogoutDialogChange = {},
                    onBackClick = {},
                    onLogoutConfirm = {}
                )
            }
        }

        composeRule.onNodeWithText("Action needed: enter your recovery code to restore keys").assertIsDisplayed()
        composeRule.onNodeWithText("Recovery code").performClick()
        composeRule.onNodeWithText("Restore key backup").assertIsDisplayed()
    }

    @Test
    fun invisibleModeHidesPeerPresenceAndVisibleModeShowsLastSeenInChat() {
        val viewerShowOnline = mutableStateOf(false)
        val fiveMinsAgo = Timestamp(Date(System.currentTimeMillis() - 5 * 60_000L))
        val peerState = mutableStateOf(
            UserProfile(
                uid = "uid_bob",
                displayName = "Bob",
                email = "bob@example.com",
                status = "online",
                showOnlineStatus = true,
                lastSeen = Timestamp(Date())
            )
        )

        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                val snackbarHostState = remember { SnackbarHostState() }
                ChatWindowContent(
                    chatId = "chat_presence",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = peerState.value,
                    isOtherTyping = false,
                    viewerShowOnline = viewerShowOnline.value,
                    messages = emptyList(),
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = "",
                    onTextChange = {},
                    selectedImageModel = null,
                    onRemoveImage = {},
                    showEmojiPicker = false,
                    onShowEmojiPickerChange = {},
                    viewingImage = null,
                    onViewingImageChange = {},
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onPickImageClick = {},
                    onSendMessage = {},
                    onRetryFailedMessage = {}
                )
            }
        }

        // Invisible mode: hides peer Online status and shows empty chat card
        composeRule.onNodeWithText("Online").assertDoesNotExist()
        composeRule.onNodeWithText("Say hello").assertIsDisplayed()

        // Visible mode: reveals peer Online, and when peer goes offline reveals relative Last seen time
        composeRule.runOnUiThread { viewerShowOnline.value = true }
        composeRule.onNodeWithText("Online").assertIsDisplayed()

        composeRule.runOnUiThread {
            peerState.value = peerState.value.copy(status = "offline", lastSeen = fiveMinsAgo)
        }
        composeRule.onNodeWithText("Last seen 5 min ago").assertIsDisplayed()
    }

    @Test
    fun searchUserRowShowsOnlyNameAndEmail() {
        val fiveMinsAgo = Timestamp(Date(System.currentTimeMillis() - 5 * 60_000L))
        val peer = UserProfile(
            uid = "uid_carol",
            displayName = "Carol",
            email = "carol@example.com",
            status = "offline",
            showOnlineStatus = true,
            lastSeen = fiveMinsAgo
        )

        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                UserListItem(
                    user = peer,
                    onClick = {}
                )
            }
        }

        composeRule.onNodeWithText("Carol").assertIsDisplayed()
        composeRule.onNodeWithText("carol@example.com").assertIsDisplayed()
        composeRule.onNodeWithText("Last seen 5 min ago", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Online").assertDoesNotExist()
    }

    @Test
    fun longPressOpensSixReactionsAndTogglesReactionOnMessageAndImage() {
        val sampleImage = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var messages by remember {
                    mutableStateOf(
                        listOf(
                            Message(
                                id = "msg_react_1",
                                text = "React to this message",
                                senderId = "uid_bob",
                                timestamp = Timestamp(Date()),
                                status = "seen"
                            ),
                            Message(
                                id = "msg_react_img",
                                text = "",
                                senderId = "uid_bob",
                                timestamp = Timestamp(Date()),
                                status = "seen",
                                imageUrl = sampleImage
                            )
                        )
                    )
                }
                var viewingImage by remember { mutableStateOf<String?>(null) }
                val snackbarHostState = remember { SnackbarHostState() }

                ChatWindowContent(
                    chatId = "chat_reactions",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = UserProfile(uid = "uid_bob", displayName = "Bob", status = "online"),
                    isOtherTyping = false,
                    messages = messages,
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = "",
                    onTextChange = {},
                    selectedImageModel = null,
                    onRemoveImage = {},
                    showEmojiPicker = false,
                    onShowEmojiPickerChange = {},
                    viewingImage = viewingImage,
                    onViewingImageChange = { viewingImage = it },
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onPickImageClick = {},
                    onSendMessage = {},
                    onRetryFailedMessage = {},
                    onToggleReaction = { targetMsg, reaction ->
                        messages = messages.map { m ->
                            if (m.id != targetMsg.id) {
                                m
                            } else {
                                val updated = m.reactions.toMutableMap()
                                if (updated["uid_alice"] == reaction.key) {
                                    updated.remove("uid_alice")
                                } else {
                                    updated["uid_alice"] = reaction.key
                                }
                                m.copy(reactions = updated)
                            }
                        }
                    }
                )
            }
        }

        // Long-press text message -> opens all 6 reactions BELOW the message
        val msgBounds = composeRule.onNodeWithText("React to this message")
            .fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithText("React to this message").performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription("React with Love").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("React with Wow").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("React with Like").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("React with Dislike").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("React with Angry").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("React with Sad").assertIsDisplayed()
        val msgReactionBounds = composeRule.onNodeWithContentDescription("React with Love")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(msgReactionBounds.top >= msgBounds.bottom - 4f)

        composeRule.onNodeWithContentDescription("React with Love").performClick()
        composeRule.onNodeWithContentDescription("Toggle Love reaction").assertIsDisplayed()

        // Touching outside the open reaction bar immediately hides it
        composeRule.onNodeWithText("React to this message").performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription("React with Wow").assertIsDisplayed()
        composeRule.onNodeWithText("React to this message").performClick()
        composeRule.onNodeWithContentDescription("React with Wow").assertDoesNotExist()

        // Long-press image in chat -> opens reactions BELOW the image
        val imgBounds = composeRule.onNodeWithContentDescription("Message image")
            .fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithContentDescription("Message image").performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription("React with Wow").assertIsDisplayed()
        val imgReactionBounds = composeRule.onNodeWithContentDescription("React with Wow")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(imgReactionBounds.top >= imgBounds.bottom - 4f)

        composeRule.onNodeWithContentDescription("React with Wow").performClick()
        composeRule.onNodeWithContentDescription("Toggle Wow reaction").assertIsDisplayed()

        // Tap image to open fullscreen preview -> no message bar and no reactions shown
        composeRule.onNodeWithContentDescription("Message image").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithContentDescription("Fullscreen message image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Fullscreen message image").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Send message").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("React with Wow").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Close").performClick()
    }

    @Test
    fun chatWindowDisplaysAccessibleAudioAndVideoCallButtonsAndTriggersCallbacks() {
        var audioClicks = 0
        var videoClicks = 0
        val peer = UserProfile(
            uid = "uid_bob",
            displayName = "Bob",
            email = "bob@example.com",
            status = "online",
            showOnlineStatus = true
        )

        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                val snackbarHostState = remember { SnackbarHostState() }
                ChatWindowContent(
                    chatId = "chat_calls",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = peer,
                    isOtherTyping = false,
                    messages = emptyList(),
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = "",
                    onTextChange = {},
                    selectedImageModel = null,
                    onRemoveImage = {},
                    showEmojiPicker = false,
                    onShowEmojiPickerChange = {},
                    viewingImage = null,
                    onViewingImageChange = {},
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onAudioCallClick = { audioClicks++ },
                    onVideoCallClick = { videoClicks++ },
                    onPickImageClick = {},
                    onSendMessage = {},
                    onRetryFailedMessage = {}
                )
            }
        }

        val audioNode = composeRule.onNodeWithContentDescription("Audio call")
        val videoNode = composeRule.onNodeWithContentDescription("Video call")
        audioNode.assertIsDisplayed().performClick()
        videoNode.assertIsDisplayed().performClick()
        assertEquals(1, audioClicks)
        assertEquals(1, videoClicks)
    }

    @Test
    fun homeBottomTabsSwitchBetweenChatsCallsAndSettings() {
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var selectedTab by remember { mutableStateOf(HomeTab.CHATS) }
                HomeScreenScaffold(
                    selectedTab = selectedTab,
                    onSelectTab = { selectedTab = it },
                    chatsContent = { Text("Chats body") },
                    callsContent = { Text("Calls body") },
                    settingsContent = { Text("Settings body") }
                )
            }
        }

        composeRule.onNodeWithText("Chats body").assertIsDisplayed()
        composeRule.onNodeWithText("Calls").performClick()
        composeRule.onNodeWithText("Calls body").assertIsDisplayed()
        composeRule.onNodeWithText("Settings").performClick()
        composeRule.onNodeWithText("Settings body").assertIsDisplayed()
    }

    @Test
    fun callsScreenShowsCallHistoryAndRedialButtons() {
        var audioCalls = 0
        var videoCalls = 0
        var newCallClicks = 0
        val record = CallRecord(
            id = "call_1",
            participants = listOf("uid_alice", "uid_bob"),
            callerId = "uid_alice",
            calleeId = "uid_bob",
            type = "video",
            status = "initiated",
            timestamp = Timestamp(Date())
        )
        val peers = mapOf(
            "uid_bob" to UserProfile(uid = "uid_bob", displayName = "Bob", email = "bob@example.com")
        )

        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                CallsScreenContent(
                    currentUserId = "uid_alice",
                    calls = listOf(record),
                    peerProfiles = peers,
                    isLoading = false,
                    hasError = false,
                    onNewCallClick = { newCallClicks++ },
                    onAudioCallClick = { _, _ -> audioCalls++ },
                    onVideoCallClick = { _, _ -> videoCalls++ }
                )
            }
        }

        composeRule.onNodeWithText("Bob").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Audio call").assertIsDisplayed().performClick()
        composeRule.onNodeWithContentDescription("Video call").assertIsDisplayed().performClick()
        composeRule.onNodeWithContentDescription("New call").assertIsDisplayed().performClick()
        assertEquals(1, audioCalls)
        assertEquals(1, videoCalls)
        assertEquals(1, newCallClicks)
    }

    @Test
    fun settingsAllowsSwitchingToRestoreModeAndShowsSyncWarningAndTurnRelaySetup() {
        val sampleRecoveryCode = "A1B2-C3D4-E5F6-G7H8-J9K0-M1N2-P3Q4-R5S6"
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var showRecovery by remember { mutableStateOf(false) }
                var forceRestore by remember { mutableStateOf(false) }
                var showTurnDialog by remember { mutableStateOf(false) }
                SettingsScreenContent(
                    displayName = "Alice",
                    email = "alice@example.com",
                    photoUrl = null,
                    showOnline = true,
                    themeSelection = ThemeSelection.LIGHT,
                    onThemeSelect = {},
                    onToggleOnlineStatus = {},
                    recoveryCode = sampleRecoveryCode,
                    needsRecoveryRestore = false,
                    backupSyncError = "permission_denied",
                    showRecoveryDialog = showRecovery,
                    onShowRecoveryDialogChange = { showRecovery = it },
                    forceRestoreMode = forceRestore,
                    onForceRestoreModeChange = { forceRestore = it },
                    hasCustomTurnRelay = false,
                    showTurnRelayDialog = showTurnDialog,
                    onShowTurnRelayDialogChange = { showTurnDialog = it },
                    showLogoutDialog = false,
                    onShowLogoutDialogChange = {},
                    onBackClick = {},
                    onLogoutConfirm = {}
                )
            }
        }

        composeRule.onNodeWithText("Backup blocked by Firestore rules — publish firestore.rules").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("TURN relay (optional)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Unrestricted background running").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("TURN relay (optional)").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            runCatching {
                composeRule.onNodeWithText("Optional TURN relay").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Optional TURN relay").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("Recovery code").performScrollTo().performClick()
        composeRule.onNodeWithText("Restore using another code").performClick()
        composeRule.onNodeWithText("Restore key backup").assertIsDisplayed()
    }

    @Test
    fun callOverlayDisplaysIncomingAndConnectedControlsCorrectly() {
        var accepted = false
        var declined = false
        var mutedToggled = false
        var cameraToggled = false
        var cameraSwitched = false
        var ended = false

        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.DARK) {
                var state by remember {
                    mutableStateOf(
                        CallService.ActiveCallState(
                            callId = "call_ui_1",
                            peerId = "uid_bob",
                            peerName = "Bob",
                            isVideoCall = true,
                            isOutgoing = false,
                            phase = CallService.CallPhase.RINGING_INCOMING
                        )
                    )
                }
                CallOverlayContent(
                    callState = state,
                    hasRemoteVideo = false,
                    onAccept = {
                        accepted = true
                        state = state.copy(
                            phase = CallService.CallPhase.CONNECTED,
                            connectedAtMillis = System.currentTimeMillis(),
                            isCameraEnabled = true
                        )
                    },
                    onDecline = { declined = true },
                    onEnd = { ended = true },
                    onToggleMute = { mutedToggled = true },
                    onToggleSpeaker = {},
                    onToggleCamera = { cameraToggled = true },
                    onSwitchCamera = { cameraSwitched = true }
                )
            }
        }

        composeRule.onNodeWithText("Bob").assertIsDisplayed()
        composeRule.onNodeWithText("Incoming video call").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Decline").performClick()
        assertTrue(declined)

        composeRule.onNodeWithContentDescription("Accept").performClick()
        assertTrue(accepted)

        composeRule.onNodeWithText("Waiting for peer video…").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Mute microphone").performClick()
        assertTrue(mutedToggled)
        composeRule.onNodeWithContentDescription("Toggle camera").performClick()
        assertTrue(cameraToggled)
        composeRule.onNodeWithContentDescription("Switch camera").performClick()
        assertTrue(cameraSwitched)
        composeRule.onNodeWithContentDescription("End call").performClick()
        assertTrue(ended)
    }

    @Test
    fun swipeToReplyWorksDirectionallyForOwnAndOtherMessages() {
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var text by remember { mutableStateOf("") }
                var replyTarget by remember { mutableStateOf<Message?>(null) }
                var messages by remember {
                    mutableStateOf(
                        listOf(
                            Message(
                                id = "msg_mine",
                                text = "Mine message",
                                senderId = "uid_alice",
                                timestamp = Timestamp(Date(1_700_000_000_000L)),
                                status = "sent"
                            ),
                            Message(
                                id = "msg_other",
                                text = "Bob message",
                                senderId = "uid_bob",
                                timestamp = Timestamp(Date(1_700_000_060_000L)),
                                status = "sent"
                            )
                        )
                    )
                }
                val snackbarHostState = remember { SnackbarHostState() }

                ChatWindowContent(
                    chatId = "chat_reply",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = UserProfile(uid = "uid_bob", displayName = "Bob", status = "online"),
                    isOtherTyping = false,
                    messages = messages,
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = text,
                    onTextChange = { text = it },
                    selectedImageModel = null,
                    onRemoveImage = {},
                    replyTarget = replyTarget,
                    onReplyTargetChange = { replyTarget = it },
                    showEmojiPicker = false,
                    onShowEmojiPickerChange = {},
                    viewingImage = null,
                    onViewingImageChange = {},
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onPickImageClick = {},
                    onSendMessage = {
                        val trimmed = text.trim()
                        val target = replyTarget
                        if (trimmed.isNotEmpty()) {
                            messages = messages + Message(
                                id = "msg_reply_new",
                                text = trimmed,
                                senderId = "uid_alice",
                                timestamp = Timestamp(Date(1_700_000_120_000L)),
                                status = "sent",
                                replyToMessageId = target?.id,
                                replyToSenderId = target?.senderId,
                                replyToText = target?.text
                            )
                            text = ""
                            replyTarget = null
                        }
                    },
                    onRetryFailedMessage = {}
                )
            }
        }

        // Wrong directions must NOT activate reply
        composeRule.onNodeWithText("Mine message").performTouchInput {
            swipeRight(startX = left + 8f, endX = right - 8f)
        }
        composeRule.onAllNodesWithText("Reply to You").assertCountEquals(0)

        composeRule.onNodeWithText("Bob message").performTouchInput {
            swipeLeft(startX = right - 8f, endX = left + 8f)
        }
        composeRule.onAllNodesWithText("Reply to Bob").assertCountEquals(0)

        // Own message swipes right-to-left -> selects reply
        composeRule.onNodeWithText("Mine message").performTouchInput {
            swipeLeft(startX = right - 8f, endX = left - 180f)
        }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithText("Reply to You").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Reply to You").assertIsDisplayed()

        // Cancel reply clears banner
        composeRule.onNodeWithContentDescription("Cancel reply").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithText("Reply to You").fetchSemanticsNodes().isEmpty()
        }

        // Other user message swipes left-to-right -> selects reply and sends quoted reply
        composeRule.onNodeWithText("Bob message").performTouchInput {
            swipeRight(startX = left + 8f, endX = right + 180f)
        }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithText("Reply to Bob").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Message").performTextInput("Thanks Bob")
        composeRule.onNodeWithContentDescription("Send message").performClick()

        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithText("Thanks Bob").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Thanks Bob").assertIsDisplayed()
        composeRule.onAllNodesWithText("Reply to Bob").assertCountEquals(0)
    }

    @Test
    fun doubleTapBubbleTriggersLoveReaction() {
        var reactedKey: String? = null
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var messages by remember {
                    mutableStateOf(
                        listOf(
                            Message(
                                id = "msg_heart_1",
                                text = "Tap twice on me",
                                senderId = "uid_bob",
                                timestamp = Timestamp(Date(1_700_000_000_000L)),
                                status = "sent"
                            )
                        )
                    )
                }
                val snackbarHostState = remember { SnackbarHostState() }

                ChatWindowContent(
                    chatId = "chat_heart",
                    otherUserId = "uid_bob",
                    currentUserId = "uid_alice",
                    otherUser = UserProfile(uid = "uid_bob", displayName = "Bob", status = "online"),
                    isOtherTyping = false,
                    messages = messages,
                    pendingMessages = emptyList(),
                    isLoadingMessages = false,
                    messagesError = false,
                    text = "",
                    onTextChange = {},
                    selectedImageModel = null,
                    onRemoveImage = {},
                    showEmojiPicker = false,
                    onShowEmojiPickerChange = {},
                    viewingImage = null,
                    onViewingImageChange = {},
                    isSending = false,
                    isCompressingImage = false,
                    snackbarHostState = snackbarHostState,
                    onBackClick = {},
                    onRetryLoadMessages = {},
                    onPickImageClick = {},
                    onSendMessage = {},
                    onRetryFailedMessage = {},
                    onToggleReaction = { msg, reaction ->
                        reactedKey = reaction.key
                        messages = messages.map {
                            if (it.id == msg.id) {
                                it.copy(reactions = it.reactions + ("uid_alice" to reaction.key))
                            } else {
                                it
                            }
                        }
                    }
                )
            }
        }

        composeRule.onNodeWithText("Tap twice on me").performTouchInput {
            doubleClick()
        }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithContentDescription("Toggle Love reaction").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(MessageReaction.LOVE.key, reactedKey)
    }
}
