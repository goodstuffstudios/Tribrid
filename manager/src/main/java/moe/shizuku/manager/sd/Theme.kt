package moe.shizuku.manager.sd

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import moe.shizuku.manager.ShizukuSettings

// Teal is always the phone, amber is always the card.
private val Dark = darkColorScheme(
    primary = Color(0xFFF2B544), onPrimary = Color(0xFF2A1C00),
    primaryContainer = Color(0xFF4A3608), onPrimaryContainer = Color(0xFFFFDF9E),
    secondary = Color(0xFF5CC8C0), onSecondary = Color(0xFF00322F),
    secondaryContainer = Color(0xFF1B4543), onSecondaryContainer = Color(0xFFB5EFEA),
    background = Color(0xFF0E1A1F), onBackground = Color(0xFFE3ECEE),
    surface = Color(0xFF0E1A1F), onSurface = Color(0xFFE3ECEE),
    surfaceVariant = Color(0xFF22343B), onSurfaceVariant = Color(0xFFA3B6BC),
    surfaceContainerLow = Color(0xFF14232A), surfaceContainer = Color(0xFF182930),
    surfaceContainerHigh = Color(0xFF1E3038), surfaceContainerHighest = Color(0xFF263A43),
    outline = Color(0xFF6C828A), outlineVariant = Color(0xFF2D424B),
    error = Color(0xFFFF8F7A), onError = Color(0xFF4A0E03),
)

private val Light = lightColorScheme(
    primary = Color(0xFF8A5A00), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDF9E), onPrimaryContainer = Color(0xFF2B1B00),
    secondary = Color(0xFF0B6E68), onSecondary = Color.White,
    secondaryContainer = Color(0xFFBFECE7), onSecondaryContainer = Color(0xFF00201E),
    background = Color(0xFFF1F6F7), onBackground = Color(0xFF10201F),
    surface = Color(0xFFF1F6F7), onSurface = Color(0xFF122025),
    surfaceVariant = Color(0xFFD8E3E6), onSurfaceVariant = Color(0xFF465A61),
    surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFE7EFF1),
    surfaceContainerHigh = Color(0xFFDFE9EB), surfaceContainerHighest = Color(0xFFD5E1E4),
    outline = Color(0xFF6B8088), outlineVariant = Color(0xFFC2D0D4),
    error = Color(0xFFB3261E), onError = Color.White,
)

@Composable
fun TribridTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isDark()) Dark else Light, content = content)

/** Follows the theme chosen in the app's own settings. */
@Composable
private fun isDark() = when (ShizukuSettings.getNightMode()) {
    AppCompatDelegate.MODE_NIGHT_YES -> true
    AppCompatDelegate.MODE_NIGHT_NO -> false
    else -> isSystemInDarkTheme()
}
