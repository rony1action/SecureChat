package com.securechat.app.update

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun UpdatePrompt() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var update by remember { mutableStateOf<Update?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        update = runCatching { AppUpdater.check(context) }.getOrNull()
    }

    val available = update ?: return
    AlertDialog(
        onDismissRequest = { if (!busy) update = null },
        title = { Text("Update available") },
        text = {
            Text(
                when {
                    busy -> "Downloading…"
                    failed -> "Download failed. Check your connection and try again."
                    else -> "${available.name} is ready to install."
                }
            )
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                if (!AppUpdater.canInstall(context)) {
                    AppUpdater.openInstallPermission(context)
                } else {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            AppUpdater.downloadAndInstall(context, available)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed = true
                        }
                        busy = false
                    }
                }
            }) { Text("Update") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { update = null }) { Text("Later") } }
    )
}
