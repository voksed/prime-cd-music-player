package dev.primecd.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import dev.primecd.lyrics.LyricLine

/**
 * How far into line [i] the singer is, 0..1. Lyrics only carry line times, so the words are
 * spread over the line's time, capped by a natural pace so a long pause after the line
 * doesn't stretch it.
 */
fun lineProgress(lines: List<LyricLine>, i: Int, positionMs: Long): Float {
    val line = lines[i]
    val next = lines.getOrNull(i + 1)?.timeMs ?: (line.timeMs + 5_000)
    val natural = (line.text.length * 75L).coerceIn(1_200, 8_000)
    val span = minOf(next - line.timeMs, natural).coerceAtLeast(300)
    return ((positionMs - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
}

/** The line with the sung words in [sung] and the rest in [rest], whole words at a time. */
fun karaoke(text: String, progress: Float, sung: Color, rest: Color): AnnotatedString = buildAnnotatedString {
    val cut = (text.length * progress).toInt()
    // Snap to the end of the word being sung, so a word lights up as a whole.
    val end = if (cut <= 0) 0 else text.indexOf(' ', cut - 1).let { if (it < 0) text.length else it }
    withStyle(SpanStyle(color = sung)) { append(text.substring(0, end)) }
    withStyle(SpanStyle(color = rest)) { append(text.substring(end)) }
}
