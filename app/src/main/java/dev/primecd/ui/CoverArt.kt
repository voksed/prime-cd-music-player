package dev.primecd.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Scale
import dev.primecd.CoverMode
import dev.primecd.CoverStyle
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The cover in the player, in one of three styles: HD (the picture), ASCII
 * (shape-matched coloured glyphs, as `render_ascii`) or Pixel (blocky half-block pixels),
 * each as a spinning disc, a card turning on its vertical axis, or a still square.
 * [angleDeg] is the current spin.
 */
@Composable
fun CoverArt(url: Any?, style: CoverStyle, mode: CoverMode, angleDeg: Float, size: Dp) {
    if (style == CoverStyle.HD && mode == CoverMode.CASSETTE) { Cassette(url, angleDeg, size); return }
    if (style == CoverStyle.HD) {
        val density = LocalDensity.current.density
        val shape = if (mode == CoverMode.DISC) CircleShape else RoundedCornerShape(size * 0.06f)
        Box(
            Modifier.size(size).graphicsLayer {
                when (mode) {
                    CoverMode.DISC -> rotationZ = angleDeg
                    CoverMode.SPIN3D -> { rotationY = angleDeg; cameraDistance = 14 * density }
                    CoverMode.STATIC, CoverMode.CASSETTE -> {}
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Artwork(url, size, shape = shape)
            if (mode == CoverMode.DISC) {
                Box(Modifier.size(size * 0.14f).clip(CircleShape).background(Background))
                Box(Modifier.size(size * 0.05f).clip(CircleShape).background(SurfaceHigh))
            }
            if (mode == CoverMode.SPIN3D) {
                // The back of the card is darker.
                val back = cos(Math.toRadians(angleDeg.toDouble())) < 0
                if (back) Box(Modifier.size(size).clip(shape).background(Color.Black.copy(alpha = 0.45f)))
            }
        }
        return
    }
    val texture = rememberTexture(url)
    val angle = Math.toRadians(angleDeg.toDouble()).toFloat()
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    }
    Canvas(Modifier.size(size)) {
        val tex = texture ?: return@Canvas
        if (style == CoverStyle.ASCII) drawAscii(tex, mode, angle, paint) else drawPixels(tex, mode, angle)
    }
}

/** Linear-light RGB of the cover, square, [Texture.SIZE]² samples. */
class Texture(val rgb: FloatArray) {
    fun sample(u: Float, v: Float, out: FloatArray) {
        val x = (u.coerceIn(0f, 0.9999f) * SIZE).toInt()
        val y = (v.coerceIn(0f, 0.9999f) * SIZE).toInt()
        val i = (y * SIZE + x) * 3
        out[0] = rgb[i]; out[1] = rgb[i + 1]; out[2] = rgb[i + 2]
    }

    companion object {
        const val SIZE = 128
        private val TO_LINEAR = FloatArray(256) { (it / 255f).toDouble().pow(2.2).toFloat() }

        fun from(bitmap: Bitmap): Texture {
            val side = minOf(bitmap.width, bitmap.height)
            val square = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
            val scaled = Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
            val px = IntArray(SIZE * SIZE)
            scaled.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
            val rgb = FloatArray(SIZE * SIZE * 3)
            for (i in px.indices) {
                val p = px[i]
                rgb[i * 3] = TO_LINEAR[(p shr 16) and 0xff]
                rgb[i * 3 + 1] = TO_LINEAR[(p shr 8) and 0xff]
                rgb[i * 3 + 2] = TO_LINEAR[p and 0xff]
            }
            return Texture(rgb)
        }
    }
}

@Composable
private fun rememberTexture(url: Any?): Texture? {
    val context = LocalContext.current
    var texture by remember(url) { mutableStateOf<Texture?>(null) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val result = context.imageLoader.execute(
            ImageRequest.Builder(context).data(url).size(256).scale(Scale.FILL).allowHardware(false)
                .apply { if (needsLetterboxCrop(url)) transformations(LetterboxCrop) }.build()
        )
        val bitmap = ((result as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        texture = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Texture.from(bitmap) }
    }
    return texture
}

/**
 * Colour and coverage at (x, y) in -1..1 (y up), for the given mode, like `sample_mode`.
 * Returns coverage; writes linear RGB to [out].
 */
private fun sampleMode(tex: Texture, x: Float, y: Float, angle: Float, mode: CoverMode, out: FloatArray): Float = when (mode) {
    CoverMode.STATIC -> if (abs(x) > 1 || abs(y) > 1) 0f else { tex.sample(x * 0.5f + 0.5f, 0.5f - y * 0.5f, out); 1f }
    CoverMode.DISC -> {
        val r = sqrt(x * x + y * y)
        when {
            r > 1f || r < 0.14f -> 0f
            r < 0.19f -> { out[0] = 0.28f; out[1] = 0.30f; out[2] = 0.34f; 0.9f }
            r > 0.96f -> { val rim = ((1 - r) / 0.04f).coerceIn(0f, 1f); out[0] = 0.25f * rim; out[1] = 0.28f * rim; out[2] = 0.33f * rim; rim }
            else -> {
                val ca = cos(-angle); val sa = sin(-angle)
                val rx = x * ca - y * sa
                val ry = x * sa + y * ca
                tex.sample(rx * 0.5f + 0.5f, 0.5f - ry * 0.5f, out)
                1f
            }
        }
    }
    // The cassette only rocks a little either way.
    CoverMode.CASSETTE -> sampleMode(tex, x, y, sin(angle) * CASSETTE_ROCK, CoverMode.SPIN3D, out)
    CoverMode.SPIN3D -> {
        val c = cos(angle)
        if (abs(c) < 0.03f) 0f else {
            val sx = x / c
            if (abs(sx) > 1 || abs(y) > 1) 0f else {
                tex.sample(sx * 0.5f + 0.5f, 0.5f - y * 0.5f, out)
                if (c < 0) { out[0] *= 0.55f; out[1] *= 0.55f; out[2] *= 0.55f }
                1f
            }
        }
    }
}

/** How far the cassette rocks either way, radians. */
private const val CASSETTE_ROCK = 0.31f

/**
 * A compact cassette with the cover as its label, rocking a little left and right while the
 * reels in its window turn. [angleDeg] drives both.
 */
@Composable
private fun Cassette(url: Any?, angleDeg: Float, size: Dp) {
    val density = LocalDensity.current.density
    val rock = sin(Math.toRadians(angleDeg.toDouble())).toFloat() * Math.toDegrees(CASSETTE_ROCK.toDouble()).toFloat()
    val height = size * 0.64f
    Box(
        Modifier.size(size, height).graphicsLayer {
            rotationY = rock
            rotationX = 6f
            cameraDistance = 12 * density
        },
    ) {
        // The shell.
        Canvas(Modifier.size(size, height)) {
            val r = size.toPx() * 0.04f
            drawRoundRect(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFF34373E), Color(0xFF1A1C20))),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
            )
            drawRoundRect(Color.White.copy(alpha = 0.08f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f * density))
            // The lower plate with the head openings.
            val w = this.size.width; val h = this.size.height
            val plate = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.2f, h); lineTo(w * 0.26f, h * 0.8f); lineTo(w * 0.74f, h * 0.8f); lineTo(w * 0.8f, h); close()
            }
            drawPath(plate, Color(0xFF2A2C31))
            for (x in listOf(0.33f, 0.45f, 0.55f, 0.67f)) drawCircle(Color.Black.copy(alpha = 0.7f), radius = w * 0.012f, center = Offset(w * x, h * 0.9f))
            // Screws.
            for ((sx, sy) in listOf(0.04f to 0.06f, 0.96f to 0.06f, 0.04f to 0.94f, 0.96f to 0.94f, 0.5f to 0.94f))
                drawCircle(Color(0xFF55585F), radius = w * 0.013f, center = Offset(w * sx, h * sy))
        }
        // The label: the cover, cropped to the label's shape.
        Box(
            Modifier.padding(start = size * 0.06f, top = size * 0.045f)
                .size(size * 0.88f, height * 0.7f)
                .clip(RoundedCornerShape(size * 0.02f)),
        ) {
            coil.compose.AsyncImage(url, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
            // The tape window with its two reels.
            Canvas(Modifier.matchParentSize()) {
                val w = this.size.width; val h = this.size.height
                drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.35f))))
                val win = androidx.compose.ui.geometry.Rect(Offset(w * 0.22f, h * 0.4f), Size(w * 0.56f, h * 0.36f))
                drawRoundRect(Color(0xE6101114), win.topLeft, win.size, androidx.compose.ui.geometry.CornerRadius(h * 0.08f))
                // Tape between the reels.
                drawRect(Color(0xFF3B2A1E), Offset(win.left + win.width * 0.2f, win.top + win.height * 0.62f), Size(win.width * 0.6f, win.height * 0.12f))
                val spin = Math.toRadians(angleDeg * 4.0).toFloat()
                for (cx in listOf(win.left + win.width * 0.22f, win.left + win.width * 0.78f)) {
                    val c = Offset(cx, win.center.y)
                    val rr = win.height * 0.36f
                    drawCircle(Color(0xFF3B2A1E), radius = rr * 1.15f, center = c)
                    drawCircle(Color(0xFFE8E6E1), radius = rr * 0.62f, center = c)
                    for (k in 0 until 6) {
                        val a = spin + k * (Math.PI / 3).toFloat()
                        drawLine(Color(0xFF1A1C20), Offset(c.x + cos(a) * rr * 0.25f, c.y + sin(a) * rr * 0.25f),
                            Offset(c.x + cos(a) * rr * 0.58f, c.y + sin(a) * rr * 0.58f), strokeWidth = rr * 0.14f)
                    }
                    drawCircle(Color(0xFF1A1C20), radius = rr * 0.2f, center = c)
                }
            }
        }
    }
}

