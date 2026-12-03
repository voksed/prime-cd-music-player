package dev.primecd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.primecd.App
import dev.primecd.playback.SLEEP_END_OF_TRACK

/** The moon button: stop the music after a while or at the end of the track. */
@Composable
fun SleepButton() {
    val hub = App.instance.player
    val sleep by hub.sleep.collectAsState()
    var open by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sleep) {
        while (sleep != null && sleep != SLEEP_END_OF_TRACK) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) }
    }
    val left = sleep?.takeIf { it != SLEEP_END_OF_TRACK }?.let { ((it - now) / 60_000 + 1).coerceAtLeast(1) }
    Box(contentAlignment = Alignment.BottomCenter) {
        if (Term.on) TermButton(if (left != null) "${left}m" else if (sleep != null) "end" else "zzz", "Таймер сна", active = sleep != null) { open = true }
        else IconButton(onClick = { open = true }) {
            Icon(Icons.Default.Bedtime, "Таймер сна", tint = if (sleep != null) Accent else MaterialTheme.colorScheme.onBackground)
        }
        if (sleep != null && !Term.on) Text(if (left != null) "$left" else "трек", color = Accent, fontSize = 9.sp)
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Таймер сна") },
        text = {
            Column {
                if (sleep != null) Text(
                    if (left != null) "Музыка остановится через $left мин" else "Музыка остановится после этого трека",
                    color = Accent, modifier = Modifier.padding(bottom = 8.dp))
                listOf(10, 15, 30, 45, 60, 90).forEach { m ->
                    Text("$m минут", Modifier.fillMaxWidth().clickable { open = false; hub.sleepIn(m) }.padding(vertical = 12.dp))
                }
                Text("После этого трека", Modifier.fillMaxWidth().clickable { open = false; hub.sleepAtEndOfTrack() }.padding(vertical = 12.dp))
            }
        },
        confirmButton = {
            if (sleep != null) TextButton(onClick = { open = false; hub.cancelSleep(); hub.say("Таймер сна выключен") }) { Text("Выключить таймер") }
            else TextButton(onClick = { open = false }) { Text("Закрыть") }
        },
    )
}
