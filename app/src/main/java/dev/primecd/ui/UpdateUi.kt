package dev.primecd.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.primecd.App
import dev.primecd.update.UpdateState

/** Offers a new release once per version; shows download progress while it installs. */
@Composable
fun UpdatePrompt() {
    val updater = App.instance.updater
    val state by updater.state.collectAsState()
    var dismissed by rememberSaveable { mutableStateOf<String?>(null) }
    when (val s = state) {
        is UpdateState.Available -> if (dismissed != s.release.version) AlertDialog(
            onDismissRequest = { dismissed = s.release.version },
            title = { Text("Доступна версия ${s.release.version}") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text("Установлена ${updater.currentVersion}", color = Muted, fontSize = 13.sp)
                    if (s.release.notes.isNotBlank()) Text(releaseNotes(s.release.notes), fontSize = 14.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { if (updater.ensureInstallAllowed()) updater.install(s.release) }) { Text("Обновить") }
            },
            dismissButton = { TextButton(onClick = { dismissed = s.release.version }) { Text("Позже") } },
        )
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Обновление до ${s.release.version}") },
            text = {
                Column {
                    Text("Скачиваю… ${(s.progress * 100).toInt()}%")
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth(), color = Accent)
                }
            },
            confirmButton = {},
        )
        else -> {}
    }
}

/** GitHub's generated notes are Markdown; keep them readable as plain text. */
private fun releaseNotes(markdown: String) = markdown.lines()
    .filterNot { it.startsWith("**Full Changelog**") }
    .joinToString("\n") { it.removePrefix("## ").removePrefix("### ").replace("**", "").replace(Regex("^\\* "), "• ") }
    .trim()

/** Human line for the settings screen. */
fun updateStatusText(state: UpdateState): String? = when (state) {
    UpdateState.Idle -> null
    UpdateState.Checking -> "Проверяю GitHub…"
    UpdateState.UpToDate -> "Установлена последняя версия"
    is UpdateState.Available -> "Доступна версия ${state.release.version}"
    is UpdateState.Downloading -> "Скачиваю ${state.release.version}… ${(state.progress * 100).toInt()}%"
    is UpdateState.Installing -> "Устанавливаю ${state.release.version}…"
    is UpdateState.Failed -> state.message
}
