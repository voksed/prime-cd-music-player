package dev.primecd.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.primecd.App
import dev.primecd.library.Backup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LastFmSettings() {
    val lastFm = App.instance.lastFm
    val account by lastFm.account.collectAsState()
    val enabled by lastFm.enabled.collectAsState()
    val scope = rememberCoroutineScope()
    val a = account
    if (a != null) {
        Row(Modifier.fillMaxWidth().clickable { lastFm.setEnabled(!enabled) }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Скробблить как ${a.user}")
                Text("Трек засчитывается, когда прослушана половина или 4 минуты. Без сети — отправится позже", color = Muted, fontSize = 13.sp)
            }
            Switch(enabled, lastFm::setEnabled)
        }
        OutlinedButton(shape = pill(), onClick = { lastFm.logout(); App.instance.player.say("Вы вышли из Last.fm") }) { Text("Выйти из Last.fm") }
        return
    }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Text("Нужен свой API-ключ: last.fm/api/account/create (название и описание — любые). Пароль отправляется в Last.fm один раз и не хранится.",
        color = Muted, fontSize = 13.sp)
    OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true)
    OutlinedTextField(secret, { secret = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Shared secret") }, singleLine = true)
    OutlinedTextField(user, { user = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Логин Last.fm") }, singleLine = true)
    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Пароль") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFFF6B6B), fontSize = 13.sp) }
    FilledTonalButton(shape = pill(), enabled = !busy && user.isNotEmpty() && password.isNotEmpty() && key.length >= 16 && secret.length >= 16, onClick = {
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { lastFm.login(user, password, key, secret) } }
            busy = false
            result.onSuccess { password = ""; App.instance.player.say("Last.fm подключён") }
                .onFailure { error = "Не удалось войти: ${it.message}" }
        }
    }) { Text(if (busy) "Входим…" else "Войти в Last.fm") }
}

@Composable
fun BackupSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var restoring by remember { mutableStateOf<android.net.Uri?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Backup.write(context, uri) } }
            App.instance.player.say(r.fold({ "Резервная копия сохранена" }, { "Не удалось сохранить: ${it.message}" }))
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoring = uri }
    Text("Плейлисты на телефоне, история, итоги, «Не рекомендовать», свои обложки и настройки — одним файлом. Аккаунт и скачанные треки в копию не входят.",
        color = Muted, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(shape = pill(), onClick = {
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            save.launch("prime-cd-$day.zip")
        }) { Text("Сохранить копию") }
        OutlinedButton(shape = pill(), onClick = { open.launch(arrayOf("application/zip", "application/octet-stream")) }) { Text("Восстановить") }
    }
    restoring?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("Восстановить из копии?") },
            text = { Text("Плейлисты, история и настройки заменятся данными из файла. Приложение перезапустится.") },
            confirmButton = {
                TextButton(onClick = {
                    restoring = null
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { Backup.restore(context, uri) } }
                        r.onSuccess { Backup.restart(context) }
                            .onFailure { App.instance.player.say("Не удалось восстановить: ${it.message}") }
                    }
                }) { Text("Восстановить") }
            },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("Отмена") } },
        )
    }
}
