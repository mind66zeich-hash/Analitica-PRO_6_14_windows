package it.coscienza.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFF6FD3C0), onPrimary = Color(0xFF00201B),
    secondary = Color(0xFF9CC9F2), tertiary = Color(0xFFF2C46F),
    background = Color(0xFF0F1318), surface = Color(0xFF151B22), surfaceVariant = Color(0xFF1E2731),
    onBackground = Color(0xFFE3E8EE), onSurface = Color(0xFFE3E8EE), onSurfaceVariant = Color(0xFFA9B6C4),
    error = Color(0xFFFF8A80)
)
private val Light = lightColorScheme(
    primary = Color(0xFF00695C), onPrimary = Color.White,
    secondary = Color(0xFF2B5E8C), tertiary = Color(0xFF8A5A00),
    background = Color(0xFFF6F8FA), surface = Color.White, surfaceVariant = Color(0xFFE6ECF2),
    onBackground = Color(0xFF14191F), onSurface = Color(0xFF14191F), onSurfaceVariant = Color(0xFF4A5764)
)

@Composable
fun CoscienzaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
