package dev.primecd.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import dev.primecd.App

/**
 * "Терминал": the interface as monospace text on black, like a terminal.
 * Read during composition, so switching it redraws everything.
 */
object Term {
    var on by mutableStateOf(false)
}

val Accent: Color get() = if (Term.on) Color(0xFF5FFF87) else Color(0xFF7CF5C2)
val Accent2: Color get() = if (Term.on) Color(0xFFFFD75F) else Color(0xFFB18CFF)
val Background: Color get() = if (Term.on) Color(0xFF050505) else Color(0xFF0B0D10)
val Surface: Color get() = if (Term.on) Color(0xFF0D0D0D) else Color(0xFF15181D)
val SurfaceHigh: Color get() = if (Term.on) Color(0xFF262626) else Color(0xFF1E2229)
val Muted: Color get() = if (Term.on) Color(0xFF8A8A8A) else Color(0xFF8A93A0)
val OnBackground: Color get() = if (Term.on) Color(0xFFD7D7D7) else Color(0xFFE8ECF1)

/** Rounded in the normal look, square in the terminal one. */
fun rounded(radius: Dp): Shape = if (Term.on) RectangleShape else RoundedCornerShape(radius)

private fun Typography.mono(): Typography {
    fun TextStyle.m() = copy(fontFamily = FontFamily.Monospace)
    return copy(
        displayLarge = displayLarge.m(), displayMedium = displayMedium.m(), displaySmall = displaySmall.m(),
        headlineLarge = headlineLarge.m(), headlineMedium = headlineMedium.m(), headlineSmall = headlineSmall.m(),
        titleLarge = titleLarge.m(), titleMedium = titleMedium.m(), titleSmall = titleSmall.m(),
        bodyLarge = bodyLarge.m(), bodyMedium = bodyMedium.m(), bodySmall = bodySmall.m(),
        labelLarge = labelLarge.m(), labelMedium = labelMedium.m(), labelSmall = labelSmall.m(),
    )
}

@Composable
fun MusicTheme(content: @Composable () -> Unit) {
    val terminal by App.instance.settings.terminal.flow.collectAsState()
    Term.on = terminal
    SideEffect { Term.on = terminal }
    val square = RoundedCornerShape(0)
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = if (terminal) Color.Black else Color(0xFF00382A),
            secondary = Accent2,
            background = Background,
            onBackground = OnBackground,
            surface = Surface,
            onSurface = OnBackground,
            surfaceVariant = SurfaceHigh,
            onSurfaceVariant = Muted,
            surfaceContainer = Surface,
            surfaceContainerHigh = if (terminal) Color(0xFF111111) else SurfaceHigh,
            surfaceContainerHighest = SurfaceHigh,
            outline = if (terminal) Color(0xFF3A3A3A) else Color(0xFF8A93A0),
            secondaryContainer = if (terminal) Color(0xFF1F3A26) else Color(0xFF3A3150),
        ),
        typography = if (terminal) Typography().mono() else Typography(),
        shapes = if (terminal) Shapes(square, square, square, square, square) else Shapes(),
        content = content,
    )
}

/** Material buttons are pills whatever the theme's shapes say; square them in the terminal. */
fun pill(): Shape = if (Term.on) RectangleShape else androidx.compose.foundation.shape.CircleShape
