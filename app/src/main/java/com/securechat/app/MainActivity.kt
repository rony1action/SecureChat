package com.securechat.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.securechat.app.data.FirebaseConfig
import com.securechat.app.data.repository.ChatRepository
import com.securechat.app.service.CallForegroundService
import com.securechat.app.service.CallService
import com.securechat.app.service.SecureChatMessagingService
import com.securechat.app.ui.screen.CallOverlayScreen
import com.securechat.app.ui.screen.ChatWindowScreen
import com.securechat.app.ui.screen.HomeScreen
import com.securechat.app.ui.screen.LoginScreen
import com.securechat.app.ui.theme.SecureChatTheme
import com.securechat.app.update.UpdatePrompt
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class MainActivity : FragmentActivity() {
    private lateinit var auth: FirebaseAuth
    private val repository = ChatRepository.instance
    private var isSigningIn by mutableStateOf(false)
    private var signInErrorMessage by mutableStateOf<String?>(null)
    private var pendingNotificationTarget by mutableStateOf<Pair<String, String>?>(null)
    private var pendingAcceptCallAction by mutableStateOf(false)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val googleSignInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            val idToken = account.idToken
            if (idToken.isNullOrBlank()) {
                isSigningIn = false
                signInErrorMessage = getString(R.string.login_error_generic)
                Log.e("MainActivity", "Google sign in failed: missing idToken")
                return@registerForActivityResult
            }
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            auth.signInWithCredential(credential).addOnCompleteListener { authTask ->
                isSigningIn = false
                if (authTask.isSuccessful) {
                    signInErrorMessage = null
                    val user = auth.currentUser
                    if (user != null) {
                        lifecycleScope.launch {
                            repository.ensureUserDocument(user)
                        }
                    }
                } else {
                    signInErrorMessage = getString(R.string.login_error_generic)
                    Log.e("MainActivity", "Firebase signInWithCredential failed", authTask.exception)
                }
            }
        } catch (e: ApiException) {
            isSigningIn = false
            val isCanceled = e.statusCode == CommonStatusCodes.CANCELED ||
                e.statusCode == GoogleSignInStatusCodes.SIGN_IN_CANCELLED
            if (!isCanceled) {
                signInErrorMessage = getString(R.string.login_error_generic)
            }
            Log.e("MainActivity", "Google sign in failed", e)
        } catch (e: Exception) {
            isSigningIn = false
            signInErrorMessage = getString(R.string.login_error_generic)
            Log.e("MainActivity", "Unexpected Google sign in error", e)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        auth = FirebaseAuth.getInstance()
        SecureChatMessagingService.ensureNotificationChannel(this)
        pendingNotificationTarget = extractNotificationTarget(intent)
        pendingAcceptCallAction = intent?.getStringExtra(CallForegroundService.EXTRA_CALL_ACTION) ==
            CallForegroundService.EXTRA_CALL_ACTION_ACCEPT

        setContent {
            SecureChatTheme {
                UpdatePrompt()
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()
                    val scope = rememberCoroutineScope()
                    var currentUser by remember { mutableStateOf(auth.currentUser) }

                    // Sync Auth state and navigation
                    DisposableEffect(Unit) {
                        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
                            val newUser = firebaseAuth.currentUser
                            if (currentUser != newUser) {
                                currentUser = newUser
                                if (newUser == null) {
                                    navController.navigate("login") {
                                        popUpTo(0) { inclusive = true }
                                    }
                                } else {
                                    navController.navigate("home") {
                                        popUpTo("login") { inclusive = true }
                                    }
                                }
                            }
                        }
                        auth.addAuthStateListener(listener)
                        onDispose { auth.removeAuthStateListener(listener) }
                    }

                    // Ensure Firestore user doc exists, request notification permission, and sync FCM token
                    LaunchedEffect(currentUser?.uid) {
                        currentUser?.let { user ->
                            repository.ensureUserDocument(user)
                            requestNotificationsIfNeeded()
                            runCatching {
                                val fcmToken = FirebaseMessaging.getInstance().token.await()
                                repository.registerFcmToken(fcmToken)
                            }
                        }
                    }

                    val activeCall by CallService.activeCall.collectAsState()
                    val localVideoTrack by CallService.localVideoTrack.collectAsState()
                    val remoteVideoTrack by CallService.remoteVideoTrack.collectAsState()

                    // Start or stop persistent background call & message listener service cleanly with auth state
                    LaunchedEffect(currentUser?.uid) {
                        val uid = currentUser?.uid
                        if (uid != null) {
                            CallForegroundService.startMonitoring(this@MainActivity)
                        } else {
                            CallForegroundService.stopMonitoring(this@MainActivity)
                        }
                    }

                    // Handle pending call-accept action when launched from an incoming call notification
                    LaunchedEffect(pendingAcceptCallAction, activeCall?.callId, activeCall?.phase) {
                        val call = activeCall
                        if (pendingAcceptCallAction && call != null && call.phase == CallService.CallPhase.RINGING_INCOMING) {
                            val micGranted = ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            val camGranted = !call.isVideoCall || ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.CAMERA
                            ) == PackageManager.PERMISSION_GRANTED
                            if (micGranted && camGranted) {
                                pendingAcceptCallAction = false
                                CallService.acceptIncomingCall(this@MainActivity)
                            }
                        } else if (call == null || call.phase != CallService.CallPhase.RINGING_INCOMING) {
                            pendingAcceptCallAction = false
                        }
                    }

                    // Open specific conversation when user taps a push notification
                    LaunchedEffect(currentUser?.uid, pendingNotificationTarget) {
                        val target = pendingNotificationTarget
                        if (currentUser != null && target != null) {
                            val (chatId, otherUserId) = target
                            pendingNotificationTarget = null
                            val encodedChatId = Uri.encode(chatId)
                            val encodedOtherUserId = Uri.encode(otherUserId)
                            navController.navigate("chatWindow/$encodedChatId?otherUserId=$encodedOtherUserId") {
                                launchSingleTop = true
                            }
                        }
                    }

                    // Handle online status + foreground/background state for notifications and FGS monitoring
                    val lifecycleOwner = LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner, currentUser) {
                        val observer = LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_START -> {
                                    CallForegroundService.setAppInForeground(true)
                                    if (currentUser != null) {
                                        CallForegroundService.startMonitoring(this@MainActivity)
                                    }
                                }
                                Lifecycle.Event.ON_STOP -> {
                                    CallForegroundService.setAppInForeground(false)
                                }
                                Lifecycle.Event.ON_RESUME -> {
                                    if (currentUser != null) {
                                        scope.launch { repository.updateOnlineStatus(true) }
                                    }
                                }
                                Lifecycle.Event.ON_PAUSE -> {
                                    if (currentUser != null) {
                                        scope.launch { repository.updateOnlineStatus(false) }
                                    }
                                }
                                else -> {}
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }

                    LaunchedEffect(activeCall?.phase) {
                        val call = activeCall
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            setShowWhenLocked(call != null)
                            setTurnScreenOn(call?.phase == CallService.CallPhase.RINGING_INCOMING)
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = if (currentUser != null) "home" else "login",
                        enterTransition = {
                            slideIntoContainer(
                                AnimatedContentTransitionScope.SlideDirection.Start,
                                animationSpec = tween(260)
                            ) + fadeIn(animationSpec = tween(220))
                        },
                        exitTransition = {
                            slideOutOfContainer(
                                AnimatedContentTransitionScope.SlideDirection.Start,
                                targetOffset = { it / 4 },
                                animationSpec = tween(260)
                            ) + fadeOut(animationSpec = tween(180))
                        },
                        popEnterTransition = {
                            slideIntoContainer(
                                AnimatedContentTransitionScope.SlideDirection.End,
                                initialOffset = { it / 4 },
                                animationSpec = tween(260)
                            ) + fadeIn(animationSpec = tween(220))
                        },
                        popExitTransition = {
                            slideOutOfContainer(
                                AnimatedContentTransitionScope.SlideDirection.End,
                                animationSpec = tween(260)
                            ) + fadeOut(animationSpec = tween(180))
                        }
                    ) {
                        composable("login") {
                            LoginScreen(
                                onSignInClick = { email -> signIn(email) },
                                isLoading = isSigningIn,
                                errorMessage = signInErrorMessage
                            )
                        }
                        composable("home") {
                            HomeScreen(
                                onChatClick = { chat ->
                                    val otherUserId = chat.participants.find { it != auth.currentUser?.uid } ?: ""
                                    val encodedChatId = Uri.encode(chat.id)
                                    val encodedOtherUserId = Uri.encode(otherUserId)
                                    navController.navigate("chatWindow/$encodedChatId?otherUserId=$encodedOtherUserId") {
                                        launchSingleTop = true
                                    }
                                },
                                onLogoutClick = {
                                    scope.launch {
                                        repository.updateOnlineStatus(false)
                                        repository.unregisterFcmToken()
                                        CallService.endActiveCall()
                                        CallService.cleanupResources()
                                        CallForegroundService.stopMonitoring(this@MainActivity)
                                        repository.clearSessionCaches()
                                        val gso = getGoogleSignInOptions()
                                        GoogleSignIn.getClient(this@MainActivity, gso).signOut().addOnCompleteListener {
                                            auth.signOut()
                                        }
                                    }
                                }
                            )
                        }
                        composable(
                            route = "chatWindow/{chatId}?otherUserId={otherUserId}",
                            arguments = listOf(
                                navArgument("chatId") { type = NavType.StringType },
                                navArgument("otherUserId") {
                                    type = NavType.StringType
                                    defaultValue = ""
                                }
                            )
                        ) { backStackEntry ->
                            val chatId = backStackEntry.arguments?.getString("chatId") ?: ""
                            val otherUserId = backStackEntry.arguments?.getString("otherUserId") ?: ""
                            ChatWindowScreen(
                                chatId = chatId,
                                otherUserId = otherUserId,
                                onBackClick = { navController.popBackStack() }
                            )
                        }
                    }
                    activeCall?.let { call ->
                        CallOverlayScreen(
                            callState = call,
                            localVideoTrack = localVideoTrack,
                            remoteVideoTrack = remoteVideoTrack
                        )
                    }
                    }
                }
            }
        }
    }

    private fun signIn(email: String? = null) {
        if (isSigningIn) return
        isSigningIn = true
        signInErrorMessage = null
        val gso = getGoogleSignInOptions(email)
        val googleSignInClient = GoogleSignIn.getClient(this, gso)
        googleSignInLauncher.launch(googleSignInClient.signInIntent)
    }

    private fun getGoogleSignInOptions(email: String? = null): GoogleSignInOptions {
        return GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(FirebaseConfig.GOOGLE_WEB_CLIENT_ID)
            .requestEmail()
            .apply { if (email != null) setAccountName(email) }
            .build()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractNotificationTarget(intent)?.let { pendingNotificationTarget = it }
        if (intent.getStringExtra(CallForegroundService.EXTRA_CALL_ACTION) == CallForegroundService.EXTRA_CALL_ACTION_ACCEPT) {
            pendingAcceptCallAction = true
        }
    }

    private fun extractNotificationTarget(intent: Intent?): Pair<String, String>? {
        val chatId = intent?.getStringExtra(SecureChatMessagingService.EXTRA_CHAT_ID)?.takeIf { it.isNotBlank() }
            ?: return null
        val otherUid = intent.getStringExtra(SecureChatMessagingService.EXTRA_OTHER_USER_ID).orEmpty()
        return chatId to otherUid
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        CallService.cleanupResources()
    }
}
