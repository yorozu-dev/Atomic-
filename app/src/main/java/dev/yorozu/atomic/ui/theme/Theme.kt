package dev.yorozu.atomic.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Paleta inspirada en iOS
val IosBlue = Color(0xFF007AFF)
val IosGroupedLight = Color(0xFFF2F2F7)
val IosGroupedDark = Color(0xFF000000)
val IosCardDark = Color(0xFF1C1C1E)

private val Light = lightColorScheme(
    primary = IosBlue, background = IosGroupedLight, surface = Color.White,
    surfaceVariant = Color(0xFFE5E5EA), onSurfaceVariant = Color(0xFF8E8E93)
)
private val Dark = darkColorScheme(
    primary = Color(0xFF0A84FF), background = IosGroupedDark, surface = IosCardDark,
    surfaceVariant = Color(0xFF2C2C2E), onSurfaceVariant = Color(0xFF8E8E93)
)

@Composable
fun AtomicTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(20.dp)
        ),
        content = content
    )
}
