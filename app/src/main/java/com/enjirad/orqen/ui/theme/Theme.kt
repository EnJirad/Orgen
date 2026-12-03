package com.enjirad.orqen.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// ---------------------------------------------------------------------------
// Orqen brand palette
//
// Emerald is the primary accent, mint the secondary, and the neutrals come from
// the supplied brand pack (dark #141414, light #F4F4F1). Surfaces are neutral
// rather than tinted so long code and terminal sessions stay readable.
// ---------------------------------------------------------------------------

val OrqenEmerald = Color(0xFF10B981)
val OrqenMint = Color(0xFF6EE7B7)
val OrqenTeal = Color(0xFF2DD4BF)
val OrqenInk = Color(0xFF141414)
val OrqenLight = Color(0xFFF4F4F1)

val OrqenDarkBackground = Color(0xFF0D0F0F)
val OrqenDarkSurface = Color(0xFF141818)
val OrqenDarkSurfaceVariant = Color(0xFF1C2121)
val OrqenDarkOutline = Color(0xFF2A3131)

private val DarkColors = darkColorScheme(
    primary = OrqenEmerald,
    onPrimary = Color(0xFF04231A),
    primaryContainer = Color(0xFF0C3B2C),
    onPrimaryContainer = Color(0xFFB9F5DF),
    secondary = OrqenMint,
    onSecondary = Color(0xFF06281D),
    tertiary = OrqenTeal,
    onTertiary = Color(0xFF00251F),
    background = OrqenDarkBackground,
    onBackground = Color(0xFFE7ECEA),
    surface = OrqenDarkSurface,
    onSurface = Color(0xFFE7ECEA),
    surfaceVariant = OrqenDarkSurfaceVariant,
    onSurfaceVariant = Color(0xFF9BA5A1),
    outline = OrqenDarkOutline,
    outlineVariant = Color(0xFF333B39),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A0808),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B8F65),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFF5E6),
    onPrimaryContainer = Color(0xFF042A1E),
    secondary = Color(0xFF0F7A6B),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF157A5C),
    onTertiary = Color(0xFFFFFFFF),
    background = OrqenLight,
    onBackground = Color(0xFF1A1D1C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1D1C),
    surfaceVariant = Color(0xFFE7EAE5),
    onSurfaceVariant = Color(0xFF56605C),
    outline = Color(0xFFCFD5D0),
    outlineVariant = Color(0xFFDDE3DE),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
)

enum class AppThemeMode { SYSTEM, DARK, LIGHT }

@Composable
fun OrqenTheme(themeMode: AppThemeMode = AppThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val isDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDark
            insetsController.isAppearanceLightNavigationBars = !isDark
        }
    }

    MaterialTheme(
        colorScheme = if (isDark) DarkColors else LightColors,
        content = content,
    )
}

/** Legacy entry point retained for existing call sites. */
@Composable
fun OrqenTheme(themeMode: AppThemeMode = AppThemeMode.SYSTEM, content: @Composable () -> Unit) =
    OrqenTheme(themeMode, content)
