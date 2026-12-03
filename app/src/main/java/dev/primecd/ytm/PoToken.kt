package dev.primecd.ytm

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * What a browser on youtube.com has and this app needs to stream like one:
 *  - proof-of-origin tokens: BotGuard's challenge from the youtube.com page runs in a hidden
 *    WebView (with the page's `ytcfg`), its answer becomes an integrity token, and that mints a
 *    PO token per video. googlevideo streams more than the first MiB only with one.
 *  - the page's visitor id, which the tokens belong to;
 *  - the `n` parameter of streaming URLs, transformed by the current player's base.js. The
 *    transform is found and run by yt-dlp's EJS solver (assets/ejs) in a second WebView.
 */
class YouTubeWeb(private val context: Context, private val http: OkHttpClient) {
    private val lock = Mutex()
    private var bot: WebSession? = null
    private var botExpiresAtMs = 0L
    private var solver: WebSession? = null
    private var player: PlayerJs? = null
    private val nCache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
    }

    /** The page's visitor id; the PO tokens are valid only together with it. */
    @Volatile var visitorData: String? = null
        private set

    data class PlayerJs(val hash: String, val signatureTimestamp: Int, val code: String)

    /** A PO token for [identifier] (a video id for streams), running BotGuard first when needed. */
    suspend fun poToken(identifier: String): String = lock.withLock {
        withTimeout(60_000) {
            if (bot == null || System.currentTimeMillis() > botExpiresAtMs) attest()
            val out = JSONObject(bot!!.call("mint", JSONArray().put(JSONArray(listOf(identifier)))))
            out.getString(identifier)
        }
    }

    /** Forgets the attestation: the next token comes from a fresh BotGuard run. */
    suspend fun reattest() = lock.withLock { botExpiresAtMs = 0 }

    /** The current player: its signature timestamp must go with the `n` it transforms. */
    suspend fun player(): PlayerJs = lock.withLock { loadPlayer() }

    suspend fun solveN(n: String): String = lock.withLock {
        synchronized(nCache) { nCache[n] }?.let { return@withLock it }
        withTimeout(30_000) {
            val js = loadPlayer()
            val s = solver ?: WebSession.open(context).also {
                val lib = context.assets.open("ejs/yt.solver.lib.min.js").bufferedReader().readText()
                val core = context.assets.open("ejs/yt.solver.core.js").bufferedReader().readText()
                // In a page, the solver's `globalThis.location = ...` would navigate away; a worker
                // can shadow `location` with a plain property, as in the engines EJS targets.
                it.call("startSolver", JSONArray().put("$lib\nvar meriyah = lib.meriyah, astring = lib.astring;\n$core"))
                solver = it
            }
            if (s.tag != js.hash) {
                s.call("setPlayer", JSONArray().put(js.code))
                s.tag = js.hash
            }
            val solved = s.call("solveN", JSONArray().put(n))
            synchronized(nCache) { nCache[n] = solved }
            solved
        }
    }

    /** Replaces `n=` in a googlevideo URL with its transformed value. */
    suspend fun decipherUrl(url: String): String {
        val match = Regex("""([?&])n=([^&]+)""").find(url) ?: return url
        val n = android.net.Uri.decode(match.groupValues[2])
        val solved = solveN(n)
        return url.replaceRange(match.range, match.groupValues[1] + "n=" + android.net.Uri.encode(solved))
    }

    private suspend fun loadPlayer(): PlayerJs {
        player?.let { return it }
        val js = withContext(Dispatchers.IO) {
            val iframe = get("https://www.youtube.com/iframe_api")
            val hash = Regex("""player\\?/([0-9a-f]{8})\\?/""").find(iframe)?.groupValues?.get(1)
                ?: throw YtmException("Не найдена версия плеера YouTube")
            // The es6 build runs under the solver in every engine it was tried with.
            val code = get("https://www.youtube.com/s/player/$hash/player_es6.vflset/en_US/base.js")
            val sts = Regex("""signatureTimestamp:(\d+)""").find(code)?.groupValues?.get(1)?.toInt()
                ?: throw YtmException("В плеере YouTube нет signatureTimestamp")
            PlayerJs(hash, sts, code)
        }
        player = js
        return js
    }

    /** Drops the cached player so the next stream picks up a new one. */
    fun forgetPlayer() {
        player = null
        synchronized(nCache) { nCache.clear() }
    }

    private suspend fun attest() {
        withContext(Dispatchers.Main) { bot?.close() }
        bot = null
        val page = withContext(Dispatchers.IO) { loadPage() } ?: throw YtmException("youtube.com не отдал страницу для аттестации")
        val challenge = page.challenge ?: withContext(Dispatchers.IO) { createChallenge() }
        val session = WebSession.open(context)
        session.call("setConfig", JSONArray().put(page.ytcfg))
        val interpreter = challenge.interpreter ?: withContext(Dispatchers.IO) { get(challenge.interpreterUrl!!) }
        val response = session.call("runBotGuard", JSONArray().put(interpreter).put(challenge.program).put(challenge.globalName))
        val (token, ttl) = withContext(Dispatchers.IO) { generateIntegrityToken(response) }
        session.call("makeMinter", JSONArray().put(token))
        bot = session
        visitorData = page.visitorData
        // Renew a little early; YouTube states the token's lifetime.
        botExpiresAtMs = System.currentTimeMillis() + (ttl * 1000 * 0.8).toLong()
    }

    private fun get(url: String): String = http.newCall(
        Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept-Language", "en-US,en;q=0.7").build()
    ).execute().use {
        if (!it.isSuccessful) throw YtmException("YouTube ответил ${it.code}")
        it.body?.string().orEmpty()
    }

    private data class Challenge(val interpreter: String?, val interpreterUrl: String?, val program: String, val globalName: String)

    private data class Page(val ytcfg: String, val visitorData: String?, val challenge: Challenge?)

    /** youtube.com's own attestation challenge (`window.ytAtN`) and config (`ytcfg`). */
    private fun loadPage(): Page? = runCatching {
        val html = get("https://www.youtube.com/")
        val cfgStart = html.indexOf("ytcfg.set({")
        if (cfgStart < 0) return null
        val cfg = balancedObject(html, cfgStart + "ytcfg.set(".length) ?: return null
        val visitor = JSONObject(cfg).optString("VISITOR_DATA").takeIf { it.isNotEmpty() }
        val atn = Regex("""window\.ytAtN\(\s*\{\s*'R'\s*:\s*'((?:[^'\\]|\\.)*)'""").find(html)
        val challenge = atn?.let {
            val r = JSONObject(unescapeJs(it.groupValues[1]))
            val bg = r.optJSONObject("bgChallenge") ?: return@let null
            val url = bg.optJSONObject("interpreterUrl")?.optString("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue")
                ?.let { u -> if (u.startsWith("//")) "https:$u" else u }
            Challenge(null, url, bg.getString("program"), bg.getString("globalName"))
        }
        Page(cfg, visitor, challenge)
    }.getOrNull()

    private fun post(endpoint: String, body: String): String {
        val request = Request.Builder().url("https://www.youtube.com/api/jnn/v1/$endpoint")
            .header("Content-Type", "application/json+protobuf")
            .header("x-goog-api-key", API_KEY)
            .header("x-user-agent", "grpc-web-javascript/0.1")
            .header("User-Agent", USER_AGENT)
            .post(body.toRequestBody("application/json+protobuf".toMediaType()))
            .build()
        http.newCall(request).execute().use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw YtmException("BotGuard $endpoint: HTTP ${it.code}")
            return text
        }
    }

    /** Fallback challenge source when the page has none. */
    private fun createChallenge(): Challenge {
        val raw = JSONArray(post("Create", JSONArray().put(REQUEST_KEY).toString()))
        // The answer is sometimes scrambled: base64 whose bytes are shifted by 97.
        val data = if (raw.length() > 1 && raw.opt(1) is String) {
            val bytes = Base64.decode(raw.getString(1), Base64.DEFAULT)
            JSONArray(String(ByteArray(bytes.size) { (bytes[it] + 97).toByte() }, Charsets.UTF_8))
        } else raw.getJSONArray(0)
        fun firstString(index: Int) = (data.opt(index) as? JSONArray)?.let { arr ->
            (0 until arr.length()).map { arr.opt(it) }.firstOrNull { it is String } as String?
        }
        val script = firstString(1)
        val url = firstString(2)?.let { if (it.startsWith("//")) "https:$it" else it }
        if (script == null && url == null) throw YtmException("BotGuard не прислал интерпретатор")
        return Challenge(script, url, data.getString(4), data.getString(5))
    }

    /** Returns the integrity token and its lifetime in seconds. */
    private fun generateIntegrityToken(botguardResponse: String): Pair<String, Long> {
        val reply = JSONArray(post("GenerateIT", JSONArray().put(REQUEST_KEY).put(botguardResponse).toString()))
        val token = reply.optString(0).takeIf { it.isNotEmpty() } ?: throw YtmException("BotGuard не выдал integrity-токен")
        return token to reply.optLong(1, 3600).coerceAtLeast(300)
    }

    /** The `{...}` starting at [start], respecting strings. */
    private fun balancedObject(s: String, start: Int): String? {
        var depth = 0
        var inString = false
        var quote = ' '
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (inString) {
                if (c == '\\') i++ else if (c == quote) inString = false
            } else when (c) {
                '"', '\'' -> { inString = true; quote = c }
                '{' -> depth++
                '}' -> if (--depth == 0) return s.substring(start, i + 1)
            }
            i++
        }
        return null
    }

    /** Decodes a single-quoted JS string body: hex and unicode escapes and simple ones. */
    private fun unescapeJs(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { append(c); i++; continue }
            when (val e = s[i + 1]) {
                'x' -> { append(s.substring(i + 2, i + 4).toInt(16).toChar()); i += 4 }
                'u' -> { append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 }
                'n' -> { append('\n'); i += 2 }
                't' -> { append('\t'); i += 2 }
                'r' -> { append('\r'); i += 2 }
                else -> { append(e); i += 2 }
            }
        }
    }

    /** A blank page with youtube.com as its origin; calls go through a JS bridge. */
    private class WebSession private constructor(private val web: WebView) {
        private val pending = ConcurrentHashMap<Int, CompletableDeferred<String>>()
        private val ids = AtomicInteger()
        var tag: String? = null

        inner class Bridge {
            @JavascriptInterface fun onResult(id: Int, value: String) { pending.remove(id)?.complete(value) }
            @JavascriptInterface fun onError(id: Int, message: String) {
                pending.remove(id)?.completeExceptionally(YtmException("YouTube JS: ${message.take(300)}"))
            }
        }

        suspend fun call(function: String, args: JSONArray): String {
            val id = ids.incrementAndGet()
            val result = CompletableDeferred<String>()
            pending[id] = result
            val list = (0 until args.length()).joinToString(",") { i ->
                when (val v = args.get(i)) {
                    is String -> JSONObject.quote(v)
                    else -> v.toString()
                }
            }
            withContext(Dispatchers.Main) { web.evaluateJavascript("$function($id,$list)", null) }
            return result.await()
        }

        suspend fun eval(code: String) {
            val done = CompletableDeferred<Unit>()
            withContext(Dispatchers.Main) { web.evaluateJavascript("$code\n;0") { done.complete(Unit) } }
            done.await()
        }

        fun close() {
            web.stopLoading()
            web.destroy()
        }

        companion object {
            @SuppressLint("SetJavaScriptEnabled")
            suspend fun open(context: Context): WebSession = withContext(Dispatchers.Main) {
                val web = WebView(context.applicationContext)
                web.settings.javaScriptEnabled = true
                web.settings.userAgentString = USER_AGENT
                val session = WebSession(web)
                web.addJavascriptInterface(session.Bridge(), "Bridge")
                val loaded = CompletableDeferred<Unit>()
                web.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { loaded.complete(Unit) }
                }
                web.loadDataWithBaseURL("https://www.youtube.com/", PAGE, "text/html", "utf-8", null)
                loaded.await()
                session
            }
        }
    }

    companion object {
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val CLIENT_VERSION = "2.20261201.00.00"

        /** BotGuard runs like `bgutils-js`; the solver call matches yt-dlp's EJS interface. */
        private val PAGE = """
<!DOCTYPE html><html><head><script>
function u8ToBase64(u8) {
  let s = ''; for (let i = 0; i < u8.length; i++) s += String.fromCharCode(u8[i]);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_');
}
function base64ToU8(b64) {
  const s = atob(b64.replace(/-/g, '+').replace(/_/g, '/').replace(/\./g, '='));
  const u8 = new Uint8Array(s.length); for (let i = 0; i < s.length; i++) u8[i] = s.charCodeAt(i);
  return u8;
}
function fail(id, e) { Bridge.onError(id, String((e && (e.stack || e.message)) || e)); }
function setConfig(id, cfg) {
  try { window.yt = window.yt || {}; window.yt.config_ = JSON.parse(cfg); Bridge.onResult(id, 'ok'); } catch (e) { fail(id, e); }
}
async function runBotGuard(id, interpreter, program, globalName) {
  try {
    new Function(interpreter)();
    const vm = window[globalName];
    if (!vm || !vm.a) throw new Error('VM ' + globalName + ' не найдена');
    let asyncSnapshot = null;
    vm.a(program, (snapshot) => { asyncSnapshot = snapshot; }, true, undefined, () => {}, [[], []]);
    for (let i = 0; i < 250 && !asyncSnapshot; i++) await new Promise(r => setTimeout(r, 20));
    if (!asyncSnapshot) throw new Error('BotGuard не отдал snapshot');
    window.webPoSignalOutput = [];
    const response = await new Promise(resolve =>
      asyncSnapshot(resolve, [undefined, undefined, window.webPoSignalOutput, undefined]));
    Bridge.onResult(id, response);
  } catch (e) { fail(id, e); }
}
async function makeMinter(id, integrityToken) {
  try {
    const getMinter = window.webPoSignalOutput && window.webPoSignalOutput[0];
    if (!getMinter) throw new Error('нет webPoSignalOutput');
    window.__minter = await getMinter(base64ToU8(integrityToken));
    Bridge.onResult(id, 'ok');
  } catch (e) { fail(id, e); }
}
async function mint(id, identifiers) {
  try {
    const out = {};
    for (const identifier of identifiers) {
      const token = await window.__minter(new TextEncoder().encode(identifier));
      if (!(token instanceof Uint8Array)) throw new Error('минтер вернул не байты');
      out[identifier] = u8ToBase64(token);
    }
    Bridge.onResult(id, JSON.stringify(out));
  } catch (e) { fail(id, e); }
}
const WORKER_PRELUDE = "try { Object.defineProperty(self, 'location', { value: undefined, writable: true, configurable: true }); } catch (e) {}\n";
const WORKER_MAIN = `
let player = null;
onmessage = (e) => {
  const m = e.data;
  if (m.player !== undefined) { player = m.player; postMessage({ id: m.id, ok: 'ok' }); return; }
  try {
    const out = jsc({ type: 'player', player, output_preprocessed: false, requests: [{ type: 'n', challenges: [m.n] }] });
    const r = out.responses[0];
    if (r.type !== 'result') throw new Error(r.error || 'solver error');
    postMessage({ id: m.id, ok: r.data[m.n] });
  } catch (err) { postMessage({ id: m.id, err: String((err && (err.stack || err.message)) || err) }); }
};`;
let solverWorker = null;
function startSolver(id, code) {
  try {
    const blob = new Blob([WORKER_PRELUDE, code, WORKER_MAIN], { type: 'text/javascript' });
    solverWorker = new Worker(URL.createObjectURL(blob));
    solverWorker.onmessage = (e) => { const m = e.data; if (m.err !== undefined) Bridge.onError(m.id, m.err); else Bridge.onResult(m.id, m.ok); };
    solverWorker.onerror = (e) => Bridge.onError(id, 'worker: ' + (e.message || e));
    Bridge.onResult(id, 'ok');
  } catch (e) { fail(id, e); }
}
function setPlayer(id, code) { solverWorker.postMessage({ id, player: code }); }
function solveN(id, n) { solverWorker.postMessage({ id, n }); }
</script></head><body></body></html>
""".trimIndent()
    }
}
