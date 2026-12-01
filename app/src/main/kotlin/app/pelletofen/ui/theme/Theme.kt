package app.pelletofen.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.pelletofen.data.settings.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF9A4600),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBC8),
    onPrimaryContainer = Color(0xFF321300),
    secondary = Color(0xFF755846),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBC8),
    onSecondaryContainer = Color(0xFF2B1709),
    tertiary = Color(0xFF00658E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC7E7FF),
    onTertiaryContainer = Color(0xFF001E2E),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFFF8F5),
    onBackground = Color(0xFF221A15),
    surface = Color(0xFFFFF8F5),
    onSurface = Color(0xFF221A15),
    surfaceVariant = Color(0xFFF4DED3),
    onSurfaceVariant = Color(0xFF52443C),
    outline = Color(0xFF85746A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB68A),
    onPrimary = Color(0xFF532200),
    primaryContainer = Color(0xFF763300),
    onPrimaryContainer = Color(0xFFFFDBC8),
    secondary = Color(0xFFE5BFA9),
    onSecondary = Color(0xFF432B1C),
    secondaryContainer = Color(0xFF5B4130),
    onSecondaryContainer = Color(0xFFFFDBC8),
    tertiary = Color(0xFF85CFFF),
    onTertiary = Color(0xFF00344C),
    tertiaryContainer = Color(0xFF004C6C),
    onTertiaryContainer = Color(0xFFC7E7FF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF1A120D),
    onBackground = Color(0xFFF0DFD7),
    surface = Color(0xFF1A120D),
    onSurface = Color(0xFFF0DFD7),
    surfaceVariant = Color(0xFF52443C),
    onSurfaceVariant = Color(0xFFD7C3B8),
    outline = Color(0xFF9F8D83),
)

/** Colors of the operating states (container + content, contrast ≥ 4.5:1). */
@Immutable
data class StatusColors(
    val off: Pair<Color, Color>,
    val starting: Pair<Color, Color>,
    val heating: Pair<Color, Color>,
    val idle: Pair<Color, Color>,
    val shuttingDown: Pair<Color, Color>,
    val alarm: Pair<Color, Color>,
)

private val LightStatus = StatusColors(
    off = Color(0xFFE7E1DE) to Color(0xFF2E2A28),
    starting = Color(0xFFFFE08A) to Color(0xFF3B2F00),
    heating = Color(0xFFFFB38A) to Color(0xFF3A1500),
    idle = Color(0xFFC7E7FF) to Color(0xFF001E2E),
    shuttingDown = Color(0xFFE2DAF5) to Color(0xFF1F1A33),
    alarm = Color(0xFFBA1A1A) to Color(0xFFFFFFFF),
)

private val DarkStatus = StatusColors(
    off = Color(0xFF3B3532) to Color(0xFFEDE0DA),
    starting = Color(0xFF5A4800) to Color(0xFFFFE08A),
    heating = Color(0xFF7A3000) to Color(0xFFFFDBC8),
    idle = Color(0xFF004C6C) to Color(0xFFC7E7FF),
    shuttingDown = Color(0xFF3F3757) to Color(0xFFE6DEFF),
    alarm = Color(0xFF93000A) to Color(0xFFFFDAD6),
)

val LocalStatusColors = staticCompositionLocalOf { LightStatus }

@Composable
fun PelletTheme(themeMode: ThemeMode = ThemeMode.SYSTEM, dynamicColor: Boolean = true, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalStatusColors provides if (dark) DarkStatus else LightStatus) {
        MaterialTheme(colorScheme = colors, typography = MaterialTheme.typography, content = content)
    }
}
