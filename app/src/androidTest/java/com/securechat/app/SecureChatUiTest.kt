package com.securechat.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.Timestamp
import com.securechat.app.data.model.Message
import com.securechat.app.data.model.UserProfile
import com.securechat.app.ui.screen.ChatWindowContent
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
        composeRule.onNodeWithText("Typing…").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Send message").performClick()
        composeRule.onNodeWithContentDescription("End-to-end encrypted").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Message image").assertIsDisplayed().performClick()
        composeRule.onNodeWithContentDescription("Fullscreen message image").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close").performClick()

        tempFile.delete()
    }

    @Test
    fun settingsHidesEncryptionUiAndShowsLogoutConfirmation() {
        composeRule.setContent {
            SecureChatTheme(forcedSelection = ThemeSelection.LIGHT) {
                var theme by remember { mutableStateOf(ThemeSelection.LIGHT) }
                var showLogout by remember { mutableStateOf(false) }
                SettingsScreenContent(
                    displayName = "Alice",
                    email = "alice@example.com",
                    photoUrl = null,
                    showOnline = true,
                    themeSelection = theme,
                    onThemeSelect = { theme = it },
                    onToggleOnlineStatus = {},
                    showLogoutDialog = showLogout,
                    onShowLogoutDialogChange = { showLogout = it },
                    onBackClick = {},
                    onLogoutConfirm = {}
                )
            }
        }

        composeRule.onNodeWithText("End-to-End Encryption").assertDoesNotExist()
        composeRule.onNodeWithText("Log out").performClick()
        composeRule.onNodeWithText("Log out of SecureChat?").assertIsDisplayed()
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
}
