package dev.primecd.ytm

import android.content.SharedPreferences
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Browser cookies for music.youtube.com:
 * InnerTube accepts them when every request is signed with a SAPISIDHASH.
 */
class CookieJar(val cookies: Map<String, String>, val authUser: Int = 0) {

    val usable get() = sapisid != null

    private val sapisid get() = listOf("SAPISID", "__Secure-3PAPISID").firstNotNullOfOrNull { cookies[it]?.takeIf(String::isNotEmpty) }

    /** `Cookie`, `Authorization` and `X-Goog-AuthUser` for a request made now. */
    fun headers(nowSecs: Long = System.currentTimeMillis() / 1000): Map<String, String>? {
        val sid = sapisid ?: return null
        return mapOf(
            "Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value}" },
            "Authorization" to sapisidHash(sid, nowSecs),
            "X-Goog-AuthUser" to authUser.toString(),
            "X-Origin" to InnerTube.ORIGIN,
        )
    }

    fun toJson(): JSONObject = JSONObject().put("auth_user", authUser).put("cookies", JSONObject(cookies))

    companion object {
        private val DOMAINS = setOf("youtube.com", "music.youtube.com", "www.youtube.com", "google.com", "accounts.google.com")

        fun sapisidHash(sid: String, nowSecs: Long): String {
            val digest = MessageDigest.getInstance("SHA-1").digest("$nowSecs $sid ${InnerTube.ORIGIN}".toByteArray())
            return "SAPISIDHASH ${nowSecs}_" + digest.joinToString("") { "%02x".format(it) }
        }

        private fun validName(name: String) = name.isNotEmpty() && name.all { it.isLetterOrDigit() && it.code < 128 || it in "!#$%&'*+-.^_|~" }
        private fun validValue(value: String) = value.all { it.code in 0x21..0x7e && it !in ";,\\\"" }

        /** From a `Cookie:` header value, as WebView's CookieManager returns it. */
        fun fromHeader(header: String, authUser: Int = 0): CookieJar = CookieJar(
            header.split(';').mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) null else part.substring(0, eq).trim() to part.substring(eq + 1).trim()
            }.filter { validName(it.first) && validValue(it.second) }.toMap(),
            authUser,
        )

        private val PATHS = listOf("/youtubei", "/watch", "/playlist", "/s/player", "/api", "/signin")
        private fun allowedPath(path: String) = path == "/" || PATHS.any { path == it || path.startsWith("$it/") }

        /**
         * From a Netscape `cookies.txt`, keeping what a browser would send to
         * music.youtube.com/youtubei: live, secure, matching domain and path (`CookieJar::parse` + `matches`).
         */
        fun fromNetscape(text: String, authUser: Int = 0, nowSecs: Long = System.currentTimeMillis() / 1000): CookieJar {
            val host = "music.youtube.com"
            val path = "/youtubei/v1/browse"
            val rows = mutableListOf<Triple<String, String, String>>() // cookie path, name, value
            for (raw in text.removePrefix("\uFEFF").lines()) {
                val line = raw.removePrefix("#HttpOnly_")
                if (line.isBlank() || line.startsWith("#")) continue
                val f = line.split('\t')
                if (f.size < 7) continue
                val subdomains = f[0].startsWith(".") || f[1] == "TRUE"
                val domain = f[0].trimStart('.')
                val cookiePath = f[2]
                val secure = f[3] == "TRUE"
                val expires = f[4].toLongOrNull() ?: continue
                val name = f[5]
                val value = f[6].trim()
                val domainOk = domain in DOMAINS && (host == domain || (subdomains && host.endsWith(".$domain")))
                val pathOk = allowedPath(cookiePath) && (path == cookiePath ||
                    (path.startsWith(cookiePath) && (cookiePath.endsWith("/") || path[cookiePath.length] == '/')))
                if (!secure || !domainOk || !pathOk || (expires != 0L && expires <= nowSecs)) continue
                if (validName(name) && validValue(value)) rows += Triple(cookiePath, name, value)
            }
            val out = linkedMapOf<String, String>()
            rows.sortedByDescending { it.first.length }.forEach { (_, name, value) -> out.putIfAbsent(name, value) }
            return CookieJar(out, authUser)
        }

        fun fromJson(o: JSONObject): CookieJar {
            val c = o.getJSONObject("cookies")
            return CookieJar(c.keys().asSequence().associateWith { c.getString(it) }, o.optInt("auth_user"))
        }
    }
}

