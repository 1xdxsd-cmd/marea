package com.marea.music.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.transform.RoundedCornersTransformation
import com.marea.music.MainActivity
import com.marea.music.MareaApp
import com.marea.music.R
import com.marea.music.player.PlaybackUiState
import com.marea.music.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Widget de pantalla de inicio: portada, canción, artista y botones anterior / reproducir /
 * siguiente, con el cristal azul de Marea. Se actualiza solo cuando cambia la canción o la pausa.
 * Idea tomada de Square y Apolo Music.
 */
class MareaWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val controller = (context.applicationContext as MareaApp).container.playerController
        render(context, controller.uiState.value, lastCover)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val controller = (context.applicationContext as MareaApp).container.playerController
        when (intent.action) {
            ACTION_TOGGLE -> controller.togglePlayPause()
            ACTION_NEXT -> controller.playNext()
            ACTION_PREVIOUS -> controller.playPrevious()
        }
    }

    companion object {
        private const val ACTION_TOGGLE = "com.marea.music.widget.TOGGLE"
        private const val ACTION_NEXT = "com.marea.music.widget.NEXT"
        private const val ACTION_PREVIOUS = "com.marea.music.widget.PREVIOUS"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var lastCover: Bitmap? = null
        private var lastCoverUrl: String? = null

        /** La app lo llama al arrancar: el widget sigue al reproductor mientras Marea esté viva. */
        fun bind(context: Context, controller: PlayerController) {
            val app = context.applicationContext
            scope.launch {
                controller.uiState
                    .map { Triple(it.currentTrack?.id, it.isPlaying, it.isAd) }
                    .distinctUntilChanged()
                    .collect {
                        val state = controller.uiState.value
                        if (!hasWidgets(app)) return@collect
                        val url = state.currentTrack?.bestCoverUrl.orEmpty()
                        if (url != lastCoverUrl) {
                            lastCoverUrl = url
                            lastCover = loadCover(app, url)
                        }
                        render(app, controller.uiState.value, lastCover)
                    }
            }
        }

        private fun hasWidgets(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            return manager.getAppWidgetIds(ComponentName(context, MareaWidget::class.java)).isNotEmpty()
        }

        private suspend fun loadCover(context: Context, url: String): Bitmap? {
            if (url.isBlank()) return null
            return withContext(Dispatchers.IO) {
                runCatching {
                    val request = ImageRequest.Builder(context)
                        .data(url)
                        .size(256)
                        .allowHardware(false)
                        .transformations(RoundedCornersTransformation(36f))
                        .build()
                    val drawable = (context.imageLoader.execute(request) as? SuccessResult)?.drawable
                        ?: return@runCatching null
                    (drawable as? BitmapDrawable)?.bitmap ?: drawable.toBitmap()
                }.getOrNull()
            }
        }

        private fun render(context: Context, state: PlaybackUiState, cover: Bitmap?) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MareaWidget::class.java))
            if (ids.isEmpty()) return
            val views = RemoteViews(context.packageName, R.layout.widget_marea)
            val track = state.currentTrack
            if (track == null) {
                views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_idle_title))
                views.setTextViewText(R.id.widget_artist, context.getString(R.string.widget_idle_subtitle))
                views.setImageViewResource(R.id.widget_cover, R.drawable.marea_logo)
            } else {
                views.setTextViewText(R.id.widget_title, if (state.isAd) "Anuncio" else track.cleanTitle.ifBlank { track.title })
                views.setTextViewText(R.id.widget_artist, if (state.isAd) "Tu música sigue en unos segundos" else track.artist)
                if (cover != null && !state.isAd) {
                    views.setImageViewBitmap(R.id.widget_cover, cover)
                } else {
                    views.setImageViewResource(R.id.widget_cover, R.drawable.marea_logo)
                }
            }
            views.setImageViewResource(
                R.id.widget_play,
                if (state.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
            )
            views.setOnClickPendingIntent(R.id.widget_play, action(context, ACTION_TOGGLE, 1))
            views.setOnClickPendingIntent(R.id.widget_next, action(context, ACTION_NEXT, 2))
            views.setOnClickPendingIntent(R.id.widget_prev, action(context, ACTION_PREVIOUS, 3))
            views.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            manager.updateAppWidget(ids, views)
        }

        private fun action(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                code,
                Intent(context, MareaWidget::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
    }
}
