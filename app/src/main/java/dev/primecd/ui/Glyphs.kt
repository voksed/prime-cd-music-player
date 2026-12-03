package dev.primecd.ui

/**
 * Shape-aware glyphs : brightness of
 * the six regions [top-L, top-R, mid-L, mid-R, bot-L, bot-R] each character covers.
 */
internal object Glyphs {
    class Glyph(val ch: Char, val w: FloatArray)

    val ALL = arrayOf(
        Glyph('.', floatArrayOf(0.00f, 0.00f, 0.00f, 0.00f, 0.18f, 0.18f)),
        Glyph(',', floatArrayOf(0.00f, 0.00f, 0.00f, 0.00f, 0.12f, 0.30f)),
        Glyph('`', floatArrayOf(0.28f, 0.04f, 0.00f, 0.00f, 0.00f, 0.00f)),
        Glyph(39.toChar(), floatArrayOf(0.16f, 0.24f, 0.00f, 0.00f, 0.00f, 0.00f)), // apostrophe
        Glyph('"', floatArrayOf(0.34f, 0.34f, 0.00f, 0.00f, 0.00f, 0.00f)),
        Glyph('^', floatArrayOf(0.36f, 0.36f, 0.10f, 0.10f, 0.00f, 0.00f)),
        Glyph('_', floatArrayOf(0.00f, 0.00f, 0.00f, 0.00f, 0.48f, 0.48f)),
        Glyph('-', floatArrayOf(0.00f, 0.00f, 0.34f, 0.34f, 0.00f, 0.00f)),
        Glyph('~', floatArrayOf(0.08f, 0.08f, 0.36f, 0.36f, 0.04f, 0.04f)),
        Glyph(':', floatArrayOf(0.06f, 0.06f, 0.28f, 0.28f, 0.22f, 0.22f)),
        Glyph(';', floatArrayOf(0.04f, 0.04f, 0.26f, 0.26f, 0.24f, 0.36f)),
        Glyph('=', floatArrayOf(0.06f, 0.06f, 0.52f, 0.52f, 0.14f, 0.14f)),
        Glyph('/', floatArrayOf(0.05f, 0.58f, 0.28f, 0.34f, 0.58f, 0.05f)),
        Glyph('\\', floatArrayOf(0.58f, 0.05f, 0.34f, 0.28f, 0.05f, 0.58f)),
        Glyph('|', floatArrayOf(0.28f, 0.28f, 0.42f, 0.42f, 0.28f, 0.28f)),
        Glyph('!', floatArrayOf(0.34f, 0.34f, 0.36f, 0.36f, 0.24f, 0.24f)),
        Glyph('(', floatArrayOf(0.12f, 0.42f, 0.46f, 0.10f, 0.12f, 0.42f)),
        Glyph(')', floatArrayOf(0.42f, 0.12f, 0.10f, 0.46f, 0.42f, 0.12f)),
        Glyph('[', floatArrayOf(0.58f, 0.22f, 0.56f, 0.06f, 0.58f, 0.22f)),
        Glyph(']', floatArrayOf(0.22f, 0.58f, 0.06f, 0.56f, 0.22f, 0.58f)),
        Glyph('<', floatArrayOf(0.08f, 0.46f, 0.52f, 0.12f, 0.08f, 0.46f)),
        Glyph('>', floatArrayOf(0.46f, 0.08f, 0.12f, 0.52f, 0.46f, 0.08f)),
        Glyph('r', floatArrayOf(0.06f, 0.08f, 0.58f, 0.42f, 0.48f, 0.06f)),
        Glyph('7', floatArrayOf(0.64f, 0.68f, 0.14f, 0.52f, 0.36f, 0.14f)),
        Glyph('L', floatArrayOf(0.56f, 0.04f, 0.56f, 0.06f, 0.68f, 0.58f)),
        Glyph('J', floatArrayOf(0.06f, 0.56f, 0.08f, 0.56f, 0.54f, 0.64f)),
        Glyph('T', floatArrayOf(0.68f, 0.68f, 0.32f, 0.32f, 0.28f, 0.28f)),
        Glyph('Y', floatArrayOf(0.62f, 0.62f, 0.44f, 0.44f, 0.26f, 0.26f)),
        Glyph('v', floatArrayOf(0.06f, 0.06f, 0.54f, 0.54f, 0.38f, 0.38f)),
        Glyph('n', floatArrayOf(0.06f, 0.06f, 0.62f, 0.62f, 0.52f, 0.52f)),
        Glyph('u', floatArrayOf(0.04f, 0.04f, 0.52f, 0.52f, 0.64f, 0.64f)),
        Glyph('c', floatArrayOf(0.06f, 0.06f, 0.62f, 0.34f, 0.58f, 0.38f)),
        Glyph('o', floatArrayOf(0.08f, 0.08f, 0.62f, 0.62f, 0.60f, 0.60f)),
        Glyph('d', floatArrayOf(0.08f, 0.62f, 0.58f, 0.68f, 0.62f, 0.68f)),
        Glyph('b', floatArrayOf(0.62f, 0.08f, 0.68f, 0.58f, 0.68f, 0.62f)),
        Glyph('p', floatArrayOf(0.10f, 0.08f, 0.68f, 0.58f, 0.66f, 0.24f)),
        Glyph('q', floatArrayOf(0.08f, 0.10f, 0.58f, 0.68f, 0.24f, 0.66f)),
        Glyph('P', floatArrayOf(0.76f, 0.64f, 0.74f, 0.54f, 0.58f, 0.08f)),
        Glyph('F', floatArrayOf(0.76f, 0.68f, 0.72f, 0.48f, 0.56f, 0.06f)),
        Glyph('+', floatArrayOf(0.16f, 0.16f, 0.62f, 0.62f, 0.20f, 0.20f)),
        Glyph('*', floatArrayOf(0.56f, 0.56f, 0.58f, 0.58f, 0.14f, 0.14f)),
        Glyph('X', floatArrayOf(0.68f, 0.68f, 0.66f, 0.66f, 0.68f, 0.68f)),
        Glyph('H', floatArrayOf(0.70f, 0.70f, 0.80f, 0.80f, 0.70f, 0.70f)),
        Glyph('%', floatArrayOf(0.78f, 0.42f, 0.56f, 0.56f, 0.42f, 0.78f)),
        Glyph('#', floatArrayOf(0.80f, 0.80f, 0.88f, 0.88f, 0.80f, 0.80f)),
        Glyph('M', floatArrayOf(0.88f, 0.88f, 0.86f, 0.86f, 0.74f, 0.74f)),
        Glyph('W', floatArrayOf(0.74f, 0.74f, 0.86f, 0.86f, 0.88f, 0.88f)),
        Glyph('@', floatArrayOf(0.92f, 0.92f, 0.98f, 0.98f, 0.92f, 0.92f)),
    )

    /** Nearest glyph by squared distance, like `match_shape_glyph`. */
    fun match(v: FloatArray): Char {
        var best = '.'
        var bestDist = Float.MAX_VALUE
        for (g in ALL) {
            var d = 0f
            for (i in 0 until 6) { val x = v[i] - g.w[i]; d += x * x }
            if (d < bestDist) { bestDist = d; best = g.ch }
        }
        return best
    }
}
