package io.github.ryomeblog.coderoam.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object CrColors {
    val ok = Color(0xFF8DD8AF)
    val warn = Color(0xFFE9B18A)
    val muted = Color(0xFF98A7BB)
    val bad = Color(0xFFFFB1B9)
    val added = Color(0xFF204131)
    val addedText = Color(0xFFA6EDC3)
    val removed = Color(0xFF492A35)
    val removedText = Color(0xFFFFB1B9)
    val console = Color(0xFF090C12)
}

private val scheme = darkColorScheme(
    primary = Color(0xFF91BFFF),
    primaryContainer = Color(0xFF244A79),
    background = Color(0xFF0B0E14),
    surface = Color(0xFF141923),
    surfaceVariant = Color(0xFF1D2531),
    surfaceContainer = Color(0xFF1D2531),
    onBackground = Color(0xFFE3E8EF),
    onSurface = Color(0xFFE3E8EF),
)

@Composable
fun CodeRoamTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)
