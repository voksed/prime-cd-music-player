package dev.primecd.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.RemoteViews
import coil.request.ImageRequest
import coil.request.SuccessResult
import dev.primecd.App
import dev.primecd.R
import dev.primecd.playback.NowPlaying

/** The home-screen widget: cover, title and prev / play / next. */
class NowWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = App.get(context)
        render(context, app.player.now.value, app.player.playing.value, null)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val hub = App.get(context).player
        when (intent.action) {
            PLAY -> if (hub.now.value == null) open(context) else hub.toggle()
            NEXT -> hub.next()
            PREV -> hub.previous()
        }
    }

    private fun open(context: Context) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object {
        private const val PLAY = "dev.primecd.widget.PLAY"
        private const val NEXT = "dev.primecd.widget.NEXT"
        private const val PREV = "dev.primecd.widget.PREV"
        private var lastArt: Pair<String?, Bitmap?> = null to null

        private fun action(context: Context, name: String, code: Int) = PendingIntent.getBroadcast(
            context, code, Intent(context, NowWidget::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, NowWidget::class.java))

        fun render(context: Context, now: NowPlaying?, playing: Boolean, art: Bitmap?) {
            val ids = ids(context)
            if (ids.isEmpty()) return
            val v = RemoteViews(context.packageName, R.layout.widget_now)
            v.setTextViewText(R.id.widget_title, now?.title?.ifBlank { null } ?: context.getString(R.string.app_name))
            v.setTextViewText(R.id.widget_artist, now?.artist?.ifBlank { null } ?: if (now == null) "Нажмите, чтобы открыть" else "")
            if (art != null) v.setImageViewBitmap(R.id.widget_cover, art) else v.setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
            v.setImageViewResource(R.id.widget_play, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            v.setOnClickPendingIntent(R.id.widget_play, action(context, PLAY, 1))
            v.setOnClickPendingIntent(R.id.widget_next, action(context, NEXT, 2))
            v.setOnClickPendingIntent(R.id.widget_prev, action(context, PREV, 3))
            v.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 4,
                Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
        }

        /** Called by the player on every track or play-state change. */
        suspend fun update(context: Context, now: NowPlaying?, playing: Boolean) {
            if (ids(context).isEmpty()) return
            val url = now?.artwork
            val art = if (url == lastArt.first) lastArt.second else {
                val bmp = url?.let {
                    val result = coil.Coil.imageLoader(context).execute(ImageRequest.Builder(context).data(it).size(192).allowHardware(false).build())
                    ((result as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                }
                lastArt = url to bmp
                bmp
            }
            render(context, now, playing, art)
        }
    }
}
