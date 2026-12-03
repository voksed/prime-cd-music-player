package dev.primecd.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.primecd.App
import dev.primecd.playback.QueueEntry
import dev.primecd.radio.RadioCatalog
import dev.primecd.radio.RadioStation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RadioViewModel : ViewModel() {
    val stations = MutableStateFlow(RadioCatalog.CURATED)
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    fun search(query: String) {
        loading.value = true
        error.value = null
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { App.instance.radio.search(query) } }
            loading.value = false
            result.onSuccess { stations.value = it }.onFailure { error.value = it.message }
        }
    }
}

@Composable
fun RadioScreen() {
    val vm: RadioViewModel = viewModel()
    val app = App.instance
    val stations by vm.stations.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val favorites by app.settings.favorites.collectAsState()
    val now by app.player.now.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        SearchField(query, { query = it; if (it.isEmpty()) vm.search("") }, "Станция, жанр или URL потока", onSubmit = { vm.search(query) })
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = !onlyFavorites, onClick = { onlyFavorites = false }, label = { Text(if (query.isBlank()) "Подборка" else "Результаты") })
            Spacer(Modifier.width(8.dp))
            FilterChip(selected = onlyFavorites, onClick = { onlyFavorites = true }, label = { Text("★ Избранное (${favorites.size})") })
        }
        val list = if (onlyFavorites) favorites else stations
        when {
            loading && !onlyFavorites -> CenterMessage("Ищу станции на radio-browser.info…", loading = true)
            error != null && !onlyFavorites -> CenterMessage(error!!)
            list.isEmpty() -> CenterMessage(if (onlyFavorites) "Добавь станции в избранное звёздочкой" else "Ничего не найдено")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(list.size, key = { list[it].url }) { i ->
                    val s = list[i]
                    val fav = favorites.any { it.url == s.url }
                    StationRow(s, fav, now?.mediaId == "radio:${s.url}",
                        onPlay = { app.player.play(list.map(QueueEntry::radio), i) },
                        onFavorite = { app.settings.toggleFavorite(s) })
                }
            }
        }
    }
}

@Composable
private fun StationRow(s: RadioStation, favorite: Boolean, active: Boolean, onPlay: () -> Unit, onFavorite: () -> Unit) {
    val info = listOf(s.codec, if (s.bitrate > 0) "${s.bitrate}k" else "", s.country).filter { it.isNotBlank() }.joinToString(" · ")
    TrackRow(s.name, listOf(info, s.tags).filter { it.isNotBlank() }.joinToString(" — "), null, active = active, extra = {
        IconButton(onClick = onFavorite) {
            Icon(if (favorite) Icons.Default.Star else Icons.Default.StarBorder, "Избранное", tint = if (favorite) Accent else Muted)
        }
    }, onClick = onPlay)
}
