package app.gimodi.android.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColors = darkColorScheme(
    primary = Color(0xFF82AAFF),
    onPrimary = Color(0xFF0F111A),
    secondary = Color(0xFF89DDFF),
    background = Color(0xFF0F111A),
    surface = Color(0xFF0F111A),
    surfaceContainer = Color(0xFF181A26),
    surfaceContainerHigh = Color(0xFF1F2233),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF3B6FD8),
    secondary = Color(0xFF00838F),
)

val SpeakingColor = Color(0xFF4CAF50)
val DangerColor = Color(0xFFE53935)

@Composable
fun GimodiTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/** Parses a role color like "#3fa7ff"; null if absent or invalid. */
fun parseRoleColor(hex: String?): Color? {
    if (hex == null || !hex.startsWith("#") || (hex.length != 7 && hex.length != 9)) return null
    return runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrNull()
}
