package dev.primecd.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import dev.primecd.App
import dev.primecd.CoverMode
import dev.primecd.CoverStyle
import dev.primecd.VisualizerMode
import dev.primecd.lyrics.LyricsState
import dev.primecd.lyrics.activeIndex
import dev.primecd.playback.NowPlaying
import dev.primecd.playback.PlaybackEvents
import dev.primecd.playback.Spectrum
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private enum class PlayerView { COVER, LYRICS, QUEUE, ZEN }

@Composable
fun MiniPlayer(onOpen: () -> Unit) {
    val hub = App.instance.player
    val now by hub.now.collectAsState()
    val playing by hub.playing.collectAsState()
    val progress by hub.progress.collectAsState()
    val icy by PlaybackEvents.icyTitle.collectAsState()
    val n = now ?: return
    if (Term.on) {
        Column(Modifier.fillMaxWidth().background(Surface).clickable(onClick = onOpen).padding(horizontal = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((if (playing) "> " else "| ") + (if (n.isRadio) icy ?: n.title else n.title) +
                    (if (n.artist.isNotBlank()) " — " + n.artist else ""),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), color = OnBackground)
                TermButton(if (playing) "||" else " >", "Пауза / пуск", onClick = hub::toggle)
                TermButton(">|", "Следующий", onClick = hub::next)
            }
            if (!n.isRadio && progress.durationMs > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                AsciiBar(progress.positionMs.toFloat() / progress.durationMs, Modifier.weight(1f), size = 11.sp)
                Text(" ${formatTime(progress.positionMs)}/${formatTime(progress.durationMs)}", color = Muted, fontSize = 11.sp)
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().background(Surface).clickable(onClick = onOpen)) {
        if (!n.isRadio && progress.durationMs > 0) {
            LinearProgressIndicator(
                progress = { (progress.positionMs.toFloat() / progress.durationMs).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(2.dp), color = Accent, trackColor = SurfaceHigh, drawStopIndicator = {},
            )
        }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(n.artwork, 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (n.isRadio) icy ?: n.title else n.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Text(if (n.isRadio && icy != null) n.title else n.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted,
                    style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = hub::toggle) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Пауза / пуск") }
            IconButton(onClick = hub::next) { Icon(Icons.Default.SkipNext, "Следующий") }
        }
    }
}

@Composable
fun PlayerScreen(onClose: () -> Unit) {
    val app = App.instance
    val hub = app.player
    val now by hub.now.collectAsState()
    val playing by hub.playing.collectAsState()
    val buffering by hub.buffering.collectAsState()
    val icy by PlaybackEvents.icyTitle.collectAsState()
    val error by PlaybackEvents.error.collectAsState()
    var view by rememberSaveable { mutableStateOf(PlayerView.COVER) }
    val n = now ?: run {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    // Drawn above the screens: no tap may reach the search field underneath (it popped the
    // keyboard up over the player), and a field focused before opening lets go of it.
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.clearFocus(force = true); keyboard?.hide() }
    // Drawn above the Scaffold, so it sets its own content colour for text and icons.
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
    Column(
        Modifier.fillMaxSize()
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .playerBackdrop()
            .statusBarsPadding().navigationBarsPadding().metalFrame().padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Свернуть") }
            Text(
                when { n.isRadio -> "Интернет-радио"; n.isYtm -> dev.primecd.sources.SourceKind.of(dev.primecd.ytm.sourceOf(n.mediaId.removePrefix("ytm:")) ?: "yt").label; else -> "Локальная музыка" },
                color = Muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f), textAlign = TextAlign.Center,
            )
            VisualMenu()
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (view) {
                PlayerView.COVER -> CoverWithVisualizer(n, playing)
                PlayerView.LYRICS -> LyricsView()
                PlayerView.QUEUE -> QueueView()
                PlayerView.ZEN -> ZenView(n, playing)
            }
        }

        Text(if (n.isRadio) icy ?: n.title else n.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(if (n.isRadio && icy != null) n.title else listOf(n.artist, n.album).filter { it.isNotBlank() }.joinToString(" · "),
            color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(8.dp))

        if (n.isRadio) {
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (playing) Color(0xFFFF5370) else Muted))
                Spacer(Modifier.width(8.dp))
                Text("В ЭФИРЕ", color = Muted, style = MaterialTheme.typography.labelMedium)
            }
        } else SeekBar()

        Controls(playing, buffering, n.isRadio)
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            ToggleIcon(Icons.Default.Lyrics, "Текст", view == PlayerView.LYRICS, enabled = !n.isRadio) {
                view = if (view == PlayerView.LYRICS) PlayerView.COVER else PlayerView.LYRICS
            }
            ToggleIcon(Icons.Default.SelfImprovement, "Zen", view == PlayerView.ZEN) {
                view = if (view == PlayerView.ZEN) PlayerView.COVER else PlayerView.ZEN
            }
            CoverButton(n)
            SleepButton()
            if (n.isYtm) {
                val id = n.mediaId.removePrefix("ytm:")
                TrackMenu(dev.primecd.ytm.YtTrack(id, n.title, n.artist, n.durationMs.takeIf { it > 0 }, n.artwork))
            }
            ToggleIcon(Icons.AutoMirrored.Filled.QueueMusic, "Очередь", view == PlayerView.QUEUE) {
                view = if (view == PlayerView.QUEUE) PlayerView.COVER else PlayerView.QUEUE
            }
        }
    }
    }
}

