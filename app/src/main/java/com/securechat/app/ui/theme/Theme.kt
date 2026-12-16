package com.securechat.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.securechat.app.data.preferences.ThemePreferencesRepository
import kotlinx.coroutines.launch

enum class ThemeSelection {
    LIGHT, DARK, AUTO
}

@Immutable
data class SecureChatColors(
    val isDark: Boolean,
    val online: Color,
    val offline: Color,
    val telegramHeader: Color,
    val onTelegramHeader: Color,
    val onTelegramHeaderMuted: Color,
    val chatWallpaper: Color,
    val datePillBg: Color,
    val datePillText: Color,
    val outgoingBubble: Color,
    val onOutgoingBubble: Color,
    val outgoingBubbleMeta: Color,
    val outgoingSeenTick: Color,
    val incomingBubble: Color,
    val onIncomingBubble: Color,
    val unreadHighlight: Color,
    val patternTint: Color,
    val overlayScrim: Color,
    val onOverlayScrim: Color
)

@Stable
class ThemeController(
    val selection: ThemeSelection,
    val onSelect: (ThemeSelection) -> Unit
)

val LocalSecureChatColors = staticCompositionLocalOf {
    SecureChatColors(
        isDark = false,
        online = LightOnline,
        offline = LightOnSurfaceVariant,
        telegramHeader = TelegramLightHeader,
        onTelegramHeader = TelegramLightOnHeader,
        onTelegramHeaderMuted = TelegramLightOnHeaderMuted,
        chatWallpaper = TelegramLightWallpaper,
        datePillBg = TelegramLightDatePill,
        datePillText = Color.White,
        outgoingBubble = TelegramLightOutgoing,
        onOutgoingBubble = TelegramLightOnOutgoing,
        outgoingBubbleMeta = TelegramLightOutgoingMeta,
        outgoingSeenTick = TelegramLightSeenTick,
        incomingBubble = LightSurface,
        onIncomingBubble = LightOnSurface,
        unreadHighlight = BlueLightContainer.copy(alpha = 0.22f),
        patternTint = TelegramLightHeader.copy(alpha = 0.10f),
        overlayScrim = DarkScrim.copy(alpha = 0.92f),
        onOverlayScrim = Color.White
    )
}

val LocalThemeController = compositionLocalOf {
    ThemeController(selection = ThemeSelection.AUTO, onSelect = {})
}

private val LightExtendedColors = SecureChatColors(
    isDark = false,
    online = LightOnline,
    offline = LightOnSurfaceVariant,
    telegramHeader = TelegramLightHeader,
    onTelegramHeader = TelegramLightOnHeader,
    onTelegramHeaderMuted = TelegramLightOnHeaderMuted,
    chatWallpaper = TelegramLightWallpaper,
    datePillBg = TelegramLightDatePill,
    datePillText = Color.White,
    outgoingBubble = TelegramLightOutgoing,
    onOutgoingBubble = TelegramLightOnOutgoing,
    outgoingBubbleMeta = TelegramLightOutgoingMeta,
    outgoingSeenTick = TelegramLightSeenTick,
    incomingBubble = LightSurface,
    onIncomingBubble = LightOnSurface,
    unreadHighlight = BlueLightContainer.copy(alpha = 0.22f),
    patternTint = TelegramLightHeader.copy(alpha = 0.10f),
    overlayScrim = DarkScrim.copy(alpha = 0.92f),
    onOverlayScrim = Color.White
)

private val DarkExtendedColors = SecureChatColors(
    isDark = true,
    online = DarkOnline,
    offline = DarkOnSurfaceVariant,
    telegramHeader = TelegramDarkHeader,
    onTelegramHeader = TelegramDarkOnHeader,
    onTelegramHeaderMuted = TelegramDarkOnHeaderMuted,
    chatWallpaper = TelegramDarkWallpaper,
    datePillBg = TelegramDarkDatePill,
    datePillText = DarkOnSurface,
    outgoingBubble = TelegramDarkOutgoing,
    onOutgoingBubble = TelegramDarkOnOutgoing,
    outgoingBubbleMeta = TelegramDarkOutgoingMeta,
    outgoingSeenTick = TelegramDarkSeenTick,
    incomingBubble = TelegramDarkIncoming,
    onIncomingBubble = DarkOnSurface,
    unreadHighlight = BlueDarkContainer.copy(alpha = 0.26f),
    patternTint = BlueDarkPrimary.copy(alpha = 0.05f),
    overlayScrim = DarkScrim.copy(alpha = 0.94f),
    onOverlayScrim = DarkOnSurface
)

