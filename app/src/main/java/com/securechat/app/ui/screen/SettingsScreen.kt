package com.securechat.app.ui.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SettingsSuggest
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.securechat.app.BuildConfig
import com.securechat.app.R
import com.securechat.app.data.model.UserProfile
import com.securechat.app.data.repository.ChatRepository
import com.securechat.app.service.CallService
import com.securechat.app.ui.components.UserAvatarWithPresence
import com.securechat.app.ui.theme.LocalThemeController
import com.securechat.app.ui.theme.ThemeSelection
import com.securechat.app.update.AppUpdater
import com.securechat.app.update.Update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBackClick: () -> Unit,
    onLogoutClick: () -> Unit,
    showBackButton: Boolean = true,
    bottomContentPadding: Dp = 0.dp
) {
    val repository = remember { ChatRepository.instance }
    val scope = rememberCoroutineScope()
    val currentUser = repository.getCurrentUser()
    var userProfile by remember(currentUser?.uid) {
        mutableStateOf(currentUser?.uid?.let { repository.getCachedUserProfile(it) })
    }
    var recoveryCode by remember(currentUser?.uid) { mutableStateOf<String?>(null) }
    var needsRecoveryRestore by remember(currentUser?.uid) {
        mutableStateOf(repository.needsKeyRecoveryRestore())
    }
    var showRecoveryDialog by rememberSaveable { mutableStateOf(false) }
    var forceRestoreMode by rememberSaveable { mutableStateOf(false) }
    var showRotateConfirmDialog by rememberSaveable { mutableStateOf(false) }
    var recoveryRestoreInput by rememberSaveable { mutableStateOf("") }
    var recoveryError by remember { mutableStateOf<String?>(null) }
    var isRecoveryBusy by remember { mutableStateOf(false) }
    var showTurnRelayDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutDialog by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val backupSyncError by repository.observeBackupSyncError().collectAsState()

    var savedRelayConfig by remember { mutableStateOf(CallService.loadIceRelayConfig(context)) }
    var turnUrlInput by rememberSaveable { mutableStateOf(savedRelayConfig.turnUrl) }
    var turnUsernameInput by rememberSaveable { mutableStateOf(savedRelayConfig.turnUsername) }
    var turnPasswordInput by rememberSaveable { mutableStateOf(savedRelayConfig.turnPassword) }
    var turnRelayError by remember { mutableStateOf<String?>(null) }
    var isIgnoringBatteryOpt by remember {
        mutableStateOf(isAppIgnoringBatteryOptimizations(context))
    }
    val availableUpdate by AppUpdater.availableUpdate.collectAsState()
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateStatusChecked by remember { mutableStateOf(false) }
    var updateCheckFailed by remember { mutableStateOf(false) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                isIgnoringBatteryOpt = isAppIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val themeController = LocalThemeController.current
    val copiedMsg = stringResource(R.string.recovery_copied_snackbar)
    val rotatedMsg = stringResource(R.string.recovery_rotated_snackbar)
    val restoredMsg = stringResource(R.string.recovery_restored_snackbar)
    val invalidRecoveryMsg = stringResource(R.string.recovery_error_invalid)
    val noBackupMsg = stringResource(R.string.recovery_error_no_backup)
    val permissionBackupMsg = stringResource(R.string.recovery_error_permission)
    val turnSavedMsg = stringResource(R.string.call_config_saved)
    val turnInvalidMsg = stringResource(R.string.call_config_invalid)

    LaunchedEffect(currentUser?.uid) {
        currentUser?.uid?.let { uid ->
            recoveryCode = repository.getLocalRecoveryCode()
            needsRecoveryRestore = repository.needsKeyRecoveryRestore()
            repository.getUserProfile(uid).collect {
                userProfile = it
                recoveryCode = repository.getLocalRecoveryCode()
                needsRecoveryRestore = repository.needsKeyRecoveryRestore()
            }
        }
    }

    val displayName = userProfile?.displayName?.ifBlank { null }
        ?: currentUser?.displayName
        ?: stringResource(R.string.label_user_fallback)
    val email = userProfile?.email?.ifBlank { null } ?: currentUser?.email ?: ""
    val showOnline = userProfile?.showOnlineStatus ?: true

    SettingsScreenContent(
        displayName = displayName,
        email = email,
        photoUrl = userProfile?.photoURL?.ifBlank { null } ?: currentUser?.photoUrl?.toString(),
        showOnline = showOnline,
        themeSelection = themeController.selection,
        onThemeSelect = themeController.onSelect,
        onToggleOnlineStatus = { show ->
            scope.launch {
                repository.updateShowOnlineStatus(show)
            }
        },
        recoveryCode = recoveryCode,
        needsRecoveryRestore = needsRecoveryRestore,
        backupSyncError = backupSyncError,
        showRecoveryDialog = showRecoveryDialog,
        onShowRecoveryDialogChange = { show ->
            recoveryError = null
            if (!show) forceRestoreMode = false
            showRecoveryDialog = show
        },
        forceRestoreMode = forceRestoreMode,
        onForceRestoreModeChange = {
            recoveryError = null
            forceRestoreMode = it
        },
        showRotateConfirmDialog = showRotateConfirmDialog,
        onShowRotateConfirmDialogChange = { showRotateConfirmDialog = it },
        recoveryRestoreInput = recoveryRestoreInput,
        onRecoveryRestoreInputChange = {
            recoveryRestoreInput = it
            recoveryError = null
        },
        recoveryError = recoveryError,
        isRecoveryBusy = isRecoveryBusy,
        onCopyRecoveryCode = { code ->
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Recovery code", code)))
                snackbarHostState.showSnackbar(copiedMsg)
            }
        },
        onRestoreWithRecoveryCode = {
            scope.launch {
                isRecoveryBusy = true
                val result = repository.restoreIdentityWithRecoveryCode(recoveryRestoreInput)
                isRecoveryBusy = false
                if (result.isSuccess) {
                    recoveryCode = repository.getLocalRecoveryCode()
                    needsRecoveryRestore = repository.needsKeyRecoveryRestore()
                    recoveryRestoreInput = ""
                    recoveryError = null
                    forceRestoreMode = false
                    showRecoveryDialog = false
                    snackbarHostState.showSnackbar(restoredMsg)
                } else {
                    val err = result.exceptionOrNull()
                    recoveryError = when (err) {
                        is ChatRepository.BackupPermissionDeniedException -> permissionBackupMsg
                        is ChatRepository.NoRecoveryBackupFoundException -> noBackupMsg
                        else -> invalidRecoveryMsg
                    }
                }
            }
        },
        onRotateKeysConfirm = {
            scope.launch {
                isRecoveryBusy = true
                val result = repository.rotateIdentityKeys()
                isRecoveryBusy = false
                showRotateConfirmDialog = false
                result.onSuccess { newCode ->
                    recoveryCode = newCode
                    needsRecoveryRestore = false
                    forceRestoreMode = false
                    recoveryError = null
                    showRecoveryDialog = true
                    snackbarHostState.showSnackbar(rotatedMsg)
                }.onFailure { err ->
                    val message = if (err is ChatRepository.BackupPermissionDeniedException) {
                        permissionBackupMsg
                    } else {
                        err.message ?: permissionBackupMsg
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        },
        hasCustomTurnRelay = savedRelayConfig.turnUrl.isNotBlank(),
        hasBuiltInTurnRelay = CallService.defaultBuiltInTurnConfig().turnUrl.isNotBlank(),
        turnRelayHostSummary = savedRelayConfig.turnUrl,
        showTurnRelayDialog = showTurnRelayDialog,
        onShowTurnRelayDialogChange = {
            turnRelayError = null
            showTurnRelayDialog = it
        },
        turnUrlInput = turnUrlInput,
        onTurnUrlChange = {
            turnUrlInput = it
            turnRelayError = null
        },
        turnUsernameInput = turnUsernameInput,
        onTurnUsernameChange = { turnUsernameInput = it },
        turnPasswordInput = turnPasswordInput,
        onTurnPasswordChange = { turnPasswordInput = it },
        turnRelayError = turnRelayError,
        onSaveTurnRelayConfig = {
            val cleanUrl = turnUrlInput.trim()
            if (!CallService.isValidRelayInput(cleanUrl)) {
                turnRelayError = turnInvalidMsg
            } else {
                val updated = CallService.IceRelayConfig(
                    turnUrl = cleanUrl,
                    turnUsername = turnUsernameInput.trim(),
                    turnPassword = turnPasswordInput
                )
                CallService.saveIceRelayConfig(context, updated)
                savedRelayConfig = updated
                showTurnRelayDialog = false
                scope.launch { snackbarHostState.showSnackbar(turnSavedMsg) }
            }
        },
        isIgnoringBatteryOptimizations = isIgnoringBatteryOpt,
        onRequestIgnoreBatteryOptimizations = {
            openBatteryOptimizationSettings(context)
        },
        availableUpdate = availableUpdate,
        isCheckingUpdate = isCheckingUpdate,
        updateStatusChecked = updateStatusChecked,
        updateCheckFailed = updateCheckFailed,
        onCheckForUpdatesClick = {
            val existing = availableUpdate
            if (existing != null) {
                AppUpdater.showPrompt()
            } else if (!isCheckingUpdate) {
                isCheckingUpdate = true
                updateCheckFailed = false
                scope.launch {
                    try {
                        val found = AppUpdater.check(context, openPromptIfFound = true)
                        updateStatusChecked = true
                        if (found == null) {
                            updateCheckFailed = false
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        updateCheckFailed = true
                    } finally {
                        isCheckingUpdate = false
                    }
                }
            }
        },
        snackbarHostState = snackbarHostState,
        showBackButton = showBackButton,
        bottomContentPadding = bottomContentPadding,
        showLogoutDialog = showLogoutDialog,
        onShowLogoutDialogChange = { showLogoutDialog = it },
        onBackClick = onBackClick,
        onLogoutConfirm = onLogoutClick
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreenContent(
    displayName: String,
    email: String,
    photoUrl: String?,
    showOnline: Boolean,
    themeSelection: ThemeSelection,
    onThemeSelect: (ThemeSelection) -> Unit,
    onToggleOnlineStatus: (Boolean) -> Unit,
    recoveryCode: String? = null,
    needsRecoveryRestore: Boolean = false,
    backupSyncError: String? = null,
    showRecoveryDialog: Boolean = false,
    onShowRecoveryDialogChange: (Boolean) -> Unit = {},
    forceRestoreMode: Boolean = false,
    onForceRestoreModeChange: (Boolean) -> Unit = {},
    showRotateConfirmDialog: Boolean = false,
    onShowRotateConfirmDialogChange: (Boolean) -> Unit = {},
    recoveryRestoreInput: String = "",
    onRecoveryRestoreInputChange: (String) -> Unit = {},
    recoveryError: String? = null,
    isRecoveryBusy: Boolean = false,
    onCopyRecoveryCode: (String) -> Unit = {},
    onRestoreWithRecoveryCode: () -> Unit = {},
    onRotateKeysConfirm: () -> Unit = {},
    hasCustomTurnRelay: Boolean = false,
    hasBuiltInTurnRelay: Boolean = false,
    turnRelayHostSummary: String = "",
    showTurnRelayDialog: Boolean = false,
    onShowTurnRelayDialogChange: (Boolean) -> Unit = {},
    turnUrlInput: String = "",
    onTurnUrlChange: (String) -> Unit = {},
    turnUsernameInput: String = "",
    onTurnUsernameChange: (String) -> Unit = {},
    turnPasswordInput: String = "",
    onTurnPasswordChange: (String) -> Unit = {},
    turnRelayError: String? = null,
    onSaveTurnRelayConfig: () -> Unit = {},
    isIgnoringBatteryOptimizations: Boolean = false,
    onRequestIgnoreBatteryOptimizations: () -> Unit = {},
    availableUpdate: Update? = null,
    isCheckingUpdate: Boolean = false,
    updateStatusChecked: Boolean = false,
    updateCheckFailed: Boolean = false,
    onCheckForUpdatesClick: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    showBackButton: Boolean = true,
    bottomContentPadding: Dp = 0.dp,
    showLogoutDialog: Boolean,
    onShowLogoutDialogChange: (Boolean) -> Unit,
    onBackClick: () -> Unit,
    onLogoutConfirm: () -> Unit
) {
    val inRestoreMode = forceRestoreMode || needsRecoveryRestore || recoveryCode.isNullOrBlank()
    if (showRecoveryDialog) {
        AlertDialog(
            onDismissRequest = { if (!isRecoveryBusy) onShowRecoveryDialogChange(false) },
            title = {
                Text(
                    text = stringResource(
                        if (inRestoreMode) {
                            R.string.recovery_dialog_restore_title
                        } else {
                            R.string.recovery_dialog_view_title
                        }
                    ),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                if (inRestoreMode) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = stringResource(R.string.recovery_dialog_restore_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = recoveryRestoreInput,
                            onValueChange = onRecoveryRestoreInputChange,
                            enabled = !isRecoveryBusy,
                            label = { Text(stringResource(R.string.recovery_input_label)) },
                            placeholder = { Text(stringResource(R.string.recovery_input_placeholder)) },
                            isError = recoveryError != null,
                            supportingText = recoveryError?.let { err -> { Text(err) } },
                            singleLine = false,
                            maxLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(
                            onClick = {
                                onShowRecoveryDialogChange(false)
                                onShowRotateConfirmDialogChange(true)
                            },
                            enabled = !isRecoveryBusy,
                            modifier = Modifier.sizeIn(minHeight = 48.dp)
                        ) {
                            Text(stringResource(R.string.recovery_action_reset_new))
                        }
                    }
                } else {
                    val activeCode = recoveryCode.orEmpty()
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = stringResource(R.string.recovery_dialog_view_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Text(
                                text = activeCode,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            )
                        }
                        TextButton(
                            onClick = {
                                onShowRecoveryDialogChange(false)
                                onShowRotateConfirmDialogChange(true)
                            },
                            enabled = !isRecoveryBusy,
                            modifier = Modifier.sizeIn(minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.recovery_action_rotate))
                        }
                        TextButton(
                            onClick = { onForceRestoreModeChange(true) },
                            enabled = !isRecoveryBusy,
                            modifier = Modifier.sizeIn(minHeight = 48.dp)
                        ) {
                            Text(stringResource(R.string.recovery_action_switch_restore))
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onShowRecoveryDialogChange(false) },
                    enabled = !isRecoveryBusy,
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.action_close))
                }
            },
            confirmButton = {
                if (inRestoreMode) {
                    Button(
                        onClick = onRestoreWithRecoveryCode,
                        enabled = !isRecoveryBusy && recoveryRestoreInput.isNotBlank(),
                        modifier = Modifier.sizeIn(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.recovery_action_restore))
                    }
                } else {
                    val activeCode = recoveryCode.orEmpty()
                    Button(
                        onClick = { onCopyRecoveryCode(activeCode) },
                        modifier = Modifier.sizeIn(minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.recovery_action_copy))
                    }
                }
            }
        )
    }

    if (showTurnRelayDialog) {
        AlertDialog(
            onDismissRequest = { onShowTurnRelayDialogChange(false) },
            title = {
                Text(
                    text = stringResource(R.string.call_config_dialog_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.call_config_dialog_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = turnUrlInput,
                        onValueChange = onTurnUrlChange,
                        label = { Text(stringResource(R.string.call_config_turn_url_label)) },
                        isError = turnRelayError != null,
                        supportingText = turnRelayError?.let { err -> { Text(err) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = turnUsernameInput,
                        onValueChange = onTurnUsernameChange,
                        label = { Text(stringResource(R.string.call_config_turn_user_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = turnPasswordInput,
                        onValueChange = onTurnPasswordChange,
                        label = { Text(stringResource(R.string.call_config_turn_pass_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onShowTurnRelayDialogChange(false) },
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = onSaveTurnRelayConfig,
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.call_config_save))
                }
            }
        )
    }

    if (showRotateConfirmDialog) {
        AlertDialog(
            onDismissRequest = { if (!isRecoveryBusy) onShowRotateConfirmDialogChange(false) },
            title = {
                Text(
                    text = stringResource(R.string.recovery_rotate_confirm_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.recovery_rotate_confirm_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { onShowRotateConfirmDialogChange(false) },
                    enabled = !isRecoveryBusy,
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = onRotateKeysConfirm,
                    enabled = !isRecoveryBusy,
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.recovery_rotate_action))
                }
            }
        )
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { onShowLogoutDialogChange(false) },
            title = {
                Text(
                    text = stringResource(R.string.logout_confirm_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.logout_confirm_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { onShowLogoutDialogChange(false) },
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onShowLogoutDialogChange(false)
                        onLogoutConfirm()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.sizeIn(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.logout_confirm_action))
                }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column {
                    TopAppBar(
                        title = {
                            Text(
                                text = stringResource(R.string.settings_title),
                                style = MaterialTheme.typography.titleLarge
                            )
                        },
                        navigationIcon = {
                            if (showBackButton) {
                                IconButton(
                                    onClick = onBackClick,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(R.string.action_back)
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .consumeWindowInsets(innerPadding)
                    .padding(
                        top = innerPadding.calculateTopPadding(),
                        bottom = innerPadding.calculateBottomPadding() + bottomContentPadding
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 24.dp,
                        bottom = 24.dp
                    ),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                UserAvatarWithPresence(
                    photoUrl = photoUrl,
                    email = email,
                    displayName = displayName,
                    isOnline = false,
                    size = 96.dp,
                    showPresenceDot = false,
                    contentDescriptionText = stringResource(R.string.cd_user_avatar, displayName)
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = displayName,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )
                if (email.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = email,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(28.dp))

                SettingsSectionTitle(stringResource(R.string.settings_section_appearance))
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .padding(8.dp)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemeOption(
                            label = stringResource(R.string.settings_theme_light),
                            icon = Icons.Outlined.LightMode,
                            isSelected = themeSelection == ThemeSelection.LIGHT
                        ) {
                            onThemeSelect(ThemeSelection.LIGHT)
                        }
                        ThemeOption(
                            label = stringResource(R.string.settings_theme_dark),
                            icon = Icons.Outlined.DarkMode,
                            isSelected = themeSelection == ThemeSelection.DARK
                        ) {
                            onThemeSelect(ThemeSelection.DARK)
                        }
                        ThemeOption(
                            label = stringResource(R.string.settings_theme_auto),
                            icon = Icons.Outlined.SettingsSuggest,
                            isSelected = themeSelection == ThemeSelection.AUTO
                        ) {
                            onThemeSelect(ThemeSelection.AUTO)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                SettingsSectionTitle(stringResource(R.string.settings_section_privacy))
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 64.dp)
                            .toggleable(
                                value = showOnline,
                                role = Role.Switch,
                                onValueChange = onToggleOnlineStatus
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsRowIcon(
                            icon = if (showOnline) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_online_status_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.settings_online_status_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = showOnline,
                            onCheckedChange = null
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                SettingsSectionTitle(stringResource(R.string.settings_section_key_backup))
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 64.dp)
                            .clickable(role = Role.Button) { onShowRecoveryDialogChange(true) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsRowIcon(
                            icon = Icons.Outlined.Key,
                            containerColor = if (needsRecoveryRestore || backupSyncError != null) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            contentColor = if (needsRecoveryRestore || backupSyncError != null) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_recovery_code_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(
                                    when {
                                        needsRecoveryRestore -> R.string.settings_recovery_code_subtitle_restore
                                        backupSyncError != null -> R.string.settings_backup_permission_warning
                                        else -> R.string.settings_recovery_code_subtitle_ready
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (needsRecoveryRestore || backupSyncError != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
                SettingsSectionTitle(stringResource(R.string.settings_section_calling))
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 64.dp)
                            .clickable(role = Role.Button) { onShowTurnRelayDialogChange(true) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsRowIcon(
                            icon = Icons.Outlined.Call,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_call_config_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = when {
                                    hasCustomTurnRelay && turnRelayHostSummary.isNotBlank() -> {
                                        stringResource(R.string.settings_call_config_ready, turnRelayHostSummary)
                                    }
                                    hasBuiltInTurnRelay -> {
                                        stringResource(R.string.settings_call_config_builtin)
                                    }
                                    else -> {
                                        stringResource(R.string.settings_call_config_missing)
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 64.dp)
                            .clickable(role = Role.Button) { onRequestIgnoreBatteryOptimizations() }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsRowIcon(
                            icon = Icons.Outlined.BatteryChargingFull,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_battery_opt_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(
                                    if (isIgnoringBatteryOptimizations) {
                                        R.string.settings_battery_opt_unrestricted
                                    } else {
                                        R.string.settings_battery_opt_restricted
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                SettingsSectionTitle(stringResource(R.string.settings_section_updates))
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 64.dp)
                            .clickable(role = Role.Button, onClick = onCheckForUpdatesClick)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsRowIcon(
                            icon = Icons.Outlined.SystemUpdate,
                            containerColor = if (availableUpdate != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            contentColor = if (availableUpdate != null) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_update_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = when {
                                    isCheckingUpdate -> stringResource(R.string.settings_update_checking)
                                    availableUpdate != null -> stringResource(
                                        R.string.settings_update_available,
                                        availableUpdate.name
                                    )
                                    updateCheckFailed -> stringResource(R.string.settings_update_check_failed)
                                    updateStatusChecked -> stringResource(
                                        R.string.settings_update_uptodate,
                                        BuildConfig.VERSION_NAME
                                    )
                                    else -> stringResource(
                                        R.string.settings_update_current,
                                        BuildConfig.VERSION_NAME,
                                        BuildConfig.VERSION_CODE
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    availableUpdate != null -> MaterialTheme.colorScheme.primary
                                    updateCheckFailed -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        if (isCheckingUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else if (availableUpdate != null) {
                            FilledTonalButton(
                                onClick = onCheckForUpdatesClick,
                                modifier = Modifier.sizeIn(minHeight = 40.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(stringResource(R.string.update_action_download_install))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                SettingsSectionTitle(stringResource(R.string.settings_section_account))
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 56.dp)
                            .clickable(role = Role.Button) { onShowLogoutDialogChange(true) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsRowIcon(
                            icon = Icons.AutoMirrored.Filled.Logout,
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = stringResource(R.string.settings_log_out),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.settings_emoji_attribution),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun SettingsRowIcon(
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        modifier = Modifier.size(40.dp),
        shape = RoundedCornerShape(12.dp),
        color = containerColor
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, bottom = 8.dp)
    )
}

@Composable
fun RowScope.ThemeOption(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = tween(200),
        label = "theme_option_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(200),
        label = "theme_option_fg"
    )
    Surface(
        onClick = onClick,
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 64.dp)
            .semantics { selected = isSelected },
        shape = MaterialTheme.shapes.small,
        color = containerColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center
            )
        }
    }
}

private fun isAppIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openBatteryOptimizationSettings(context: Context) {
    val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(directIntent) }.onFailure {
        val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(fallbackIntent) }
    }
}