@Composable
private fun ToggleIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    if (Term.on) {
        val short = when (label) { "Текст" -> "txt"; "Zen" -> "zen"; "Очередь" -> "que"; "Перемешать" -> "shf"; else -> label.take(3).lowercase() }
        TermButton(short, label, active = active, enabled = enabled, onClick = onClick)
        return
    }
    val tint by animateColorAsState(if (active) Accent else MaterialTheme.colorScheme.onBackground, label = "tint")
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, label, tint = if (enabled) tint else Muted.copy(alpha = 0.4f)) }
}

@Composable
private fun VisualMenu() {
    val settings = App.instance.settings
    val vis by settings.visualizer.collectAsState()
    val cover by settings.cover.collectAsState()
    val style by settings.style.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.GraphicEq, "Вид") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text("Визуализатор", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            VisualizerMode.entries.forEach { m ->
                DropdownMenuItem(text = { Text((if (m == vis) "● " else "   ") + m.label) }, onClick = { settings.setVisualizer(m) })
            }
            Text("Обложка", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            CoverMode.entries.forEach { m ->
                DropdownMenuItem(text = { Text((if (m == cover) "● " else "   ") + m.label) }, onClick = { settings.setCover(m) })
            }
            Text("Стиль", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            CoverStyle.entries.forEach { m ->
                DropdownMenuItem(text = { Text((if (m == style) "● " else "   ") + m.label) }, onClick = { settings.setStyle(m) })
            }
        }
    }
}

