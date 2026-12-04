package dev.primecd.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import dev.primecd.App

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Background.toArgb()), SystemBarStyle.dark(Surface.toArgb()))
        super.onCreate(savedInstanceState)
        App.get(this).player.connect()
        if (savedInstanceState == null) takeLink(intent)
        androidx.core.content.ContextCompat.registerReceiver(this, unlocked,
            android.content.IntentFilter(android.content.Intent.ACTION_USER_PRESENT), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            MusicTheme {
                val lockLyrics by App.instance.settings.lockLyrics.flow.collectAsState()
                if (locked && lockLyrics) LockLyrics(onUnlock = ::unlock) else Root()
            }
        }
    }

    /** True while the activity is shown over the lock screen. */
    private var locked by mutableStateOf(false)
    private val unlocked = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) { locked = false }
    }

    override fun onResume() {
        super.onResume()
        // Over the lock screen only when the lyrics are wanted there, and then only the lyrics.
        val show = App.get(this).settings.lockLyrics.value
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(show)
        else @Suppress("DEPRECATION") if (show) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        locked = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
    }

    private fun unlock() {
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && keyguard != null) keyguard.requestDismissKeyguard(this, object : android.app.KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { locked = false }
        }) else locked = false
    }

    override fun onDestroy() {
        unregisterReceiver(unlocked)
        super.onDestroy()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
    }

    /** A link shared into the app ("Поделиться") or opened with it. */
    private fun takeLink(intent: android.content.Intent?) {
        val text = when (intent?.action) {
            android.content.Intent.ACTION_SEND -> intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
            android.content.Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return
        val link = Regex("https?://[^\\s]+").find(text)?.value ?: text.trim().takeIf { it.isNotEmpty() } ?: return
        App.get(this).links.value = link
    }
}

private val AUDIO_PERMISSION =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
private fun Root() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = App.instance
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    var hasAudio by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, AUDIO_PERMISSION) == PackageManager.PERMISSION_GRANTED)
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[AUDIO_PERMISSION] == true) hasAudio = true
    }
    val request = {
        val wanted = mutableListOf(AUDIO_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        // Saving downloads to Music/ needs it before scoped storage.
        if (Build.VERSION.SDK_INT < 29) wanted += Manifest.permission.WRITE_EXTERNAL_STORAGE
        permissions.launch(wanted.toTypedArray())
    }
    LaunchedEffect(Unit) {
        if (!hasAudio) request()
        app.updater.checkInBackground()
    }

    val snackbar = remember { SnackbarHostState() }
    // One collector for every message; clearing the source must not cancel what is on screen.
    LaunchedEffect(Unit) {
        kotlinx.coroutines.flow.merge(
            app.player.status.filterNotNull().onEach { app.player.clearStatus() },
            app.downloads.messages.filterNotNull().onEach { app.downloads.consumeMessage() },
        ).collect { message ->
            snackbar.currentSnackbarData?.dismiss()
            launch { snackbar.showSnackbar(message) }
        }
    }

    BackHandler(enabled = playerOpen) { playerOpen = false }

    // Shared links: YouTube opens in the YouTube Music tab, other services are imported.
    val link by app.links.collectAsState()
    LaunchedEffect(link) {
        val l = link ?: return@LaunchedEffect
        val host = runCatching { android.net.Uri.parse(l).host.orEmpty() }.getOrDefault("")
        val youtube = host.endsWith("youtube.com") || host == "youtu.be"
        if (!youtube && l.startsWith("http")) {
            app.links.value = null
            app.importer.start(l, null)
            app.pendingSection.value = dev.primecd.ytm.BrowseTarget.Mine
        }
        playerOpen = false
        tab = 1
    }

    Box(Modifier.fillMaxSize().lookBackdrop()) {
        Scaffold(
            containerColor = if (Term.aero || Term.metal) androidx.compose.ui.graphics.Color.Transparent else Background,
            contentColor = OnBackground,
            bottomBar = {
                Column {
                    MiniPlayer(onOpen = { playerOpen = true })
                    if (Term.on) TermTabs(tab) { tab = it } else NavigationBar(containerColor = if (Term.aero) Surface.copy(alpha = 0.78f) else Surface) {
                        listOf(
                            Triple("Локальные", Icons.Default.LibraryMusic, 0),
                            Triple("Онлайн", Icons.Default.PlayCircle, 1),
                            Triple("Радио", Icons.Default.Radio, 2),
                            Triple("Настройки", Icons.Default.Settings, 3),
                        ).forEach { (label, icon, index) ->
                            NavigationBarItem(
                                selected = tab == index,
                                onClick = { tab = index },
                                icon = { Icon(icon, null) },
                                label = { Text(label, maxLines = 1, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(indicatorColor = Accent.copy(alpha = 0.18f), selectedIconColor = Accent),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding)) {
                when (tab) {
                    0 -> LocalScreen(hasAudio, request)
                    1 -> YtmScreen()
                    2 -> RadioScreen()
                    else -> SettingsScreen()
                }
            }
        }
        AnimatedVisibility(playerOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            PlayerScreen(onClose = { playerOpen = false })
        }
        UpdatePrompt()
        // Above the player too, so messages show wherever the user is.
        SnackbarHost(snackbar, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 140.dp))
    }
}
