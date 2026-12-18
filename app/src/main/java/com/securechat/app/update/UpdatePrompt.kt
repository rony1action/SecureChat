package com.securechat.app.update

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.securechat.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun UpdatePrompt() {
    val context = LocalContext.current.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val available by AppUpdater.availableUpdate.collectAsState()
    val promptVisible by AppUpdater.promptVisible.collectAsState()

    var busy by remember { mutableStateOf(false) }
    var failedMessage by remember { mutableStateOf<String?>(null) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(0L) }
    var hasInstallPermission by remember { mutableStateOf(AppUpdater.canInstall(context)) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasInstallPermission = AppUpdater.canInstall(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        runCatching { AppUpdater.check(context, openPromptIfFound = true) }
    }

    val update = available
    if (!promptVisible || update == null) return

    AlertDialog(
        onDismissRequest = { if (!busy) AppUpdater.dismissPrompt() },
        title = {
            Text(
                text = stringResource(R.string.update_dialog_title),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (update.sizeBytes > 0L) {
                        stringResource(
                            R.string.update_dialog_ready_with_size,
                            update.name,
                            formatMegabytes(update.sizeBytes)
                        )
                    } else {
                        stringResource(R.string.update_dialog_ready, update.name)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (update.notes.isNotBlank() && !busy) {
                    Text(
                        text = update.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4
                    )
                }

                if (!hasInstallPermission && !busy) {
                    Text(
                        text = stringResource(R.string.update_permission_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (busy) {
                    Spacer(modifier = Modifier.height(4.dp))
                    if (totalBytes > 0L) {
                        val fraction = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.update_downloading_progress,
                                    formatMegabytes(downloadedBytes),
                                    formatMegabytes(totalBytes)
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${(fraction * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = stringResource(R.string.update_downloading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                val err = failedMessage
                if (!err.isNullOrBlank()) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                modifier = Modifier.sizeIn(minHeight = 48.dp),
                onClick = {
                    if (!AppUpdater.canInstall(context)) {
                        AppUpdater.openInstallPermission(context)
                    } else {
                        busy = true
                        failedMessage = null
                        downloadedBytes = 0L
                        totalBytes = update.sizeBytes
                        scope.launch {
                            try {
                                AppUpdater.downloadAndInstall(context, update) { dl, total ->
                                    scope.launch(Dispatchers.Main) {
                                        downloadedBytes = dl
                                        if (total > 0L) totalBytes = total
                                    }
                                }
                                withContext(Dispatchers.Main) {
                                    AppUpdater.dismissPrompt()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failedMessage = e.message?.takeIf { it.isNotBlank() }
                                    ?: context.getString(R.string.update_download_failed)
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
            ) {
                Text(
                    stringResource(
                        when {
                            !hasInstallPermission -> R.string.update_action_allow_install
                            failedMessage != null -> R.string.action_retry
                            else -> R.string.update_action_download_install
                        }
                    )
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                modifier = Modifier.sizeIn(minHeight = 48.dp),
                onClick = { AppUpdater.dismissPrompt() }
            ) {
                Text(stringResource(R.string.update_action_later))
            }
        }
    )
}

private fun formatMegabytes(bytes: Long): String =
    String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