@Composable
private fun SeekBar() {
    val hub = App.instance.player
    val progress by hub.progress.collectAsState()
    var dragging by remember { mutableStateOf<Float?>(null) }
    val duration = progress.durationMs.coerceAtLeast(1)
    val value = dragging ?: (progress.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    if (Term.on) {
        AsciiBar(value, onSeek = { hub.seekTo((it * duration).toLong()) }, onDrag = { dragging = it })
        Row(Modifier.fillMaxWidth()) {
            Text(formatTime((value * duration).toLong()), color = Muted, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.weight(1f))
            Text(formatTime(progress.durationMs), color = Muted, style = MaterialTheme.typography.labelSmall)
        }
        return
    }
    Slider(
        value = value,
        onValueChange = { dragging = it },
        onValueChangeFinished = { dragging?.let { hub.seekTo((it * duration).toLong()) }; dragging = null },
        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = SurfaceHigh),
    )
    Row(Modifier.fillMaxWidth()) {
        Text(formatTime(((dragging ?: value) * duration).toLong()), color = Muted, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.weight(1f))
        Text(formatTime(progress.durationMs), color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun Controls(playing: Boolean, buffering: Boolean, live: Boolean) {
    val hub = App.instance.player
    val shuffle by hub.shuffle.collectAsState()
    val repeat by hub.repeat.collectAsState()
    if (Term.on) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TermButton("shf", "Перемешать", active = shuffle, enabled = !live, onClick = hub::toggleShuffle)
            TermButton("|<", "Предыдущий", size = 20.sp, onClick = hub::previous)
            TermButton(if (buffering) "..." else if (playing) "||" else " >", "Пауза / пуск", active = true, size = 26.sp, onClick = hub::toggle)
            TermButton(">|", "Следующий", size = 20.sp, onClick = hub::next)
            TermButton(when (repeat) { Player.REPEAT_MODE_ONE -> "rp1"; Player.REPEAT_MODE_ALL -> "rep"; else -> "rep" }, "Повтор",
                active = repeat != Player.REPEAT_MODE_OFF, onClick = hub::cycleRepeat)
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        ToggleIcon(Icons.Default.Shuffle, "Перемешать", shuffle, enabled = !live, onClick = hub::toggleShuffle)
        IconButton(onClick = hub::previous, modifier = Modifier.size(56.dp)) { Icon(Icons.Default.SkipPrevious, "Предыдущий", Modifier.size(36.dp)) }
        FilledIconButton(onClick = hub::toggle, modifier = Modifier.size(72.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Accent, contentColor = Color(0xFF00382A))) {
            if (buffering) CircularProgressIndicator(Modifier.size(28.dp), color = Color(0xFF00382A), strokeWidth = 3.dp)
            else Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Пауза / пуск", Modifier.size(40.dp))
        }
        IconButton(onClick = hub::next, modifier = Modifier.size(56.dp)) { Icon(Icons.Default.SkipNext, "Следующий", Modifier.size(36.dp)) }
        ToggleIcon(if (repeat == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, "Повтор",
            repeat != Player.REPEAT_MODE_OFF, onClick = hub::cycleRepeat)
    }
}

@Composable
private fun spinAngle(key: Any, playing: Boolean, mode: CoverMode): Float {
    // The disc turns at 33⅓ rpm, the 3D card slower; both hold their angle when paused.
    var angle by remember(key) { mutableFloatStateOf(0f) }
    LaunchedEffect(playing, mode) {
        if (!playing || mode == CoverMode.STATIC) return@LaunchedEffect
        val speed = when (mode) { CoverMode.DISC -> 200f; else -> 60f }
        var last = 0L
        while (true) withFrameNanos { t ->
            if (last != 0L) angle = (angle + (t - last) / 1e9f * speed) % 360f
            last = t
        }
    }
    return if (mode == CoverMode.STATIC) 0f else angle
}

@Composable
private fun CoverWithVisualizer(n: NowPlaying, playing: Boolean) {
    val settings = App.instance.settings
    val vis by settings.visualizer.collectAsState()
    val coverMode by settings.cover.collectAsState()
    val style by settings.style.collectAsState()
    val levels by Spectrum.levels.collectAsState()
    val angle = spinAngle(n.mediaId, playing, coverMode)

    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f, matchHeightConstraintsFirst = true), contentAlignment = Alignment.Center) {
        val side = min(maxWidth.value, maxHeight.value).dp
        // The terminal draws every spectrum as its rows of block characters.
        val mode = if (Term.on && vis != VisualizerMode.RING && vis != VisualizerMode.OFF) VisualizerMode.BARS else vis
        when (mode) {
            VisualizerMode.BARS -> if (Term.on) {
                CoverArt(n.artwork, style, coverMode, angle, side * 0.88f)
                AsciiSpectrum(levels, Modifier.align(Alignment.BottomCenter), rows = 6, size = 12.sp)
            } else CoverWithBars(n.artwork, style, coverMode, angle, side, levels)
            VisualizerMode.WINAMP -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CoverArt(n.artwork, style, coverMode, angle, side * 0.64f)
                Spacer(Modifier.height(side * 0.05f))
                WinampPanel(Modifier.width(side * 0.94f).height(side * 0.24f), levels)
            }
            VisualizerMode.RING, VisualizerMode.PLASMA, VisualizerMode.SPIKES -> {
                val coverSide = side * if (mode == VisualizerMode.SPIKES) 0.6f else 0.68f
                when (mode) {
                    VisualizerMode.RING -> RingSpectrum(Modifier.fillMaxSize(), coverSide, levels)
                    VisualizerMode.PLASMA -> Plasma(Modifier.fillMaxSize(), levels)
                    else -> if (coverMode != CoverMode.SPHERE) SpikesSpectrum(Modifier.fillMaxSize(), coverSide, levels)
                }
                // The sphere grows its own spikes; it gets the whole square.
                CoverArt(n.artwork, style, coverMode, angle, if (coverMode == CoverMode.SPHERE) side else coverSide)
            }
            VisualizerMode.OFF -> CoverArt(n.artwork, style, coverMode, angle, if (coverMode == CoverMode.SPHERE) side else side * 0.88f)
        }
    }
}