data class OAuthCredentials(val clientId: String, val clientSecret: String)

data class OAuthTokens(val accessToken: String, val refreshToken: String?, val scope: String, val expiresAtSecs: Long) {
    val writable get() = scope.split(' ').contains(OAuthClient.WRITE_SCOPE)
    val readable get() = writable || scope.split(' ').contains(OAuthClient.READ_SCOPE)
}

sealed class Session {
    abstract val name: String
    data object Guest : Session() { override val name = "Гость" }
    data class Cookies(val jar: CookieJar, override val name: String) : Session()
    data class OAuth(val credentials: OAuthCredentials, val tokens: OAuthTokens, override val name: String) : Session()

    val signedIn get() = this !is Guest
    val writable get() = this is Cookies || (this is OAuth && tokens.writable)
}

/** Keeps the session in the app's private preferences. */
class AccountStore(private val prefs: SharedPreferences) {
    private val _session = MutableStateFlow(load())
    val session: StateFlow<Session> = _session

    fun set(session: Session) {
        _session.value = session
        val json = when (session) {
            Session.Guest -> null
            is Session.Cookies -> JSONObject().put("kind", "cookies").put("name", session.name).put("jar", session.jar.toJson())
            is Session.OAuth -> JSONObject().put("kind", "oauth").put("name", session.name)
                .put("client_id", session.credentials.clientId).put("client_secret", session.credentials.clientSecret)
                .put("access", session.tokens.accessToken).put("refresh", session.tokens.refreshToken)
                .put("scope", session.tokens.scope).put("expires", session.tokens.expiresAtSecs)
        }
        prefs.edit().putString("session", json?.toString()).apply()
    }

    /** Swaps refreshed OAuth tokens in without touching anything else. */
    fun updateTokens(tokens: OAuthTokens) {
        val s = _session.value as? Session.OAuth ?: return
        set(s.copy(tokens = tokens))
    }

    private fun load(): Session = runCatching {
        val o = JSONObject(prefs.getString("session", null) ?: return Session.Guest)
        when (o.getString("kind")) {
            "cookies" -> Session.Cookies(CookieJar.fromJson(o.getJSONObject("jar")), o.optString("name"))
            "oauth" -> Session.OAuth(
                OAuthCredentials(o.getString("client_id"), o.getString("client_secret")),
                OAuthTokens(o.getString("access"), o.optString("refresh").takeIf { it.isNotEmpty() && it != "null" },
                    o.optString("scope"), o.optLong("expires")),
                o.optString("name"),
            )
            else -> Session.Guest
        }
    }.getOrDefault(Session.Guest)
}

/** OAuth: the device-code flow ("войти по коду") and token refresh. */
class OAuthClient(baseClient: OkHttpClient) {
    private val client = baseClient.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()

    data class DeviceCode(val verificationUrl: String, val userCode: String, val deviceCode: String, val expiresIn: Long, val interval: Long)

