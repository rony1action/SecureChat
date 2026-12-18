package com.securechat.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Update(
    val code: Long,
    val name: String,
    val apkUrl: String,
    val sizeBytes: Long = 0L,
    val notes: String = ""
)

object AppUpdater {
    private const val LATEST = "https://api.github.com/repos/rony1action/SecureChat/releases/latest"
    private const val MAX_REDIRECTS = 5

    private val availableUpdateFlow = MutableStateFlow<Update?>(null)
    private val promptVisibleFlow = MutableStateFlow(false)

    val availableUpdate: StateFlow<Update?> = availableUpdateFlow.asStateFlow()
    val promptVisible: StateFlow<Boolean> = promptVisibleFlow.asStateFlow()

    fun showPrompt() {
        if (availableUpdateFlow.value != null) {
            promptVisibleFlow.value = true
        }
    }

    fun dismissPrompt() {
        promptVisibleFlow.value = false
    }

    private fun openWithRedirects(rawUrl: String, acceptHeader: String? = null): HttpURLConnection {
        var currentUrl = rawUrl
        repeat(MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "SecureChat-Android")
                if (!acceptHeader.isNullOrBlank()) {
                    setRequestProperty("Accept", acceptHeader)
                }
            }
            val code = conn.responseCode
            if (code in 300..308 && code != 304) {
                val nextLocation = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                if (nextLocation.isBlank()) {
                    throw IOException("Redirect response missing Location header (HTTP $code)")
                }
                currentUrl = URL(URL(currentUrl), nextLocation).toString()
            } else {
                if (code !in 200..299) {
                    conn.disconnect()
                    throw IOException("HTTP $code while fetching update")
                }
                return conn
            }
        }
        throw IOException("Too many redirects while fetching update")
    }

    internal fun parseReleaseJson(rawJson: String, installedVersionCode: Long): Update? {
        val json = JSONObject(rawJson)
        val code = json.optString("tag_name").removePrefix("build-").toLongOrNull() ?: return null
        if (code <= installedVersionCode) return null
        val assets = json.optJSONArray("assets") ?: return null
        val apkAsset = (0 until assets.length())
            .map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name") == "SecureChat.apk" }
            ?: return null
        val url = apkAsset.optString("browser_download_url")
        if (url.isBlank()) return null
        val sizeBytes = apkAsset.optLong("size", 0L).coerceAtLeast(0L)
        val notes = json.optString("body", "").trim().take(280)
        return Update(
            code = code,
            name = json.optString("name", "build-$code"),
            apkUrl = url,
            sizeBytes = sizeBytes,
            notes = notes
        )
    }

    /** Returns a newer release, or null if up to date. Throws on network errors. */
    suspend fun check(context: Context, openPromptIfFound: Boolean = false): Update? = withContext(Dispatchers.IO) {
        val conn = openWithRedirects(LATEST, acceptHeader = "application/vnd.github+json")
        val raw = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        val update = parseReleaseJson(raw, installed)
        availableUpdateFlow.value = update
        if (update != null && openPromptIfFound) {
            promptVisibleFlow.value = true
        }
        update
    }

    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) = context.startActivity(
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    /** Streams the APK into a system install session. Android rejects a different signing key. */
    suspend fun downloadAndInstall(
        context: Context,
        update: Update,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        val conn = openWithRedirects(update.apkUrl)
        try {
            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: update.sizeBytes
            installer.openSession(id).use { session ->
                conn.inputStream.use { input ->
                    session.openWrite("app.apk", 0, totalBytes.takeIf { it > 0L } ?: -1L).use { output ->
                        val buffer = ByteArray(8192)
                        var downloaded = 0L
                        var lastReported = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded - lastReported >= 65_536L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastReported = downloaded
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        onProgress(downloaded, totalBytes)
                        session.fsync(output)
                    }
                }
                val callback = PendingIntent.getBroadcast(
                    context,
                    id,
                    Intent(context, InstallReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(callback.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        } finally {
            conn.disconnect()
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                Toast.makeText(context, "Update cancelled", Toast.LENGTH_SHORT).show()
            }
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                Toast.makeText(
                    context,
                    "Signature mismatch: uninstall debug build before installing release APK",
                    Toast.LENGTH_LONG
                ).show()
            }
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                val msg = if (detail.isNotBlank()) "Update not installed: $detail" else "Update was not installed"
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }
}
