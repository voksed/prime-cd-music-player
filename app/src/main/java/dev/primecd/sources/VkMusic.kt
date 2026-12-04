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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * VK Музыка through the audio API that third-party VK clients use. VK does not offer that API
 * openly, so this is experimental: it may stop working whenever VK changes something.
 * Only the access token is kept, never the password.
 */
class VkMusic(private val http: OkHttpClient, private val prefs: SharedPreferences) : MusicSource {
    override val key = "vk"
    override val label = "VK Музыка"
    private val _account = MutableStateFlow(prefs.getString("name", null)?.takeIf { prefs.getString("token", null) != null })
    override val account: StateFlow<String?> = _account

    private val token get() = prefs.getString("token", null)
    private val uid get() = prefs.getString("uid", null)

    /** Where a sign-in stands after one try. */
    sealed class Step {
        data class Done(val name: String) : Step()
        /** A code from SMS or the authenticator app is needed. */
        data class Code(val hint: String) : Step()
        data class Captcha(val sid: String, val image: String) : Step()
        /** VK wants the sign-in confirmed in its own page. */
        data class Browser(val url: String) : Step()
    }

    /** Direct sign-in with login and password. Network: call off the main thread. */
    fun login(user: String, password: String, code: String? = null, captchaSid: String? = null, captchaKey: String? = null): Step {
        val form = FormBody.Builder()
            .add("grant_type", "password").add("client_id", CLIENT_ID).add("client_secret", CLIENT_SECRET)
            .add("username", user.trim()).add("password", password)
            .add("v", V).add("2fa_supported", "1").add("scope", "audio,offline").add("lang", "ru")
        code?.takeIf { it.isNotBlank() }?.let { form.add("code", it.trim()) }
        if (captchaSid != null && captchaKey != null) form.add("captcha_sid", captchaSid).add("captcha_key", captchaKey.trim())
        val body = http.newCall(Request.Builder().url("https://oauth.vk.com/token").header("User-Agent", UA).post(form.build()).build())
            .execute().use { it.body?.string().orEmpty() }
        val o = runCatching { JSONObject(body) }.getOrElse { throw YtmException("VK ответил непонятно") }
        o.optString("access_token").takeIf { it.isNotBlank() }?.let { return Step.Done(signIn(it)) }
        val error = o.optString("error")
        return when {
            error == "need_captcha" -> Step.Captcha(o.getString("captcha_sid"), o.getString("captcha_img"))
            error == "need_validation" && o.has("validation_type") ->
                Step.Code(o.optString("phone_mask").takeIf { it.isNotBlank() }?.let { "Код из SMS на $it" }
                    ?: if (o.optString("validation_type").contains("app")) "Код из приложения-аутентификатора" else "Код подтверждения")
            error == "need_validation" && o.has("redirect_uri") -> Step.Browser(o.getString("redirect_uri"))
            error == "invalid_client" || error == "invalid_request" ->
                throw YtmException(o.optString("error_description").ifBlank { "Неверный логин или пароль" })
            else -> throw YtmException(o.optString("error_description").ifBlank { error.ifBlank { "VK не пустил" } })
        }
    }

    /** Keeps [token] once VK confirms it works. Returns the account name. */
    fun signIn(token: String): String {
        val t = token.trim()
        prefs.edit().putString("token", t).apply()
        val user = runCatching { call("users.get").optJSONArray("response").objects().first() }.getOrElse {
            prefs.edit().remove("token").apply()
            throw YtmException("VK не принял вход: ${it.message}")
        }
        val name = "${user.optString("first_name")} ${user.optString("last_name")}".trim()
        prefs.edit().putString("uid", user.optLong("id").toString()).putString("name", name).apply()
        _account.value = name
        return name
    }

    override fun logout() {
        prefs.edit().clear().apply()
        _account.value = null
    }

    private fun needLogin(): Nothing = throw NeedLogin(key, "Войди во ВКонтакте, чтобы слушать VK Музыку здесь")

    private fun call(method: String, params: Map<String, String> = emptyMap()): JSONObject {
        val t = token ?: needLogin()
        val form = FormBody.Builder().add("v", V).add("access_token", t).add("lang", "ru")
        params.forEach { (k, v) -> form.add(k, v) }
        val body = http.newCall(Request.Builder().url("https://api.vk.com/method/$method").header("User-Agent", UA).post(form.build()).build())
            .execute().use { it.body?.string().orEmpty() }
        val o = JSONObject(body)
        o.optJSONObject("error")?.let { e ->
            when (e.optInt("error_code")) {
                5 -> { logout(); needLogin() }
                201, 203 -> throw YtmException("VK закрыл доступ к этой музыке")
                else -> throw YtmException("VK: " + e.optString("error_msg"))
            }
        }
        return o
    }

    private fun response(method: String, params: Map<String, String> = emptyMap()): JSONObject =
        call(method, params).optJSONObject("response") ?: JSONObject()