/**
 * The cover with the spectrum standing on its edges, as wide as the cover: bars rise above it
 * and their reflection hangs below. In «3D ось» the whole set turns together around the axis.
 */
@Composable
private fun CoverWithBars(art: Any?, style: CoverStyle, mode: CoverMode, angle: Float, side: androidx.compose.ui.unit.Dp, levels: FloatArray) {
    val coverSide = side * 0.62f
    val barsHeight = side * 0.17f
    val turning = mode == CoverMode.SPIN3D
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    Column(
        Modifier.graphicsLayer {
            if (turning) { rotationY = angle; cameraDistance = 14 * density }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BarsSpectrum(Modifier.width(coverSide).height(barsHeight), levels)
        Spacer(Modifier.height(side * 0.015f))
        Box {
            CoverArt(art, style, if (turning) CoverMode.STATIC else mode, angle, coverSide)
            // The back of the card is darker, as the plain «3D ось» cover is.
            if (turning && cos(Math.toRadians(angle.toDouble())) < 0)
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)))
        }
        Spacer(Modifier.height(side * 0.015f))
        BarsSpectrum(Modifier.width(coverSide).height(barsHeight).graphicsLayer { scaleY = -1f; alpha = 0.45f }, levels)
    }
}

/** Spectrum rays around a cover of [coverSide], filling [modifier]'s square. */
@Composable
private fun RingSpectrum(modifier: Modifier, coverSide: androidx.compose.ui.unit.Dp, levels: FloatArray) {
    Canvas(modifier) {
        val c = center
        val r0 = coverSide.toPx() / 2 + 6.dp.toPx()
        val maxLen = (size.minDimension / 2 - r0).coerceAtLeast(4.dp.toPx())
        val count = Spectrum.BANDS * 2
        val stroke = (2 * PI * r0 / count * 0.55).toFloat()
        for (i in 0 until count) {
            // Mirror the bands so lows meet at the top and highs at the bottom.
            val band = if (i < Spectrum.BANDS) i else count - 1 - i
            val level = levels[band]
            val a = -PI / 2 + 2 * PI * i / count
            val len = 3.dp.toPx() + level * maxLen
            val start = Offset(c.x + (r0 * cos(a)).toFloat(), c.y + (r0 * sin(a)).toFloat())
            val end = Offset(c.x + ((r0 + len) * cos(a)).toFloat(), c.y + ((r0 + len) * sin(a)).toFloat())
            drawLine(lerp(Accent, Accent2, band.toFloat() / Spectrum.BANDS).copy(alpha = 0.35f + 0.65f * level),
                start, end, strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

/** Spectrum as bars rising from the bottom of [modifier], with peak caps that fall slowly, as in old players. */
@Composable
private fun BarsSpectrum(modifier: Modifier, levels: FloatArray) {
    val peaks = remember { FloatArray(Spectrum.BANDS) }
    val lastFrame = remember { longArrayOf(0L) }
    Canvas(modifier) {
        val now = System.nanoTime()
        val dt = if (lastFrame[0] == 0L) 0f else ((now - lastFrame[0]) / 1e9f).coerceAtMost(0.1f)
        lastFrame[0] = now
        val w = size.width / Spectrum.BANDS
        val cap = (size.height * 0.035f).coerceAtLeast(2f)
        for (i in 0 until Spectrum.BANDS) {
            val level = levels[i]
            val h = (0.04f + level * 0.96f) * size.height
            drawRect(
                Brush.verticalGradient(listOf(Accent2, Accent), startY = size.height - h, endY = size.height),
                topLeft = Offset(i * w + w * 0.15f, size.height - h),
                size = androidx.compose.ui.geometry.Size(w * 0.7f, h),
                alpha = 0.85f,
            )
            peaks[i] = maxOf(level, peaks[i] - dt * 0.45f)
            val py = size.height - (0.04f + peaks[i] * 0.96f) * size.height - cap * 1.6f
            drawRect(Color.White.copy(alpha = 0.85f), Offset(i * w + w * 0.15f, py.coerceAtLeast(0f)), androidx.compose.ui.geometry.Size(w * 0.7f, cap))
        }
    }
}

@Composable
private fun LyricsView() {
    val hub = App.instance.player
    val state by hub.lyrics.collectAsState()
    val position = rememberLyricsPosition()
    val offset by hub.lyricsOffset.collectAsState()
    val translation by hub.translation.collectAsState()
    val karaokeOn by App.instance.settings.karaoke.flow.collectAsState()
    when (val s = state) {
        LyricsState.Loading -> CenterMessage("Ищу текст…", loading = true)
        LyricsState.Instrumental -> CenterMessage("♪ Инструментал ♪")
        LyricsState.Unavailable -> CenterMessage("Текст не найден")
        is LyricsState.Plain -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 24.dp)) {
            items(s.lines.size) { i ->
                Text(s.lines[i], fontSize = 18.sp, modifier = Modifier.padding(top = 4.dp))
                translation?.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, fontSize = 14.sp) }
                Spacer(Modifier.height(4.dp))
            }
            item { Text("Источник: ${s.source}", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 16.dp)) }
        }
        is LyricsState.Synced -> Column(Modifier.fillMaxSize()) {
            val active = activeIndex(s.lines, position.longValue)
            val list = rememberLazyListState()
            // Keep the sung line a third of the way down, scrolling smoothly to it.
            LaunchedEffect(active) {
                val i = active ?: return@LaunchedEffect
                val viewport = list.layoutInfo.viewportSize.height
                list.animateScrollToItem(i, scrollOffset = -viewport / 3)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 120.dp)) {
                    items(s.lines.size) { i ->
                        val line = s.lines[i]
                        val isActive = i == active
                        val color by animateColorAsState(
                            when { isActive -> Accent; active != null && i < active -> Muted; else -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f) },
                            animationSpec = androidx.compose.animation.core.tween(120),
                            label = "lyric",
                        )
                        // Grow the sung line by scaling, not by font size, so nothing reflows.
                        val scale by androidx.compose.animation.core.animateFloatAsState(
                            if (isActive) ACTIVE_SCALE else 1f, androidx.compose.animation.core.tween(160), label = "scale",
                        )
                        val text = line.text.ifBlank { "♪" }
                        Text(
                            if (isActive && karaokeOn && line.text.isNotBlank())
                                karaoke(text, lineProgress(s.lines, i, position.longValue), Accent, MaterialTheme.colorScheme.onBackground)
                            else androidx.compose.ui.text.AnnotatedString(text),
                            color = color,
                            fontSize = 20.sp,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                            // Laid out narrower by the growth, so the enlarged line still fits the screen.
                            modifier = Modifier.fillMaxWidth(1f / ACTIVE_SCALE)
                                .clickable { hub.seekTo((line.timeMs - offset).coerceAtLeast(0)) }
                                .padding(vertical = 7.dp)
                                .graphicsLayer {
                                    scaleX = scale; scaleY = scale
                                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                                },
                        )
                        translation?.getOrNull(i)?.takeIf { it.isNotBlank() }?.let {
                            Text(it, color = Muted.copy(alpha = if (isActive) 1f else 0.7f), fontSize = 15.sp,
                                modifier = Modifier.padding(bottom = 6.dp))
                        }
                    }
                }
            }
            LyricsOffsetBar(offset) { hub.shiftLyrics(it) }
        }
    }
}

