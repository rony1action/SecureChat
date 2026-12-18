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
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Update(val code: Long, val name: String, val apkUrl: String)

object AppUpdater {
    private const val LATEST = "https://api.github.com/repos/rony1action/SecureChat/releases/latest"

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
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
        return Update(code, json.optString("name", "build-$code"), url)
    }

    /** Returns a newer release, or null if up to date. Throws on network errors. */
    suspend fun check(context: Context): Update? = withContext(Dispatchers.IO) {
        val raw = open(LATEST).inputStream.bufferedReader().use { it.readText() }
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        parseReleaseJson(raw, installed)
    }

    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) = context.startActivity(
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    /** Streams the APK into a system install session. Android rejects a different signing key. */
    suspend fun downloadAndInstall(context: Context, update: Update) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                open(update.apkUrl).inputStream.use { input ->
                    session.openWrite("app.apk", 0, -1).use { output ->
                        input.copyTo(output)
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
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Toast.makeText(context, "Update was not installed", Toast.LENGTH_LONG).show()
        }
    }
}
