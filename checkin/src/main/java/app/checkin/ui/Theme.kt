package app.checkin.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Light = lightColorScheme(
    primary = Color(0xFF2952CC), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FF), onPrimaryContainer = Color(0xFF0B1F5C),
    secondary = Color(0xFF4E5B7A), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3E8F4), onSecondaryContainer = Color(0xFF1A2440),
    tertiaryContainer = Color(0xFFDDF3E7), onTertiaryContainer = Color(0xFF0D3B26),
    errorContainer = Color(0xFFFFE2DD), onErrorContainer = Color(0xFF5C1209),
    background = Color(0xFFF5F7FB), onBackground = Color(0xFF151A26),
    surface = Color(0xFFF5F7FB), onSurface = Color(0xFF151A26),
    surfaceVariant = Color(0xFFE6EAF2), onSurfaceVariant = Color(0xFF545D70),
    surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFEEF1F7),
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE6EAF2),
    outline = Color(0xFFB4BCCC), outlineVariant = Color(0xFFDDE2EC),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFB4C5FF), onPrimary = Color(0xFF0B1F5C),
    primaryContainer = Color(0xFF243B8A), onPrimaryContainer = Color(0xFFDCE4FF),
    secondary = Color(0xFFBDC6DD), onSecondary = Color(0xFF273148),
    secondaryContainer = Color(0xFF353F58), onSecondaryContainer = Color(0xFFDCE2F5),
    tertiaryContainer = Color(0xFF14432E), onTertiaryContainer = Color(0xFFC4EED7),
    errorContainer = Color(0xFF5C1E15), onErrorContainer = Color(0xFFFFDAD3),
    background = Color(0xFF10131A), onBackground = Color(0xFFE3E6EE),
    surface = Color(0xFF10131A), onSurface = Color(0xFFE3E6EE),
    surfaceVariant = Color(0xFF2B303C), onSurfaceVariant = Color(0xFFC0C6D4),
    surfaceContainerLow = Color(0xFF181C24), surfaceContainer = Color(0xFF1C2029),
    surfaceContainerHigh = Color(0xFF20252F), surfaceContainerHighest = Color(0xFF2B303C),
    outline = Color(0xFF8A92A3), outlineVariant = Color(0xFF3A404D),
)

@Composable
fun CheckinTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp),
        ),
        content = content,
    )
}