    private fun post(endpoint: String, values: Map<String, String>): JSONObject {
        val form = FormBody.Builder().apply { values.forEach { (k, v) -> add(k, v) } }.build()
        val body = try {
            client.newCall(Request.Builder().url("https://oauth2.googleapis.com$endpoint").post(form).build())
                .execute().use { it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw YtmException("Сервис входа Google недоступен")
        }
        return runCatching { JSONObject(body) }.getOrElse { throw YtmException("Некорректный ответ Google. Проверь настройки OAuth-клиента") }
    }

    fun deviceCode(credentials: OAuthCredentials, write: Boolean): DeviceCode {
        val o = post("/device/code", mapOf("client_id" to credentials.clientId, "scope" to if (write) WRITE_SCOPE else READ_SCOPE))
        o.optString("error").takeIf { it.isNotEmpty() }?.let { throw YtmException("Google отклонил OAuth-клиент: $it") }
        val url = o.optString("verification_url").ifEmpty { o.optString("verification_uri") }
        val host = runCatching { Uri.parse(url) }.getOrNull()
        if (host?.scheme != "https" || host.host !in setOf("www.google.com", "google.com", "accounts.google.com")) {
            throw YtmException("Google вернул неизвестный адрес входа")
        }
        val code = o.optString("user_code")
        if (code.isEmpty() || code.length > 32 || !code.all { it.isLetterOrDigit() || it == '-' }) throw YtmException("Google вернул некорректный код входа")
        return DeviceCode(url, code, o.getString("device_code"), o.optLong("expires_in", 1800).coerceAtMost(3600), o.optLong("interval", 5).coerceAtLeast(1))
    }

    /** Polls until the user confirms the code; blocking, run off the main thread. */
    fun await(credentials: OAuthCredentials, code: DeviceCode, cancelled: () -> Boolean): OAuthTokens {
        val deadline = System.currentTimeMillis() + code.expiresIn * 1000
        var interval = code.interval * 1000
        while (true) {
            val next = System.currentTimeMillis() + interval
            while (System.currentTimeMillis() < next) {
                if (cancelled()) throw YtmException("Вход отменён")
                if (System.currentTimeMillis() >= deadline) throw YtmException("Срок действия кода истёк")
                Thread.sleep(100)
            }
            val reply = post("/token", mapOf(
                "client_id" to credentials.clientId, "client_secret" to credentials.clientSecret,
                "device_code" to code.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            ))
            if (cancelled()) throw YtmException("Вход отменён")
            when (reply.optString("error")) {
                "authorization_pending" -> {}
                "slow_down" -> interval += 5000
                "access_denied" -> throw YtmException("В доступе к аккаунту отказано")
                "expired_token" -> throw YtmException("Срок действия кода истёк")
                "" -> return tokens(reply, null)
                else -> throw YtmException("Google отклонил вход. Проверь OAuth-клиент")
            }
        }
    }

    fun refresh(credentials: OAuthCredentials, old: OAuthTokens): OAuthTokens {
        val refresh = old.refreshToken ?: throw YtmException("Войди по коду снова")
        val reply = post("/token", mapOf(
            "client_id" to credentials.clientId, "client_secret" to credentials.clientSecret,
            "refresh_token" to refresh, "grant_type" to "refresh_token",
        ))
        if (reply.optString("error").isNotEmpty()) throw YtmException("Не удалось обновить токен. Войди по коду снова")
        return tokens(reply, old)
    }

    private fun tokens(o: JSONObject, old: OAuthTokens?): OAuthTokens {
        val access = o.optString("access_token").takeIf { it.isNotEmpty() } ?: throw YtmException("Google не выдал токен YouTube")
        val t = OAuthTokens(
            accessToken = access,
            refreshToken = o.optString("refresh_token").takeIf { it.isNotEmpty() } ?: old?.refreshToken,
            scope = o.optString("scope").ifEmpty { old?.scope ?: "" },
            expiresAtSecs = System.currentTimeMillis() / 1000 + o.optLong("expires_in", 3600),
        )
        if (!t.readable) throw YtmException("Google не выдал разрешение YouTube")
        return t
    }

    companion object {
        const val WRITE_SCOPE = "https://www.googleapis.com/auth/youtube"
        const val READ_SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
    }
}

/** Data API: playlists, likes and edits through the YouTube Data API v3. */
class DataApi(baseClient: OkHttpClient, private val oauth: OAuthClient, private val store: AccountStore) {
    private val client = baseClient.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()

    private fun session() = store.session.value as? Session.OAuth ?: throw YtmException.denied()

    @Synchronized
    private fun access(afterUnauthorized: String?): OAuthTokens {
        val s = session()
        val stale = afterUnauthorized?.let { s.tokens.accessToken == it } ?: (s.tokens.expiresAtSecs <= System.currentTimeMillis() / 1000 + 30)
        if (!stale) return s.tokens
        val fresh = oauth.refresh(s.credentials, s.tokens)
        store.updateTokens(fresh)
        return fresh
    }

