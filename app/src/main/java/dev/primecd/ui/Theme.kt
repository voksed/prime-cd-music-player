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
import androidx.compose.ui.unit.dp
import dev.primecd.App
import dev.primecd.Look

/**
 * "Терминал": the interface as monospace text on black, like a terminal.
 * Read during composition, so switching it redraws everything.
 */
object Term {
    var look by mutableStateOf(Look.NORMAL)
    val on: Boolean get() = look == Look.TERMINAL
    val aero: Boolean get() = look == Look.AERO
    val metal: Boolean get() = look == Look.METAL
}

/** One colour per look: normal, terminal, Aero, metal. */
private fun pick(normal: Long, term: Long, aero: Long, metal: Long) = Color(
    when (Term.look) { Look.NORMAL -> normal; Look.TERMINAL -> term; Look.AERO -> aero; Look.METAL -> metal }
)

val Accent: Color get() = pick(0xFF7CF5C2, 0xFF5FFF87, 0xFF5CC8FF, 0xFFD8DEE6)
val Accent2: Color get() = pick(0xFFB18CFF, 0xFFFFD75F, 0xFF9BE15D, 0xFFE0303A)
val Background: Color get() = pick(0xFF0B0D10, 0xFF050505, 0xFF071528, 0xFF050505)
val Surface: Color get() = pick(0xFF15181D, 0xFF0D0D0D, 0xFF10264A, 0xFF111113)
val SurfaceHigh: Color get() = pick(0xFF1E2229, 0xFF262626, 0xFF1A3A66, 0xFF1F1F23)
val Muted: Color get() = pick(0xFF8A93A0, 0xFF8A8A8A, 0xFF9DB8DA, 0xFF8E8E96)
val OnBackground: Color get() = pick(0xFFE8ECF1, 0xFFD7D7D7, 0xFFEAF4FF, 0xFFEDEDED)

/** Rounded in the normal look, square in the terminal one, glassy-round in Aero, cut in metal. */
fun rounded(radius: Dp): Shape = when (Term.look) {
    Look.TERMINAL -> RectangleShape
    Look.METAL -> androidx.compose.foundation.shape.CutCornerShape(radius * 0.6f)
    else -> RoundedCornerShape(radius)
}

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
    val look by App.instance.settings.look.collectAsState()
    Term.look = look
    SideEffect { Term.look = look }
    val terminal = look == Look.TERMINAL
    val square = RoundedCornerShape(0)
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = when (look) { Look.TERMINAL, Look.METAL -> Color.Black; Look.AERO -> Color(0xFF002A44); else -> Color(0xFF00382A) },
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
            outline = pick(0xFF8A93A0, 0xFF3A3A3A, 0xFF5D8BC0, 0xFF55555C),
            secondaryContainer = pick(0xFF3A3150, 0xFF1F3A26, 0xFF1F4F86, 0xFF3A1216),
            error = if (look == Look.METAL) Color(0xFFFF4D57) else Color(0xFFFFB4AB),
        ),
        typography = if (terminal) Typography().mono() else Typography(),
        shapes = when (look) {
            Look.TERMINAL -> Shapes(square, square, square, square, square)
            Look.METAL -> androidx.compose.foundation.shape.CutCornerShape(4.dp).let { c ->
                Shapes(c, c, androidx.compose.foundation.shape.CutCornerShape(8.dp), androidx.compose.foundation.shape.CutCornerShape(12.dp), androidx.compose.foundation.shape.CutCornerShape(16.dp))
            }
            else -> Shapes()
        },
        content = content,
    )
}

/** Material buttons are pills whatever the theme's shapes say; square them in the terminal. */
fun pill(): Shape = when (Term.look) {
    Look.TERMINAL -> RectangleShape
    Look.METAL -> androidx.compose.foundation.shape.CutCornerShape(30)
    else -> androidx.compose.foundation.shape.CircleShape
}
