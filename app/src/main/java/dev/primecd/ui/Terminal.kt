package dev.primecd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val MONO = TextStyle(fontFamily = FontFamily.Monospace)

/**
 * A button of the terminal look: `[ text ]`, inverted when active. [description] is what
 * TalkBack reads, since "[>|]" says nothing to a screen reader.
 */
@Composable
fun TermButton(
    text: String,
    description: String,
    active: Boolean = false,
    enabled: Boolean = true,
    size: TextUnit = 16.sp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val fg = when { !enabled -> Muted.copy(alpha = 0.4f); active -> Color.Black; else -> OnBackground }
    Text(
        "[$text]",
        style = MONO,
        fontSize = size,
        color = fg,
        maxLines = 1,
        modifier = modifier
            .semantics { contentDescription = description }
            .background(if (active && enabled) Accent else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

/** How many monospace characters of [size] fit in the available width. */
@Composable
private fun charsFor(widthPx: Int, size: TextUnit): Int {
    val measurer = rememberTextMeasurer()
    val w = remember(size) { measurer.measure("0000000000", MONO.copy(fontSize = size)).size.width / 10f }
    return (widthPx / w).toInt().coerceAtLeast(4)
}

/** `[#########>---------]`: progress as text; tap or drag to seek when [onSeek] is given. */
@Composable
fun AsciiBar(fraction: Float, modifier: Modifier = Modifier, size: TextUnit = 14.sp, onSeek: ((Float) -> Unit)? = null, onDrag: ((Float?) -> Unit)? = null) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val n = charsFor(widthPx, size) - 2
        val f = fraction.coerceIn(0f, 1f)
        val done = (f * n).toInt().coerceIn(0, n)
        val bar = "[" + "#".repeat(done) + (if (done < n) ">" + "-".repeat(n - done - 1) else "") + "]"
        var dragX by remember { mutableStateOf<Float?>(null) }
        val input = if (onSeek == null) Modifier else Modifier
            .pointerInput(widthPx) { detectTapGestures { onSeek((it.x / widthPx).coerceIn(0f, 1f)) } }
            .pointerInput(widthPx) {
                detectHorizontalDragGestures(
                    onDragStart = { dragX = it.x; onDrag?.invoke(it.x / widthPx) },
                    onDragEnd = { dragX?.let { x -> onSeek((x / widthPx).coerceIn(0f, 1f)) }; dragX = null; onDrag?.invoke(null) },
                    onDragCancel = { dragX = null; onDrag?.invoke(null) },
                ) { change, delta -> dragX = ((dragX ?: change.position.x) + delta).coerceIn(0f, widthPx.toFloat()); onDrag?.invoke(dragX!! / widthPx) }
            }
        Text(bar, style = MONO, fontSize = size, color = Accent, maxLines = 1, overflow = TextOverflow.Clip,
            modifier = input.padding(vertical = 8.dp))
    }
}

private val BLOCKS = charArrayOf(' ', '▁', '▂', '▃', '▄', '▅', '▆', '▇', '█')

/** The spectrum as rows of block characters, like the terminal visualizer. */
@Composable
fun AsciiSpectrum(levels: FloatArray, modifier: Modifier = Modifier, rows: Int = 8, size: TextUnit = 14.sp) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val cols = charsFor(widthPx, size)
        Column {
            for (r in rows - 1 downTo 0) {
                val line = CharArray(cols) { c ->
                    val i = if (levels.isEmpty()) 0 else (c * levels.size / cols).coerceIn(0, levels.size - 1)
                    val v = (levels.getOrElse(i) { 0f }.coerceIn(0f, 1f) * rows - r) * 8
                    BLOCKS[v.toInt().coerceIn(0, 8)]
                }
                // Lower rows in the accent, the peaks in the second colour.
                Text(String(line), style = MONO, fontSize = size, lineHeight = size, maxLines = 1,
                    color = if (r >= rows * 2 / 3) Accent2 else Accent, overflow = TextOverflow.Clip)
            }
        }
    }
}

/** A heading of the terminal look: `── Title ──────`. */
@Composable
fun TermHeading(title: String, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val n = charsFor(widthPx, 15.sp)
        val head = "── $title "
        Text(head + "─".repeat((n - head.length).coerceAtLeast(2)), style = MONO, fontSize = 15.sp, color = Accent,
            maxLines = 1, overflow = TextOverflow.Clip)
    }
}

/** The bottom tabs as a line of text buttons. */
@Composable
fun TermTabs(selected: Int, onSelect: (Int) -> Unit) {
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().background(Surface).navigationBarsPadding().padding(vertical = 4.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly,
    ) {
        listOf("1 Файлы" to "Локальные", "2 YouTube" to "YouTube Music", "3 Радио" to "Радио", "4 Опции" to "Настройки")
            .forEachIndexed { i, (label, name) -> TermButton(label, name, active = i == selected, size = 13.sp) { onSelect(i) } }
    }
}

/** An icon button, or `[text]` in the terminal look. */
@Composable
fun IconOrTerm(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, description: String, onClick: () -> Unit) {
    if (Term.on) TermButton(text, description, size = 14.sp, onClick = onClick)
    else androidx.compose.material3.IconButton(onClick = onClick) { androidx.compose.material3.Icon(icon, description) }
}
