package dev.primecd.library

import android.content.SharedPreferences
import dev.primecd.playback.NowPlaying
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Last.fm scrobbling with the user's own API account (last.fm/api/account/create):
 * "now playing" when a track starts, a scrobble once half of it (or 4 minutes) is heard.
 * Scrobbles made offline wait in a file and go out with the next one.
 */
class LastFm(private val http: OkHttpClient, private val prefs: SharedPreferences, private val queueFile: File) {
    data class Account(val user: String, val key: String, val secret: String, val session: String)

    private val _account = MutableStateFlow(load())
    val account: StateFlow<Account?> = _account
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", true))
    val enabled: StateFlow<Boolean> = _enabled
    private val lock = Mutex()

    private fun load(): Account? {
        val session = prefs.getString("session", null) ?: return null
        return Account(prefs.getString("user", "")!!, prefs.getString("key", "")!!, prefs.getString("secret", "")!!, session)
    }

    fun setEnabled(on: Boolean) { _enabled.value = on; prefs.edit().putBoolean("enabled", on).apply() }

    /** auth.getMobileSession: the password goes to Last.fm once and is not kept. */
    fun login(user: String, password: String, key: String, secret: String) {
        val o = call(mapOf("method" to "auth.getMobileSession", "username" to user, "password" to password, "api_key" to key), secret)
        val session = o.optJSONObject("session") ?: throw IllegalStateException("Last.fm не дал сессию")
        val name = session.optString("name", user)
        prefs.edit().putString("user", name).putString("key", key).putString("secret", secret)
            .putString("session", session.getString("key")).apply()
        _account.value = load()
    }

    fun logout() {
        prefs.edit().remove("session").remove("user").apply()
        _account.value = null
    }

    private fun call(params: Map<String, String>, secret: String): JSONObject {
        val sig = md5(params.toSortedMap().entries.joinToString("") { it.key + it.value } + secret)
        val body = FormBody.Builder().apply {
            params.forEach { (k, v) -> add(k, v) }
            add("api_sig", sig)
            add("format", "json")
        }.build()
        val text = http.newCall(Request.Builder().url("https://ws.audioscrobbler.com/2.0/").post(body).build()).execute()
            .use { it.body?.string().orEmpty() }
        val o = runCatching { JSONObject(text) }.getOrElse { throw IllegalStateException("Last.fm не ответил") }
        if (o.has("error")) throw IllegalStateException(o.optString("message", "ошибка ${o.optInt("error")}"))
        return o
    }

    private fun signed(a: Account, method: String, extra: Map<String, String>) =
        call(mapOf("method" to method, "api_key" to a.key, "sk" to a.session) + extra, a.secret)

    private data class Play(val artist: String, val track: String, val album: String, val durationS: Long, val ts: Long) {
        fun json() = JSONObject().put("a", artist).put("t", track).put("al", album).put("d", durationS).put("ts", ts)
    }

    private fun readQueue(): MutableList<Play> = runCatching {
        val arr = JSONArray(queueFile.readText())
        (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Play(it.getString("a"), it.getString("t"), it.optString("al"), it.optLong("d"), it.getLong("ts")) }
            .toMutableList()
    }.getOrDefault(mutableListOf())

    private fun writeQueue(list: List<Play>) {
        if (list.isEmpty()) queueFile.delete()
        else writeAtomically(queueFile, JSONArray(list.takeLast(2000).map { it.json() }).toString())
    }

    private suspend fun scrobble(play: Play) = lock.withLock {
        val a = _account.value ?: return@withLock
        val queue = readQueue().apply { add(play) }
        // Up to 50 per request, oldest first; what fails stays queued.
        while (queue.isNotEmpty()) {
            val batch = queue.take(50)
            val params = mutableMapOf<String, String>()
            batch.forEachIndexed { i, p ->
                params["artist[$i]"] = p.artist
                params["track[$i]"] = p.track
                params["timestamp[$i]"] = (p.ts / 1000).toString()
                if (p.album.isNotBlank()) params["album[$i]"] = p.album
                if (p.durationS > 0) params["duration[$i]"] = p.durationS.toString()
            }
            if (runCatching { signed(a, "track.scrobble", params) }.isFailure) break
            repeat(batch.size) { queue.removeAt(0) }
        }
        writeQueue(queue)
    }

    private fun nowPlaying(p: Play) {
        val a = _account.value ?: return
        runCatching {
            signed(a, "track.updateNowPlaying", buildMap {
                put("artist", p.artist); put("track", p.track)
                if (p.album.isNotBlank()) put("album", p.album)
                if (p.durationS > 0) put("duration", p.durationS.toString())
            })
        }
    }

    /** Follows the player: counts the time actually heard, so seeking past the middle doesn't count. */
    fun follow(scope: CoroutineScope, now: StateFlow<NowPlaying?>, playing: StateFlow<Boolean>, clean: (NowPlaying) -> Pair<String, String>) {
        var current: Play? = null
        var heardMs = 0L
        var since: Long? = null
        var durationMs = 0L
        fun finish() {
            val p = current ?: return
            since?.let { heardMs += System.currentTimeMillis() - it }
            since = null
            val enough = durationMs > 30_000 && heardMs >= minOf(durationMs / 2, 240_000)
            if (enough && _enabled.value && _account.value != null) scope.launch(Dispatchers.IO) { scrobble(p) }
            current = null
        }
        scope.launch {
            combine(now, playing) { n, p -> n to p }.collect { (n, isPlaying) ->
                val id = n?.mediaId
                if (id != lastId) {
                    finish()
                    lastId = id
                    if (n != null && !n.isRadio && n.title.isNotBlank()) {
                        val (title, artist) = clean(n)
                        durationMs = n.durationMs
                        heardMs = 0
                        current = Play(artist, title, n.album, n.durationMs / 1000, System.currentTimeMillis())
                        if (_enabled.value && artist.isNotBlank()) current?.let { p -> scope.launch(Dispatchers.IO) { nowPlaying(p) } }
                    }
                }
                if (current != null) {
                    if (n != null && n.durationMs > 0) durationMs = n.durationMs
                    if (isPlaying && since == null) since = System.currentTimeMillis()
                    if (!isPlaying && since != null) { heardMs += System.currentTimeMillis() - since!!; since = null }
                }
            }
        }
    }

    private var lastId: String? = null

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
