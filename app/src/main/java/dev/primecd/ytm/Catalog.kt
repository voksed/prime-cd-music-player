package dev.primecd.ytm

import dev.primecd.library.PlaylistStore
import dev.primecd.library.Recommender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/**
 * One entry point for catalog reads and edits, routed by session like `ytm::session::Session`:
 * cookies go through InnerTube as the account, OAuth through the YouTube Data API.
 */
class Catalog(
    val tube: InnerTube,
    private val data: DataApi,
    private val store: AccountStore,
    private val playlists: PlaylistStore,
    private val recommender: Recommender,
    private val history: dev.primecd.library.History,
    private val playLog: dev.primecd.library.PlayLog,
    private val sources: (String?) -> dev.primecd.sources.MusicSource?,
) {

    val session get() = store.session.value

    fun page(target: BrowseTarget, continuation: String? = null): YtmPage {
        if (target is BrowseTarget.Ext)
            return (sources(target.source) ?: throw YtmException("Неизвестный источник")).page(target, continuation)
        when (target) {
            BrowseTarget.Mine -> return minePage()
            is BrowseTarget.LocalList -> return localPage(target.id)
            BrowseTarget.History -> return historyPage()
            is BrowseTarget.Stats -> return statsPage(target.monthsAgo)
            BrowseTarget.Home -> if (continuation == null) return homePage()
            else -> {}
        }
        val viaData = session is Session.OAuth &&
            (target is BrowseTarget.Library || target is BrowseTarget.Likes || target is BrowseTarget.DataPlaylist)
        return if (viaData) data.page(target, continuation) else tube.page(target, continuation)
    }

    /** Recommendations from what was played, on top of the catalog's own home. */
    private fun homePage(): YtmPage = runBlocking(Dispatchers.IO) {
        val recs = async { runCatching { recommender.shelves() }.getOrDefault(emptyList()) }
        val base = async { runCatching { tube.page(BrowseTarget.Home) } }
        val shelves = recs.await()
        val page = base.await().getOrElse { e -> if (shelves.isEmpty()) throw e else YtmPage() }
        page.shelves.addAll(0, shelves)
        page
    }

    private fun minePage(): YtmPage {
        val lists = playlists.all.value
        val saved = dev.primecd.App.instance.downloads.saved.value
        val items = lists.map { pl ->
            val offline = pl.tracks.count { it.videoId in saved }
            val downloaded = when {
                offline == 0 -> null
                offline == pl.tracks.size -> "скачан"
                else -> "скачано $offline"
            }
            YtmItem.Collection(pl.name,
                listOfNotNull("${pl.tracks.size} ${plural(pl.tracks.size)}", pl.source?.let { "из $it" }, downloaded).joinToString(" · "),
                pl.tracks.firstOrNull()?.thumbnail, BrowseTarget.LocalList(pl.id), editable = true)
        }
        return YtmPage(title = "Мои плейлисты", shelves = if (items.isEmpty()) mutableListOf() else mutableListOf(YtmShelf("На телефоне", items, null)))
    }

    private fun historyPage(): YtmPage {
        val entries = history.entries.value
        if (entries.isEmpty()) throw YtmException("История пуста: включи что-нибудь с YouTube")
        val now = System.currentTimeMillis()
        val groups = entries.groupBy { e ->
            val days = (dev.primecd.library.PlayLog.dayStart(now) - dev.primecd.library.PlayLog.dayStart(e.lastPlayed)) / 86_400_000L
            when {
                days <= 0L -> "Сегодня"
                days == 1L -> "Вчера"
                days < 7L -> "На этой неделе"
                days < 31L -> "В этом месяце"
                else -> "Раньше"
            }
        }
        return YtmPage(title = "История", shelves = groups.map { (title, list) ->
            YtmShelf(title, list.map { YtmItem.Track(it.track, null, note = if (it.plays > 1) "×${it.plays}" else null) }, null)
        }.toMutableList())
    }

    private fun statsPage(monthsAgo: Int): YtmPage = statsOf(monthsAgo).apply {
        moods += MoodChip("← Прошлый месяц", BrowseTarget.Stats(monthsAgo + 1))
        if (monthsAgo > 0) moods += MoodChip("Следующий →", BrowseTarget.Stats(monthsAgo - 1))
        if (shelves.isEmpty()) shelves += YtmShelf("В этом месяце ничего не слушал", emptyList(), null)
    }

    private fun statsOf(monthsAgo: Int): YtmPage {
        val from = dev.primecd.library.PlayLog.monthStart(monthsAgo)
        val to = dev.primecd.library.PlayLog.monthStart(monthsAgo - 1)
        val plays = playLog.all().filter { it.at in from until to }
        val month = java.text.SimpleDateFormat("LLLL yyyy", java.util.Locale("ru")).format(java.util.Date(from))
        if (plays.isEmpty()) return YtmPage(title = "Итоги: $month", shelves = mutableListOf())
        val known = history.entries.value.associateBy { it.track.videoId }
        val minutes = plays.sumOf { it.durationMs } / 60_000
        val title = "Итоги: $month"
        val shelves = mutableListOf<YtmShelf>()
        val tracks = plays.groupBy { it.videoId }.entries.sortedByDescending { it.value.size }.take(15).map { (id, list) ->
            val track = known[id]?.track ?: YtTrack(id, list.first().title, list.first().artist,
                list.first().durationMs.takeIf { it > 0 }, if (isForeign(id)) null else "https://i.ytimg.com/vi/$id/hqdefault.jpg")
            YtmItem.Track(track, null, note = times(list.size))
        }
        val artists = plays.groupBy { it.artist.removeSuffix(" - Topic") }.entries.sortedByDescending { it.value.size }.take(10).map { (artist, list) ->
            val cover = list.firstNotNullOfOrNull { known[it.videoId]?.track?.thumbnail }
            YtmItem.Collection(artist, times(list.size), cover, BrowseTarget.Search(artist))
        }
        val hours = if (minutes >= 60) "${minutes / 60} ч ${minutes % 60} мин" else "$minutes мин"
        shelves += YtmShelf("${plays.size} прослушиваний · $hours · ${plays.map { it.videoId }.distinct().size} треков", tracks, null)
        shelves += YtmShelf("Твои исполнители", artists, null)
        return YtmPage(title = title, shelves = shelves)
    }

    private fun times(n: Int) = when {
        n % 10 in 2..4 && n % 100 !in 12..14 -> "$n раза"
        else -> "$n раз"
    }

    private fun localPage(id: String): YtmPage {
        val pl = playlists.get(id) ?: throw YtmException("Плейлист удалён")
        val shelves = mutableListOf<YtmShelf>()
        if (pl.tracks.isNotEmpty()) shelves += YtmShelf("Треки",
            pl.tracks.map { YtmItem.Track(it, null, Occurrence.Local(it.videoId)) }, null)
        return YtmPage(title = pl.name, shelves = shelves)
    }

    fun mutate(action: Mutation) {
        // The phone's own playlists need no account.
        val local = when (action) {
            is Mutation.Add -> action.playlist as? BrowseTarget.LocalList
            is Mutation.Remove -> action.playlist as? BrowseTarget.LocalList
            else -> null
        }
        if (local != null) {
            when (action) {
                is Mutation.Add -> if (!playlists.add(local.id, action.track ?: throw YtmException("Нет данных трека")))
                    throw YtmException("Этот трек уже в плейлисте")
                is Mutation.Remove -> playlists.remove(local.id, action.videoId)
                else -> {}
            }
            return
        }
        if (action is Mutation.Rate && isForeign(action.videoId)) {
            sources(sourceOf(action.videoId))!!.like(action.videoId.substringAfter('.'), action.liked)
            return
        }
        remoteMutate(action)
    }

    private fun remoteMutate(action: Mutation) = when (session) {
        is Session.OAuth -> data.mutate(action)
        is Session.Cookies -> tube.mutate(action)
        Session.Guest -> throw YtmException("Войди в аккаунт YouTube Music в настройках")
    }

    private fun plural(n: Int) = when {
        n % 10 == 1 && n % 100 != 11 -> "трек"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "трека"
        else -> "треков"
    }

    /** The account's own playlists, for "Добавить в плейлист". */
    fun editablePlaylists(): List<YtmItem.Collection> {
        val out = mutableListOf<YtmItem.Collection>()
        var token: String? = null
        repeat(5) {
            val page = page(BrowseTarget.Library, token)
            page.shelves.flatMap { it.items }.filterIsInstance<YtmItem.Collection>()
                .filter { it.editable && out.none { o -> o.target == it.target } }.forEach(out::add)
            token = page.shelves.firstNotNullOfOrNull { it.continuation } ?: return out
        }
        return out
    }
}
