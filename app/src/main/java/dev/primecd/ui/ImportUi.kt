package dev.primecd.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.primecd.App

/**
 * Moving in from another service: a playlist link (Spotify, Яндекс Музыка, Apple Music,
 * Deezer, YouTube), a pasted list of tracks, or a CSV / TXT export.
 */
@Composable
fun ImportDialog(onDismiss: () -> Unit) {
    val app = App.instance
    var input by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            onDismiss()
            app.importer.startFile(uri, name.takeIf { it.isNotBlank() })
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Перенести музыку") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Вставь ссылку на открытый плейлист или альбом: Spotify, Яндекс Музыка, Apple Music, Deezer, YouTube. " +
                    "Или список треков, по одному в строке: «Исполнитель - Название». " +
                    "Треки ищутся в сервисе, выбранном во вкладке «Онлайн»: " +
                    dev.primecd.sources.SourceKind.of(App.instance.settings.source.value).label + ".",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(input, { input = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 220.dp),
                    placeholder = { Text("https://open.spotify.com/playlist/…") })
                OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Название (необязательно)") })
                OutlinedButton(shape = pill(), onClick = { pickFile.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream")) }) {
                    Icon(Icons.Default.FileOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Файл CSV или TXT")
                }
                Text("«Любимые треки» и закрытые плейлисты по ссылке не открываются. Выгрузи их в CSV: " +
                    "Spotify через exportify.app, ВК, SoundCloud и другие через TuneMyMusic или Soundiiz.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        },
        confirmButton = {
            TextButton(enabled = input.isNotBlank(), onClick = {
                onDismiss()
                app.importer.start(input, name.takeIf { it.isNotBlank() })
            }) { Text("Перенести") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** How far an import has got; shown while it runs. */
@Composable
fun ImportProgressCard(modifier: Modifier = Modifier) {
    val app = App.instance
    val progress by app.importer.progress.collectAsState()
    val p = progress ?: return
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(if (p.total == 0) "Читаю список…" else "Ищу треки: ${p.done} из ${p.total} · найдено ${p.found}",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                IconButton(onClick = { app.importer.cancel() }) { Icon(Icons.Default.Close, "Остановить") }
            }
            Spacer(Modifier.size(6.dp))
            if (p.total == 0) LinearProgressIndicator(Modifier.fillMaxWidth().padding(end = 12.dp))
            else LinearProgressIndicator(progress = { p.done.toFloat() / p.total }, modifier = Modifier.fillMaxWidth().padding(end = 12.dp))
        }
    }
}

/** A name for a new playlist on the phone, or a new name for one. */
@Composable
fun NameDialog(title: String, initial: String, action: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Название") }) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onDismiss(); onDone(name.trim()) }) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
