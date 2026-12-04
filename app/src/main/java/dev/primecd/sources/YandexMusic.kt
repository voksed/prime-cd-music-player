package dev.primecd.sources

import android.content.SharedPreferences
import dev.primecd.ytm.BrowseTarget
import dev.primecd.ytm.YtTrack
import dev.primecd.ytm.YtmException
import dev.primecd.ytm.YtmItem
import dev.primecd.ytm.YtmPage
import dev.primecd.ytm.YtmShelf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Яндекс Музыка through the API its Android app uses, with the user's own OAuth token.
 * Without Яндекс Плюс the service hands out 30-second previews only.
 */
class YandexMusic(private val http: OkHttpClient, private val prefs: SharedPreferences) : MusicSource {
    override val key = "ym"
    override val label = "Яндекс Музыка"
    private val _account = MutableStateFlow(prefs.getString("name", null)?.takeIf { prefs.getString("token", null) != null })
    override val account: StateFlow<String?> = _account

    private val token get() = prefs.getString("token", null)
    private val uid get() = prefs.getString("uid", null)
    val hasPlus get() = prefs.getBoolean("plus", false)

    /** Checks [token] and keeps it. Network: call off the main thread. */
    fun signIn(token: String) {
        val t = token.trim()
        if (t.isEmpty()) throw YtmException("Пустой токен")
        prefs.edit().putString("token", t).apply()
        val result = runCatching { get("account/status").getJSONObject("result") }.getOrElse {
            prefs.edit().remove("token").apply()
            throw YtmException("Яндекс не принял вход: ${it.message}")
        }
        val acc = result.getJSONObject("account")
        val id = acc.optLong("uid")
        if (id == 0L) {
            prefs.edit().remove("token").apply()
            throw YtmException("Яндекс не принял токен")
        }
        val name = acc.optString("displayName").ifBlank { acc.optString("login") }.ifBlank { "Яндекс $id" }
        val plus = result.optJSONObject("plus")?.optBoolean("hasPlus") == true
        prefs.edit().putString("uid", id.toString()).putString("name", name).putBoolean("plus", plus).apply()
        _account.value = name
    }

    override fun logout() {
        prefs.edit().clear().apply()
        _account.value = null
    }

    private fun needLogin(): Nothing = throw NeedLogin(key, "Войди в Яндекс Музыку, чтобы слушать её здесь")

