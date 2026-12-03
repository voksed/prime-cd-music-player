package dev.primecd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.primecd.App
import dev.primecd.playback.QueueEntry
import dev.primecd.ytm.BrowseTarget
import dev.primecd.ytm.Session
import dev.primecd.ytm.YtmItem
import dev.primecd.ytm.YtmPage
import dev.primecd.ytm.YtmShelf
import dev.primecd.ytm.waveTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class YtmEntry(
    val target: BrowseTarget,
    val section: BrowseTarget,
    /** Opened from a playlist card the account may edit. */
    val editable: Boolean = false,
    val page: YtmPage? = null,
    val error: String? = null,
    val loadingMore: Int? = null,
    /** Opened from a shared link to a single video: play it as soon as it loads. */
    val autoplay: Boolean = false,
    /** The page needs this source's account ("ym", "vk"). */
    val login: String? = null,
)

/** The first page of an online source. */
fun homeOf(source: String): BrowseTarget = if (source == "yt") BrowseTarget.Home else BrowseTarget.Ext(source, "home")

class YtmViewModel : ViewModel() {
    private val catalog = App.instance.catalog
    private val start = homeOf(App.instance.settings.source.value)
    val stack = MutableStateFlow(listOf(YtmEntry(start, start)))

    init { load() }

    private fun update(block: (YtmEntry) -> YtmEntry) {
        val s = stack.value
        stack.value = s.dropLast(1) + block(s.last())
    }

    fun load() {
        val target = stack.value.last().target
        update { it.copy(page = null, error = null, login = null) }
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { catalog.page(target) } }
            if (stack.value.last().target != target) return@launch
            update { e ->
                result.fold({ e.copy(page = it) }, {
                    e.copy(error = it.message ?: "Ошибка загрузки", login = (it as? dev.primecd.sources.NeedLogin)?.source)
                })
            }
            val e = stack.value.last()
            if (e.autoplay) {
                update { it.copy(autoplay = false) }
                val items = e.page?.shelves?.flatMap { it.items }.orEmpty()
                if (items.any { it is YtmItem.Track }) App.instance.player.playYtm(items, items.indexOfFirst { it is YtmItem.Track })
            }
        }
    }

    /** A YouTube link shared into the app. */
    fun open(link: String) {
        val target = BrowseTarget.fromInput(link).getOrElse { App.instance.player.say(it.message ?: "Ссылка не распознана"); return }
        stack.value = stack.value + YtmEntry(target, stack.value.last().section, autoplay = target is BrowseTarget.Video)
        load()
    }

    /** Reloads without blanking the page, for changes made on the phone (playlists, imports). */
    fun refresh() {
        val target = stack.value.last().target
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { catalog.page(target) } }
            if (stack.value.last().target != target) return@launch
            result.onSuccess { page -> update { it.copy(page = page, error = null) } }
                .onFailure { e -> if (target is BrowseTarget.LocalList) back() else update { it.copy(error = e.message) } }
        }
    }

    fun navigate(target: BrowseTarget, editable: Boolean = false, section: BrowseTarget = stack.value.last().section) {
        stack.value = stack.value + YtmEntry(target, section, editable)
        load()
    }

    fun section(target: BrowseTarget) {
        stack.value = listOf(YtmEntry(target, target))
        load()
    }

    fun back(): Boolean {
        if (stack.value.size <= 1) return false
        stack.value = stack.value.dropLast(1)
        return true
    }

    fun search(input: String): String? {
        val source = App.instance.settings.source.value
        val text = input.trim()
        // Words search the chosen service; a YouTube link still opens on YouTube.
        if (source != "yt" && text.isNotEmpty() && !text.contains("://")) {
            navigate(BrowseTarget.Ext(source, "search", text))
            return null
        }
        val target = BrowseTarget.fromInput(input).getOrElse { return it.message }
        navigate(target)
        return null
    }

    /** Appends the next part of a shelf (search results, long playlists). */
    fun more(shelfIndex: Int) {
        val entry = stack.value.last()
        val page = entry.page ?: return
        val shelf = page.shelves.getOrNull(shelfIndex) ?: return
        val token = shelf.continuation ?: return
        if (entry.loadingMore != null) return
        update { it.copy(loadingMore = shelfIndex) }
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { catalog.page(entry.target, token) } }
            if (stack.value.last().target != entry.target) return@launch
            update { e ->
                val p = e.page ?: return@update e.copy(loadingMore = null)
                val shelves = p.shelves.toMutableList()
                val old = shelves[shelfIndex]
                shelves[shelfIndex] = result.fold(
                    { next ->
                        YtmShelf(old.title, old.items + next.shelves.flatMap { it.items },
                            next.shelves.firstNotNullOfOrNull { it.continuation }?.takeIf { it != token })
                    },
                    { YtmShelf(old.title, old.items, null) },
                )
                e.copy(page = p.copy(shelves = shelves), loadingMore = null)
            }
        }
    }
}