/** Small control to move synced lyrics earlier or later in half-second steps. */
@Composable
private fun LyricsOffsetBar(offset: Long, shift: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.TextButton(onClick = { shift(-500) }) { Text("−0,5 с") }
        Text(
            if (offset == 0L) "текст по времени" else "сдвиг " + (if (offset > 0) "+" else "−") + "%.1f с".format(kotlin.math.abs(offset) / 1000.0),
            color = Muted, fontSize = 13.sp,
            modifier = Modifier.clickable { shift(-offset) }.padding(horizontal = 8.dp),
        )
        androidx.compose.material3.TextButton(onClick = { shift(500) }) { Text("+0,5 с") }
    }
}

/** How much the sung line grows. */
private const val ACTIVE_SCALE = 1.18f

/** How far ahead the highlight runs, to land with the voice rather than after it. */
private const val LYRICS_LEAD_MS = 150L

/**
 * Playback position for lyrics, advanced on every frame from the last reported position
 * (reports come every 100 ms), plus the user's shift and a small lead.
 */
@Composable
internal fun rememberLyricsPosition(): androidx.compose.runtime.MutableLongState {
    val hub = App.instance.player
    val progress by hub.progress.collectAsState()
    val playing by hub.playing.collectAsState()
    val offset by hub.lyricsOffset.collectAsState()
    val position = remember { androidx.compose.runtime.mutableLongStateOf(progress.positionMs) }
    LaunchedEffect(progress.positionMs, playing, offset) {
        val base = progress.positionMs + offset + LYRICS_LEAD_MS
        val start = System.nanoTime()
        position.longValue = base
        if (playing) while (true) withFrameNanos { position.longValue = base + (it - start).coerceAtLeast(0) / 1_000_000 }
    }
    return position
}