    private fun request(path: String, query: Map<String, String> = emptyMap(), form: Map<String, String>? = null): JSONObject {
        val url = BASE.toHttpUrl().newBuilder().addPathSegments(path).apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val b = Request.Builder().url(url)
            .header("X-Yandex-Music-Client", CLIENT)
            .header("Accept-Language", "ru")
            .header("User-Agent", "Yandex-Music-API")
        token?.let { b.header("Authorization", "OAuth $it") }
        if (form != null) b.post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())
        http.newCall(b.build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (r.code == 401 || r.code == 403) {
                if (token != null) logout()
                needLogin()
            }
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull()
                throw YtmException("Яндекс Музыка ответила ${r.code}" + (msg?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""))
            }
            return JSONObject(body)
        }
    }

    private fun get(path: String, query: Map<String, String> = emptyMap()) = request(path, query)

    private fun me(): String = uid ?: needLogin()

    // --- Parsing ------------------------------------------------------------------------

    private fun cover(uri: String?, size: String = "400x400"): String? =
        uri?.takeIf { it.isNotBlank() }?.let { "https://" + it.replace("%%", size) }

    private fun track(o: JSONObject?): YtTrack? {
        if (o == null) return null
        val id = o.opt("id")?.toString()?.takeIf { it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c == '-' } } ?: return null
        if (o.has("available") && !o.optBoolean("available") && !o.optBoolean("availableForPremiumUsers")) return null
        val version = o.optString("version").takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        val artists = o.optJSONArray("artists").objects().map { it.optString("name") }.filter { it.isNotBlank() }
        val album = o.optJSONArray("albums").objects().firstOrNull()
        return YtTrack(
            "ym.$id",
            o.optString("title") + version,
            artists.joinToString(", ").ifBlank { "Неизвестный исполнитель" },
            o.optLong("durationMs").takeIf { it > 0 },
            cover(o.optString("coverUri").ifBlank { album?.optString("coverUri") }),
        )
    }

    private fun tracks(list: List<JSONObject>): List<YtmItem.Track> = list.mapNotNull { track(it)?.let(::tracksItem) }

    private fun album(o: JSONObject): YtmItem.Collection? {
        val id = o.opt("id")?.toString() ?: return null
        val artists = o.optJSONArray("artists").objects().joinToString(", ") { it.optString("name") }
        val year = o.optInt("year").takeIf { it > 0 }?.toString()
        return YtmItem.Collection(o.optString("title"), listOfNotNull(artists.ifBlank { null }, year).joinToString(" · "),
            cover(o.optString("coverUri")), BrowseTarget.Ext(key, "album", id))
    }

    private fun artist(o: JSONObject): YtmItem.Collection? {
        val id = o.opt("id")?.toString() ?: return null
        return YtmItem.Collection(o.optString("name"), "Исполнитель", cover(o.optJSONObject("cover")?.optString("uri")),
            BrowseTarget.Ext(key, "artist", id))
    }

    private fun playlist(o: JSONObject): YtmItem.Collection? {
        val owner = o.optJSONObject("owner")?.opt("uid")?.toString() ?: o.opt("uid")?.toString() ?: return null
        val kind = o.opt("kind")?.toString() ?: return null
        val c = o.optJSONObject("cover")
        val pic = c?.optString("uri")?.takeIf { it.isNotBlank() } ?: c?.optJSONArray("itemsUri")?.optString(0)
        val n = o.optInt("trackCount")
        return YtmItem.Collection(o.optString("title"), if (n > 0) count(n) else "Плейлист", cover(pic ?: o.optString("ogImage")),
            BrowseTarget.Ext(key, "playlist", "$owner:$kind"))
    }

    /** Full track objects for ids that came without them (likes, some playlists). */
    private fun fetchTracks(ids: List<String>): List<YtmItem.Track> {
        if (ids.isEmpty()) return emptyList()
        val arr = request("tracks", form = mapOf("track-ids" to ids.joinToString(","))).optJSONArray("result")
        val byId = arr.objects().associateBy { it.opt("id")?.toString() }
        return ids.mapNotNull { byId[it.substringBefore(':')]?.let { o -> track(o)?.let(::tracksItem) } }
    }

    // --- Pages --------------------------------------------------------------------------

    override fun page(target: BrowseTarget.Ext, continuation: String?): YtmPage = when (target.kind) {
        "home" -> home()
        "search" -> search(target.arg, continuation)
        "likes" -> likes(continuation)
        "playlists" -> playlists()
        "playlist" -> playlistPage(target.arg)
        "album" -> albumPage(target.arg)
        "artist" -> artistPage(target.arg)
        "wave" -> wave(target.arg, continuation)
        else -> throw YtmException("Неизвестный раздел")
    }

    /** Works without an account too: the chart and new releases, plus personal mixes once signed in. */
    private fun home(): YtmPage = runCatching { homeOnce() }.getOrElse { homeOnce() }

    private fun homeOnce(): YtmPage {
        val page = YtmPage()
        runCatching {
            val blocks = get("landing3", mapOf("blocks" to "personalplaylists")).optJSONObject("result")?.optJSONArray("blocks").objects()
            val lists = blocks.flatMap { it.optJSONArray("entities").objects() }
                .mapNotNull { it.optJSONObject("data")?.optJSONObject("data")?.let(::playlist) }
            if (lists.isNotEmpty()) page.shelves += YtmShelf("Собрано для тебя", lists, null, cards = true)
        }
        runCatching {
            val chart = get("landing3/chart").optJSONObject("result")?.optJSONObject("chart")
            val items = chart?.optJSONArray("tracks").objects().mapNotNull { e -> track(e.optJSONObject("track"))?.let(::tracksItem) }
            if (items.isNotEmpty()) page.shelves += YtmShelf("Чарт", items, null)
        }
        runCatching {
            val res = get("landing3/new-releases").optJSONObject("result")
            val ids = res?.optJSONArray("newReleases")?.let { a -> (0 until minOf(a.length(), 20)).map { a.get(it).toString() } }.orEmpty()
            if (ids.isNotEmpty()) {
                val albums = request("albums", form = mapOf("album-ids" to ids.joinToString(","))).optJSONArray("result").objects().mapNotNull(::album)
                if (albums.isNotEmpty()) page.shelves += YtmShelf("Новые релизы", albums, null, cards = true)
            }
        }
        if (page.shelves.isEmpty()) {
            // Everything failing at once is the network or the token, worth saying which.
            if (token != null) get("account/status") else get("landing3/chart")
            throw YtmException("Яндекс Музыка не вернула главную")
        }
        return page
    }

    private fun search(query: String, continuation: String?): YtmPage {
        if (continuation != null) {
            val n = continuation.toInt()
            val res = get("search", mapOf("text" to query, "type" to "track", "page" to "$n", "nocorrect" to "false"))
                .getJSONObject("result").optJSONObject("tracks")
            val items = tracks(res?.optJSONArray("results").objects())
            val more = items.isNotEmpty() && (n + 1) * (res?.optInt("perPage") ?: 20) < (res?.optInt("total") ?: 0)
            return YtmPage(shelves = mutableListOf(YtmShelf("Треки", items, if (more) "${n + 1}" else null)))
        }
        val res = get("search", mapOf("text" to query, "type" to "all", "page" to "0", "nocorrect" to "false")).getJSONObject("result")
        val page = YtmPage(title = "«$query»")
        res.optJSONObject("best")?.let { best ->
            val r = best.optJSONObject("result")
            val item = when (best.optString("type")) {
                "artist" -> r?.let(::artist)
                "album" -> r?.let(::album)
                "playlist" -> r?.let(::playlist)
                else -> null
            }
            if (item != null) page.shelves += YtmShelf("Лучший результат", listOf(item), null)
        }
        val t = res.optJSONObject("tracks")
        val items = tracks(t?.optJSONArray("results").objects())
        if (items.isNotEmpty()) {
            val more = (t?.optInt("total") ?: 0) > items.size
            page.shelves += YtmShelf("Треки", items, if (more) "1" else null)
        }
        res.optJSONObject("artists")?.optJSONArray("results").objects().mapNotNull(::artist)
            .takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Исполнители", it, null, cards = true) }
        res.optJSONObject("albums")?.optJSONArray("results").objects().mapNotNull(::album)
            .takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Альбомы", it, null, cards = true) }
        res.optJSONObject("playlists")?.optJSONArray("results").objects().mapNotNull(::playlist)
            .takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Плейлисты", it, null, cards = true) }
        if (page.shelves.isEmpty()) throw YtmException("Ничего не нашлось")
        return page
    }

    private fun likes(continuation: String?): YtmPage {
        val all = get("users/${me()}/likes/tracks").getJSONObject("result").getJSONObject("library").optJSONArray("tracks").objects()
            .mapNotNull { it.opt("id")?.toString() }
        if (all.isEmpty()) throw YtmException("Лайкнутых треков пока нет")
        val from = continuation?.toIntOrNull() ?: 0
        val part = all.drop(from).take(PAGE)
        val next = (from + PAGE).takeIf { it < all.size }?.toString()
        return YtmPage(title = if (continuation == null) "Мне нравится · ${count(all.size)}" else "",
            shelves = mutableListOf(YtmShelf("Треки", fetchTracks(part), next)))
    }

    private fun playlists(): YtmPage {
        val mine = get("users/${me()}/playlists/list").optJSONArray("result").objects().mapNotNull(::playlist)
        val liked = runCatching {
            get("users/${me()}/likes/playlists").optJSONArray("result").objects().mapNotNull { it.optJSONObject("playlist")?.let(::playlist) }
        }.getOrDefault(emptyList())
        val likes = YtmItem.Collection("Мне нравится", "Лайкнутые треки", null, BrowseTarget.Ext(key, "likes"))
        val page = YtmPage(title = "Плейлисты")
        page.shelves += YtmShelf("Мои", listOf(likes) + mine, null)
        if (liked.isNotEmpty()) page.shelves += YtmShelf("Сохранённые", liked, null)
        return page
    }

    private fun playlistPage(arg: String): YtmPage {
        val (owner, kind) = arg.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val res = get("users/$owner/playlists/$kind", mapOf("rich-tracks" to "true")).getJSONObject("result")
        val entries = res.optJSONArray("tracks").objects()
        val rich = entries.mapNotNull { e -> e.optJSONObject("track")?.let { track(it) } }
        val items = if (rich.isNotEmpty()) rich.map(::tracksItem)
        else entries.mapNotNull { e -> e.opt("id")?.toString() }.chunked(PAGE).flatMap(::fetchTracks)
        return YtmPage(title = res.optString("title"), shelves = mutableListOf(YtmShelf(count(items.size), items, null)))
    }

    private fun albumPage(id: String): YtmPage {
        val res = get("albums/$id/with-tracks").getJSONObject("result")
        val volumes = res.optJSONArray("volumes")
        val list = (0 until (volumes?.length() ?: 0)).flatMap { volumes!!.optJSONArray(it).objects() }
        val artists = res.optJSONArray("artists").objects().joinToString(", ") { it.optString("name") }
        return YtmPage(title = res.optString("title"), shelves = mutableListOf(YtmShelf(
            listOfNotNull(artists.ifBlank { null }, res.optInt("year").takeIf { it > 0 }?.toString()).joinToString(" · "), tracks(list), null)))
    }

    private fun artistPage(id: String): YtmPage {
        val res = get("artists/$id/brief-info").getJSONObject("result")
        val page = YtmPage(title = res.optJSONObject("artist")?.optString("name").orEmpty())
        tracks(res.optJSONArray("popularTracks").objects()).takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Популярные треки", it, null) }
        res.optJSONArray("albums").objects().mapNotNull(::album).takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Альбомы", it, null, cards = true) }
        res.optJSONArray("alsoAlbums").objects().mapNotNull(::album).takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Сборники", it, null, cards = true) }
        res.optJSONArray("similarArtists").objects().mapNotNull(::artist).takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Похожие", it, null, cards = true) }
        return page
    }

    /**
     * «Моя волна» of Яндекс (or the station of one track, [seed]). The continuation is the
     * last track handed out: the station continues after it. Without an account, which the
     * stations need, the wave walks from track to similar track instead.
     */
    private fun wave(seed: String, continuation: String?): YtmPage {
        val items = if (token == null) similarWave(seed, continuation) else {
            val station = if (seed.isBlank()) "user:onyourwave" else "track:$seed"
            val query = mutableMapOf("settings2" to "true")
            continuation?.let { query["queue"] = it }
            get("rotor/station/$station/tracks", query).getJSONObject("result").optJSONArray("sequence").objects()
                .mapNotNull { track(it.optJSONObject("track"))?.let(::tracksItem) }
        }
        // "Волна от трека" starts with that track, so a playing one keeps playing.
        val withSeed = if (continuation == null && seed.isNotBlank() && items.none { it.track.videoId == "ym.$seed" })
            fetchTracks(listOf(seed)) + items else items
        val last = withSeed.lastOrNull()?.track?.videoId?.removePrefix("ym.")
        return YtmPage(title = "Моя волна", shelves = mutableListOf(YtmShelf("Моя волна", withSeed, last)))
    }

    private fun similarWave(seed: String, continuation: String?): List<YtmItem.Track> {
        val from = continuation ?: seed.ifBlank {
            get("landing3/chart").optJSONObject("result")?.optJSONObject("chart")?.optJSONArray("tracks").objects()
                .shuffled().firstNotNullOfOrNull { it.optJSONObject("track")?.opt("id")?.toString() }
                ?: throw YtmException("Не из чего начать волну")
        }
        return get("tracks/$from/similar").optJSONObject("result")?.optJSONArray("similarTracks").objects()
            .mapNotNull { track(it)?.let(::tracksItem) }.shuffled()
    }

    // --- Playback -----------------------------------------------------------------------

    override fun stream(id: String): Stream {
        val infos = get("tracks/$id/download-info").optJSONArray("result").objects()
        val best = infos.filter { it.optString("codec") == "mp3" }.maxByOrNull { it.optInt("bitrateInKbps") }
            ?: throw YtmException("Яндекс не отдал MP3 для этого трека")
        val xml = http.newCall(Request.Builder().url(best.getString("downloadInfoUrl")).build()).execute().use { r ->
            if (!r.isSuccessful) throw YtmException("Яндекс Музыка ответила ${r.code}")
            r.body?.string().orEmpty()
        }
        fun tag(name: String) = Regex("<$name>([^<]*)</$name>").find(xml)?.groupValues?.get(1)
            ?: throw YtmException("Яндекс изменил формат ссылки на трек")
        val host = tag("host")
        val path = tag("path")
        val sign = md5(SALT + path.substring(1) + tag("s"))
        return Stream("https://$host/get-mp3/$sign/${tag("ts")}$path", hls = false, preview = best.optBoolean("preview"))
    }

    override fun describe(id: String): YtTrack? =
        request("tracks", form = mapOf("track-ids" to id)).optJSONArray("result").objects().firstOrNull()?.let(::track)

    override fun searchTracks(query: String): List<YtTrack> =
        get("search", mapOf("text" to query, "type" to "track", "page" to "0", "nocorrect" to "false"))
            .getJSONObject("result").optJSONObject("tracks")?.optJSONArray("results").objects().mapNotNull(::track)

    override fun like(id: String, liked: Boolean) {
        request("users/${me()}/likes/tracks/${if (liked) "add-multiple" else "remove"}", form = mapOf("track-ids" to id))
    }

    companion object {
        private const val BASE = "https://api.music.yandex.net"
        private const val CLIENT = "YandexMusicAndroid/24023621"
        private const val SALT = "XGRlBW9FXlekgbPrRHuSiA"
        private const val PAGE = 100
        /** The app's own OAuth client: the token comes back in the address after sign-in. */
        const val CLIENT_ID = "23cabbbdc6cd418abb4b39c32c41195d"
        const val SIGN_IN = "https://oauth.yandex.ru/authorize?response_type=token&client_id=$CLIENT_ID"
    }
}
