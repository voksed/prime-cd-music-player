package dev.primecd.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.primecd.App
import dev.primecd.local.LocalLibrary
import dev.primecd.local.LocalTrack
import dev.primecd.local.SortMode
import dev.primecd.playback.QueueEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LocalViewModel(application: Application) : AndroidViewModel(application) {
    val tracks = MutableStateFlow<List<LocalTrack>?>(null)
    val query = MutableStateFlow("")
    val folderMode = MutableStateFlow(false)
    val folder = MutableStateFlow("")
    val reversed = MutableStateFlow(false)

    fun scan() = viewModelScope.launch {
        tracks.value = withContext(Dispatchers.IO) { runCatching { LocalLibrary.scan(getApplication()) }.getOrDefault(emptyList()) }
    }
}

@Composable
fun LocalScreen(hasPermission: Boolean, onRequestPermission: () -> Unit) {
    val vm: LocalViewModel = viewModel()
    val app = App.instance
    val tracks by vm.tracks.collectAsState()
    val query by vm.query.collectAsState()
    val folderMode by vm.folderMode.collectAsState()
    val folder by vm.folder.collectAsState()
    val reversed by vm.reversed.collectAsState()
    val sort by app.settings.sort.collectAsState()
    val now by app.player.now.collectAsState()
    // Re-read covers when one is picked by hand.
    @Suppress("UNUSED_VARIABLE") val coversVersion by app.covers.version.collectAsState()

    if (!hasPermission) {
        CenterMessage("Нужен доступ к аудиофайлам, чтобы показать твою музыку") {
            FilledTonalButton(shape = pill(), onClick = onRequestPermission) { Text("Разрешить") }
        }
        return
    }
    // Rescan whenever the tab opens, so files added since show up.
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.scan() }
    if (tracks == null) {
        CenterMessage("Сканирую музыку…", loading = true)
        return
    }
    val all = tracks!!

    Column(Modifier.fillMaxSize()) {
        SearchField(query, { vm.query.value = it }, "Трек, артист, альбом или папка")
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = !folderMode, onClick = { vm.folderMode.value = false }, label = { Text("Все треки") })
            Spacer(Modifier.width(8.dp))
            FilterChip(selected = folderMode, onClick = { vm.folderMode.value = true }, label = { Text("Папки") })
            Spacer(Modifier.weight(1f))
            if (!folderMode) {
                var menu by remember { mutableStateOf(false) }
                TextButton(onClick = { menu = true }) { Text(sort.label + if (reversed) " ↑" else "") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    SortMode.entries.forEach { mode ->
                        DropdownMenuItem(text = { Text(mode.label) }, onClick = { app.settings.setSort(mode); menu = false })
                    }
                }
                IconOrTerm(Icons.Default.SwapVert, if (reversed) "z-a" else "a-z", "Обратный порядок") { vm.reversed.value = !reversed }
            }
        }

        if (all.isEmpty()) {
            CenterMessage("На устройстве не найдено аудиофайлов длиннее 15 секунд") {
                FilledTonalButton(shape = pill(), onClick = { vm.scan() }) { Text("Обновить") }
            }
            return@Column
        }

        if (folderMode && query.isBlank()) {
            FolderBrowser(all, folder, { vm.folder.value = it }, now?.mediaId)
        } else {
            val list = remember(all, query, sort, reversed) { LocalLibrary.filter(LocalLibrary.sort(all, sort, reversed), query) }
            PlayButtons(
                onPlay = { app.player.play(list.map(QueueEntry::local)) },
                onShuffle = { app.player.play(list.shuffled().map(QueueEntry::local)) },
                count = list.size,
            )
            LazyColumn(Modifier.fillMaxSize()) {
                items(list.size, key = { list[it].id }) { i ->
                    val t = list[i]
                    TrackRow(t.title, "${t.artist} · ${t.album}".trimEnd(' ', '·'), t.coverUri.also { coversVersion }, t.badge,
                        active = now?.mediaId == "local:${t.uri}") {
                        app.player.play(list.map(QueueEntry::local), i)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayButtons(onPlay: () -> Unit, onShuffle: () -> Unit, count: Int) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(tracksLabel(count), color = Muted, modifier = Modifier.weight(1f))
        IconOrTerm(Icons.Default.Shuffle, "shf", "Перемешать", onShuffle)
        IconOrTerm(Icons.Default.PlayArrow, ">", "Играть", onPlay)
    }
}

@Composable
private fun FolderBrowser(all: List<LocalTrack>, path: String, open: (String) -> Unit, nowId: String?) {
    val app = App.instance
    val node = remember(all, path) { LocalLibrary.folder(all, path) }
    @Suppress("UNUSED_VARIABLE") val coversVersion by app.covers.version.collectAsState()
    androidx.activity.compose.BackHandler(enabled = path.isNotEmpty()) { open(path.substringBeforeLast('/', "")) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (path.isNotEmpty()) IconButton(onClick = { open(path.substringBeforeLast('/', "")) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
            }
            Text(if (path.isEmpty()) "Все папки" else path, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 12.dp), color = Muted)
            if (path.isNotEmpty()) TextButton(onClick = {
                app.player.play(LocalLibrary.underFolder(all, path).map(QueueEntry::local))
            }) { Text("Играть папку") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(node.folders, key = { "d:$it" }) { sub ->
                val count = remember(all, sub) { all.count { it.folder == sub || it.folder.startsWith("$sub/") } }
                Row(Modifier.fillMaxWidth().clickable { open(sub) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Folder, null, tint = Accent2)
                    Spacer(Modifier.width(16.dp))
                    Text(sub.substringAfterLast('/'), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("$count", color = Muted)
                }
            }
            items(node.tracks.size, key = { "t:" + node.tracks[it].id }) { i ->
                val t = node.tracks[i]
                TrackRow(t.title, t.artist, t.coverUri.also { coversVersion }, t.badge, active = nowId == "local:${t.uri}") {
                    app.player.play(node.tracks.map(QueueEntry::local), i)
                }
            }
        }
    }
}

private fun tracksLabel(n: Int): String {
    val word = when {
        n % 100 in 11..14 -> "треков"
        n % 10 == 1 -> "трек"
        n % 10 in 2..4 -> "трека"
        else -> "треков"
    }
    return "$n $word"
}
