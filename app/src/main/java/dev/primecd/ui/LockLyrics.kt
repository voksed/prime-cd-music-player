package dev.primecd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.primecd.App
import dev.primecd.lyrics.LyricsState
import dev.primecd.lyrics.activeIndex

/**
 * Over the lock screen the main activity shows only this: the current lyric line and the
 * controls, nothing of the library. Android lets an app appear over the lock screen only if
 * it was in front when the screen went off, so that's when it shows.
 */
@Composable
fun LockLyrics(onUnlock: () -> Unit) {
    val hub = App.instance.player
    val now by hub.now.collectAsState()
    val playing by hub.playing.collectAsState()
    val lyrics by hub.lyrics.collectAsState()
    val translation by hub.translation.collectAsState()
    val karaokeOn by App.instance.settings.karaoke.flow.collectAsState()
    val position = rememberLyricsPosition()
    Column(
        Modifier.fillMaxSize().background(Background).systemBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(now?.title.orEmpty(), color = OnBackground, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(now?.artist.orEmpty(), color = Muted, fontSize = 13.sp, maxLines = 1)
        Spacer(Modifier.weight(1f))
        val s = lyrics
        if (s is LyricsState.Synced) {
            val i = activeIndex(s.lines, position.longValue)
            val line = i?.let { s.lines[it].text.ifBlank { "♪" } } ?: "♪"
            Text(
                if (i != null && karaokeOn && s.lines[i].text.isNotBlank())
                    karaoke(line, lineProgress(s.lines, i, position.longValue), Accent, OnBackground)
                else androidx.compose.ui.text.AnnotatedString(line),
                color = Accent, fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            translation?.getOrNull(i ?: -1)?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = Muted, fontSize = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(20.dp))
            Text(s.lines.getOrNull((i ?: -1) + 1)?.text.orEmpty(), color = Muted, fontSize = 20.sp, textAlign = TextAlign.Center, maxLines = 2)
        } else Artwork(now?.artwork, 260.dp)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = hub::previous) { Icon(Icons.Default.SkipPrevious, "Предыдущий", tint = OnBackground) }
            IconButton(onClick = hub::toggle) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Играть или пауза", tint = Accent) }
            IconButton(onClick = hub::next) { Icon(Icons.Default.SkipNext, "Следующий", tint = OnBackground) }
        }
        TextButton(onClick = onUnlock) { Text("Разблокировать", color = Muted, style = MaterialTheme.typography.labelLarge) }
    }
}
