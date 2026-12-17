package com.securechat.app.service

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.firebase.auth.FirebaseUser
import com.zegocloud.uikit.plugin.common.PluginCallbackListener
import com.zegocloud.uikit.plugin.invitation.ZegoInvitationType
import com.zegocloud.uikit.prebuilt.call.ZegoUIKitPrebuiltCallService
import com.zegocloud.uikit.prebuilt.call.invite.ZegoUIKitPrebuiltCallInvitationConfig
import com.zegocloud.uikit.service.defines.ZegoUIKitUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object CallService {
    enum class AuthMode {
        TOKEN_AUTH,
        DEBUG_APP_SIGN,
        DISABLED
    }

    private const val TAG = "CallService"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    @Volatile
    private var isInitialized: Boolean = false

    fun isCallServiceReady(): Boolean = isInitialized

    fun resolveAuthMode(
        isDebugBuild: Boolean,
        appId: Long,
        debugAppSign: String,
        tokenEndpoint: String
    ): AuthMode {
        if (appId <= 0L) return AuthMode.DISABLED
        if (tokenEndpoint.isNotBlank()) return AuthMode.TOKEN_AUTH
        if (isDebugBuild && debugAppSign.isNotBlank()) return AuthMode.DEBUG_APP_SIGN
        return AuthMode.DISABLED
    }

    suspend fun initForUser(
        application: Application,
        user: FirebaseUser,
        isDebugBuild: Boolean,
        appId: Long,
        debugAppSign: String,
        tokenEndpoint: String
    ) {
        val userName = user.displayName?.takeIf { it.isNotBlank() } ?: "User"
        when (resolveAuthMode(isDebugBuild, appId, debugAppSign, tokenEndpoint)) {
            AuthMode.TOKEN_AUTH -> {
                val idToken = runCatching { user.getIdToken(false).await()?.token }.getOrNull().orEmpty()
                val zegoToken = withContext(Dispatchers.IO) {
                    fetchZegoToken(tokenEndpoint, idToken, appId, user.uid)
                }
                if (!zegoToken.isNullOrBlank()) {
                    initWithToken(application, appId, zegoToken, user.uid, userName)
                } else if (isDebugBuild && debugAppSign.isNotBlank()) {
                    init(application, appId, debugAppSign, user.uid, userName)
                } else {
                    Log.w(TAG, "Zego token auth unavailable; call service disabled")
                }
            }
            AuthMode.DEBUG_APP_SIGN -> {
                if (isDebugBuild) {
                    init(application, appId, debugAppSign, user.uid, userName)
                }
            }
            AuthMode.DISABLED -> {
                Log.i(TAG, "Zego config not provided; call service disabled")
            }
        }
    }

    fun init(application: Application, appID: Long, appSign: String, userID: String, userName: String) {
        if (appID <= 0L || appSign.isBlank() || userID.isBlank()) return
        runCatching {
            val config = ZegoUIKitPrebuiltCallInvitationConfig().apply {
                showDeclineButton = true
            }
            ZegoUIKitPrebuiltCallService.init(application, appID, appSign, userID, userName, config)
            isInitialized = true
        }.onFailure { e ->
            isInitialized = false
            Log.e(TAG, "Error initializing Zego with AppSign", e)
        }
    }

    fun initWithToken(application: Application, appID: Long, token: String, userID: String, userName: String) {
        if (appID <= 0L || token.isBlank() || userID.isBlank()) return
        runCatching {
            val config = ZegoUIKitPrebuiltCallInvitationConfig().apply {
                showDeclineButton = true
            }
            ZegoUIKitPrebuiltCallService.initWithToken(application, appID, token, userID, userName, config)
            isInitialized = true
        }.onFailure { e ->
            isInitialized = false
            Log.e(TAG, "Error initializing Zego with Token", e)
        }
    }

    fun startCallInvitation(
        activity: Activity?,
        targetUserId: String,
        targetUserName: String,
        isVideoCall: Boolean,
        onError: (String?) -> Unit
    ) {
        if (!isInitialized || activity == null || targetUserId.isBlank()) {
            onError(null)
            return
        }
        val invitee = ZegoUIKitUser(targetUserId, targetUserName.ifBlank { targetUserId })
        val invitationType = if (isVideoCall) {
            ZegoInvitationType.VIDEO_CALL
        } else {
            ZegoInvitationType.VOICE_CALL
        }
        val mainHandler = Handler(Looper.getMainLooper())
        runCatching {
            ZegoUIKitPrebuiltCallService.sendInvitationWithUIChange(
                activity,
                listOf(invitee),
                invitationType,
                PluginCallbackListener { result ->
                    val code = (result?.get("code") as? Number)?.toInt() ?: 0
                    if (code != 0) {
                        val msg = result?.get("message")?.toString()?.takeIf { it.isNotBlank() }
                        Log.w(TAG, "Call invitation failed (code=$code): $msg")
                        mainHandler.post { onError(msg) }
                    }
                }
            )
        }.onFailure { e ->
            Log.e(TAG, "Error starting call invitation", e)
            onError(null)
        }
    }

    fun unInit() {
        isInitialized = false
        runCatching {
            ZegoUIKitPrebuiltCallService.unInit()
        }.onFailure { e ->
            Log.w(TAG, "Error during Zego unInit", e)
        }
    }

    internal fun parseTokenResponse(jsonBody: String): String? {
        val trimmed = jsonBody.trim()
        if (!trimmed.startsWith("{")) return null
        val match = Regex("\"token\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(trimmed) ?: return null
        return match.groupValues.getOrNull(1)
            ?.replace("\\\"", "\"")
            ?.replace("\\\\", "\\")
            ?.takeIf { it.isNotBlank() }
    }

    private fun fetchZegoToken(
        endpoint: String,
        firebaseIdToken: String,
        appId: Long,
        userId: String
    ): String? {
        val parsed = runCatching { URL(endpoint) }.getOrNull() ?: return null
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            Log.e(TAG, "Refusing non-HTTPS Zego token endpoint")
            return null
        }
        var connection: HttpURLConnection? = null
        return runCatching {
            connection = (parsed.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (firebaseIdToken.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $firebaseIdToken")
                }
            }
            val payload = "{\"appId\":$appId,\"userId\":\"${userId.replace("\\", "\\\\").replace("\"", "\\\"")}\"}"
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "Zego token request failed with HTTP $code")
                return@runCatching null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            parseTokenResponse(body)
        }.getOrElse { e ->
            Log.e(TAG, "Error fetching Zego token", e)
            null
        }.also {
            connection?.disconnect()
        }
    }
}
