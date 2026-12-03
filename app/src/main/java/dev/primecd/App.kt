package dev.primecd

import android.app.Application
import android.content.Context
import dev.primecd.lyrics.LyricsRepository
import dev.primecd.playback.PlayerHub
import dev.primecd.radio.RadioCatalog
import dev.primecd.ytm.AccountStore
import dev.primecd.ytm.Catalog
import dev.primecd.ytm.DataApi
import dev.primecd.ytm.InnerTube
import dev.primecd.ytm.OAuthClient
import dev.primecd.ytm.Session
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class App : Application() {
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }
    val accounts by lazy { AccountStore(getSharedPreferences("account", MODE_PRIVATE)) }
    val oauth by lazy { OAuthClient(http) }
    val innerTube by lazy { InnerTube(http) { (accounts.session.value as? Session.Cookies)?.jar } }
    val dataApi by lazy { DataApi(http, oauth, accounts) }
    val history by lazy { dev.primecd.library.History(java.io.File(filesDir, "history.json")) }
    val playlists by lazy { dev.primecd.library.PlaylistStore(java.io.File(filesDir, "playlists.json")) }
    val playLog by lazy { dev.primecd.library.PlayLog(java.io.File(filesDir, "playlog.tsv")) }
    val dislikes by lazy { dev.primecd.library.Dislikes(getSharedPreferences("dislikes", MODE_PRIVATE)) }
    val searchHistory by lazy { dev.primecd.library.SearchHistory(getSharedPreferences("search", MODE_PRIVATE)) }
    /** Links shared into the app or opened with it, waiting for the screens to take them. */
    val links = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** A YouTube Music tab section to switch to (e.g. "Мои" while a shared playlist imports). */
    val pendingSection = kotlinx.coroutines.flow.MutableStateFlow<dev.primecd.ytm.BrowseTarget?>(null)
    val recommender by lazy { dev.primecd.library.Recommender(innerTube, history, dislikes) }
    val importer by lazy { dev.primecd.library.Importer(this, http) }
    val yandex by lazy { dev.primecd.sources.YandexMusic(http, getSharedPreferences("yandex", MODE_PRIVATE)) }
    val vk by lazy { dev.primecd.sources.VkMusic(http, getSharedPreferences("vk", MODE_PRIVATE)) }
    /** Яндекс or VK by key ("ym", "vk"); null for YouTube. */
    fun source(key: String?): dev.primecd.sources.MusicSource? = when (key) { "ym" -> yandex; "vk" -> vk; else -> null }
    val catalog by lazy { Catalog(innerTube, dataApi, accounts, playlists, recommender, history, playLog, ::source) }
    val radio by lazy { RadioCatalog(http) }
    val lyrics by lazy { LyricsRepository(http, cacheDir) }
    val settings by lazy { Settings(getSharedPreferences("settings", MODE_PRIVATE)) }
    val player by lazy { PlayerHub(this) }
    val youtubeWeb by lazy { dev.primecd.ytm.YouTubeWeb(this, http) }
    val sabr by lazy { dev.primecd.ytm.SabrStream(http, youtubeWeb) }
    val sabrCache by lazy { dev.primecd.playback.SabrCache(java.io.File(cacheDir, "sabr"), sabr) }
    val covers by lazy { CoverStore(this) }
    val downloads by lazy { Downloader(this, http, innerTube, sabr) }
    val lastFm by lazy { dev.primecd.library.LastFm(http, getSharedPreferences("lastfm", MODE_PRIVATE), java.io.File(filesDir, "lastfm-queue.json")) }
    val updater by lazy { dev.primecd.update.Updater(this, http, getSharedPreferences("update", MODE_PRIVATE)) }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        const val USER_AGENT = "PrimeCD/" + BuildConfig.VERSION_NAME
        lateinit var instance: App
            private set

        fun get(context: Context) = context.applicationContext as App
    }
}
