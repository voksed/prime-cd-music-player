package dev.primecd.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import dev.primecd.App
import dev.primecd.sources.VkMusic
import dev.primecd.sources.YandexMusic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ErrorColor = androidx.compose.ui.graphics.Color(0xFFFF6B6B)

/** Яндекс Музыка in the settings: who is signed in, sign in / out. */
@Composable
fun YandexSettings() {
    val ym = App.instance.yandex
    val account by ym.account.collectAsState()
    val a = account
    if (a != null) {
        Text("Вошёл как $a" + if (ym.hasPlus) " · Плюс" else " · без Плюса: звук берётся с YouTube", color = Muted, fontSize = 13.sp)
        OutlinedButton(shape = pill(), onClick = { ym.logout(); App.instance.player.say("Вы вышли из Яндекс Музыки") }) { Text("Выйти из Яндекса") }
    } else {
        Text("Поиск, «Моя волна», лайки, плейлисты и чарт Яндекса со своим аккаунтом. Без Плюса Яндекс отдаёт лишь 30 секунд, поэтому звук такого трека берётся с YouTube, и он играет целиком.",
            color = Muted, fontSize = 13.sp)
        YandexLoginButton()
    }
}

@Composable
fun YandexLoginButton(modifier: Modifier = Modifier.fillMaxWidth()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pasting by remember { mutableStateOf(false) }
    val signIn = { token: String ->
        busy = true
        error = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { App.instance.yandex.signIn(token) } }
            busy = false
            r.onSuccess { App.instance.player.say("Яндекс Музыка подключена") }.onFailure { error = it.message }
        }
    }
    val web = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val token = r.data?.getStringExtra(TokenLoginActivity.EXTRA_TOKEN)
        if (r.resultCode == Activity.RESULT_OK && token != null) signIn(token)
    }
    Column(modifier) {
        FilledTonalButton(shape = pill(), enabled = !busy, modifier = Modifier.fillMaxWidth(),
            onClick = { web.launch(TokenLoginActivity.intent(context, YandexMusic.SIGN_IN)) }) {
            Text(if (busy) "Проверяю…" else "Войти в Яндекс")
        }
        TextButton(onClick = { pasting = true }) { Text("У меня есть токен") }
        error?.let { Text(it, color = ErrorColor, fontSize = 13.sp) }
    }
    if (pasting) TokenDialog("Токен Яндекс Музыки", { pasting = false }) { signIn(it) }
}

/** VK Музыка in the settings. */
@Composable
fun VkSettings() {
    val vk = App.instance.vk
    val account by vk.account.collectAsState()
    val a = account
    Text("Экспериментально: VK не открывает музыку сторонним приложениям официально, и в любой момент это может перестать работать.",
        color = Muted, fontSize = 13.sp)
    if (a != null) {
        Text("Вошёл как $a", color = Muted, fontSize = 13.sp)
        OutlinedButton(shape = pill(), onClick = { vk.logout(); App.instance.player.say("Вы вышли из VK") }) { Text("Выйти из VK") }
    } else VkLoginButton()
}

@Composable
fun VkLoginButton(modifier: Modifier = Modifier.fillMaxWidth()) {
    var open by remember { mutableStateOf(false) }
    FilledTonalButton(shape = pill(), modifier = modifier, onClick = { open = true }) { Text("Войти во ВКонтакте") }
    if (open) VkLoginDialog { open = false }
}

@Composable
private fun VkLoginDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vk = App.instance.vk
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var codeHint by remember { mutableStateOf<String?>(null) }
    var captcha by remember { mutableStateOf<VkMusic.Step.Captcha?>(null) }
    var captchaKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pasting by remember { mutableStateOf(false) }

    fun finishWith(token: String) {
        busy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { vk.signIn(token) } }
            busy = false
            r.onSuccess { App.instance.player.say("VK подключён: $it"); onDismiss() }.onFailure { error = it.message }
        }
    }
    val web = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val token = r.data?.getStringExtra(TokenLoginActivity.EXTRA_TOKEN)
        if (r.resultCode == Activity.RESULT_OK && token != null) finishWith(token)
    }

    fun submit() {
        busy = true
        error = null
        val c = captcha
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { vk.login(user, password, code.takeIf { codeHint != null }, c?.sid, c?.let { captchaKey }) }
            }
            busy = false
            r.onSuccess { step ->
                captcha = null
                captchaKey = ""
                when (step) {
                    is VkMusic.Step.Done -> { password = ""; App.instance.player.say("VK подключён: ${step.name}"); onDismiss() }
                    is VkMusic.Step.Code -> { codeHint = step.hint; code = "" }
                    is VkMusic.Step.Captcha -> captcha = step
                    is VkMusic.Step.Browser -> web.launch(TokenLoginActivity.intent(context, step.url))
                }
            }.onFailure { error = it.message }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Вход во ВКонтакте") },
        text = {
            Column {
                Text("Пароль уходит только в VK и не сохраняется: приложение хранит лишь ключ доступа.", color = Muted, fontSize = 13.sp)
                OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("Телефон или почта") }, singleLine = true)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Пароль") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                codeHint?.let { hint ->
                    OutlinedTextField(code, { code = it.trim() }, Modifier.fillMaxWidth(), label = { Text(hint) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                captcha?.let { c ->
                    AsyncImage(c.image, "Капча", Modifier.fillMaxWidth().height(60.dp))
                    OutlinedTextField(captchaKey, { captchaKey = it }, Modifier.fillMaxWidth(), label = { Text("Символы с картинки") }, singleLine = true)
                }
                error?.let { Text(it, color = ErrorColor, fontSize = 13.sp) }
                TextButton(onClick = { web.launch(TokenLoginActivity.intent(context, VkMusic.SIGN_IN)) }) { Text("Войти через страницу VK") }
                TextButton(onClick = { pasting = true }) { Text("У меня есть токен") }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && user.isNotBlank() && password.isNotEmpty() && (codeHint == null || code.isNotEmpty()),
                onClick = { submit() }) { Text(if (busy) "Входим…" else "Войти") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
    if (pasting) TokenDialog("Токен VK (Kate Mobile)", { pasting = false }) { finishWith(it) }
}

@Composable
private fun TokenDialog(title: String, onDismiss: () -> Unit, onToken: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(text, { text = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Токен или ссылка с access_token") }, singleLine = true)
        },
        confirmButton = {
            TextButton(enabled = text.isNotEmpty(), onClick = {
                onDismiss()
                onToken(TokenLoginActivity.tokenIn(text) ?: text)
            }) { Text("Готово") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** YouTube / Яндекс / VK at the top of the «Онлайн» tab. */
@Composable
fun SourceSwitcher(current: String, onPick: (String) -> Unit) {
    androidx.compose.foundation.layout.Row(
        // Not reachable by keyboard focus: the Enter that submits a search must not land on a source.
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusProperties { canFocus = false },
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        dev.primecd.sources.SourceKind.entries.forEach { kind ->
            if (Term.on) TermButton(kind.short, kind.label, active = kind.key == current) { if (kind.key != current) onPick(kind.key) }
            else androidx.compose.material3.FilterChip(
                selected = kind.key == current,
                onClick = { if (kind.key != current) onPick(kind.key) },
                label = { Text(kind.short + if (kind == dev.primecd.sources.SourceKind.VK) " β" else "") },
            )
        }
    }
}
