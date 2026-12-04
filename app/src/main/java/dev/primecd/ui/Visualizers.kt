package dev.primecd.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.primecd.playback.Spectrum
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/** Seconds since the composable appeared, ticking every frame. */
@Composable
fun rememberClock(): Float {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { t = (it - start) / 1e9f }
    }
    return t
}

private fun avg(levels: FloatArray, from: Int, to: Int): Float {
    var s = 0f
    for (i in from until to) s += levels[i]
    return s / (to - from)
}

/** Polished chrome: light and dark bands, as mercury or a bike's tank. */
val ChromeColors = listOf(
    Color(0xFF2B2E33), Color(0xFFF4F6F9), Color(0xFF7C838C), Color(0xFFE6EAEF), Color(0xFF3A3D42), Color(0xFFBFC6CF),
)

// ───────────────────────────── Winamp ─────────────────────────────

/**
 * The panel of an old desktop player: a spectrum analyzer of green-to-red bars with peak dots
 * on the left and an oscilloscope on the right, on black behind a bevelled frame.
 */
@Composable
fun WinampPanel(modifier: Modifier, levels: FloatArray) {
    val wave by Spectrum.wave.collectAsState()
    val peaks = remember { FloatArray(BARS) }
    val lastFrame = remember { longArrayOf(0L) }
    Canvas(modifier) {
        val now = System.nanoTime()
        val dt = if (lastFrame[0] == 0L) 0f else ((now - lastFrame[0]) / 1e9f).coerceAtMost(0.1f)
        lastFrame[0] = now
        val px = 1.5f.dp.toPx()
        // The bevel: light above and left, dark below and right, like a 90s window.
        drawRect(Color(0xFF29293A))
        drawRect(Color(0xFF6E6E8A), size = Size(size.width, px))
        drawRect(Color(0xFF6E6E8A), size = Size(px, size.height))
        drawRect(Color(0xFF101018), Offset(0f, size.height - px), Size(size.width, px))
        drawRect(Color(0xFF101018), Offset(size.width - px, 0f), Size(px, size.height))
        val pad = 6.dp.toPx()
        val inner = Size(size.width - 2 * pad, size.height - 2 * pad)
        drawRect(Color.Black, Offset(pad, pad), inner)

        // A faint dot grid, as the LCD of the original had.
        val gap = 4.dp.toPx()
        var gy = pad + gap
        while (gy < pad + inner.height) {
            var gx = pad + gap
            while (gx < pad + inner.width) { drawRect(Color(0xFF101A10), Offset(gx, gy), Size(px * 0.7f, px * 0.7f)); gx += gap }
            gy += gap
        }

        // The analyzer: the left half, bars of stacked cells.
        val half = inner.width * 0.52f
        val barW = half / BARS
        val cell = 3.dp.toPx()
        val cells = (inner.height / cell).toInt()
        for (b in 0 until BARS) {
            val band = (b * Spectrum.BANDS / BARS).coerceAtMost(Spectrum.BANDS - 1)
            val level = maxOf(levels[band], levels[(band + 1).coerceAtMost(Spectrum.BANDS - 1)])
            val lit = (level * cells).toInt()
            val x = pad + b * barW + barW * 0.12f
            for (c in 0 until lit) {
                val y = pad + inner.height - (c + 1) * cell
                drawRect(winampColor(c.toFloat() / cells), Offset(x, y + cell * 0.18f), Size(barW * 0.76f, cell * 0.72f))
            }
            peaks[b] = maxOf(level, peaks[b] - dt * 0.35f)
            val py = pad + inner.height - (peaks[b] * cells + 1) * cell
            drawRect(Color(0xFFC8C8D8), Offset(x, py.coerceAtLeast(pad)), Size(barW * 0.76f, cell * 0.6f))
        }

        // The oscilloscope: the right half, dots coloured by how far they swing.
        val left = pad + half + 6.dp.toPx()
        val w = pad + inner.width - left
        val mid = pad + inner.height / 2
        drawLine(Color(0xFF1F3A1F), Offset(left, mid), Offset(left + w, mid), px * 0.6f)
        var prev: Offset? = null
        for (i in wave.indices) {
            val v = (wave[i] * 2.4f).coerceIn(-1f, 1f)
            val p = Offset(left + w * i / (wave.size - 1), mid - v * inner.height * 0.46f)
            prev?.let { drawLine(winampColor(0.25f + abs(v) * 0.75f), it, p, strokeWidth = px * 1.4f, cap = StrokeCap.Square) }
            prev = p
        }
    }
}

private const val BARS = 19

