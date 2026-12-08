package com.marea.music.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.marea.music.R
import com.marea.music.data.extractor.YouTubeExtractorRepository
import com.marea.music.data.history.ListeningHistory
import com.marea.music.data.podcast.PodcastProgressStore
import com.marea.music.domain.model.TrackItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RepeatMode {
    OFF,
    ALL,
    ONE
}

data class PlaybackUiState(
    val currentTrack: TrackItem? = null,
    val queue: List<TrackItem> = emptyList(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val errorMessage: String? = null,
    /** Está sonando un anuncio (plan gratis). */
    val isAd: Boolean = false,
    /** Con Premium no hay anuncios, los saltos son ilimitados y hay ecualizador. */
    val isPremium: Boolean = false,
    /** Temporizador para dormir: momento (System.currentTimeMillis) en que se detiene la música. */
    val sleepEndsAtMs: Long? = null,
    /** Temporizador para dormir: detener al terminar la canción actual. */
    val sleepAtTrackEnd: Boolean = false,
    /** Radio infinita: al acabar la cola sigue con canciones parecidas. */
    val autoRadio: Boolean = true,
    /** Se están buscando canciones parecidas para seguir la cola. */
    val isExtendingRadio: Boolean = false
) {
    val sleepTimerActive: Boolean get() = sleepEndsAtMs != null || sleepAtTrackEnd
}

class PlayerController(
    private val context: Context,
    private val extractorRepo: YouTubeExtractorRepository,
    private val history: ListeningHistory? = null,
    private val radioQueue: RadioQueue? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    // La posición cambia 4 veces por segundo: va en su propio flujo para que solo la barra
    // de progreso y la letra se redibujen, no toda la app.
    private val _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position.asStateFlow()

    private var mediaController: MediaController? = null
    private var originalQueue: List<TrackItem> = emptyList()
    private var activeQueue: List<TrackItem> = emptyList()
    private var currentIndex: Int = -1
    private var playJob: Job? = null
    private var prefetchJob: Job? = null
    private var radioJob: Job? = null
    /** Vigila que una canción no se quede cargando sin fin. */
    private var stallJob: Job? = null
    private var podcastTicks = 0
    private val resolvedSources = java.util.concurrent.ConcurrentHashMap<String, String>()

    // ---- Plan gratis: anuncios y límite de saltos ----
    private val freePrefs = context.getSharedPreferences(FREE_PREFS, Context.MODE_PRIVATE)
    private var premium = false
    private var songsSinceAd = 0
    private var nextAd = (0 until AD_RESOURCES.size).random()
    /** Canción que sonará cuando termine el anuncio. */
    private var indexAfterAd: Int? = null

    // ---- Volumen: fundido entre canciones × fundido del temporizador para dormir ----
    private var trackFade = 1f
    private var sleepFade = 1f
    private var fadeJob: Job? = null
    private var endFadeStarted = false
    private var sleepJob: Job? = null

    // ---- Recuperación cuando una canción falla ----
    /** Canción que ya se reintentó una vez (con un enlace nuevo o en línea). */
    private var retriedTrackId: String? = null
    /** Canciones seguidas que fallaron, para no saltar la cola entera sin fin. */
    private var consecutiveFailures = 0

    // ---- Radio infinita ----
    private val playerPrefs = context.getSharedPreferences("marea_player", Context.MODE_PRIVATE)

    init {
        _uiState.update { it.copy(autoRadio = playerPrefs.getBoolean("auto_radio", true)) }
        EqualizerManager.init(context)
        AudioEffectsManager.init(context)
        VolumeBoostManager.init(context)
        PodcastProgressStore.init(context)
        connectController()
        startProgressTicker()
    }

    private fun connectController() {
        scope.launch {
            runCatching {
                val token = SessionToken(
                    context,
                    ComponentName(context, MareaPlaybackService::class.java)
                )
                val controller = MediaController.Builder(context, token).buildAsync().await()
                mediaController = controller
                controller.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        _uiState.update { it.copy(isPlaying = isPlaying) }
                        if (!isPlaying) savePodcastProgress()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY && !_uiState.value.isAd) {
                            consecutiveFailures = 0
                        }
                        watchForStall(playbackState, controller)
                        _uiState.update {
                            it.copy(
                                isBuffering = playbackState == Player.STATE_BUFFERING,
                                durationMs = controller.duration.coerceAtLeast(0L)
                            )
                        }
                        if (playbackState == Player.STATE_ENDED) {
                            if (_uiState.value.isAd) finishAd() else handleTrackEnded()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (_uiState.value.isAd) {
                            finishAd()
                            return
                        }
                        handlePlaybackFailure(
                            reason = error.localizedMessage,
                            resumeAtMs = controller.currentPosition.coerceAtLeast(0L)
                        )
                    }
                })
            }
        }
    }

    private fun startProgressTicker() {
        scope.launch {
            while (true) {
                val controller = mediaController
                if (controller != null && controller.isPlaying) {
                    val pos = controller.currentPosition.coerceAtLeast(0L)
                    val dur = controller.duration.coerceAtLeast(_uiState.value.durationMs)
                    _position.value = pos
                    if (++podcastTicks % 20 == 0) savePodcastProgress()
                    if (_uiState.value.durationMs != dur) {
                        _uiState.update { it.copy(durationMs = dur) }
                    }
                    maybeStartEndFade(pos, controller.duration)
                }
                delay(250L)
            }
        }
    }

    fun playTrack(track: TrackItem, queue: List<TrackItem> = listOf(track)) {
        cancelRadio()
        originalQueue = queue
        if (_uiState.value.shuffleEnabled && queue.size > 1) {
            val remaining = queue.filter { it.id != track.id }.shuffled()
            activeQueue = listOf(track) + remaining
            currentIndex = 0
        } else {
            activeQueue = queue
            currentIndex = queue.indexOfFirst { it.id == track.id }.takeIf { it >= 0 } ?: 0
        }
        if (_uiState.value.isAd) {
            // La canción elegida suena en cuanto termine el anuncio.
            indexAfterAd = currentIndex
            _uiState.update { it.copy(queue = activeQueue) }
            return
        }
        playAtIndex(currentIndex)
    }

    fun toggleShuffle() {
        val nextShuffle = !_uiState.value.shuffleEnabled
        val currentTrack = if (_uiState.value.isAd) {
            indexAfterAd?.let { activeQueue.getOrNull(it) }
        } else {
            _uiState.value.currentTrack
        }
        if (originalQueue.isNotEmpty()) {
            if (nextShuffle) {
                if (currentTrack != null) {
                    val remaining = originalQueue.filter { it.id != currentTrack.id }.shuffled()
                    activeQueue = listOf(currentTrack) + remaining
                    currentIndex = 0
                } else {
                    activeQueue = originalQueue.shuffled()
                    currentIndex = 0
                }
            } else {
                activeQueue = originalQueue
                currentIndex = if (currentTrack != null) {
                    originalQueue.indexOfFirst { it.id == currentTrack.id }.takeIf { it >= 0 } ?: 0
                } else 0
            }
        }
        if (_uiState.value.isAd && indexAfterAd != null) indexAfterAd = currentIndex
        _uiState.update { it.copy(shuffleEnabled = nextShuffle, queue = activeQueue) }
        prefetchNextTrack()
    }

    fun cycleRepeatMode() {
        val nextMode = when (_uiState.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        _uiState.update { it.copy(repeatMode = nextMode) }
    }

    private fun handleTrackEnded() {
        _uiState.value.currentTrack?.takeIf { it.isPodcast }?.let { PodcastProgressStore.markFinished(it.id) }
        if (activeQueue.isEmpty()) return
        if (_uiState.value.sleepAtTrackEnd) {
            mediaController?.seekTo(0L)
            stopForSleep()
            return
        }
        when (_uiState.value.repeatMode) {
            RepeatMode.ONE -> {
                endFadeStarted = false
                mediaController?.seekTo(0L)
                mediaController?.play()
                fadeTrackTo(1f, FADE_IN_MS)
            }
            RepeatMode.ALL -> {
                currentIndex = (currentIndex + 1) % activeQueue.size
                playAtIndex(currentIndex)
            }
            RepeatMode.OFF -> {
                if (currentIndex + 1 < activeQueue.size) {
                    currentIndex += 1
                    playAtIndex(currentIndex)
                } else if (_uiState.value.autoRadio) {
                    // Se acabó la cola: sigue con música parecida.
                    extendWithRadio(playWhenReady = true)
                } else {
                    _position.value = 0L
                    _uiState.update { it.copy(isPlaying = false, positionMs = 0L) }
                }
            }
        }
    }

    /** Pasa a la siguiente canción. Devuelve false si no se pudo (fin de la cola, anuncio o sin saltos). */
    fun playNext(): Boolean {
        if (activeQueue.isEmpty()) return false
        if (blockedByAd()) return false
        if (!hasNextTrack()) {
            // Al final de la cola, "siguiente" arranca la radio infinita.
            val canRadio = _uiState.value.autoRadio && activeQueue.getOrNull(currentIndex)?.isPodcast != true
            if (!canRadio || !consumeFreeSkip()) return false
            extendWithRadio(playWhenReady = true)
            return true
        }
        if (!consumeFreeSkip()) return false
        currentIndex = if (currentIndex + 1 < activeQueue.size) currentIndex + 1 else 0
        playAtIndex(currentIndex)
        return true
    }

    /**
     * Regresa a la canción anterior. Con [restartFirst], si ya pasaron 3 s solo vuelve al inicio de
     * la canción actual (botón ⏮). Al deslizar la portada se pasa siempre a la anterior.
     */
    fun playPrevious(restartFirst: Boolean = true): Boolean {
        if (blockedByAd()) return false
        val controller = mediaController
        if (restartFirst && controller != null && controller.currentPosition > 3_000L) {
            seekTo(0L)
            return true
        }
        if (activeQueue.isEmpty()) return false
        if (currentIndex - 1 >= 0) {
            currentIndex -= 1
        } else if (_uiState.value.repeatMode == RepeatMode.ALL && activeQueue.size > 1) {
            currentIndex = activeQueue.lastIndex
        } else {
            return false
        }
        playAtIndex(currentIndex)
        return true
    }

    // ---------- Cola ----------

    /** Salta a la canción [index] de la cola (cuenta como un salto en el plan gratis). */
    fun jumpTo(index: Int): Boolean {
        if (index !in activeQueue.indices || index == currentIndex) return false
        if (blockedByAd()) return false
        if (!consumeFreeSkip()) return false
        currentIndex = index
        playAtIndex(index)
        return true
    }

    /** Quita una canción de la cola (no la que suena). */
    fun removeFromQueue(index: Int) {
        if (index !in activeQueue.indices || index == currentIndex) return
        val removed = activeQueue[index]
        activeQueue = activeQueue.filterIndexed { i, _ -> i != index }
        originalQueue = originalQueue.filter { it.id != removed.id }
        if (index < currentIndex) currentIndex -= 1
        if (indexAfterAd != null && index < indexAfterAd!!) indexAfterAd = indexAfterAd!! - 1
        _uiState.update { it.copy(queue = activeQueue) }
        prefetchNextTrack()
    }

    fun setAutoRadio(enabled: Boolean) {
        playerPrefs.edit().putBoolean("auto_radio", enabled).apply()
        _uiState.update { it.copy(autoRadio = enabled) }
        if (enabled && currentIndex == activeQueue.lastIndex) extendWithRadio(playWhenReady = false)
    }

    /**
     * Radio infinita: agrega a la cola canciones parecidas a la que suena (relacionadas de YouTube).
     * Con [playWhenReady] además pasa a la primera nueva (la cola ya había terminado).
     * Idea tomada de Sonora y AURA Music.
     */
    private fun extendWithRadio(playWhenReady: Boolean) {
        val running = radioJob
        if (running?.isActive == true) {
            // Ya se estaban buscando (desde la última canción): al terminar, pasa a la siguiente.
            if (playWhenReady) {
                val from = currentIndex
                scope.launch {
                    running.join()
                    if (currentIndex == from && from + 1 < activeQueue.size) {
                        currentIndex = from + 1
                        playAtIndex(currentIndex)
                    }
                }
            }
            return
        }
        val seed = activeQueue.getOrNull(currentIndex) ?: return
        // Los podcasts no siguen con canciones parecidas.
        if (seed.isPodcast) {
            if (playWhenReady) _uiState.update { it.copy(isPlaying = false, positionMs = 0L) }
            return
        }
        radioJob = scope.launch {
            _uiState.update { it.copy(isExtendingRadio = true) }
            val related = runCatching {
                // RadioQueue quita versiones repetidas y, sin internet, sigue con tus descargas.
                radioQueue?.similarTo(seed, activeQueue, RADIO_BATCH) ?: run {
                    val url = seed.sourceUrl.ifBlank {
                        extractorRepo.searchMusic("${seed.artist} ${seed.cleanTitle}", originalsOnly = true)
                            .firstOrNull()?.sourceUrl.orEmpty()
                    }
                    if (url.isBlank()) emptyList() else extractorRepo.getRelatedTracks(url)
                }
            }.getOrDefault(emptyList())
            val known = activeQueue.map { it.id }.toSet()
            val fresh = related
                .filter { it.id !in known && com.marea.music.data.metadata.SongFilter.isSong(it) }
                .take(RADIO_BATCH)
            _uiState.update { it.copy(isExtendingRadio = false) }
            if (fresh.isEmpty()) {
                if (playWhenReady) _uiState.update { it.copy(isPlaying = false, positionMs = 0L) }
                return@launch
            }
            activeQueue = activeQueue + fresh
            originalQueue = originalQueue + fresh
            _uiState.update { it.copy(queue = activeQueue) }
            if (playWhenReady) {
                currentIndex += 1
                playAtIndex(currentIndex)
            } else {
                prefetchNextTrack()
            }
        }
    }

    private fun cancelRadio() {
        radioJob?.cancel()
        radioJob = null
        if (_uiState.value.isExtendingRadio) _uiState.update { it.copy(isExtendingRadio = false) }
    }

    private fun hasNextTrack(): Boolean =
        currentIndex + 1 < activeQueue.size ||
            (_uiState.value.repeatMode == RepeatMode.ALL && activeQueue.isNotEmpty())

    fun togglePlayPause() {
        val controller = mediaController ?: return
        if (controller.isPlaying) controller.pause() else controller.play()
    }

    fun pause() {
        mediaController?.pause()
    }

    /** Pausa y muestra un aviso (por ejemplo, la cuenta empezó a sonar en otro dispositivo). */
    fun pauseWithMessage(message: String) {
        mediaController?.pause()
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun seekTo(positionMs: Long) {
        if (_uiState.value.isAd) return
        mediaController?.seekTo(positionMs)
        _uiState.update { it.copy(positionMs = positionMs) }
        _position.value = positionMs
        // Si ya se estaba apagando el final de la canción y el usuario regresa, vuelve el volumen.
        if (endFadeStarted || trackFade < 1f) {
            endFadeStarted = false
            fadeTrackTo(1f, FADE_IN_MS)
        }
    }

    fun refreshTrackMetadata(updatedTrack: TrackItem, replayAudio: Boolean = false) {
        originalQueue = originalQueue.map { if (it.id == updatedTrack.id) updatedTrack else it }
        activeQueue = activeQueue.map { if (it.id == updatedTrack.id) updatedTrack else it }
        if (_uiState.value.currentTrack?.id == updatedTrack.id) {
            _uiState.update {
                it.copy(
                    currentTrack = updatedTrack,
                    queue = activeQueue,
                    durationMs = if (replayAudio) updatedTrack.durationSeconds * 1000L else it.durationMs
                )
            }
            if (replayAudio) {
                playAtIndex(currentIndex, countForAds = false)
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    // ---------- Plan gratis / Premium ----------

    /** Lo actualiza la app según la suscripción de la cuenta. */
    fun setPremium(value: Boolean) {
        EqualizerManager.setPremium(value)
        AudioEffectsManager.setPremium(value)
        if (premium == value) return
        premium = value
        _uiState.update { it.copy(isPremium = value) }
        if (value && _uiState.value.isAd) finishAd()
    }

    private fun blockedByAd(): Boolean {
        if (!_uiState.value.isAd) return false
        _uiState.update { it.copy(errorMessage = "Tu música sigue después del anuncio") }
        return true
    }

    /** Plan gratis: máximo [FREE_SKIPS_PER_HOUR] saltos por hora. Devuelve false si ya no quedan. */
    private fun consumeFreeSkip(): Boolean {
        if (premium) return true
        val now = System.currentTimeMillis()
        val recent = freePrefs.getString(KEY_SKIPS, "").orEmpty()
            .split(",")
            .mapNotNull { it.toLongOrNull() }
            .filter { now - it < HOUR_MS }
        if (recent.size >= FREE_SKIPS_PER_HOUR) {
            val minutes = ((HOUR_MS - (now - recent.min())) / 60_000L + 1).coerceAtLeast(1L)
            _uiState.update {
                it.copy(
                    errorMessage = "Llegaste al límite de $FREE_SKIPS_PER_HOUR saltos por hora. " +
                        "Podrás saltar de nuevo en $minutes min, o hazte Premium para saltar sin límite."
                )
            }
            return false
        }
        freePrefs.edit().putString(KEY_SKIPS, (recent + now).joinToString(",")).apply()
        return true
    }

    private fun playAd(nextIndex: Int) {
        val controller = mediaController ?: return
        playJob?.cancel()
        prefetchJob?.cancel()
        indexAfterAd = nextIndex
        songsSinceAd = 0
        val resId = AD_RESOURCES[nextAd]
        nextAd = (nextAd + 1) % AD_RESOURCES.size

        _position.value = 0L
        _uiState.update {
            it.copy(
                currentTrack = AD_TRACK,
                queue = activeQueue,
                isAd = true,
                isBuffering = true,
                positionMs = 0L,
                durationMs = 0L,
                errorMessage = null
            )
        }
        val mediaItem = MediaItem.Builder()
            .setMediaId(AD_TRACK.id)
            .setUri(Uri.parse("android.resource://${context.packageName}/$resId"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(AD_TRACK.title)
                    .setArtist(AD_TRACK.artist)
                    .build()
            )
            .build()
        fadeJob?.cancel()
        trackFade = 1f
        endFadeStarted = false
        applyVolume()
        AudioEffectsManager.setAdPlaying(true)
        controller.setMediaItem(mediaItem)
        controller.prepare()
        controller.play()
    }

    private fun finishAd() {
        val next = indexAfterAd ?: currentIndex
        indexAfterAd = null
        AudioEffectsManager.setAdPlaying(false)
        _uiState.update { it.copy(isAd = false) }
        currentIndex = next
        playAtIndex(next, countForAds = false)
    }

    private fun playAtIndex(
        index: Int,
        countForAds: Boolean = true,
        isRetry: Boolean = false,
        startAtMs: Long = 0L
    ) {
        val track = activeQueue.getOrNull(index) ?: return
        savePodcastProgress()
        if (countForAds && !premium) {
            if (songsSinceAd >= SONGS_BETWEEN_ADS && mediaController != null) {
                playAd(index)
                return
            }
            songsSinceAd += 1
        }
        if (!isRetry) retriedTrackId = null
        playJob?.cancel()
        prefetchJob?.cancel()

        // Fundido corto: la canción que suena se apaga mientras se prepara la siguiente.
        val wasPlaying = mediaController?.isPlaying == true && !_uiState.value.isAd
        if (wasPlaying) fadeTrackTo(0f, FADE_OUT_MS)

        playJob = scope.launch {
            // La barra vuelve a 0 al instante; la canción anterior se apaga con el fundido.
            _position.value = 0L
            _uiState.update {
                it.copy(
                    currentTrack = track,
                    queue = activeQueue,
                    isAd = false,
                    isBuffering = true,
                    positionMs = startAtMs,
                    durationMs = track.durationSeconds * 1000L,
                    errorMessage = null
                )
            }
            try {
                // En el reintento se pide audio en línea con un enlace nuevo: si falló el archivo
                // descargado, probablemente está dañado.
                val playableUri = kotlinx.coroutines.withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) { resolvePlayableUri(track, preferStream = isRetry) }
                } ?: throw IllegalStateException("No se pudo cargar \"${track.cleanTitle.ifBlank { track.title }}\" a tiempo")
                val mediaItem = mediaItemFor(track, playableUri)

                val controller = mediaController ?: return@launch
                // Los episodios de podcast siguen desde donde te quedaste.
                val startMs = if (startAtMs == 0L && track.isPodcast) PodcastProgressStore.resumePositionMs(track.id) else startAtMs
                if (startMs > 0L) _position.value = startMs
                if (wasPlaying) fadeJob?.join()
                fadeJob?.cancel()
                trackFade = 0f
                endFadeStarted = false
                applyVolume()
                controller.setMediaItem(mediaItem, startMs)
                controller.prepare()
                controller.play()
                fadeTrackTo(1f, FADE_IN_MS)
                if (!isRetry && !track.isPodcast) history?.record(track)

                // Última de la cola: se buscan parecidas con tiempo para que "siguiente" ya funcione.
                if (currentIndex == activeQueue.lastIndex && _uiState.value.autoRadio &&
                    _uiState.value.repeatMode == RepeatMode.OFF
                ) {
                    extendWithRadio(playWhenReady = false)
                }
                prefetchNextTrack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handlePlaybackFailure(reason = e.message, resumeAtMs = startAtMs)
            }
        }
    }

    private fun mediaItemFor(track: TrackItem, uri: Uri): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.cleanTitle.ifBlank { track.title })
            .setArtist(track.artist)
            .setAlbumTitle(track.album.ifBlank { null })
            .setArtworkUri(track.bestCoverUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    /**
     * Android Auto (u otro control externo) pidió [track] de [queue]: se deja lista la cola de
     * Marea y se devuelve la canción con su audio para que la sesión la ponga en el reproductor.
     * Siguiente/anterior siguen pasando por la cola de Marea.
     */
    suspend fun prepareExternal(track: TrackItem, queue: List<TrackItem>): MediaItem {
        cancelRadio()
        playJob?.cancel()
        prefetchJob?.cancel()
        fadeJob?.cancel()
        retriedTrackId = null
        originalQueue = queue.ifEmpty { listOf(track) }
        activeQueue = originalQueue
        currentIndex = activeQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        _uiState.update {
            it.copy(
                currentTrack = track,
                queue = activeQueue,
                isAd = false,
                isBuffering = true,
                positionMs = 0L,
                durationMs = track.durationSeconds * 1000L,
                errorMessage = null
            )
        }
        AudioEffectsManager.setAdPlaying(false)
        val uri = resolvePlayableUri(track)
        trackFade = 1f
        endFadeStarted = false
        applyVolume()
        history?.record(track)
        prefetchNextTrack()
        return mediaItemFor(track, uri)
    }

    /**
     * Una canción no se pudo reproducir. Primero se reintenta una vez pidiendo un enlace nuevo (o en
     * línea, si el archivo descargado está dañado) desde el mismo segundo; si vuelve a fallar se pasa
     * a la siguiente de la cola en lugar de quedarse detenido.
     */
    private fun handlePlaybackFailure(reason: String?, resumeAtMs: Long) {
        val track = activeQueue.getOrNull(currentIndex) ?: run {
            showStopError(reason)
            return
        }
        if (retriedTrackId != track.id) {
            retriedTrackId = track.id
            extractorRepo.forgetStream(track.sourceUrl)
            playAtIndex(
                currentIndex,
                countForAds = false,
                isRetry = true,
                startAtMs = resumeAtMs
            )
            return
        }
        consecutiveFailures += 1
        val canSkip = activeQueue.size > 1 &&
            hasNextTrack() &&
            consecutiveFailures < MAX_CONSECUTIVE_FAILURES.coerceAtMost(activeQueue.size)
        if (!canSkip) {
            showStopError(reason)
            return
        }
        val name = track.cleanTitle.ifBlank { track.title }
        currentIndex = if (currentIndex + 1 < activeQueue.size) currentIndex + 1 else 0
        playAtIndex(currentIndex)
        _uiState.update { it.copy(errorMessage = "No se pudo reproducir \"$name\". Pasamos a la siguiente.") }
    }

    private fun showStopError(reason: String?) {
        // La canción anterior pudo quedar sonando en silencio tras el fundido: se detiene.
        mediaController?.pause()
        fadeJob?.cancel()
        trackFade = 1f
        applyVolume()
        _uiState.update {
            it.copy(
                isBuffering = false,
                isPlaying = false,
                errorMessage = reason?.takeIf { r -> r.isNotBlank() } ?: "No se pudo reproducir la canción"
            )
        }
    }

    /**
     * Si la canción lleva más de [STALL_MS] cargando (enlace lento o vencido), se pide un enlace
     * nuevo una vez y sigue desde el mismo segundo.
     */
    private fun watchForStall(state: Int, controller: MediaController) {
        stallJob?.cancel()
        if (state != Player.STATE_BUFFERING || _uiState.value.isAd) return
        val track = _uiState.value.currentTrack ?: return
        if (track.isPodcast || retriedTrackId == track.id) return
        stallJob = scope.launch {
            delay(STALL_MS)
            if (controller.playbackState == Player.STATE_BUFFERING && _uiState.value.currentTrack?.id == track.id &&
                retriedTrackId != track.id
            ) {
                handlePlaybackFailure(
                    reason = "La canción tardaba en cargar",
                    resumeAtMs = controller.currentPosition.coerceAtLeast(0L)
                )
            }
        }
    }

    // ---------- Volumen y fundidos ----------

    private fun applyVolume() {
        mediaController?.volume = (trackFade * sleepFade).coerceIn(0f, 1f)
    }

    /** Lleva el volumen de la canción a [target] en [durationMs], sin cortes bruscos. */
    private fun fadeTrackTo(target: Float, durationMs: Long) {
        fadeJob?.cancel()
        val from = trackFade
        fadeJob = scope.launch {
            val steps = (durationMs / FADE_STEP_MS).coerceAtLeast(1L).toInt()
            for (i in 1..steps) {
                trackFade = from + (target - from) * (i.toFloat() / steps)
                applyVolume()
                delay(FADE_STEP_MS)
            }
            trackFade = target
            applyVolume()
        }
    }

    /** Apaga suavemente los últimos instantes de la canción (más largo si el temporizador espera el final). */
    private fun maybeStartEndFade(positionMs: Long, durationMs: Long) {
        if (endFadeStarted || _uiState.value.isAd || durationMs <= 0L) return
        val window = if (_uiState.value.sleepAtTrackEnd) SLEEP_FADE_MS else END_FADE_MS
        val remaining = durationMs - positionMs
        if (remaining in 1..window) {
            endFadeStarted = true
            fadeTrackTo(0f, remaining)
        }
    }

    // ---------- Temporizador para dormir ----------

    /** Detiene la música dentro de [minutes] minutos, bajando el volumen poco a poco al final. */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        restoreSleepVolume()
        val endsAt = System.currentTimeMillis() + minutes * 60_000L
        _uiState.update { it.copy(sleepEndsAtMs = endsAt, sleepAtTrackEnd = false) }
        sleepJob = scope.launch {
            while (true) {
                val remaining = endsAt - System.currentTimeMillis()
                if (remaining <= 0L) break
                if (remaining <= SLEEP_FADE_MS) {
                    sleepFade = remaining.toFloat() / SLEEP_FADE_MS
                    applyVolume()
                    delay(FADE_STEP_MS * 4)
                } else {
                    delay(minOf(1_000L, remaining - SLEEP_FADE_MS))
                }
            }
            stopForSleep()
        }
    }

    /** Detiene la música cuando termine la canción que está sonando. */
    fun setSleepAtTrackEnd() {
        sleepJob?.cancel()
        restoreSleepVolume()
        _uiState.update { it.copy(sleepEndsAtMs = null, sleepAtTrackEnd = true) }
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        restoreSleepVolume()
        if (endFadeStarted && _uiState.value.sleepAtTrackEnd) {
            endFadeStarted = false
            fadeTrackTo(1f, FADE_IN_MS)
        }
        _uiState.update { it.copy(sleepEndsAtMs = null, sleepAtTrackEnd = false) }
    }

    private fun restoreSleepVolume() {
        if (sleepFade != 1f) {
            sleepFade = 1f
            applyVolume()
        }
    }

    private fun stopForSleep() {
        sleepJob = null
        mediaController?.pause()
        fadeJob?.cancel()
        sleepFade = 1f
        trackFade = 1f
        endFadeStarted = false
        applyVolume()
        _uiState.update {
            it.copy(
                isPlaying = false,
                sleepEndsAtMs = null,
                sleepAtTrackEnd = false,
                errorMessage = "Temporizador terminado. Que descanses."
            )
        }
    }

    private fun savePodcastProgress() {
        val track = _uiState.value.currentTrack?.takeIf { it.isPodcast } ?: return
        val controller = mediaController ?: return
        if (controller.currentMediaItem?.mediaId != track.id) return
        val pos = controller.currentPosition.coerceAtLeast(0L)
        if (pos < 5_000L) return
        PodcastProgressStore.save(track.id, pos, controller.duration.coerceAtLeast(_uiState.value.durationMs))
    }

    /**
     * Prepara las 2 siguientes canciones: busca su audio y baja el inicio a la caché,
     * así "siguiente" (en la app o en los audífonos) arranca casi al instante.
     */
    private fun prefetchNextTrack() {
        if (activeQueue.isEmpty()) return
        val upcoming = (1..PREFETCH_AHEAD).mapNotNull { step ->
            val i = currentIndex + step
            when {
                i < activeQueue.size -> activeQueue[i]
                _uiState.value.repeatMode == RepeatMode.ALL && activeQueue.isNotEmpty() -> activeQueue[i % activeQueue.size]
                else -> null
            }
        }.filter { !it.isPodcast && it.localUri.isNullOrBlank() && it.localFilePath.isNullOrBlank() }
            .distinctBy { it.id }
        if (upcoming.isEmpty()) return

        prefetchJob?.cancel()
        prefetchJob = scope.launch(Dispatchers.IO) {
            for (next in upcoming) {
                runCatching {
                    val sourceUrl = sourceUrlFor(next) ?: return@runCatching
                    val streamUrl = extractorRepo.resolveFastStreamingAudioUrl(sourceUrl)
                    AudioPrecache.precache(context, streamUrl)
                }
            }
        }
    }

    /** Fuente de YouTube de la canción; si no tiene, la busca una sola vez y la recuerda. */
    private suspend fun sourceUrlFor(track: TrackItem, fresh: Boolean = false): String? {
        if (track.sourceUrl.isNotBlank()) return track.sourceUrl
        if (!fresh) resolvedSources[track.id]?.let { return it }
        val found = extractorRepo.searchMusic("${track.artist} ${track.cleanTitle}", originalsOnly = true)
            .firstOrNull()?.sourceUrl?.takeIf { it.isNotBlank() } ?: return null
        resolvedSources[track.id] = found
        return found
    }

    /**
     * Archivo descargado si existe y se puede leer; si no, el audio en línea. Con [preferStream] se
     * salta el archivo (por ejemplo, porque está dañado) y pide un enlace nuevo.
     */
    private suspend fun resolvePlayableUri(track: TrackItem, preferStream: Boolean = false): Uri {
        if (track.isPodcast) return Uri.parse(track.sourceUrl)
        if (!preferStream) {
            track.localUri?.takeIf { it.isNotBlank() }?.let { uriStr ->
                val parsed = Uri.parse(uriStr)
                if (isLocalUriReadable(parsed)) return parsed
            }
            track.localFilePath?.takeIf { it.isNotBlank() }?.let { path ->
                val file = java.io.File(path)
                if (file.exists() && file.length() > 0L) return Uri.fromFile(file)
            }
        }
        val sourceUrl = sourceUrlFor(track, fresh = preferStream)
            ?: throw IllegalStateException("No se encontró audio para ${track.cleanTitle}")
        if (preferStream) extractorRepo.forgetStream(sourceUrl)
        val streamUrl = extractorRepo.resolveFastStreamingAudioUrl(sourceUrl)
        return Uri.parse(streamUrl)
    }

    private fun isLocalUriReadable(uri: Uri): Boolean {
        return when (uri.scheme) {
            "content" -> runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            "file" -> uri.path?.let { java.io.File(it).let { f -> f.exists() && f.length() > 0L } } ?: false
            else -> false
        }
    }

    private companion object {
        const val FREE_PREFS = "marea_free"
        const val KEY_SKIPS = "skips"
        const val HOUR_MS = 60L * 60L * 1000L

        /** Plan gratis: saltos permitidos por hora. */
        const val FREE_SKIPS_PER_HOUR = 6

        /** Plan gratis: un anuncio cada tantas canciones. */
        const val SONGS_BETWEEN_ADS = 3

        /** Fundido al cambiar de canción. */
        const val FADE_OUT_MS = 220L
        const val FADE_IN_MS = 450L
        const val END_FADE_MS = 1_200L
        const val FADE_STEP_MS = 30L

        /** Temporizador para dormir: el volumen baja durante los últimos segundos. */
        const val SLEEP_FADE_MS = 8_000L

        /** Canciones seguidas que pueden fallar antes de detenerse. */
        const val MAX_CONSECUTIVE_FAILURES = 4

        /** Carga máxima antes de pedir un enlace nuevo, y tiempo máximo para encontrar el audio. */
        const val STALL_MS = 8_000L
        const val RESOLVE_TIMEOUT_MS = 20_000L

        /** Canciones que agrega la radio infinita cada vez. */
        const val RADIO_BATCH = 15
        /** Canciones que se preparan por adelantado. */
        const val PREFETCH_AHEAD = 2

        val AD_RESOURCES = intArrayOf(
            R.raw.marea_ad_1,
            R.raw.marea_ad_2,
            R.raw.marea_ad_3,
            R.raw.marea_ad_4,
            R.raw.marea_ad_5
        )

        val AD_TRACK = TrackItem(
            id = "marea_ad",
            title = "Anuncio",
            cleanTitle = "Anuncio",
            artist = "Tu música sigue en unos segundos",
            sourceUrl = ""
        )
    }
}