private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]

private fun toSrgb(v: Float) = (v.coerceIn(0f, 1f).toDouble().pow(1 / 2.2) * 255).toInt()

private const val ASCII_COLS = 52
/** Width / height of a monospace cell, close to a terminal's 1:2. */
private const val CELL_ASPECT = 0.55f
private val SUB = arrayOf(-0.25f to 0.33f, 0.25f to 0.33f, -0.25f to 0f, 0.25f to 0f, -0.25f to -0.33f, 0.25f to -0.33f)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAscii(tex: Texture, mode: CoverMode, angle: Float, paint: Paint) {
    val side = size.minDimension
    val cellW = side / ASCII_COLS
    val cellH = cellW / CELL_ASPECT
    val rows = (side / cellH).toInt()
    paint.textSize = cellH * 0.92f
    val stepX = 2f / ASCII_COLS
    val stepY = 2f / rows
    val c = FloatArray(3)
    val sub = FloatArray(6)
    val canvas = drawContext.canvas.nativeCanvas
    for (row in 0 until rows) {
        for (col in 0 until ASCII_COLS) {
            val bx = -1 + (col + 0.5f) * stepX
            val by = 1 - (row + 0.5f) * stepY
            var maxSub = 0f
            var cov = 0f
            var wr = 0f; var wg = 0f; var wb = 0f; var tw = 0f
            for (k in 0 until 6) {
                val cv = sampleMode(tex, bx + SUB[k].first * stepX, by + SUB[k].second * stepY, angle, mode, c)
                cov += cv
                sub[k] = 0f
                if (cv > 0.01f) {
                    // Perceptual curve so dark details and highlights both stay distinct.
                    val yv = (luma(c).pow(0.54f) * cv).coerceIn(0f, 1f)
                    sub[k] = yv
                    if (yv > maxSub) maxSub = yv
                    val w = (yv + 0.12f) * cv
                    wr += c[0] * w; wg += c[1] * w; wb += c[2] * w; tw += w
                }
            }
            if (cov < 0.35f || maxSub < 0.03f) continue
            if (maxSub > 0.08f) for (k in 0 until 6) sub[k] = ((sub[k] / maxSub).pow(1.55f) * maxSub).coerceIn(0f, 1f)
            val ch = Glyphs.match(sub)
            val inv = 1.28f / tw.coerceAtLeast(1e-5f)
            paint.color = android.graphics.Color.rgb(toSrgb(wr * inv), toSrgb(wg * inv), toSrgb(wb * inv))
            canvas.drawText(ch.toString(), col * cellW, row * cellH + cellH * 0.8f, paint)
        }
    }
}

private const val PIXELS = 56

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPixels(tex: Texture, mode: CoverMode, angle: Float) {
    val side = size.minDimension
    val cell = side / PIXELS
    val c = FloatArray(3)
    for (row in 0 until PIXELS) {
        for (col in 0 until PIXELS) {
            val x = -1 + (col + 0.5f) * 2f / PIXELS
            val y = 1 - (row + 0.5f) * 2f / PIXELS
            val cov = sampleMode(tex, x, y, angle, mode, c)
            if (cov <= 0.04f) continue
            drawRect(
                Color(toSrgb(c[0]), toSrgb(c[1]), toSrgb(c[2])),
                topLeft = Offset(col * cell, row * cell),
                size = Size(cell + 0.5f, cell + 0.5f),
                alpha = cov.coerceIn(0f, 1f),
            )
        }
    }
}