/** Green at the floor, yellow in the middle, red at the top. */
private fun winampColor(f: Float): Color = when {
    f < 0.5f -> lerp(Color(0xFF16C516), Color(0xFFE8E21A), f / 0.5f)
    else -> lerp(Color(0xFFE8E21A), Color(0xFFEF2B13), ((f - 0.5f) / 0.5f).coerceAtMost(1f))
}

// ───────────────────────────── Plasma ─────────────────────────────

/**
 * Behind the cover, in the manner of MilkDrop: the waveform bent into a ring, each new ring
 * flying out from the middle while it turns and shifts colour, so the rings make a tunnel
 * that pulses with the bass.
 */
@Composable
fun Plasma(modifier: Modifier, levels: FloatArray) {
    val wave by Spectrum.wave.collectAsState()
    val t = rememberClock()
    val trail = remember { ArrayDeque<FloatArray>() }
    val lastWave = remember { arrayOfNulls<FloatArray>(1) }
    Canvas(modifier) {
        if (lastWave[0] !== wave) {
            lastWave[0] = wave
            trail.addLast(wave.copyOf())
            while (trail.size > TRAIL) trail.removeFirst()
        }
        val bass = avg(levels, 0, 6)
        val c = center
        val maxR = size.minDimension / 2
        drawCircle(
            Brush.radialGradient(listOf(hue(t * 25f + 200f).copy(alpha = 0.18f + bass * 0.3f), Color.Transparent), c, maxR),
            radius = maxR, center = c,
        )
        val n = trail.size
        trail.forEachIndexed { k, w ->
            val age = 1f - (k + 1f) / TRAIL // newest is 0
            val r = maxR * (0.28f + age * 0.85f) * (1f + bass * 0.12f)
            if (r > maxR * 1.15f) return@forEachIndexed
            val alpha = ((1f - age) * 0.85f).coerceIn(0f, 1f) * (if (k == n - 1) 1f else 0.8f)
            rotate(t * 24f + age * 140f, c) {
                drawPath(waveRing(w, c, r, 0.55f + bass), hue(t * 40f + age * 220f).copy(alpha = alpha),
                    style = Stroke(width = (1.5f + 3f * (1f - age)) * density))
            }
        }
    }
}

private const val TRAIL = 26

