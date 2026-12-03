package dev.primecd.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.primecd.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** A newer build published on GitHub Releases. */
data class Release(val version: String, val notes: String, val apkUrl: String, val sizeBytes: Long, val page: String)

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data object UpToDate : UpdateState()
    data class Available(val release: Release) : UpdateState()
    data class Downloading(val release: Release, val progress: Float) : UpdateState()
    /** Android asks the user to confirm; the system dialog is showing. */
    data class Installing(val release: Release) : UpdateState()
    data class Failed(val message: String, val release: Release? = null) : UpdateState()
}

/**
 * Self-update from GitHub Releases: finds the newest `v*` release, downloads its
 * the APK and hands it to the system installer. The APK is signed with the
 * same release key as the installed app, so Android installs it over it, keeping data.
 */
class Updater(private val context: Context, http: OkHttpClient, private val prefs: SharedPreferences) {
    private val client = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).followRedirects(true).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private val _auto = MutableStateFlow(prefs.getBoolean("auto_update", true))
    val auto: StateFlow<Boolean> = _auto

    fun setAuto(on: Boolean) {
        _auto.value = on
        prefs.edit().putBoolean("auto_update", on).apply()
    }

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    /** On start: at most every 6 hours, and only when enabled. */
    fun checkInBackground() {
        if (!_auto.value) return
        val last = prefs.getLong("last_check", 0)
        if (System.currentTimeMillis() - last < 6 * 3600_000L) {
            // Still offer a release found earlier that was not installed.
            prefs.getString("pending", null)?.let { json -> parse(JSONObject(json))?.let { if (isNewer(it.version)) _state.value = UpdateState.Available(it) } }
            return
        }
        check(quiet = true)
    }

    fun check(quiet: Boolean = false) {
        if (_state.value is UpdateState.Checking || _state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Checking
        scope.launch {
            val result = runCatching {
                val request = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "PrimeCD/${currentVersion}")
                    .build()
                client.newCall(request).execute().use { r ->
                    when {
                        r.code == 404 -> null
                        // The anonymous API allows 60 calls an hour per IP, shared behind NAT.
                        r.code == 403 || r.code == 429 -> fromReleasePage()
                        !r.isSuccessful -> error("GitHub ответил ${r.code}")
                        else -> JSONObject(r.body?.string().orEmpty())
                    }
                }
            }
            prefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
            _state.value = result.fold(
                { json ->
                    val release = json?.let(::parse)
                    if (release != null && isNewer(release.version)) {
                        prefs.edit().putString("pending", json.toString()).apply()
                        UpdateState.Available(release)
                    } else {
                        prefs.edit().remove("pending").apply()
                        if (quiet) UpdateState.Idle else UpdateState.UpToDate
                    }
                },
                { if (quiet) UpdateState.Idle else UpdateState.Failed("Не удалось проверить обновления: ${it.message}") },
            )
        }
    }

    /**
     * Without the API: github.com/<repo>/releases/latest redirects to the newest tag, and the
     * APK has a fixed download URL. Returns the same shape as the API (no notes or size).
     */
    private fun fromReleasePage(): JSONObject? {
        val noRedirects = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        val page = noRedirects.newCall(Request.Builder().url("https://github.com/$REPO/releases/latest")
            .header("User-Agent", "PrimeCD/${currentVersion}").build()).execute().use { it.header("Location") }
            ?: return null
        val tag = page.substringAfter("/releases/tag/", "").substringBefore('?').takeIf { it.isNotEmpty() } ?: return null
        return JSONObject()
            .put("tag_name", tag)
            .put("body", "")
            .put("html_url", page)
            .put("assets", org.json.JSONArray().put(JSONObject()
                .put("name", APK_NAME)
                .put("size", 0)
                .put("browser_download_url", "https://github.com/$REPO/releases/download/$tag/$APK_NAME")))
    }

    fun dismiss() {
        _state.value = UpdateState.Idle
    }

    /** Whether Android lets this app install packages; if not, open the switch for it. */
    fun ensureInstallAllowed(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()) return true
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return false
    }

    fun install(release: Release) {
        if (_state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Downloading(release, 0f)
        scope.launch {
            val result = runCatching {
                val apk = download(release)
                commit(apk)
            }
            result.onFailure { _state.value = UpdateState.Failed("Обновление не установлено: ${it.message}", release) }
                .onSuccess { _state.value = UpdateState.Installing(release) }
        }
    }

    private fun download(release: Release): File {
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "prime-cd-${release.version}.apk")
        client.newCall(Request.Builder().url(release.apkUrl).header("User-Agent", "PrimeCD/${currentVersion}").build()).execute().use { r ->
            if (!r.isSuccessful) error("загрузка: HTTP ${r.code}")
            val body = r.body ?: error("пустой ответ")
            val total = body.contentLength().takeIf { it > 0 } ?: release.sizeBytes
            body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) _state.value = UpdateState.Downloading(release, done.toFloat() / total)
                    }
                }
            }
        }
        if (release.sizeBytes > 0 && file.length() != release.sizeBytes) error("файл скачан не полностью")
        // Refuse anything not signed like the running app: the installer would reject it anyway.
        if (!sameSigner(file)) error("APK подписан другим ключом")
        return file
    }

    @Suppress("DEPRECATION")
    private fun sameSigner(apk: File): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        else android.content.pm.PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (archive.packageName != context.packageName) return false
        val installed = pm.getPackageInfo(context.packageName, flags)
        fun sigs(info: android.content.pm.PackageInfo) = if (Build.VERSION.SDK_INT >= 28)
            info.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        else info.signatures?.map { it.toCharsString() }?.toSet()
        val mine = sigs(installed) ?: return false
        return sigs(archive) == mine
    }

    private fun commit(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(context, InstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }

    internal fun onInstallResult(status: Int, message: String?) {
        val release = (_state.value as? UpdateState.Installing)?.release ?: (_state.value as? UpdateState.Downloading)?.release
        if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            _state.value = if (status == PackageInstaller.STATUS_FAILURE_ABORTED) UpdateState.Available(release ?: return)
            else UpdateState.Failed("Android не установил обновление" + (message?.let { ": $it" } ?: ""), release)
        }
    }

    private fun parse(json: JSONObject): Release? {
        val tag = json.optString("tag_name").removePrefix("v")
        if (tag.isEmpty() || json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val assets = json.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name") == APK_NAME } ?: return null
        return Release(tag, json.optString("body").trim(), apk.getString("browser_download_url"), apk.optLong("size"), json.optString("html_url"))
    }

    private fun isNewer(version: String) = compareVersions(version, currentVersion) > 0

    companion object {
        const val REPO = "voksed/prime-cd-music-player"
        const val APK_NAME = "prime-cd.apk"

        /** Compares dotted versions numerically: "0.10.0" > "0.9.3"; suffixes after "-" are ignored. */
        fun compareVersions(a: String, b: String): Int {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val x = parts(a)
            val y = parts(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d
            }
            return 0
        }
    }
}

/** Receives the installer's verdict; asks the user to confirm when Android requires it. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            else intent.getParcelableExtra(Intent.EXTRA_INTENT)
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(context::startActivity)
        }
        dev.primecd.App.get(context).updater.onInstallResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
