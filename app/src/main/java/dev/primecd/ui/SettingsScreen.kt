package dev.primecd.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.primecd.App
import dev.primecd.CoverMode
import dev.primecd.CoverStyle
import dev.primecd.VisualizerMode
import dev.primecd.playback.BitPerfect
import dev.primecd.playback.PlaybackEvents
import dev.primecd.ytm.CookieJar
import dev.primecd.ytm.InnerTube
import dev.primecd.ytm.OAuthClient
import dev.primecd.ytm.OAuthCredentials
import dev.primecd.ytm.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen() {
    val app = App.instance
    val settings = app.settings
    val session by app.accounts.session.collectAsState()
    val vis by settings.visualizer.collectAsState()
    val cover by settings.cover.collectAsState()
    val style by settings.style.collectAsState()
    val hands by settings.zenHands.collectAsState()
    val bitPerfect by settings.bitPerfect.collectAsState()
    val output by PlaybackEvents.output.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var oauthOpen by remember { mutableStateOf(false) }

    /** Checks a candidate session against YouTube and keeps it if it works. */
    fun verify(candidate: Session) {
        busy = "Проверяю аккаунт…"
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    when (candidate) {
                        is Session.Cookies -> candidate.copy(name = InnerTube(app.http) { candidate.jar }.account())
                        else -> candidate
                    }
                }
            }
            busy = null
            result.onSuccess {
                app.accounts.set(it)
                app.player.say("Вход выполнен: ${it.name}")
            }.onFailure { app.player.say(it.message ?: "Вход не удался") }
        }
    }

    val webLogin = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val header = r.data?.getStringExtra(LoginActivity.EXTRA_COOKIES)
        if (r.resultCode == Activity.RESULT_OK && header != null) {
            val jar = CookieJar.fromHeader(header)
            if (jar.usable) verify(Session.Cookies(jar, "")) else app.player.say("Google не выдал cookies YouTube")
        }
    }
    val cookiesFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } }.getOrNull()
        val jar = text?.let { CookieJar.fromNetscape(it) }
        if (jar?.usable == true) verify(Session.Cookies(jar, ""))
        else app.player.say("В файле нет cookies YouTube (нужен SAPISID). Экспортируй cookies.txt с music.youtube.com")
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Section("Аккаунт YouTube Music")
        Text(
            when (val s = session) {
                Session.Guest -> "Гостевой режим: каталог, поиск и «Моя волна» без аккаунта"
                is Session.Cookies -> "Вошёл как ${s.name} (cookies): библиотека, лайки, личная волна, правка плейлистов"
                is Session.OAuth -> "Вошёл как ${s.name} (OAuth, ${if (s.tokens.writable) "чтение и изменения" else "только чтение"})"
            },
            color = Muted,
        )
        busy?.let { Text(it, color = Accent) }
        if (session.signedIn) {
            OutlinedButton(shape = pill(), onClick = {
                app.accounts.set(Session.Guest)
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
            }) { Text("Выйти") }
        } else {
            FilledTonalButton(shape = pill(), onClick = { webLogin.launch(Intent(context, LoginActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) {
                Text("Войти через Google")
            }
            OutlinedButton(shape = pill(), onClick = { cookiesFile.launch(arrayOf("text/plain", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                Text("Импорт cookies.txt")
            }
            OutlinedButton(shape = pill(), onClick = { oauthOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Войти по коду (OAuth, свой client_id)")
            }
        }

        Section("Яндекс Музыка")
        YandexSettings()

        Section("VK Музыка (β)")
        VkSettings()

        Section("Вид")
        val terminal by settings.terminal.flow.collectAsState()
        Toggle("Терминал (ASCII)", "Весь интерфейс текстом моноширинным шрифтом, как в терминале. " +
            "Обложка в ASCII, визуализатор столбиками из символов", terminal, { on ->
            settings.terminal.set(on)
            if (on) { settings.setStyle(CoverStyle.ASCII); settings.setVisualizer(dev.primecd.VisualizerMode.BARS) }
            else settings.setStyle(CoverStyle.HD)
        })

        Section("Обложка и визуализатор")
        Choice("Стиль", CoverStyle.entries, style, { it.label }, settings::setStyle)
        Choice("Режим", CoverMode.entries, cover, { it.label }, settings::setCover)
        Choice("Спектр", VisualizerMode.entries, vis, { it.label }, settings::setVisualizer)
        Toggle("Руки в Zen", "Две руки тянутся к обложке в Zen-виде", hands, settings::setZenHands)

        Section("Звук")
        Toggle(
            "Bit-perfect на USB-ЦАП",
            if (BitPerfect.supported) "Как WASAPI Exclusive: поток идёт в ЦАП в своей частоте, без системного микшера"
            else "Нужен Android 14 или новее",
            bitPerfect, settings::setBitPerfect, enabled = BitPerfect.supported,
        )
        output?.let { Text(it, color = Muted, fontSize = 13.sp) }
        SoundSettings()

        Section("Тексты")
        LyricsSettings()

        Section("Обновления")
        val updater = app.updater
        val updateState by updater.state.collectAsState()
        val autoUpdate by updater.auto.collectAsState()
        Text("Версия ${updater.currentVersion} · github.com/${dev.primecd.update.Updater.REPO}", color = Muted, fontSize = 13.sp)
        Toggle("Проверять при запуске", "Раз в 6 часов смотреть новые релизы на GitHub", autoUpdate, updater::setAuto)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(shape = pill(), onClick = { updater.check() }) { Text("Проверить сейчас") }
            (updateState as? dev.primecd.update.UpdateState.Available)?.let { s ->
                FilledTonalButton(shape = pill(), onClick = { if (updater.ensureInstallAllowed()) updater.install(s.release) }) { Text("Обновить до ${s.release.version}") }
            }
        }
        updateStatusText(updateState)?.let { Text(it, color = Muted, fontSize = 13.sp) }

        Section("Last.fm")
        LastFmSettings()

        Section("Резервная копия")
        BackupSettings()

        Section("Хранилище")
        OutlinedButton(shape = pill(), onClick = {
            File(context.cacheDir, "lyrics").deleteRecursively()
            app.player.say("Кэш текстов очищен")
        }) { Text("Очистить кэш текстов") }
        OutlinedButton(shape = pill(), onClick = {
            app.history.clear()
            app.playLog.clear()
            app.recommender.invalidate()
            app.player.say("История прослушиваний и итоги очищены: рекомендации начнутся заново")
        }) { Text("Очистить историю и рекомендации") }
        OutlinedButton(shape = pill(), onClick = {
            app.dislikes.clear()
            app.recommender.invalidate()
            app.player.say("Список «Не рекомендовать» очищен")
        }) { Text("Очистить «Не рекомендовать»") }
        OutlinedButton(shape = pill(), onClick = {
            app.searchHistory.clear()
            app.player.say("История поиска очищена")
        }) { Text("Очистить историю поиска") }
        Text("«Для тебя» на главной собирается из истории прослушиваний на YouTube. Она хранится только на телефоне",
            color = Muted, fontSize = 13.sp)
        Text("Скачанные треки лежат в Music/${dev.primecd.Downloader.FOLDER}", color = Muted, fontSize = 13.sp)

        Spacer(Modifier.height(16.dp))
        Text("Prime CD · github.com/${dev.primecd.update.Updater.REPO}", color = Muted, fontSize = 12.sp)
    }

    if (oauthOpen) OAuthDialog(onDismiss = { oauthOpen = false }) { verify(it) }
}

@Composable
private fun OAuthDialog(onDismiss: () -> Unit, onSession: (Session) -> Unit) {
    val app = App.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var write by remember { mutableStateOf(true) }
    var code by remember { mutableStateOf<OAuthClient.DeviceCode?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var cancelled by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { cancelled = true; job?.cancel(); onDismiss() },
        title = { Text("Вход по коду") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val c = code
                if (c == null) {
                    Text("OAuth-клиент Google типа «TVs and Limited Input devices» с включённым YouTube Data API v3", fontSize = 13.sp, color = Muted)
                    OutlinedTextField(id, { id = it.trim() }, label = { Text("client_id") }, singleLine = true)
                    OutlinedTextField(secret, { secret = it.trim() }, label = { Text("client_secret") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { write = !write }) {
                        Checkbox(write, { write = it })
                        Text("Разрешить изменения (лайки, плейлисты)")
                    }
                } else {
                    Text("Открой ${c.verificationUrl} и введи код:")
                    SelectionContainer { Text(c.userCode, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Accent) }
                    TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.verificationUrl))) }) { Text("Открыть в браузере") }
                    Text("Жду подтверждения…", color = Muted)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (code == null) TextButton(enabled = id.isNotEmpty() && secret.isNotEmpty(), onClick = {
                error = null
                val creds = OAuthCredentials(id, secret)
                job = scope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            val dc = app.oauth.deviceCode(creds, write)
                            withContext(Dispatchers.Main) { code = dc }
                            val tokens = app.oauth.await(creds, dc) { cancelled }
                            val probe = Session.OAuth(creds, tokens, "")
                            app.accounts.set(probe)
                            val name = runCatching { app.dataApi.account() }
                                .getOrElse { app.accounts.set(Session.Guest); throw it }
                            probe.copy(name = name)
                        }
                    }
                    result.onSuccess { onSession(it); onDismiss() }.onFailure { error = it.message; code = null }
                }
            }) { Text("Получить код") }
        },
        dismissButton = { TextButton(onClick = { cancelled = true; job?.cancel(); onDismiss() }) { Text("Отмена") } },
    )
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(8.dp))
    HorizontalDivider(color = SurfaceHigh)
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun <T> Choice(label: String, values: List<T>, current: T, name: (T) -> String, set: (T) -> Unit) {
    Text(label, color = Muted, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { v -> FilterChip(selected = v == current, onClick = { set(v) }, label = { Text(name(v)) }) }
    }
}

@Composable
private fun Toggle(title: String, hint: String, value: Boolean, set: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { set(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(hint, color = Muted, fontSize = 13.sp)
        }
        Switch(value, set, enabled = enabled)
    }
}
