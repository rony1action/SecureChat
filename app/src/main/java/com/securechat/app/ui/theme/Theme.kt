package com.securechat.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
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
    val online: Color,
    val offline: Color,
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
        online = LightOnline,
        offline = LightOnSurfaceVariant,
        outgoingBubble = BlueLightPrimary,
        onOutgoingBubble = Color.White,
        outgoingBubbleMeta = Color.White.copy(alpha = 0.88f),
        outgoingSeenTick = Color.White,
        incomingBubble = LightSurface,
        onIncomingBubble = LightOnSurface,
        unreadHighlight = BlueLightContainer.copy(alpha = 0.35f),
        patternTint = LightOnSurface.copy(alpha = 0.04f),
        overlayScrim = DarkScrim.copy(alpha = 0.92f),
        onOverlayScrim = Color.White
    )
}

val LocalThemeController = compositionLocalOf {
    ThemeController(selection = ThemeSelection.AUTO, onSelect = {})
}

private val LightExtendedColors = SecureChatColors(
    online = LightOnline,
    offline = LightOnSurfaceVariant,
    outgoingBubble = BlueLightPrimary,
    onOutgoingBubble = Color.White,
    outgoingBubbleMeta = Color.White.copy(alpha = 0.88f),
    outgoingSeenTick = Color.White,
    incomingBubble = LightSurface,
    onIncomingBubble = LightOnSurface,
    unreadHighlight = BlueLightContainer.copy(alpha = 0.22f),
    patternTint = LightOnSurface.copy(alpha = 0.04f),
    overlayScrim = DarkScrim.copy(alpha = 0.92f),
    onOverlayScrim = Color.White
)

private val DarkExtendedColors = SecureChatColors(
    online = DarkOnline,
    offline = DarkOnSurfaceVariant,
    outgoingBubble = BlueDarkContainer,
    onOutgoingBubble = BlueDarkOnContainer,
    outgoingBubbleMeta = BlueDarkOnContainer.copy(alpha = 0.85f),
    outgoingSeenTick = BlueDarkPrimary,
    incomingBubble = DarkSurface,
    onIncomingBubble = DarkOnSurface,
    unreadHighlight = BlueDarkContainer.copy(alpha = 0.26f),
    patternTint = DarkOnSurface.copy(alpha = 0.05f),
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
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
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