    private fun call(method: String, endpoint: String, query: Map<String, String>, body: JSONObject? = null): JSONObject? {
        val url = Uri.parse("https://www.googleapis.com/youtube/v3/$endpoint").buildUpon()
            .apply { query.forEach { (k, v) -> appendQueryParameter(k, v) } }.build().toString()
        fun send(tokens: OAuthTokens): okhttp3.Response {
            if (method != "GET" && !tokens.writable) throw YtmException("Вход только для чтения: войди по коду с правом изменений")
            val payload = body?.toString()?.toRequestBody("application/json".toMediaType())
                ?: if (method == "GET" || method == "DELETE") null else ByteArray(0).toRequestBody()
            return client.newCall(Request.Builder().url(url).header("Authorization", "Bearer ${tokens.accessToken}")
                .method(method, payload).build()).execute()
        }
        try {
            var tokens = access(null)
            var response = send(tokens)
            if (response.code == 401) {
                response.close()
                tokens = access(tokens.accessToken)
                response = send(tokens)
            }
            response.use {
                if (it.code in 400..499) throw YtmException.denied()
                if (!it.isSuccessful) throw YtmException("Сервис YouTube не ответил")
                val text = it.body?.string().orEmpty()
                return if (text.isBlank()) null else JSONObject(text)
            }
        } catch (e: IOException) {
            throw YtmException("Сервис YouTube не ответил")
        }
    }

    fun account(): String = call("GET", "channels", mapOf("part" to "snippet", "mine" to "true"))
        ?.ptr("/items/0/snippet/title") as? String ?: throw YtmException.denied()

    fun page(target: BrowseTarget, token: String?): YtmPage {
        val query = linkedMapOf("part" to "snippet", "maxResults" to "50")
        val (endpoint, title) = when (target) {
            BrowseTarget.Library -> { query["mine"] = "true"; "playlists" to "Плейлисты YouTube · Data API" }
            BrowseTarget.Likes -> { query["myRating"] = "like"; "videos" to "Лайки YouTube · Data API" }
            is BrowseTarget.DataPlaylist -> { query["playlistId"] = target.id; "playlistItems" to "Плейлист YouTube · Data API" }
            else -> throw YtmException.denied()
        }
        token?.let { query["pageToken"] = it }
        val root = call("GET", endpoint, query) ?: throw YtmException.schema()
        val rows = root.optJSONArray("items") ?: throw YtmException.schema()
        val items = (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val id = row.opt("id") as? String ?: return@mapNotNull null
            val snippet = row.optJSONObject("snippet") ?: return@mapNotNull null
            val name = snippet.opt("title") as? String ?: return@mapNotNull null
            val thumb = snippet.ptr("/thumbnails/medium/url") as? String
            if (endpoint == "playlists") {
                return@mapNotNull if (validId(id)) YtmItem.Collection(name, "YouTube · Data API", thumb, BrowseTarget.DataPlaylist(id), editable = true) else null
            }
            val video = (if (endpoint == "playlistItems") snippet.ptr("/resourceId/videoId") else id) as? String
            if (video == null || !validVideoId(video)) return@mapNotNull null
            val artist = (snippet.opt("videoOwnerChannelTitle") ?: snippet.opt("channelTitle")) as? String ?: "YouTube"
            val item = track(video, name, artist.removeSuffix(" - Topic"), null, thumb, null)
            if (endpoint == "playlistItems") item.copy(occurrence = Occurrence.Data(id)) else item
        }
        return YtmPage(title, mutableListOf(YtmShelf(title, items, root.optString("nextPageToken").takeIf { it.isNotEmpty() })))
    }

    fun mutate(action: Mutation) {
        when (action) {
            is Mutation.Create -> call("POST", "playlists", mapOf("part" to "snippet,status"), JSONObject()
                .put("snippet", JSONObject().put("title", action.title)).put("status", JSONObject().put("privacyStatus", "private")))
            is Mutation.Add -> {
                val playlist = action.playlist as? BrowseTarget.DataPlaylist ?: throw YtmException.denied()
                call("POST", "playlistItems", mapOf("part" to "snippet"), JSONObject().put("snippet", JSONObject()
                    .put("playlistId", playlist.id)
                    .put("resourceId", JSONObject().put("kind", "youtube#video").put("videoId", action.videoId))))
            }
            is Mutation.Remove -> {
                val occurrence = action.occurrence as? Occurrence.Data ?: throw YtmException.denied()
                call("DELETE", "playlistItems", mapOf("id" to occurrence.key))
            }
            is Mutation.Rate -> call("POST", "videos/rate", mapOf("id" to action.videoId, "rating" to if (action.liked) "like" else "none"))
        }
    }
}
