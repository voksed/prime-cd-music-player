package dev.primecd.ytm

import org.json.JSONArray
import org.json.JSONObject

/**
 * Walks a WEB_REMIX InnerTube response and keeps every
 * card it recognises, so small schema changes skip a card instead of failing the page.
 */
object YtmParser {

    fun page(endpoint: String, root: JSONObject): YtmPage {
        val code = (root.ptr("/error/code") as? Number)?.toInt()
        val status = root.ptr("/playabilityStatus/status") as? String
        if (code in setOf(401, 403, 404, 451) ||
            status in setOf("LOGIN_REQUIRED", "UNPLAYABLE", "ERROR") ||
            root.ptr("/alerts/0/alertRenderer/type") == "ERROR"
        ) throw YtmException.denied()
        if (code != null) throw YtmException("Каталог YouTube Music: ошибка $code")

        val out = YtmPage()
        val recognized = BooleanArray(1)
        for (key in listOf("contents", "header", "continuationContents", "onResponseReceivedActions", "onResponseReceivedEndpoints")) {
            root.opt(key)?.let { walk(it, out, recognized) }
        }
        if (out.title.isEmpty()) {
            out.title = when (endpoint) {
                "search" -> "Результаты поиска"
                "next" -> "Моя волна"
                else -> ""
            }
        }
        return when {
            out.shelves.isNotEmpty() || out.moods.isNotEmpty() -> out
            out.regionBlocked -> throw YtmException.region()
            recognized[0] && out.skippedCards == 0 -> throw YtmException.empty()
            else -> throw YtmException.schema()
        }
    }

    private val SHELVES = setOf(
        "musicShelfRenderer", "musicPlaylistShelfRenderer", "musicCarouselShelfRenderer",
        "musicShelfContinuation", "musicPlaylistShelfContinuation", "playlistPanelRenderer",
        "playlistPanelContinuation", "appendContinuationItemsAction", "reloadContinuationItemsCommand",
        "gridRenderer", "gridContinuation",
    )
    private val HEADERS = setOf(
        "musicDetailHeaderRenderer", "musicResponsiveHeaderRenderer", "musicEditablePlaylistDetailHeaderRenderer",
        "musicImmersiveHeaderRenderer", "musicHeaderRenderer", "musicVisualHeaderRenderer",
    )
    private val CONTAINERS = setOf(
        "musicShelfHeaderRenderer", "musicSideAlignedItemRenderer", "singleColumnBrowseResultsRenderer",
        "tabbedSearchResultsRenderer", "tabRenderer", "singleColumnMusicWatchNextResultsRenderer",
        "tabbedRenderer", "watchNextTabbedResultsRenderer", "musicQueueRenderer", "musicPageHeaderRenderer",
        "musicHeaderChipCloudRenderer", "twoColumnBrowseResultsRenderer", "musicSideAlignedItemHeaderRenderer",
        "tabs", "tabbed", "results", "content", "contents", "header", "secondaryContents", "chipCloud",
    )

    private fun walk(node: Any, page: YtmPage, recognized: BooleanArray) {
        if (node is JSONArray) {
            for (i in 0 until node.length()) walk(node.get(i), page, recognized)
            return
        }
        if (node !is JSONObject) return
        for (name in node.keys().asSequence().sorted()) {
            val value = node.get(name)
            when {
                name in SHELVES && value is JSONObject -> shelf(name, value, page, recognized)
                name == "musicCardShelfRenderer" && value is JSONObject -> cardShelf(name, value, page, recognized)
                name == "chipCloudRenderer" && value is JSONObject -> {
                    val chips = value.optJSONArray("chips") ?: continue
                    for (i in 0 until chips.length()) {
                        val chip = chips.optJSONObject(i)?.optJSONObject("chipCloudChipRenderer") ?: continue
                        val label = text(chip.opt("text")) ?: continue
                        val target = browse(chip.opt("navigationEndpoint")) ?: continue
                        page.moods += MoodChip(label, target)
                    }
                }
                name in HEADERS && value is JSONObject -> text(value.opt("title"))?.let { page.title = it }
                (name == "sectionListRenderer" || name == "sectionListContinuation") && value is JSONObject ->
                    sectionList(value, page, recognized)
                name in CONTAINERS -> walk(value, page, recognized)
                name in setOf("messageRenderer", "musicMessageRenderer", "musicEmptyStateRenderer") -> {
                    recognized[0] = true
                    if (value.ptr("/icon/iconType") == "MUSIC_UNAVAILABLE") page.regionBlocked = true
                }
            }
        }
    }