    // --- Parsing ------------------------------------------------------------------------

    private fun track(o: JSONObject): YtTrack? {
        val owner = o.optLong("owner_id").takeIf { it != 0L } ?: return null
        val id = o.optLong("id").takeIf { it != 0L } ?: return null
        if (o.optInt("content_restricted") != 0 && o.optString("url").isBlank()) return null
        val key = o.optString("access_key").filter { it.isLetterOrDigit() }
        val ownerPart = if (owner < 0) "m${-owner}" else "$owner"
        val thumb = o.optJSONObject("album")?.optJSONObject("thumb")?.let { t ->
            t.optString("photo_600").ifBlank { t.optString("photo_300") }
        }?.takeIf { it.isNotBlank() }
        return YtTrack("vk.$ownerPart.$id" + (if (key.isNotEmpty()) ".$key" else ""),
            o.optString("title") + o.optString("subtitle").takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty(),
            o.optString("artist").ifBlank { "Неизвестный исполнитель" },
            o.optLong("duration").takeIf { it > 0 }?.times(1000), thumb)
    }

    private fun items(r: JSONObject) = r.optJSONArray("items").objects().mapNotNull { track(it)?.let(::tracksItem) }

    private fun playlist(o: JSONObject): YtmItem.Collection {
        val owner = o.optLong("owner_id")
        val photo = o.optJSONObject("photo")?.optString("photo_600")?.takeIf { it.isNotBlank() }
            ?: o.optJSONArray("thumbs").objects().firstOrNull()?.optString("photo_600")
        val key = o.optString("access_key")
        return YtmItem.Collection(o.optString("title"), count(o.optInt("count")), photo,
            BrowseTarget.Ext(this.key, "playlist", "${owner}_${o.optLong("id")}" + (if (key.isNotBlank()) "_$key" else "")))
    }

    // --- Pages --------------------------------------------------------------------------

    override fun page(target: BrowseTarget.Ext, continuation: String?): YtmPage = when (target.kind) {
        "home" -> home()
        "search" -> search(target.arg, continuation)
        "likes" -> mine(continuation)
        "playlists" -> playlists()
        "playlist" -> playlistPage(target.arg, continuation)
        "wave" -> wave(target.arg, continuation)
        else -> throw YtmException("Неизвестный раздел")
    }

    private fun home(): YtmPage {
        if (token == null) needLogin()
        val page = YtmPage()
        val errors = mutableListOf<Throwable>()
        runCatching { items(response("audio.getRecommendations", mapOf("count" to "50"))) }
            .onSuccess { if (it.isNotEmpty()) page.shelves += YtmShelf("Рекомендации", it, null) }.onFailure(errors::add)
        runCatching { items(response("audio.get", mapOf("owner_id" to (uid ?: ""), "count" to "30"))) }
            .onSuccess { if (it.isNotEmpty()) page.shelves += YtmShelf("Моя музыка", it, null, cards = true) }.onFailure(errors::add)
        runCatching {
            call("audio.getPopular", mapOf("count" to "50", "only_eng" to "0")).optJSONArray("response").objects()
                .mapNotNull { track(it)?.let(::tracksItem) }
        }.onSuccess { if (it.isNotEmpty()) page.shelves += YtmShelf("Популярное", it, null) }.onFailure(errors::add)
        if (page.shelves.isEmpty()) throw errors.firstOrNull() ?: YtmException("VK не вернул музыку")
        return page
    }

    private fun search(query: String, continuation: String?): YtmPage {
        val offset = continuation?.toIntOrNull() ?: 0
        val r = response("audio.search", mapOf("q" to query, "count" to "$PAGE", "offset" to "$offset", "auto_complete" to "1"))
        val list = items(r)
        val next = (offset + PAGE).takeIf { list.isNotEmpty() && it < r.optInt("count") }?.toString()
        val page = YtmPage(title = if (continuation == null) "«$query»" else "")
        if (continuation == null) runCatching {
            response("audio.searchPlaylists", mapOf("q" to query, "count" to "20")).optJSONArray("items").objects().map(::playlist)
        }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { page.shelves += YtmShelf("Плейлисты и альбомы", it, null, cards = true) }
        if (list.isEmpty() && page.shelves.isEmpty()) throw YtmException("Ничего не нашлось")
        page.shelves.add(0, YtmShelf("Треки", list, next))
        return page
    }

    private fun mine(continuation: String?): YtmPage {
        val offset = continuation?.toIntOrNull() ?: 0
        val r = response("audio.get", mapOf("owner_id" to (uid ?: needLogin()), "count" to "$PAGE", "offset" to "$offset"))
        val list = items(r)
        if (list.isEmpty() && offset == 0) throw YtmException("В «Моей музыке» пока пусто")
        val next = (offset + PAGE).takeIf { list.isNotEmpty() && it < r.optInt("count") }?.toString()
        return YtmPage(title = if (continuation == null) "Моя музыка · ${count(r.optInt("count"))}" else "",
            shelves = mutableListOf(YtmShelf("Треки", list, next)))
    }

