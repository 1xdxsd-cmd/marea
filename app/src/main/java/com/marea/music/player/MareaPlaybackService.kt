package com.marea.music.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import com.marea.music.MainActivity
import com.marea.music.MareaApp
import com.marea.music.core.network.OkHttpDownloader

/**
 * Servicio de reproducción. Es una biblioteca de medios (MediaLibraryService) para que Android
 * Auto pueda navegar Escuchado recientemente, Tu top, Descargas y Playlists.
 */
@OptIn(UnstableApi::class)
class MareaPlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container get() = (application as MareaApp).container
    private val autoLibrary by lazy { AutoLibrary(container) }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        val httpFactory = OkHttpDataSource.Factory(OkHttpDownloader.getInstance().client)
            .setUserAgent(OkHttpDownloader.USER_AGENT)

        val cachedHttpFactory = CacheDataSource.Factory()
            .setCache(MareaMediaCache.getInstance(this))
            // Por pedazos, como Square: sin esto YouTube frena la descarga y al adelantar se traba.
            .setUpstreamDataSourceFactory(ChunkedDataSource.Factory(httpFactory))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        // DefaultDataSource handles content:// and file:// locally while routing http/https
        // through cachedHttpFactory (SimpleCache + OkHttp HTTP/2).
        val dataSourceFactory = DefaultDataSource.Factory(this, cachedHttpFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                // Más audio por adelantado (como Square) para no detenerse al adelantar o con
                // la señal irregular; arranca igual de rápido.
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ 500,
                /* bufferForPlaybackAfterRebufferMs = */ 1_500
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        // Cadena de audio con el karaoke de Marea (los demás efectos van sobre el reproductor).
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(AudioEffectsManager.karaoke))
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()
        }

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    dataSourceFactory,
                    // Permite adelantar/retroceder en MP3 de podcasts sin índice de búsqueda.
                    DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
                )
            )
            .setLoadControl(loadControl)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        // Ecualizador y efectos (Premium) sobre la sesión de audio del reproductor.
        EqualizerManager.attach(this, player.audioSessionId)
        AudioEffectsManager.bindPlayer(this, player)
        AudioEffectsManager.attachSession(player.audioSessionId)
        VolumeBoostManager.attach(this, player.audioSessionId)
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) {
                EqualizerManager.attach(this@MareaPlaybackService, audioSessionId)
                AudioEffectsManager.attachSession(audioSessionId)
                VolumeBoostManager.attach(this@MareaPlaybackService, audioSessionId)
            }
        })

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // La cola la maneja PlayerController (el reproductor solo tiene la canción actual), así que
        // "siguiente" / "anterior" de los audífonos, el reloj o la notificación se le pasan a él.
        val sessionPlayer = object : ForwardingPlayer(player) {
            private val queueController get() = (application as MareaApp).container.playerController

            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon().addAll(*QUEUE_COMMANDS).build()

            override fun isCommandAvailable(command: Int): Boolean =
                command in QUEUE_COMMANDS || super.isCommandAvailable(command)

            override fun hasNextMediaItem(): Boolean = true
            override fun hasPreviousMediaItem(): Boolean = true
            override fun seekToNext() {
                queueController.playNext()
            }

            override fun seekToNextMediaItem() {
                queueController.playNext()
            }

            override fun seekToPrevious() {
                queueController.playPrevious()
            }

            override fun seekToPreviousMediaItem() {
                queueController.playPrevious()
            }
        }

        mediaSession = MediaLibrarySession.Builder(this, sessionPlayer, libraryCallback)
            .setSessionActivity(sessionActivityIntent)
            .build()
    }

    /** Árbol para Android Auto y reproducción de lo que se toque ahí. */
    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(autoLibrary.root(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceScope.future {
            val all = runCatching { autoLibrary.children(parentId) }.getOrDefault(emptyList())
            val from = (page * pageSize).coerceAtMost(all.size)
            val to = (from + pageSize).coerceAtMost(all.size)
            LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            // La propia app ya manda la canción con su audio: pasa tal cual.
            if (controller.packageName == packageName) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            val requested = mediaItems.getOrNull(startIndex.coerceAtLeast(0)) ?: mediaItems.firstOrNull()
                ?: return Futures.immediateFailedFuture(IllegalArgumentException("Nada que reproducir"))
            return serviceScope.future {
                val (track, queue) = autoLibrary.resolve(requested.mediaId)
                    ?: throw IllegalArgumentException("Canción no encontrada")
                val item = container.playerController.prepareExternal(track, queue)
                MediaSession.MediaItemsWithStartPosition(listOf(item), 0, 0L)
            }
        }
    }

    private companion object {
        val QUEUE_COMMANDS = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaSession
    }

    override fun onDestroy() {
        serviceScope.cancel()
        EqualizerManager.release()
        AudioEffectsManager.release()
        VolumeBoostManager.release()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