    private fun shelf(name: String, value: JSONObject, page: YtmPage, recognized: BooleanArray) {
        val title = text(value.opt("title"))
            ?: text(value.ptr("/header/musicCarouselShelfBasicHeaderRenderer/title"))
            ?: text(value.opt("headline"))
            ?: if (name.startsWith("playlistPanel") || name.startsWith("musicPlaylist") || name == "musicShelfRenderer") "Треки" else page.title
        val entries = (value.opt("contents") ?: value.opt("continuationItems") ?: value.opt("items")) as? JSONArray
        val items = mutableListOf<YtmItem>()
        var token = continuation(value)
        if (entries != null) {
            recognized[0] = true
            for (i in 0 until entries.length()) {
                val entry = entries.opt(i)
                val item = card(entry)
                if (item != null) items += item
                else {
                    val next = continuationItem(entry)
                    if (next != null) token = next
                    else if (name != "gridRenderer" || !isGridPlaceholder(entry)) page.skippedCards++
                }
            }
        }
        if (items.isNotEmpty() || token != null) page.shelves += YtmShelf(title, items, token)
    }

    private fun cardShelf(name: String, value: JSONObject, page: YtmPage, recognized: BooleanArray) {
        recognized[0] = true
        val items = mutableListOf<YtmItem>()
        var token = continuation(value)
        val top = cardRenderer(name, value)
        if (top != null) items += top else if (text(value.opt("title")) != null) page.skippedCards++
        value.optJSONArray("contents")?.let { contents ->
            for (i in 0 until contents.length()) {
                val entry = contents.opt(i)
                val item = card(entry)
                if (item != null) items += item
                else {
                    val next = continuationItem(entry)
                    if (next != null) token = next
                    else if (entry is JSONObject && !entry.has("messageRenderer") && !entry.has("musicMessageRenderer")) page.skippedCards++
                }
            }
        }
        if (items.isNotEmpty() || token != null) {
            val title = text(value.ptr("/header/musicCardShelfHeaderBasicRenderer/title")) ?: "Лучший результат"
            page.shelves += YtmShelf(title, items, token)
        }
    }

    private fun sectionList(value: JSONObject, page: YtmPage, recognized: BooleanArray) {
        value.opt("header")?.let { walk(it, page, recognized) }
        val sections = value.optJSONArray("contents") ?: return
        if (sections.length() == 0) recognized[0] = true
        val rows = mutableListOf<YtmItem>()
        for (i in 0 until sections.length()) {
            val section = sections.opt(i)
            val contents = section.ptr("/itemSectionRenderer/contents") as? JSONArray
            if (contents != null) {
                recognized[0] = true
                for (j in 0 until contents.length()) {
                    val entry = contents.optJSONObject(j) ?: continue
                    if (entry.has("musicCardShelfRenderer") || entry.has("musicShelfRenderer")) walk(entry, page, recognized)
                    else {
                        val item = card(entry)
                        if (item != null) rows += item
                        else if (entry.has("messageRenderer")) walk(entry, page, recognized)
                        else page.skippedCards++
                    }
                }
            } else if (section != null) walk(section, page, recognized)
        }
        if (rows.isNotEmpty()) page.shelves += YtmShelf("Результаты", rows, continuation(value))
    }

    private fun continuation(renderer: JSONObject): String? {
        val values = renderer.optJSONArray("continuations") ?: return null
        for (i in 0 until values.length()) {
            val v = values.opt(i)
            val token = (v.ptr("/nextContinuationData/continuation") ?: v.ptr("/nextRadioContinuationData/continuation")) as? String
            if (token != null) return token
        }
        return null
    }

    private fun continuationItem(entry: Any?): String? =
        entry.ptr("/continuationItemRenderer/continuationEndpoint/continuationCommand/token") as? String

    private fun isGridPlaceholder(entry: Any?): Boolean {
        if (entry !is JSONObject) return false
        return entry.has("musicCreatePlaylistButtonRenderer") || entry.has("musicItemRendererDisplayPolicy") ||
            listOf(
                "/musicTwoRowItemRenderer/navigationEndpoint/createPlaylistEndpoint",
                "/musicTwoRowItemRenderer/onTap/openPopupAction",
                "/musicTwoRowItemRenderer/onTap/createPlaylistEndpoint",
                "/musicTwoRowItemRenderer/navigationEndpoint/openPopupAction",
            ).any { entry.ptr(it) != null }
    }

    /** Cards of a renderer list, e.g. the `playlistPanelVideoRenderer`s of a YouTube mix. */
    fun cards(array: JSONArray): List<YtmItem> = (0 until array.length()).mapNotNull { card(array.opt(it)) }

