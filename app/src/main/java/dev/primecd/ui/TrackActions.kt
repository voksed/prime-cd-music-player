package dev.primecd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.primecd.App
import dev.primecd.ytm.BrowseTarget
import dev.primecd.ytm.Mutation
import dev.primecd.ytm.Occurrence
import dev.primecd.ytm.YtTrack
import dev.primecd.ytm.YtmItem
import dev.primecd.ytm.waveTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs a catalog edit off the main thread and reports the result in the snackbar. */
fun runEdit(action: Mutation, done: String, after: () -> Unit = {}) {
    val app = App.instance
    kotlinx.coroutines.MainScope().launch {
        val result = runCatching { withContext(Dispatchers.IO) { app.catalog.mutate(action) } }
        app.player.say(result.fold({ done }, { it.message ?: "Не удалось изменить" }))
        if (result.isSuccess) after()
    }
}

/**
 * The ⋮ menu of a YouTube track. [playlist] and [occurrence] are set when the track is shown
 * inside one of the account's own playlists, so it can be removed from there.
 */
@Composable
fun TrackMenu(
    track: YtTrack,
    radio: BrowseTarget? = null,
    playlist: BrowseTarget? = null,
    occurrence: Occurrence? = null,
    onRemoved: () -> Unit = {},
) {
    val app = App.instance
    val session by app.accounts.session.collectAsState()
    val downloads by app.downloads.active.collectAsState()
    val saved by app.downloads.saved.collectAsState()
    var open by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    // A track of Яндекс or VK: likes go to that account, downloads are YouTube-only.
    val source = remember(track.videoId) { app.source(dev.primecd.ytm.sourceOf(track.videoId)) }
    val sourceAccount by remember(source) { source?.account ?: kotlinx.coroutines.flow.MutableStateFlow(null) }.collectAsState()
    val canLike = if (source != null) sourceAccount != null else session.writable
    Box {
        if (Term.on) TermButton("...", "Действия") { open = true }
        else IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "Действия", tint = Muted) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Моя волна от трека") },
                leadingIcon = { Icon(Icons.Default.Waves, null) },
                onClick = { open = false; app.player.startWave(waveTarget(track.videoId, radio)) },
            )
            val progress = downloads[track.videoId]
            val done = track.videoId in saved
            if (source == null) DropdownMenuItem(
                text = { Text(when {
                    progress != null -> "Скачивается… ${(progress * 100).toInt()}%"
                    done -> "Скачано · играет без сети"
                    else -> "Скачать"
                }) },
                leadingIcon = { Icon(if (done) Icons.Default.DownloadDone else Icons.Default.Download, null) },
                enabled = progress == null && !done,
                onClick = { open = false; app.downloads.download(track) },
            )
            DropdownMenuItem(
                text = { Text("Не рекомендовать трек") },
                leadingIcon = { Icon(Icons.Default.ThumbDown, null) },
                onClick = {
                    open = false
                    app.dislikes.track(track.videoId)
                    if (app.player.now.value?.mediaId == "ytm:${track.videoId}") app.player.next()
                    app.player.say("«${track.title}» больше не попадёт в рекомендации и «Мою волну»")
                },
            )
            DropdownMenuItem(
                text = { Text("Не рекомендовать «${track.artist}»") },
                leadingIcon = { Icon(Icons.Default.Block, null) },
                onClick = {
                    open = false
                    app.dislikes.artist(track.artist)
                    if (app.player.now.value?.mediaId == "ytm:${track.videoId}") app.player.next()
                    app.player.say("${track.artist} больше не попадёт в рекомендации и «Мою волну»")
                },
            )
            if (canLike) {
                DropdownMenuItem(
                    text = { Text(if (source?.key == "vk") "Добавить в «Мою музыку»" else "Нравится") },
                    leadingIcon = { Icon(Icons.Default.Favorite, null) },
                    onClick = { open = false; runEdit(Mutation.Rate(track.videoId, true), "Добавлено в понравившиеся") },
                )
                if (source?.key != "vk") DropdownMenuItem(
                    text = { Text("Убрать из понравившихся") },
                    leadingIcon = { Icon(Icons.Default.FavoriteBorder, null) },
                    onClick = { open = false; runEdit(Mutation.Rate(track.videoId, false), "Лайк убран") },
                )
            }
            DropdownMenuItem(
                text = { Text("Добавить в плейлист…") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                onClick = { open = false; picking = true },
            )
            if (session.writable || playlist is BrowseTarget.LocalList) {
                if (playlist != null && occurrence != null) DropdownMenuItem(
                    text = { Text("Удалить из этого плейлиста") },
                    leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null) },
                    onClick = {
                        open = false
                        runEdit(Mutation.Remove(playlist, track.videoId, occurrence), "Удалено из плейлиста", onRemoved)
                    },
                )
            }
        }
    }
    if (picking) PlaylistPicker(track) { picking = false }
}

@Composable
private fun PlaylistPicker(track: YtTrack, onDismiss: () -> Unit) {
    val app = App.instance
    val session by app.accounts.session.collectAsState()
    val local by app.playlists.all.collectAsState()
    var remote by remember { mutableStateOf<List<YtmItem.Collection>?>(if (session.writable) null else emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (session.writable) runCatching { withContext(Dispatchers.IO) { app.catalog.editablePlaylists() } }
            .onSuccess { remote = it }.onFailure { remote = emptyList(); error = it.message }
    }
    if (naming) NameDialog("Новый плейлист на телефоне", "", "Создать", { naming = false; onDismiss() }) { name ->
        val pl = app.playlists.create(name, listOf(track))
        app.player.say("Добавлено в «${pl.name}»")
    }
    val lists = remote?.let { r ->
        local.map { YtmItem.Collection(it.name, "на телефоне", null, BrowseTarget.LocalList(it.id), editable = true) } + r
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Добавить «${track.title}»") },
        text = {
            when {
                lists == null -> CircularProgressIndicator()
                else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    item {
                        Text("+ Новый плейлист на телефоне", modifier = Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 12.dp))
                    }
                    items(lists) { pl ->
                        Column(Modifier.fillMaxWidth().clickable {
                            onDismiss()
                            runEdit(Mutation.Add(pl.target, track.videoId, track), "Добавлено в «${pl.title}»")
                        }.padding(vertical = 10.dp)) {
                            Text(pl.title)
                            Text(if (pl.target is BrowseTarget.LocalList) "на телефоне" else "аккаунт YouTube", color = Muted,
                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                        }
                    }
                    error?.let { e -> item { Text("Плейлисты аккаунта: $e", color = Muted) } }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
fun CreatePlaylistDialog(onDismiss: () -> Unit, onCreated: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый плейлист") },
        text = {
            Column { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Название") }) }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                onDismiss()
                runEdit(Mutation.Create(name.trim()), "Плейлист «${name.trim()}» создан (приватный)", onCreated)
            }) { Text("Создать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
