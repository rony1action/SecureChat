package com.securechat.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import com.securechat.app.service.CallService
import com.securechat.app.service.SecureChatMessagingService
import com.securechat.app.ui.screen.ChatWindowScreen
import com.securechat.app.ui.screen.HomeScreen
import com.securechat.app.ui.screen.LoginScreen
import com.securechat.app.ui.theme.SecureChatTheme
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class MainActivity : ComponentActivity() {
    private lateinit var auth: FirebaseAuth
    private val repository = ChatRepository.instance
    private var isSigningIn by mutableStateOf(false)
    private var signInErrorMessage by mutableStateOf<String?>(null)
    private var pendingNotificationTarget by mutableStateOf<Pair<String, String>?>(null)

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
                            initZego(user)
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

        val initialUser = auth.currentUser
        if (initialUser != null) {
            lifecycleScope.launch {
                initZego(initialUser)
            }
        }

        setContent {
            SecureChatTheme {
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

                    // Handle online status
                    val lifecycleOwner = LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner, currentUser) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (currentUser != null) {
                                when (event) {
                                    Lifecycle.Event.ON_RESUME -> scope.launch { repository.updateOnlineStatus(true) }
                                    Lifecycle.Event.ON_PAUSE -> scope.launch { repository.updateOnlineStatus(false) }
                                    else -> {}
                                }
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }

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
                                        CallService.unInit()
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

    private suspend fun initZego(user: com.google.firebase.auth.FirebaseUser) {
        CallService.initForUser(
            application = application,
            user = user,
            isDebugBuild = BuildConfig.DEBUG,
            appId = BuildConfig.ZEGO_APP_ID,
            debugAppSign = BuildConfig.ZEGO_APP_SIGN,
            tokenEndpoint = BuildConfig.ZEGO_TOKEN_ENDPOINT
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractNotificationTarget(intent)?.let { pendingNotificationTarget = it }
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
        CallService.unInit()
    }
}
