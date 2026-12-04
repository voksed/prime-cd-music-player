package dev.primecd

import android.content.SharedPreferences
import dev.primecd.local.SortMode
import dev.primecd.radio.RadioStation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Visualizer modes. */
enum class VisualizerMode(val label: String) {
    RING("Вокруг обложки"), BARS("Столбики"), WINAMP("Winamp"), PLASMA("Плазма"), SPIKES("Шипы"), OFF("Выкл")
}

/** Cover modes. */
enum class CoverMode(val label: String) { DISC("Диск"), SPIN3D("3D ось"), SPHERE("Сфера"), STATIC("Статика") }

/** How the cover is drawn: the picture, ASCII or pixels. */
enum class CoverStyle(val label: String) { HD("HD"), ASCII("ASCII"), PIXEL("Pixel") }

/** The look of the whole interface. */
enum class Look(val label: String) { NORMAL("Обычный"), TERMINAL("Терминал"), AERO("Aero"), METAL("Металл") }

class Settings(private val prefs: SharedPreferences) {
    private val _visualizer = MutableStateFlow(enumOr(prefs.getString("visualizer", null), VisualizerMode.RING))
    val visualizer: StateFlow<VisualizerMode> = _visualizer
    private val _cover = MutableStateFlow(enumOr(prefs.getString("cover", null), CoverMode.DISC))
    val cover: StateFlow<CoverMode> = _cover
    private val _sort = MutableStateFlow(enumOr(prefs.getString("sort", null), SortMode.ARTIST))
    val sort: StateFlow<SortMode> = _sort
    private val _style = MutableStateFlow(enumOr(prefs.getString("style", null), CoverStyle.HD))
    val style: StateFlow<CoverStyle> = _style
    private val _hands = MutableStateFlow(prefs.getBoolean("zen_hands", true))
    val zenHands: StateFlow<Boolean> = _hands
    private val _bitPerfect = MutableStateFlow(prefs.getBoolean("bit_perfect", false))
    /** Android 14+: ask for a bit-perfect mixer on a USB DAC (the WASAPI Exclusive counterpart). */
    val bitPerfect: StateFlow<Boolean> = _bitPerfect
    private val _favorites = MutableStateFlow(loadFavorites())
    val favorites: StateFlow<List<RadioStation>> = _favorites

    /** A boolean setting kept in the preferences, observable from the screens and the service. */
    inner class Flag(private val key: String, default: Boolean) {
        private val state = MutableStateFlow(prefs.getBoolean(key, default))
        val flow: StateFlow<Boolean> = state
        val value get() = state.value
        fun set(on: Boolean) { state.value = on; prefs.edit().putBoolean(key, on).apply() }
    }

    inner class Decimal(private val key: String, default: Float) {
        private val state = MutableStateFlow(prefs.getFloat(key, default))
        val flow: StateFlow<Float> = state
        val value get() = state.value
        fun set(v: Float) { state.value = v; prefs.edit().putFloat(key, v).apply() }
    }

    inner class Line(private val key: String, default: String) {
        private val state = MutableStateFlow(prefs.getString(key, default) ?: default)
        val flow: StateFlow<String> = state
        val value get() = state.value
        fun set(v: String) { state.value = v; prefs.edit().putString(key, v).apply() }
    }

    /** Online catalog of the «Онлайн» tab: "yt", "ym" (Яндекс Музыка) or "vk". */
    val source = Line("source", "yt")
    /** The whole interface in monospace text, like a terminal (the old switch, kept for [look]). */
    private val terminal = Flag("terminal", false)
    private val _look = MutableStateFlow(enumOr(prefs.getString("look", null), if (terminal.value) Look.TERMINAL else Look.NORMAL))
    val look: StateFlow<Look> = _look
    fun setLook(l: Look) { _look.value = l; prefs.edit().putString("look", l.name).apply(); terminal.set(l == Look.TERMINAL) }
    /** Equalizer: on/off and the band levels in millibels, comma separated. */
    val eqOn = Flag("eq_on", false)
    val eqBands = Line("eq_bands", "")
    val eqPreset = Line("eq_preset", "Ровно")
    /** Even out loudness between YouTube tracks with their own loudness figure. */
    val normalize = Flag("normalize", true)
    /** Fade between tracks, seconds; 0 is off. */
    val crossfade = Decimal("crossfade", 0f)
    val speed = Decimal("speed", 1f)
    val skipSilence = Flag("skip_silence", false)
    /** Current lyric line over the lock screen. */
    val lockLyrics = Flag("lock_lyrics", false)
    /** Language lyrics are translated to; "" is off. */
    val translateTo = Line("translate_to", "")
    /** Word-by-word highlight of the current lyric line. */
    val karaoke = Flag("karaoke", true)

    fun setVisualizer(mode: VisualizerMode) { _visualizer.value = mode; prefs.edit().putString("visualizer", mode.name).apply() }
    fun setCover(mode: CoverMode) { _cover.value = mode; prefs.edit().putString("cover", mode.name).apply() }
    fun setStyle(style: CoverStyle) { _style.value = style; prefs.edit().putString("style", style.name).apply() }
    fun setZenHands(on: Boolean) { _hands.value = on; prefs.edit().putBoolean("zen_hands", on).apply() }
    fun setBitPerfect(on: Boolean) { _bitPerfect.value = on; prefs.edit().putBoolean("bit_perfect", on).apply() }
    fun setSort(mode: SortMode) { _sort.value = mode; prefs.edit().putString("sort", mode.name).apply() }

    fun isFavorite(station: RadioStation) = _favorites.value.any { it.url == station.url }

    fun toggleFavorite(station: RadioStation) {
        val list = _favorites.value.toMutableList()
        if (!list.removeAll { it.url == station.url }) list += station
        _favorites.value = list
        prefs.edit().putString("radio_favorites", JSONArray(list.map {
            JSONObject().put("uuid", it.uuid).put("name", it.name).put("url", it.url).put("country", it.country)
                .put("codec", it.codec).put("bitrate", it.bitrate).put("tags", it.tags)
        }).toString()).apply()
    }

    private fun loadFavorites(): List<RadioStation> = runCatching {
        val arr = JSONArray(prefs.getString("radio_favorites", "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            RadioStation(o.optString("uuid"), o.getString("name"), o.getString("url"), o.optString("country"),
                o.optString("codec"), o.optInt("bitrate"), o.optString("tags"))
        }
    }.getOrDefault(emptyList())

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback
}