@Composable
private fun QueueView() {
    val hub = App.instance.player
    val queue by hub.queue.collectAsState()
    val index by hub.index.collectAsState()
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (index - 2).coerceAtLeast(0))
    if (queue.isEmpty()) { CenterMessage("Очередь пуста"); return }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        items(queue.size) { i ->
            val m = queue[i].mediaMetadata
            TrackRow(m.title?.toString() ?: "", m.artist?.toString() ?: "", m.artworkUri, active = i == index) { hub.skipTo(i) }
        }
    }
}

/**
 * Zen: the cover alone in the middle, the two hands reaching for it from the sides (`H`),
 * and the current lyric line under it.
 */
@Composable
private fun ZenView(n: NowPlaying, playing: Boolean) {
    val app = App.instance
    val hands by app.settings.zenHands.collectAsState()
    val coverMode by app.settings.cover.collectAsState()
    val style by app.settings.style.collectAsState()
    val lyrics by app.player.lyrics.collectAsState()
    val lyricsPosition = rememberLyricsPosition()
    val vis by app.settings.visualizer.collectAsState()
    val levels by Spectrum.levels.collectAsState()
    val angle = spinAngle(n.mediaId, playing, coverMode)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val full = maxWidth
            // The slot between the hands; with the ring the cover shrinks to leave room for the rays.
            val slot = if (hands) full * 0.5f else full * 0.8f
            val coverSide = if (vis == VisualizerMode.RING || vis == VisualizerMode.PLASMA || vis == VisualizerMode.SPIKES) slot * 0.74f else slot
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hands) androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(dev.primecd.R.drawable.hand_left), null,
                    Modifier.width((full - slot) / 2).aspectRatio(390f / 183f),
                )
                Box(Modifier.size(slot), contentAlignment = Alignment.Center) {
                    if (vis == VisualizerMode.RING) RingSpectrum(Modifier.fillMaxSize(), coverSide, levels)
                    if (vis == VisualizerMode.PLASMA) Plasma(Modifier.fillMaxSize(), levels)
                    if (vis == VisualizerMode.SPIKES && coverMode != CoverMode.SPHERE) SpikesSpectrum(Modifier.fillMaxSize(), coverSide, levels)
                    CoverArt(n.artwork, style, coverMode, angle, coverSide)
                }
                if (hands) androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(dev.primecd.R.drawable.hand_right), null,
                    Modifier.width((full - slot) / 2).aspectRatio(420f / 183f),
                )
            }
        }
        if (vis == VisualizerMode.BARS) {
            Spacer(Modifier.height(16.dp))
            BarsSpectrum(Modifier.fillMaxWidth().height(72.dp), levels)
        }
        if (vis == VisualizerMode.WINAMP) {
            Spacer(Modifier.height(16.dp))
            WinampPanel(Modifier.fillMaxWidth().height(72.dp), levels)
        }
        Spacer(Modifier.height(20.dp))
        val s = lyrics
        if (s is LyricsState.Synced) {
            val i = activeIndex(s.lines, lyricsPosition.longValue)
            Text(i?.let { s.lines[it].text.ifBlank { "♪" } } ?: "♪", color = Accent, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, maxLines = 2)
            Text(s.lines.getOrNull((i ?: -1) + 1)?.text ?: "", color = Muted, fontSize = 17.sp, textAlign = TextAlign.Center, maxLines = 1)
        }
    }
}