    private fun playlists(): YtmPage {
        val lists = response("audio.getPlaylists", mapOf("owner_id" to (uid ?: needLogin()), "count" to "100"))
            .optJSONArray("items").objects().map(::playlist)
        val mine = YtmItem.Collection("Моя музыка", "Добавленные треки", null, BrowseTarget.Ext(key, "likes"))
        return YtmPage(title = "Плейлисты", shelves = mutableListOf(YtmShelf("Мои", listOf(mine) + lists, null)))
    }

    private fun playlistPage(arg: String, continuation: String?): YtmPage {
        val parts = arg.split('_')
        val offset = continuation?.toIntOrNull() ?: 0
        val params = mutableMapOf("owner_id" to parts[0], "album_id" to parts.getOrElse(1) { "" }, "playlist_id" to parts.getOrElse(1) { "" },
            "count" to "$PAGE", "offset" to "$offset")
        parts.getOrNull(2)?.let { params["access_key"] = it }
        val r = response("audio.get", params)
        val list = items(r)
        val next = (offset + PAGE).takeIf { list.isNotEmpty() && it < r.optInt("count") }?.toString()
        val title = if (continuation == null) runCatching {
            response("audio.getPlaylistById", mapOf("owner_id" to parts[0], "playlist_id" to parts.getOrElse(1) { "" })
                + (parts.getOrNull(2)?.let { mapOf("access_key" to it) } ?: emptyMap())).optString("title")
        }.getOrDefault("") else ""
        return YtmPage(title = title, shelves = mutableListOf(YtmShelf(count(r.optInt("count")), list, next)))
    }

    /** Recommendations as an endless queue; [seed] (owner.id) asks for ones like that track. */
    private fun wave(seed: String, continuation: String?): YtmPage {
        val offset = continuation?.toIntOrNull() ?: 0
        val params = mutableMapOf("count" to "30", "offset" to "$offset", "shuffle" to "1")
        if (seed.isNotBlank()) params["target_audio"] = seed.split('.').take(2).let { (o, i) -> "${o.replace("m", "-")}_$i" }
        val list = items(response("audio.getRecommendations", params))
        return YtmPage(title = "Моя волна", shelves = mutableListOf(YtmShelf("Моя волна", list, if (list.isEmpty()) null else "${offset + 30}")))
    }

    // --- Playback -----------------------------------------------------------------------

    override fun stream(id: String): Stream {
        val parts = id.split('.')
        val owner = parts[0].replace("m", "-")
        val audio = "${owner}_${parts.getOrElse(1) { "" }}" + (parts.getOrNull(2)?.let { "_$it" } ?: "")
        val item = call("audio.getById", mapOf("audios" to audio)).optJSONArray("response").objects().firstOrNull()
            ?: throw YtmException("VK не нашёл трек")
        val url = item.optString("url").takeIf { it.isNotBlank() } ?: throw YtmException("VK не отдаёт этот трек")
        return Stream(url, hls = url.contains(".m3u8"))
    }

    override fun describe(id: String): YtTrack? {
        val parts = id.split('.')
        val audio = "${parts[0].replace("m", "-")}_${parts.getOrElse(1) { "" }}" + (parts.getOrNull(2)?.let { "_$it" } ?: "")
        return call("audio.getById", mapOf("audios" to audio)).optJSONArray("response").objects().firstOrNull()?.let(::track)
    }

    override fun searchTracks(query: String): List<YtTrack> =
        response("audio.search", mapOf("q" to query, "count" to "10", "auto_complete" to "1"))
            .optJSONArray("items").objects().mapNotNull(::track)

    override fun like(id: String, liked: Boolean) {
        if (!liked) throw YtmException("Удалить трек из «Моей музыки» можно в самом VK")
        val parts = id.split('.')
        call("audio.add", mapOf("owner_id" to parts[0].replace("m", "-"), "audio_id" to parts.getOrElse(1) { "" }))
    }

    companion object {
        private const val V = "5.131"
        private const val PAGE = 100
        /** Kate Mobile: one of the clients VK still serves audio to. */
        private const val CLIENT_ID = "2685278"
        private const val CLIENT_SECRET = "lxhD8OD7dMsqtXIm5IUY"
        const val UA = "KateMobileAndroid/56 lite-460 (Android 4.4.2; SDK 19; x86; unknown Android SDK built for x86; en)"
        /** Sign-in through VK's own page, for when it asks to confirm there. */
        const val SIGN_IN = "https://oauth.vk.com/authorize?client_id=$CLIENT_ID&display=mobile&redirect_uri=https://oauth.vk.com/blank.html" +
            "&scope=audio,offline&response_type=token&v=$V"
    }
}