@Composable
fun YtmScreen() {
    val vm: YtmViewModel = viewModel()
    val app = App.instance
    val stack by vm.stack.collectAsState()
    val entry = stack.last()
    val now by app.player.now.collectAsState()
    val session by app.accounts.session.collectAsState()
    val source by app.settings.source.flow.collectAsState()
    val yandexAccount by app.yandex.account.collectAsState()
    val vkAccount by app.vk.account.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    var inputError by rememberSaveable { mutableStateOf<String?>(null) }

    // Signing in or out changes what every page shows.
    var seenSession by remember { mutableStateOf(session) }
    LaunchedEffect(session) {
        if (session != seenSession) {
            seenSession = session
            if (source == "yt") vm.section(if (session.signedIn) BrowseTarget.Library else BrowseTarget.Home)
        }
    }
    // The same for Яндекс and VK: a sign-in opens their home, a sign-out shows the sign-in.
    var seenAccounts by remember { mutableStateOf(yandexAccount to vkAccount) }
    LaunchedEffect(yandexAccount, vkAccount) {
        val now = yandexAccount to vkAccount
        if (now != seenAccounts) {
            val changed = if (now.first != seenAccounts.first) "ym" else "vk"
            seenAccounts = now
            if (source == changed) vm.section(homeOf(source))
        }
    }

    BackHandler(enabled = stack.size > 1) { vm.back() }

    val link by app.links.collectAsState()
    LaunchedEffect(link) {
        val l = link ?: return@LaunchedEffect
        app.links.value = null
        vm.open(l)
    }
    val pendingSection by app.pendingSection.collectAsState()
    LaunchedEffect(pendingSection) {
        val t = pendingSection ?: return@LaunchedEffect
        app.pendingSection.value = null
        vm.section(t)
    }

    // The phone's playlists change under the page: an import finishes, a track is added.
    val localLists by app.playlists.all.collectAsState()
    val downloaded by app.downloads.saved.collectAsState()
    LaunchedEffect(localLists, downloaded) {
        val t = vm.stack.value.last().target
        if (t == BrowseTarget.Mine || t is BrowseTarget.LocalList) vm.refresh()
    }

    Column(Modifier.fillMaxSize()) {
        var focused by remember { mutableStateOf(false) }
        var typing by remember { mutableStateOf(false) }
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val submit = { query: String ->
            input = query
            typing = false
            inputError = vm.search(query)
            if (inputError == null) app.searchHistory.add(query)
            focus.clearFocus()
            keyboard?.hide()
        }
        SourceSwitcher(source) { picked ->
            app.settings.source.set(picked)
            vm.section(homeOf(picked))
        }
        val hint = when (source) { "ym" -> "Поиск в Яндекс Музыке"; "vk" -> "Поиск в VK Музыке"; else -> "Поиск или ссылка YouTube" }
        SearchField(input, { input = it; inputError = null; typing = true }, hint,
            onSubmit = { submit(input) },
            modifier = Modifier.onFocusChanged { focused = it.isFocused })
        if (focused && (typing || input.isEmpty())) SearchSuggestions(input) { submit(it) }
        inputError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp)) }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (stack.size > 1) IconOrTerm(Icons.AutoMirrored.Filled.ArrowBack, "<", "Назад") { vm.back() }
            val sections = if (source != "yt") listOf(
                "Главная" to BrowseTarget.Ext(source, "home"),
                (if (source == "vk") "Моя музыка" else "Лайки") to BrowseTarget.Ext(source, "likes"),
                "Плейлисты" to BrowseTarget.Ext(source, "playlists"),
                "Мои" to BrowseTarget.Mine,
            ) else buildList {
                add("Главная" to BrowseTarget.Home)
                add("Навигатор" to BrowseTarget.Explore)
                add("Мои" to BrowseTarget.Mine)
                if (session.signedIn) {
                    add("Библиотека" to BrowseTarget.Library)
                    add("Лайки" to BrowseTarget.Likes)
                }
            }
            LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sections) { (label, target) ->
                    FilterChip(selected = entry.section == target && stack.size == 1, onClick = { vm.section(target) }, label = { Text(label) })
                }
            }
            FilledTonalButton(shape = pill(), onClick = {
                if (source != "yt") app.player.startWave(BrowseTarget.Ext(source, "wave"))
                else if (session is Session.Cookies) app.player.startWave(BrowseTarget.Wave)
                else app.player.startWaveAnywhere(
                    entry.page?.shelves?.flatMap { it.items }?.filterIsInstance<YtmItem.Track>()?.firstOrNull()?.track?.videoId,
                )
            }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Icon(Icons.Default.Waves, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Волна")
            }
        }

        val page = entry.page
        when {
            entry.error != null -> CenterMessage(entry.error) {
                when (entry.login) {
                    "ym" -> YandexLoginButton(Modifier)
                    "vk" -> VkLoginButton()
                    else -> FilledTonalButton(shape = pill(), onClick = { vm.load() }) { Text("Повторить") }
                }
            }
            page == null -> CenterMessage("Загрузка каталога…", loading = true)
            else -> PageContent(entry, page, now?.mediaId, session, vm)
        }
    }
}

