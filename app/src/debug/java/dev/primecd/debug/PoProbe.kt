package dev.primecd.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.primecd.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile

/**
 * Debug-only end-to-end check of the SABR path: attest, open the track, fetch the whole file.
 * `adb shell am broadcast -n io.github.voksed.musiccli/dev.primecd.debug.PoProbe --es video <id>`
 */
class PoProbe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val video = intent.getStringExtra("video") ?: "u5CVsCnxyXg"
        val m4a = intent.getBooleanExtra("m4a", false)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val app = App.get(context)
                intent.getStringExtra("n")?.let { n ->
                    val js = kotlinx.coroutines.runBlocking { app.youtubeWeb.player() }
                    log("player ${js.hash} sts=${js.signatureTimestamp}")
                    log("n $n -> " + kotlinx.coroutines.runBlocking { app.youtubeWeb.solveN(n) })
                }
                var t = System.currentTimeMillis()
                val info = app.sabr.open(video, m4a)
                log("open ${System.currentTimeMillis() - t} ms: itag=${info.format.itag} ${info.format.mime} ${info.format.contentLength} B, \"${info.title}\"")
                val delay = intent.getIntExtra("delay", 0)
                if (delay > 0) { log("waiting $delay s"); Thread.sleep(delay * 1000L) }
                t = System.currentTimeMillis()
                val out = File(context.cacheDir, "probe-$video")
                var got = 0L
                RandomAccessFile(out, "rw").use { raf ->
                    app.sabr.fetch(info, { false }) { offset, bytes, count ->
                        raf.seek(offset); raf.write(bytes, 0, count); got += count
                    }
                }
                log("fetched $got of ${info.format.contentLength} B in ${System.currentTimeMillis() - t} ms; file ${out.length()} B")
                out.delete()
                log("done")
            } catch (e: Throwable) {
                log("FAILED: ${e.message}\n${Log.getStackTraceString(e)}")
            } finally {
                pending.finish()
            }
        }
    }

    private fun log(message: String) = Log.i("PoProbe", message)
}