    private fun card(value: Any?): YtmItem? {
        value.ptr("/playlistPanelVideoWrapperRenderer/primaryRenderer")?.let { return card(it) }
        if (value !is JSONObject) return null
        for (name in value.keys().asSequence().sorted()) {
            val r = value.opt(name) as? JSONObject ?: continue
            cardRenderer(name, r)?.let { return it }
        }
        return null
    }

    private val TOP_KINDS = setOf("Album", "Single", "EP", "Playlist", "Альбом", "Сингл", "Плейлист")
    private val TRACK_KINDS = setOf("Song", "Video", "Песня", "Видео")

    private fun cardRenderer(name: String, r: JSONObject): YtmItem? {
        val titleColumn = r.ptr("/flexColumns/0/musicResponsiveListItemFlexColumnRenderer/text")
        val subtitleColumn = r.ptr("/flexColumns/1/musicResponsiveListItemFlexColumnRenderer/text")
        val (titleNode, subtitleNode) = when (name) {
            "musicResponsiveListItemRenderer" -> (titleColumn ?: return null) to subtitleColumn
            "musicTwoRowItemRenderer", "musicCardShelfRenderer", "musicNavigationButtonRenderer", "musicMultiRowListItemRenderer" ->
                ((r.opt("title") ?: r.opt("buttonText")) ?: return null) to (r.opt("subtitle") ?: r.opt("description"))
            "playlistPanelVideoRenderer" -> r.opt("title") to (r.opt("shortBylineText") ?: r.opt("longBylineText"))
            else -> return null
        }
        val endpoints = listOf(r.opt("navigationEndpoint"), titleNode.ptr("/runs/0/navigationEndpoint"), r.opt("onTap"), r.opt("clickCommand"))
        val title = text(titleNode) ?: return null
        val subtitle = text(subtitleNode) ?: ""
        val thumbnail = listOf(
            "/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails",
            "/thumbnailRenderer/musicThumbnailRenderer/thumbnail/thumbnails",
            "/thumbnail/croppedSquareThumbnailRenderer/thumbnail/thumbnails",
            "/thumbnail/thumbnails",
        ).firstNotNullOfOrNull { path ->
            val arr = r.ptr(path) as? JSONArray
            if (arr == null || arr.length() == 0) null else arr.optJSONObject(arr.length() - 1)?.optString("url")?.takeIf { it.isNotEmpty() }
        }
        val topResult = name == "musicCardShelfRenderer"
        val target = endpoints.firstNotNullOfOrNull { it?.let(::browse) }
            ?: if (topResult) {
                browse(r) ?: run {
                    val kind = subtitle.split('•').first().trim()
                    if (kind in TOP_KINDS) topResultPlaylist(r, endpoints) else null
                }
            } else null
        if (target != null) {
            val menu = r.ptr("/menu/menuRenderer/items") as? JSONArray
            val editable = target is BrowseTarget.Playlist && menu != null && (0 until menu.length()).any {
                menu.opt(it).ptr("/menuNavigationItemRenderer/navigationEndpoint/playlistEditorEndpoint/playlistId") == target.id
            }
            return YtmItem.Collection(title, subtitle, thumbnail, target, editable)
        }

        val video = (
            listOf(
                r.ptr("/playlistItemData/videoId"),
                r.opt("videoId"),
                r.ptr("/overlay/musicItemThumbnailOverlayRenderer/content/musicPlayButtonRenderer/playNavigationEndpoint/watchEndpoint/videoId"),
                r.ptr("/thumbnailOverlay/musicItemThumbnailOverlayRenderer/content/musicPlayButtonRenderer/playNavigationEndpoint/watchEndpoint/videoId"),
            ) + endpoints.map { it.ptr("/watchEndpoint/videoId") } + topResultButtons(r).map { it.ptr("/watchEndpoint/videoId") }
            ).filterIsInstance<String>().firstOrNull(::validVideoId) ?: return null

        val duration = text(r.opt("lengthText"))?.let(::durationMs)
            ?: text(r.ptr("/fixedColumns/0/musicResponsiveListItemFixedColumnRenderer/text"))?.let(::durationMs)
            ?: subtitle.split('•').reversed().firstNotNullOfOrNull(::durationMs)
        val artist = subtitle.split('•').map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it !in TRACK_KINDS && durationMs(it) == null } ?: "YouTube Music"
        val menu = r.ptr("/menu/menuRenderer/items") as? JSONArray
        var radio: BrowseTarget? = null
        if (menu != null) {
            for (i in 0 until menu.length()) {
                val item = menu.optJSONObject(i)?.optJSONObject("menuNavigationItemRenderer") ?: continue
                if (item.ptr("/icon/iconType") != "MIX") continue
                radio = watch(item.opt("navigationEndpoint"), video)
                if (radio != null) break
            }
        }
        val setId = (r.ptr("/playlistItemData/playlistSetVideoId") ?: r.ptr("/playlistItemData/setVideoId")
            ?: r.opt("playlistSetVideoId") ?: r.opt("setVideoId") ?: removeSetId(menu, video)) as? String
        val item = track(video, title, artist, duration, thumbnail, radio)
        return if (setId != null) item.copy(occurrence = Occurrence.Music(setId)) else item
    }

    /** The `setVideoId` hidden in a "remove from playlist" menu action for [video]. */
    private fun removeSetId(menu: JSONArray?, video: String): Any? {
        if (menu == null) return null
        for (i in 0 until menu.length()) {
            val actions = menu.opt(i).ptr("/menuServiceItemRenderer/serviceEndpoint/playlistEditEndpoint/actions") as? JSONArray ?: continue
            for (j in 0 until actions.length()) {
                val a = actions.optJSONObject(j) ?: continue
                if (a.opt("action") == "ACTION_REMOVE_VIDEO" && a.opt("removedVideoId") == video) a.opt("setVideoId")?.let { return it }
            }
        }
        return null
    }

    private fun topResultButtons(r: JSONObject): List<Any> {
        val buttons = r.optJSONArray("buttons") ?: return emptyList()
        return (0 until buttons.length()).mapNotNull { i ->
            val b = buttons.optJSONObject(i)?.optJSONObject("buttonRenderer") ?: return@mapNotNull null
            b.opt("command") ?: b.opt("navigationEndpoint")
        }
    }

    private fun topResultPlaylist(r: JSONObject, endpoints: List<Any?>): BrowseTarget? {
        val menu = (r.ptr("/menu/menuRenderer/items") as? JSONArray)?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.opt(it).ptr("/menuNavigationItemRenderer/navigationEndpoint") }
        } ?: emptyList()
        return (endpoints.filterNotNull() + topResultButtons(r) + menu).firstNotNullOfOrNull { endpoint ->
            browse(endpoint) ?: (endpoint.ptr("/watchEndpoint/playlistId") as? String)
                ?.takeIf { validId(it) && !it.startsWith("RD") }?.let { BrowseTarget.Playlist(it) }
        }
    }

    private fun browse(endpointAny: Any?): BrowseTarget? {
        val endpoint = endpointAny as? JSONObject ?: return null
        val pl = (endpoint.ptr("/watchPlaylistEndpoint/playlistId") ?: endpoint.opt("playlistId")) as? String
        if (pl != null && validId(pl)) return BrowseTarget.Playlist(pl)
        val e = endpoint.optJSONObject("browseEndpoint") ?: endpoint
        val id = (e.opt("browseId") as? String)?.takeIf(::validId) ?: return null
        if (id.startsWith("VL") && validId(id.substring(2))) return BrowseTarget.Playlist(id.substring(2))
        return BrowseTarget.Browse(id, e.opt("params") as? String)
    }

    private fun watch(endpointAny: Any?, fallback: String): BrowseTarget? {
        val endpoint = endpointAny as? JSONObject ?: return null
        val e = endpoint.optJSONObject("watchEndpoint") ?: endpoint.optJSONObject("watchPlaylistEndpoint") ?: return null
        return BrowseTarget.Watch(
            videoId = (e.opt("videoId") as? String)?.takeIf(::validVideoId) ?: fallback,
            playlistId = (e.opt("playlistId") as? String)?.takeIf(::validId),
            params = e.opt("params") as? String,
        )
    }

    fun text(value: Any?): String? {
        val s = when {
            value is String -> value
            value is JSONObject && value.opt("simpleText") is String -> value.getString("simpleText")
            value is JSONObject -> {
                val runs = value.optJSONArray("runs") ?: return null
                buildString { for (i in 0 until runs.length()) (runs.optJSONObject(i)?.opt("text") as? String)?.let(::append) }
            }
            else -> return null
        }
        return s.takeIf { it.isNotBlank() }
    }

    fun durationMs(text: String): Long? {
        val parts = text.trim().split(':')
        if (parts.size !in 2..3) return null
        var total = 0L
        for (p in parts) total = total * 60 + (p.toLongOrNull()?.takeIf { it >= 0 } ?: return null)
        return total * 1000
    }
}

/** JSON-pointer lookup (`/a/0/b`) over org.json values, like serde_json's `Value::pointer`. */
fun Any?.ptr(path: String): Any? {
    var cur: Any? = this
    for (part in path.split('/').drop(1)) {
        cur = when (cur) {
            is JSONObject -> cur.opt(part)
            is JSONArray -> part.toIntOrNull()?.let { cur.opt(it) }
            else -> return null
        }
        if (cur == null || cur == JSONObject.NULL) return null
    }
    return cur
}