@Composable
private fun PageContent(entry: YtmEntry, page: YtmPage, nowId: String?, session: Session, vm: YtmViewModel) {
    val app = App.instance
    var creating by remember { mutableStateOf(false) }
    if (creating) CreatePlaylistDialog(onDismiss = { creating = false }, onCreated = { vm.load() })
    var importing by remember { mutableStateOf(false) }
    if (importing) ImportDialog { importing = false }
    // Closing the dialog hands focus back to the search field, which pops the keyboard up.
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(importing) { if (!importing) { kotlinx.coroutines.delay(50); focus.clearFocus() } }
    var creatingLocal by remember { mutableStateOf(false) }
    if (creatingLocal) NameDialog("Новый плейлист на телефоне", "", "Создать", { creatingLocal = false }) { app.playlists.create(it) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val local = entry.target as? BrowseTarget.LocalList
    if (local != null && renaming) NameDialog("Переименовать", page.title, "Сохранить", { renaming = false }) { app.playlists.rename(local.id, it) }
    if (local != null && deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Удалить «${page.title}»?") },
        text = { Text("Плейлист удалится с телефона. Скачанные треки останутся.") },
        confirmButton = { TextButton(onClick = { deleting = false; app.playlists.delete(local.id); vm.back() }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Отмена") } },
    )
    val allTracks = page.shelves.flatMap { it.items }.filterIsInstance<YtmItem.Track>()
    val coversVersion by app.covers.version.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (page.title.isNotBlank()) item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(page.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (local != null) {
                    IconOrTerm(Icons.Default.Edit, "ren", "Переименовать") { renaming = true }
                    IconOrTerm(Icons.Default.Delete, "del", "Удалить плейлист") { deleting = true }
                }
                // Any YouTube playlist or album can be kept on the phone as it is.
                val ext = entry.target as? BrowseTarget.Ext
                val keepable = entry.target is BrowseTarget.Playlist || entry.target is BrowseTarget.Browse || entry.target is BrowseTarget.DataPlaylist ||
                    ext?.kind in setOf("playlist", "album", "likes")
                if (keepable && allTracks.isNotEmpty()) IconOrTerm(Icons.Default.LibraryAdd, "+", "Сохранить к себе") {
                    val from = ext?.let { dev.primecd.sources.SourceKind.of(it.source).label } ?: "YouTube"
                    val pl = app.playlists.create(page.title.substringBefore(" · "), allTracks.map { it.track }, from)
                    app.player.say("Сохранено в «Мои»: «${pl.name}», ${pl.tracks.size} треков")
                }
                // Everything on a playlist page, for listening without the network.
                val downloadable = allTracks.size > 1 && entry.target !is BrowseTarget.Search &&
                    entry.target != BrowseTarget.Home && entry.target != BrowseTarget.Explore && entry.target !is BrowseTarget.Stats &&
                    (ext == null || ext.kind in setOf("playlist", "album", "likes"))
                if (downloadable) IconOrTerm(Icons.Default.Download, "dl", "Скачать всё") {
                    val tracks = allTracks.map { it.track }
                    if (local != null) app.downloads.downloadAll(tracks, page.title)
                    else {
                        // A playlist of a service is kept in «Мои» too: the downloaded tracks stay together there, offline.
                        val from = ext?.let { dev.primecd.sources.SourceKind.of(it.source).label } ?: "YouTube"
                        val pl = app.playlists.keep(page.title.substringBefore(" · "), tracks, from)
                        app.downloads.downloadAll(tracks, pl.name, "плейлист сохранён в «Мои»")
                    }
                }
                // A collection page plays as a whole, like "Играть папку".
                if (allTracks.size > 1 && entry.target !is BrowseTarget.Search) {
                    IconOrTerm(Icons.Default.Shuffle, "shf", "Перемешать") { app.player.play(allTracks.shuffled().map { QueueEntry.ytm(it.track) }) }
                    IconOrTerm(Icons.Default.PlayArrow, ">", "Играть всё") { app.player.play(allTracks.map { QueueEntry.ytm(it.track) }) }
                }
            }
        }
        if (entry.target == BrowseTarget.Library && session.writable) item {
            OutlinedButton(shape = pill(), onClick = { creating = true }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Новый плейлист")
            }
        }
        if (entry.target == BrowseTarget.Mine) {
            item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(shape = pill(), onClick = { importing = true }) {
                        Icon(Icons.Default.SwapHoriz, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Перенести музыку")
                    }
                    OutlinedButton(shape = pill(), onClick = { creatingLocal = true }) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Новый")
                    }
                }
            }
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(shape = pill(), onClick = { vm.navigate(BrowseTarget.History) }) { Text("История") }
                    OutlinedButton(shape = pill(), onClick = { vm.navigate(BrowseTarget.Stats(0)) }) { Text("Итоги месяца") }
                }
            }
            item { ImportProgressCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            if (page.shelves.isEmpty()) item {
                Text("Здесь будут плейлисты на телефоне. Перенеси их из Spotify, Яндекс Музыки, Apple Music, Deezer " +
                    "или из списка треков, либо создай новый и добавляй треки через ⋮ → «Добавить в плейлист».",
                    color = Muted, modifier = Modifier.padding(16.dp))
            }
        }
        if (local != null && page.shelves.isEmpty()) item {
            Text("Плейлист пуст. Добавляй треки через ⋮ → «Добавить в плейлист».", color = Muted, modifier = Modifier.padding(16.dp))
        }
        if (page.moods.isNotEmpty()) item {
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(page.moods) { mood -> AssistChip(onClick = { vm.navigate(mood.target) }, label = { Text(mood.label) }) }
            }
        }
        page.shelves.forEachIndexed { shelfIndex, shelf ->
            val collections = shelf.items.count { it is YtmItem.Collection } > shelf.items.size / 2
            item(key = "h$shelfIndex") {
                if (Term.on) TermHeading(shelf.title, Modifier.padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 4.dp))
                else Text(shelf.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp))
            }
            if ((collections || shelf.cards) && entry.target != BrowseTarget.Library && entry.target != BrowseTarget.Mine) {
                item(key = "r$shelfIndex") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(shelf.items.size) { i -> Card(shelf.items[i]) { onItem(shelf.items, i, vm) } }
                    }
                }
            } else {
                items(shelf.items.size, key = { "s$shelfIndex-$it" }) { i ->
                    when (val item = shelf.items[i]) {
                        is YtmItem.Track -> TrackRow(item.title, item.subtitle,
                            app.covers.find("ytm:" + item.track.videoId)?.also { coversVersion } ?: item.thumbnail,
                            item.note ?: item.track.durationMs?.let(::formatTime), active = nowId == "ytm:${item.track.videoId}",
                            extra = {
                                TrackMenu(item.track, item.radio,
                                    playlist = entry.target.takeIf { entry.editable },
                                    occurrence = item.occurrence, onRemoved = { vm.load() })
                            }) { app.player.playYtm(shelf.items, i) }
                        is YtmItem.Collection -> TrackRow(item.title, item.subtitle, item.thumbnail,
                            trailing = if (item.editable && item.target !is BrowseTarget.LocalList) "мой" else null) { vm.navigate(item.target, item.editable) }
                    }
                }
            }
            if (shelf.continuation != null) item(key = "m$shelfIndex") {
                LaunchedEffect(shelf.items.size) { if (!collections) vm.more(shelfIndex) }
                TextButton(onClick = { vm.more(shelfIndex) }, enabled = entry.loadingMore == null,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(if (entry.loadingMore == shelfIndex) "Загрузка…" else "Ещё")
                }
            }
        }
    }
}

