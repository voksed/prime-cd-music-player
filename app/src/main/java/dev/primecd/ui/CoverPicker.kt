package dev.primecd.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.primecd.App
import dev.primecd.playback.NowPlaying
import kotlinx.coroutines.launch

/**
 * The "Обложка" button of the player: pick a picture from the gallery for this track, or for
 * the whole local album, or go back to the original cover.
 */
@Composable
fun CoverButton(n: NowPlaying) {
    val app = App.instance
    val covers = app.covers
    @Suppress("UNUSED_VARIABLE") val version by covers.version.collectAsState()
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val key = target ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching { covers.set(key, uri) }
                .onSuccess { app.player.say("Обложка сохранена") }
                .onFailure { app.player.say(it.message ?: "Не удалось сохранить обложку") }
        }
    }
    fun pick(key: String) {
        target = key
        open = false
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    if (Term.on) TermButton("img", "Обложка") { open = true }
    else IconButton(onClick = { open = true }) { Icon(Icons.Default.AddPhotoAlternate, "Обложка") }
    if (!open) return

    val trackKey = covers.trackKey(n.mediaId)
    val albumKey = n.albumId?.let { covers.albumKey(it) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Обложка") },
        text = {
            Column {
                TextButton(onClick = { pick(trackKey) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (n.isRadio) "Выбрать картинку для станции" else "Выбрать картинку для трека")
                }
                if (albumKey != null && n.album.isNotBlank()) {
                    TextButton(onClick = { pick(albumKey) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Для всего альбома «${n.album}»")
                    }
                }
                if (covers.has(trackKey)) TextButton(onClick = { covers.clear(trackKey); open = false }, modifier = Modifier.fillMaxWidth()) {
                    Text("Убрать свою обложку трека")
                }
                if (albumKey != null && covers.has(albumKey)) TextButton(onClick = { covers.clear(albumKey); open = false }, modifier = Modifier.fillMaxWidth()) {
                    Text("Убрать обложку альбома")
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Закрыть") } },
    )
}
