package dev.primecd.ui

import android.graphics.Bitmap
import coil.size.Size
import coil.transform.Transformation

/**
 * YouTube's 4:3 `hqdefault.jpg` frames a 16:9 video between black bars; cut them off so the
 * square cover shows the picture, not the bars.
 */
object LetterboxCrop : Transformation {
    override val cacheKey = "letterbox-crop"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val w = input.width
        val h = input.height
        fun dark(y: Int): Boolean {
            var sum = 0L
            val step = maxOf(1, w / 32)
            var n = 0
            var x = 0
            while (x < w) {
                val p = input.getPixel(x, y)
                sum += ((p shr 16) and 0xff) + ((p shr 8) and 0xff) + (p and 0xff)
                n++
                x += step
            }
            return sum / (3 * n) < 18
        }
        var top = 0
        while (top < h / 4 && dark(top)) top++
        var bottom = h - 1
        while (bottom > h * 3 / 4 && dark(bottom)) bottom--
        val cut = bottom - top + 1
        if (top < 4 && h - 1 - bottom < 4) return input
        return Bitmap.createBitmap(input, 0, top, w, cut)
    }
}

/** Only YouTube video stills come letterboxed. */
fun needsLetterboxCrop(url: Any?) = url is String && url.contains("i.ytimg.com/vi/")