private fun onItem(items: List<YtmItem>, index: Int, vm: YtmViewModel) {
    when (val item = items[index]) {
        is YtmItem.Track -> App.instance.player.playYtm(items, index)
        is YtmItem.Collection -> vm.navigate(item.target, item.editable)
    }
}

@Composable
private fun Card(item: YtmItem, onClick: () -> Unit) {
    Column(Modifier.width(140.dp).clickable(onClick = onClick)) {
        Artwork(item.thumbnail, 140.dp)
        Spacer(Modifier.height(6.dp))
        Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text(item.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

/** Recent searches and what YouTube suggests for the text being typed. */
@Composable
private fun SearchSuggestions(input: String, onPick: (String) -> Unit) {
    val app = App.instance
    val history by app.searchHistory.items.collectAsState()
    var remote by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(input) {
        remote = emptyList()
        if (input.isBlank() || input.startsWith("http")) return@LaunchedEffect
        kotlinx.coroutines.delay(250)
        remote = withContext(Dispatchers.IO) { app.innerTube.suggestions(input) }
    }
    val past = if (input.isBlank()) history.take(8) else history.filter { it.contains(input.trim(), ignoreCase = true) }.take(3)
    val rest = remote.filterNot { r -> past.any { it.equals(r, ignoreCase = true) } }
    if (past.isEmpty() && rest.isEmpty()) return
    androidx.compose.material3.Surface(color = Surface, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Column(Modifier.padding(vertical = 4.dp)) {
            past.forEach { q ->
                Row(Modifier.fillMaxWidth().clickable { onPick(q) }.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.History, null, tint = Muted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = { app.searchHistory.remove(q) }) { Icon(Icons.Default.Close, "Убрать из истории", tint = Muted, modifier = Modifier.size(18.dp)) }
                }
            }
            rest.forEach { q ->
                Row(Modifier.fillMaxWidth().clickable { onPick(q) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, null, tint = Muted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
