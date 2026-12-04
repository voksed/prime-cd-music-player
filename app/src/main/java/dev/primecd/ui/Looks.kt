package dev.primecd.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.PI
import kotlin.math.sin

/** The backdrop of the main screens in the current look. */
fun Modifier.lookBackdrop(): Modifier = when {
    Term.aero -> background(Brush.verticalGradient(listOf(Color(0xFF0E3566), Color(0xFF07182F), Color(0xFF071528)))).drawBehind { aeroSwooshes() }
    Term.metal -> background(Color(0xFF050505)).drawBehind {
        drawRect(Brush.radialGradient(listOf(Color(0x33E0303A), Color.Transparent), Offset(size.width / 2, size.height), size.width))
    }
    else -> background(Background)
}

/** The player's backdrop in the current look. */
fun Modifier.playerBackdrop(): Modifier = when {
    Term.on -> background(Background)
    Term.aero -> background(Brush.verticalGradient(listOf(Color(0xFF1D5DA3), Color(0xFF0B2A52), Color(0xFF071528)))).drawBehind { aeroSwooshes() }
    Term.metal -> background(Brush.verticalGradient(listOf(Color(0xFF1C0709), Color(0xFF070707), Color(0xFF050505))))
    else -> background(Brush.verticalGradient(listOf(Color(0xFF13201C), Background, Background)))
}

/** Soft light ribbons over the sky, as on the desktop of the late 2000s. */
private fun DrawScope.aeroSwooshes() {
    val w = size.width; val h = size.height
    fun ribbon(y0: Float, y1: Float, color: Color, width: Float) {
        val p = Path().apply { moveTo(-w * 0.1f, h * y0); cubicTo(w * 0.3f, h * (y0 - 0.12f), w * 0.6f, h * (y1 + 0.14f), w * 1.1f, h * y1) }
        drawPath(p, Brush.horizontalGradient(listOf(Color.Transparent, color, Color.Transparent)), style = Stroke(width = width, cap = StrokeCap.Round))
    }
    ribbon(0.34f, 0.22f, Color(0x3360D0FF), w * 0.22f)
    ribbon(0.4f, 0.3f, Color(0x2A9BE15D), w * 0.08f)
    ribbon(0.46f, 0.36f, Color(0x40FFFFFF), w * 0.012f)
    ribbon(0.78f, 0.66f, Color(0x2260D0FF), w * 0.16f)
    // The glass sheen across the top.
    drawRect(Brush.verticalGradient(listOf(Color(0x26FFFFFF), Color.Transparent), 0f, h * 0.12f))
}

/**
 * The metal look's frame: two vines of mercury winding along the edges of the screen, thorned,
 * with clusters of spikes in the corners. It breathes slowly.
 */
@Composable
fun Modifier.metalFrame(): Modifier {
    if (!Term.metal) return this
    val t by rememberInfiniteTransition(label = "vines").animateFloat(0f, (2 * PI).toFloat(),
        infiniteRepeatable(tween(7000, easing = LinearEasing)), label = "phase")
    return drawWithContent {
        drawContent()
        drawVines(t)
    }
}

private fun DrawScope.drawVines(t: Float) {
    densityNow = density
    val inset = 7.dp()
    val w = size.width; val h = size.height
    // The frame's path as one loop: top, right, bottom, left.
    val edges = listOf(
        Offset(inset, inset) to Offset(w - inset, inset),
        Offset(w - inset, inset) to Offset(w - inset, h - inset),
        Offset(w - inset, h - inset) to Offset(inset, h - inset),
        Offset(inset, h - inset) to Offset(inset, inset),
    )
    val chrome = Brush.linearGradient(ChromeColors, Offset.Zero, Offset(38.dp(), 38.dp()), TileMode.Mirror)
    for ((vine, phase) in listOf(0 to 0f, 1 to PI.toFloat())) {
        val p = Path()
        var first = true
        for ((a, b) in edges) {
            val d = b - a
            val len = d.getDistance()
            val n = Offset(-d.y / len, d.x / len) // inward
            val steps = (len / 6.dp()).toInt().coerceAtLeast(8)
            for (s in 0..steps) {
                val f = s.toFloat() / steps
                val along = a + d * f
                val amp = 4.5f.dp() * (1f - 0.25f * vine)
                val off = amp * sin(f * len / 22.dp() + t + phase)
                val pt = along + n * (off + 3.dp())
                if (first) { p.moveTo(pt.x, pt.y); first = false } else p.lineTo(pt.x, pt.y)
            }
            // Thorns where this vine swings outward.
            val thorns = (len / 44.dp()).toInt()
            for (k in 0 until thorns) {
                val f = (k + 0.5f + vine * 0.5f) / thorns
                val base = a + d * f + n * (3.dp() + 4.5f.dp() * sin(f * len / 22.dp() + t + phase))
                val out = if ((k + vine) % 2 == 0) n else -n
                val tipLen = (7f + 3f * sin(t * 2 + k)).dp()
                val dir = d / len
                val thorn = Path().apply {
                    moveTo(base.x - dir.x * 2.5f.dp(), base.y - dir.y * 2.5f.dp())
                    lineTo(base.x + out.x * tipLen + dir.x * 2.dp(), base.y + out.y * tipLen + dir.y * 2.dp())
                    lineTo(base.x + dir.x * 2.5f.dp(), base.y + dir.y * 2.5f.dp())
                    close()
                }
                drawPath(thorn, chrome)
            }
        }
        drawPath(p, Color.Black.copy(alpha = 0.6f), style = Stroke(width = (4.5f - vine).dp() + 2.dp(), cap = StrokeCap.Round))
        drawPath(p, chrome, style = Stroke(width = (4.5f - vine).dp(), cap = StrokeCap.Round))
    }
    // Spikes bursting from each corner.
    for ((cx, cy) in listOf(0f to 0f, w to 0f, w to h, 0f to h)) {
        val corner = Offset(cx, cy)
        val inward = Offset(if (cx == 0f) 1f else -1f, if (cy == 0f) 1f else -1f)
        for (k in -2..2) {
            val ang = Math.atan2(inward.y.toDouble(), inward.x.toDouble()) + k * 0.32
            val dir = Offset(Math.cos(ang).toFloat(), Math.sin(ang).toFloat())
            val side = Offset(-dir.y, dir.x)
            val len = (if (k == 0) 34f else 22f - abs(k) * 3f).dp() * (1f + 0.06f * sin(t * 2 + k))
            val base = corner + inward * 6.dp()
            val spike = Path().apply {
                moveTo(base.x + side.x * 4.dp(), base.y + side.y * 4.dp())
                lineTo(base.x + dir.x * len, base.y + dir.y * len)
                lineTo(base.x - side.x * 4.dp(), base.y - side.y * 4.dp())
                close()
            }
            drawPath(spike, Brush.linearGradient(ChromeColors, base + side * 4.dp(), base - side * 4.dp()))
        }
        drawCircle(Brush.radialGradient(listOf(Color.White, Color(0xFF6D737B), Color(0xFF1C1D21)), corner + inward * 9.dp(), 7.dp()),
            radius = 7.dp(), center = corner + inward * 9.dp())
    }
}

private fun abs(i: Int) = kotlin.math.abs(i)
private fun Float.dp(): Float = this * densityNow
private fun Int.dp(): Float = this * densityNow
/** The density of the frame being drawn, for the dp helpers above (drawing is on the main thread). */
private var densityNow = 1f