private val DarkColorScheme = darkColorScheme(
    primary = BlueDarkPrimary,
    onPrimary = BlueDarkOnPrimary,
    primaryContainer = BlueDarkContainer,
    onPrimaryContainer = BlueDarkOnContainer,
    secondary = DarkOnSurfaceVariant,
    onSecondary = DarkBackground,
    secondaryContainer = DarkSurfaceHigh,
    onSecondaryContainer = DarkOnSurface,
    tertiary = BlueDarkTertiary,
    onTertiary = BlueDarkOnPrimary,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceHigh,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = DarkSurfaceLowest,
    surfaceContainerLow = DarkSurfaceLow,
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = DarkSurfaceHigh,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer
)

private val LightColorScheme = lightColorScheme(
    primary = BlueLightPrimary,
    onPrimary = Color.White,
    primaryContainer = BlueLightContainer,
    onPrimaryContainer = BlueLightOnContainer,
    secondary = LightOnSurfaceVariant,
    onSecondary = Color.White,
    secondaryContainer = LightSurfaceHigh,
    onSecondaryContainer = LightOnSurface,
    tertiary = BlueLightLink,
    onTertiary = Color.White,
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceContainer,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightSurfaceLow,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceHigh,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = LightError,
    onError = Color.White,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer
)

object SecureChatTheme {
    val colors: SecureChatColors
        @Composable
        @ReadOnlyComposable
        get() = LocalSecureChatColors.current
}

@Composable
fun SecureChatTheme(
    forcedSelection: ThemeSelection? = null,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    val resolvedSelection: ThemeSelection
    val onSelect: (ThemeSelection) -> Unit

    if (forcedSelection != null || view.isInEditMode) {
        resolvedSelection = forcedSelection ?: ThemeSelection.AUTO
        onSelect = {}
    } else {
        val context = LocalContext.current.applicationContext
        val repository = remember(context) { ThemePreferencesRepository(context) }
        val scope = rememberCoroutineScope()
        val storedSelection by repository.themeSelection.collectAsStateWithLifecycle(
            initialValue = ThemeSelection.AUTO
        )
        resolvedSelection = storedSelection
        onSelect = remember(repository, scope) {
            { selection: ThemeSelection ->
                scope.launch {
                    repository.setThemeSelection(selection)
                }
            }
        }
    }

    val darkTheme = when (resolvedSelection) {
        ThemeSelection.LIGHT -> false
        ThemeSelection.DARK -> true
        ThemeSelection.AUTO -> isSystemInDarkTheme()
    }

    if (!view.isInEditMode) {
        DisposableEffect(darkTheme) {
            val window = (view.context as? Activity)?.window
            val controller = window?.let { WindowCompat.getInsetsController(it, view) }
            controller?.isAppearanceLightStatusBars = !darkTheme
            controller?.isAppearanceLightNavigationBars = !darkTheme
            onDispose {}
        }
    }

    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors
    val themeController = remember(resolvedSelection, onSelect) {
        ThemeController(selection = resolvedSelection, onSelect = onSelect)
    }

    CompositionLocalProvider(
        LocalThemeController provides themeController,
        LocalSecureChatColors provides extendedColors
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = SecureChatShapes,
            content = content
        )
    }
}

@Composable
fun TelegramSystemStatusBar(lightIcons: Boolean) {
    val view = LocalView.current
    val defaultLightStatusBars = !SecureChatTheme.colors.isDark
    if (!view.isInEditMode) {
        DisposableEffect(lightIcons, defaultLightStatusBars) {
            val window = (view.context as? Activity)?.window
            val controller = window?.let { WindowCompat.getInsetsController(it, view) }
            controller?.isAppearanceLightStatusBars = !lightIcons
            onDispose {
                controller?.isAppearanceLightStatusBars = defaultLightStatusBars
            }
        }
    }
}