/** The waveform as a closed ring of radius [r]; mirrored so the ends meet. */
private fun waveRing(w: FloatArray, c: Offset, r: Float, gain: Float): Path = Path().apply {
    val steps = 128
    for (s in 0..steps) {
        val f = s.toFloat() / steps
        val i = ((if (f < 0.5f) f * 2 else (1 - f) * 2) * (w.size - 1)).toInt()
        val rr = r * (1f + (w[i] * gain).coerceIn(-0.6f, 0.6f))
        val a = 2 * PI * f - PI / 2
        val x = c.x + (rr * cos(a)).toFloat(); val y = c.y + (rr * sin(a)).toFloat()
        if (s == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** A rainbow colour; in the terminal, a shade between its green and amber instead. */
private fun hue(deg: Float): Color {
    val d = ((deg % 360f) + 360f) % 360f
    return if (Term.on) lerp(Accent, Accent2, abs(d - 180f) / 180f) else Color.hsv(d, 0.75f, 1f)
}

// ───────────────────────────── Spikes ─────────────────────────────

/** Chrome spikes around a cover of [coverSide], growing with the bands and reddening at the tips. */
@Composable
fun SpikesSpectrum(modifier: Modifier, coverSide: Dp, levels: FloatArray) {
    val t = rememberClock()
    Canvas(modifier) {
        val c = center
        val r0 = coverSide.toPx() / 2 + 2.dp.toPx()
        val maxLen = (size.minDimension / 2 - r0).coerceAtLeast(4.dp.toPx())
        val count = Spectrum.BANDS * 2
        val halfBase = (PI * r0 / count * 0.95).toFloat()
        for (i in 0 until count) {
            val band = if (i < Spectrum.BANDS) i else count - 1 - i
            val level = levels[band]
            // A little jitter, so the crown looks forged rather than machined.
            val jitter = 0.85f + 0.15f * sin(i * 12.9898f + t * 7f)
            val len = (6.dp.toPx() + level * maxLen) * jitter
            val a = (-PI / 2 + 2 * PI * i / count).toFloat()
            val dir = Offset(cos(a), sin(a)); val side = Offset(-dir.y, dir.x)
            val base = c + dir * r0
            val tip = c + dir * (r0 + len)
            val p = Path().apply {
                moveTo(base.x + side.x * halfBase, base.y + side.y * halfBase)
                lineTo(tip.x, tip.y)
                lineTo(base.x - side.x * halfBase, base.y - side.y * halfBase)
                close()
            }
            drawPath(p, Brush.linearGradient(ChromeColors, base + side * halfBase, base - side * halfBase))
            if (level > 0.35f) {
                val mid = c + dir * (r0 + len * 0.55f)
                val q = Path().apply {
                    moveTo(mid.x + side.x * halfBase * 0.45f, mid.y + side.y * halfBase * 0.45f)
                    lineTo(tip.x, tip.y)
                    lineTo(mid.x - side.x * halfBase * 0.45f, mid.y - side.y * halfBase * 0.45f)
                    close()
                }
                drawPath(q, Color(0xFFE0303A).copy(alpha = ((level - 0.35f) / 0.65f).coerceIn(0f, 1f) * 0.85f))
            }
        }
    }
}

// ───────────────────────────── Sphere ─────────────────────────────

/**
 * In place of the cover: a ball of mercury that never keeps its shape. Two crowns of spikes turn
 * against each other and stab out with the music; the surface wobbles and swells with the bass.
 */
@Composable
fun MetalSphere(size: Dp) {
    val levels by Spectrum.levels.collectAsState()
    val t = rememberClock()
    Canvas(Modifier.size(size)) { drawSphere(levels, t) }
}

private fun DrawScope.drawSphere(levels: FloatArray, t: Float) {
    val c = center
    val bass = avg(levels, 0, 6)
    val mids = avg(levels, 6, 24)
    val r = size.minDimension * 0.27f * (1f + bass * 0.12f)
    // A red glow behind, breathing with the bass.
    drawCircle(Brush.radialGradient(listOf(Color(0xFFE0303A).copy(alpha = 0.15f + bass * 0.35f), Color.Transparent), c, r * 2.2f),
        radius = r * 2.2f, center = c)
    val outline = Path()
    val steps = 360
    for (s in 0..steps) {
        val th = (2 * PI * s / steps).toFloat()
        val wobble = 0.07f * sin(3 * th + t * 1.3f) + 0.05f * sin(5 * th - t * 0.9f + 1f) + 0.04f * sin(8 * th + t * 2.3f)
        val spike = maxOf(
            crown(th, t * 0.25f, 13, levels, t, 0f),
            crown(th, -t * 0.18f, 21, levels, t, 17f) * 0.75f,
        )
        val rr = (r * (1f + wobble * (1f + bass * 2f) + spike * (0.3f + mids * 0.55f + bass * 0.3f)))
            .coerceAtMost(size.minDimension * 0.49f)
        val x = c.x + rr * cos(th); val y = c.y + rr * sin(th)
        if (s == 0) outline.moveTo(x, y) else outline.lineTo(x, y)
    }
    outline.close()
    // Chrome: a hot highlight up and to the left, dark bands, a pale rim from the floor.
    drawPath(outline, Brush.radialGradient(
        0f to Color.White, 0.18f to Color(0xFFDDE2E8), 0.42f to Color(0xFF6D737B), 0.62f to Color(0xFF1C1D21),
        0.82f to Color(0xFF9AA1AA), 1f to Color(0xFF2B2D31),
        center = Offset(c.x - r * 0.35f, c.y - r * 0.4f), radius = r * 2.3f,
    ))
    drawPath(outline, Color.White.copy(alpha = 0.35f), style = Stroke(width = 1.2f * density))
    // A reflected window, the oldest trick for making a ball look like metal.
    scale(1f, 0.55f, Offset(c.x - r * 0.3f, c.y - r * 0.5f)) {
        drawCircle(Color.White.copy(alpha = 0.55f), radius = r * 0.22f, center = Offset(c.x - r * 0.3f, c.y - r * 0.5f))
    }
}

/** How far a crown of [k] spikes, turned by [turn], stabs out at angle [th]: 0..~1.3. */
private fun crown(th: Float, turn: Float, k: Int, levels: FloatArray, t: Float, seed: Float): Float {
    val phase = (th + turn) * k / (2 * PI.toFloat())
    val idx = floor(phase)
    val frac = phase - idx
    val tri = (1f - abs(frac - 0.5f) * 2f).coerceAtLeast(0f)
    val n = (((idx % k) + k) % k).toInt()
    val band = (n * Spectrum.BANDS / k).coerceIn(0, Spectrum.BANDS - 1)
    val len = 0.25f + levels[band] * 0.9f + 0.15f * sin(n * 12.9898f + seed + t * 3.1f)
    return tri.pow(7) * len
}
