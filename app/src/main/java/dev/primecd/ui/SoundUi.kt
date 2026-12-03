package dev.primecd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.primecd.App
import dev.primecd.playback.Sound
import java.util.Locale

/** The sound part of the settings: equalizer, loudness, crossfade, speed, silence. */
@Composable
fun SoundSettings() {
    val s = App.instance.settings
    val bitPerfect by s.bitPerfect.collectAsState()
    val eqOn by s.eqOn.flow.collectAsState()
    val bands by s.eqBands.flow.collectAsState()
    val preset by s.eqPreset.flow.collectAsState()
    val info by Sound.eq.collectAsState()
    val normalize by s.normalize.flow.collectAsState()
    val crossfade by s.crossfade.flow.collectAsState()
    val speed by s.speed.flow.collectAsState()
    val skip by s.skipSilence.flow.collectAsState()

    SoundToggle("Выравнивать громкость", "Тихие и громкие треки YouTube звучат одинаково: громкие приглушаются по их же оценке громкости", normalize, s.normalize::set)
    SoundToggle("Пропускать тишину", "Вырезать паузы в начале, в конце и внутри треков", skip, s.skipSilence::set)

    Text(if (crossfade < 0.5f) "Плавный переход: выкл" else "Плавный переход: ${crossfade.toInt()} с", modifier = Modifier.padding(top = 8.dp))
    Text("Трек затихает в конце и плавно начинается следующий", color = Muted, fontSize = 13.sp)
    Slider(crossfade, { s.crossfade.set(it.toInt().toFloat()) }, valueRange = 0f..12f, steps = 11, colors = sliderColors())

    Text("Скорость: ${String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.')}×", modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 2f).forEach { v ->
            FilterChip(selected = kotlin.math.abs(speed - v) < 0.01f, onClick = { s.speed.set(v) },
                label = { Text(String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.') + "×") })
        }
    }
    Slider(speed, { s.speed.set((it * 20).toInt() / 20f) }, valueRange = 0.5f..2f, colors = sliderColors())

    SoundToggle(
        "Эквалайзер",
        if (bitPerfect) "Не работает вместе с bit-perfect: поток идёт в ЦАП как есть" else "Системный эквалайзер Android на звук плеера",
        eqOn && !bitPerfect, s.eqOn::set, enabled = !bitPerfect,
    )
    val eq = info
    if (eqOn && !bitPerfect) {
        if (eq == null) Text("Эквалайзер появится, когда что-нибудь заиграет", color = Muted, fontSize = 13.sp)
        else {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                eq.presets.forEach { (name, levels) ->
                    FilterChip(selected = name == preset, onClick = {
                        s.eqPreset.set(name)
                        s.eqBands.set(levels.joinToString(","))
                    }, label = { Text(name) })
                }
            }
            val levels = Sound.parseBands(bands)
            eq.centersHz.forEachIndexed { i, hz ->
                val level = levels.getOrElse(i) { 0 }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (hz >= 1000) "${hz / 1000}k" else "$hz", Modifier.width(48.dp), fontSize = 13.sp, color = Muted)
                    Slider(
                        level.toFloat(),
                        { v ->
                            val next = List(eq.centersHz.size) { j -> if (j == i) (v / 100).toInt() * 100 else levels.getOrElse(j) { 0 } }
                            s.eqBands.set(next.joinToString(","))
                            s.eqPreset.set("Свой")
                        },
                        valueRange = eq.minMb.toFloat()..eq.maxMb.toFloat(),
                        colors = sliderColors(),
                        modifier = Modifier.weight(1f),
                    )
                    Text(String.format(Locale.US, "%+.0f дБ", level / 100f), Modifier.width(64.dp), fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun sliderColors() = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent)

@Composable
private fun SoundToggle(title: String, hint: String, value: Boolean, set: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { set(!value) }.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(hint, color = Muted, fontSize = 13.sp)
        }
        Switch(value, set, enabled = enabled)
    }
}

/** Lyrics: word highlight, the lock screen, translation. */
@Composable
fun LyricsSettings() {
    val s = App.instance.settings
    val karaoke by s.karaoke.flow.collectAsState()
    val lock by s.lockLyrics.flow.collectAsState()
    val lang by s.translateTo.flow.collectAsState()
    SoundToggle("Караоке", "Слова текущей строки подсвечиваются по мере пения", karaoke, s.karaoke::set)
    SoundToggle("Текст на экране блокировки", "Если экран погас, пока приложение было открыто, поверх блокировки — текущая строка и кнопки, без доступа к библиотеке",
        lock, s.lockLyrics::set)
    Text("Перевод текста", modifier = Modifier.padding(top = 8.dp))
    Text("Под каждой строкой — перевод (Google Translate). Песни на этом же языке не переводятся", color = Muted, fontSize = 13.sp)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = lang.isEmpty(), onClick = { s.translateTo.set("") }, label = { Text("Выкл") })
        dev.primecd.lyrics.TRANSLATE_LANGUAGES.forEach { (code, name) ->
            FilterChip(selected = lang == code, onClick = { s.translateTo.set(code) }, label = { Text(name) })
        }
    }
}
