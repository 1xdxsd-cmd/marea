@file:OptIn(kotlinx.coroutines.FlowPreview::class)

package com.marea.music.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.marea.music.AppContainer
import com.marea.music.data.extractor.ParsedYouTubeInput
import com.marea.music.data.history.ListeningHistory
import com.marea.music.data.history.TopArtist
import com.marea.music.data.extractor.YouTubeUrlParser
import com.marea.music.data.local.PlaylistEntity
import com.marea.music.data.local.PlaylistTrackCrossRef
import com.marea.music.data.local.TrackEntity
import com.marea.music.data.metadata.TitleCleaner
import com.marea.music.domain.model.DownloadStatus
import com.marea.music.domain.model.LocalPlaylist
import com.marea.music.domain.model.LyricsResult
import com.marea.music.domain.model.PlaylistPreview
import com.marea.music.domain.model.PlaylistResult
import com.marea.music.domain.model.TrackItem
import com.marea.music.player.PlaybackUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val originalsOnly: Boolean = true,
    val isLoading: Boolean = false,
    val error: String? = null,
    val results: List<TrackItem> = emptyList(),
    /** Playlists de YouTube que coinciden con la búsqueda. */
    val playlists: List<PlaylistResult> = emptyList(),
    val playlistPreview: PlaylistPreview? = null,
    val selectedPlaylistIds: Set<String> = emptySet(),
    val infoMessage: String? = null
)

data class ArtistUiState(
    val artistName: String,
    val downloadedTracks: List<TrackItem> = emptyList(),
    val recommendedTracks: List<TrackItem> = emptyList(),
    val isLoadingRecommendations: Boolean = false
)

class MareaViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val dao = container.database.mareaDao()

    private val _searchState = MutableStateFlow(SearchUiState())
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    private val _lyricsState = MutableStateFlow<LyricsResult?>(null)
    val lyricsState: StateFlow<LyricsResult?> = _lyricsState.asStateFlow()

    private val _isLoadingLyrics = MutableStateFlow(false)
    val isLoadingLyrics: StateFlow<Boolean> = _isLoadingLyrics.asStateFlow()

    /** Traducción de la letra (una por línea sincronizada, o por línea de texto si no hay tiempos). */
    private val _lyricsTranslation = MutableStateFlow<List<String>?>(null)
    val lyricsTranslation: StateFlow<List<String>?> = _lyricsTranslation.asStateFlow()

    private val _showTranslation = MutableStateFlow(false)
    val showTranslation: StateFlow<Boolean> = _showTranslation.asStateFlow()

    private val _isTranslating = MutableStateFlow(false)
    val isTranslating: StateFlow<Boolean> = _isTranslating.asStateFlow()

    /** Ajuste de sincronía de la letra para la canción actual (positivo = la letra va antes). */
    private val _lyricsOffsetMs = MutableStateFlow(0L)
    val lyricsOffsetMs: StateFlow<Long> = _lyricsOffsetMs.asStateFlow()

    private val lyricsPrefs = container.appContext.getSharedPreferences("marea_lyrics", android.content.Context.MODE_PRIVATE)
    private var lyricsTrackId: String? = null
    private var translateJob: Job? = null

    private val _rawRecommendations = MutableStateFlow<List<TrackItem>>(emptyList())
    private val _isLoadingRecommendations = MutableStateFlow(false)
    val isLoadingRecommendations: StateFlow<Boolean> = _isLoadingRecommendations.asStateFlow()

    private val _selectedArtistName = MutableStateFlow<String?>(null)
    private val _rawArtistRecs = MutableStateFlow<List<TrackItem>>(emptyList())
    private val _isLoadingArtistRecs = MutableStateFlow(false)

    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    private var searchJob: Job? = null
    private var enrichJob: Job? = null
    private var recommendJob: Job? = null
    private var artistJob: Job? = null
    private var lyricsJob: Job? = null
    private var artistMixJob: Job? = null
    private var searchGeneration = 0L

    val playbackState: StateFlow<PlaybackUiState> = container.playerController.uiState

    // ---- Tu top: lo que más has escuchado y canciones de esos artistas ----

    val topArtists: StateFlow<List<TopArtist>> = container.listeningHistory.entries
        .map { ListeningHistory.topArtistsOf(it, limit = 12) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _artistMix = MutableStateFlow<List<TrackItem>>(emptyList())
    private val _isLoadingArtistMix = MutableStateFlow(false)
    val isLoadingArtistMix: StateFlow<Boolean> = _isLoadingArtistMix.asStateFlow()

    val allSavedTracksMap: StateFlow<Map<String, TrackItem>> = dao.observeAllTracks()
        .map { list -> list.associate { it.id to it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Canciones de una lista ya resueltas a su id de YouTube (id original -> id descargado). */
    private val _resolvedIds = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Canciones a las que se les tocó descargar y aún buscan su fuente. */
    private val _resolvingIds = MutableStateFlow<Set<String>>(emptySet())

    /** Todo lo necesario para saber el estado de descarga de cualquier canción en cualquier lista. */
    private class SavedIndex(
        val byId: Map<String, TrackItem>,
        val byNormalized: Map<String, TrackItem>,
        val aliases: Map<String, String>,
        val resolving: Set<String>
    ) {
        fun match(track: TrackItem): TrackItem? =
            byId[track.id]?.takeIf { it.downloadStatus != DownloadStatus.NONE }
                ?: aliases[track.id]?.let { byId[it] }
                ?: byNormalized[normalizedKey(track)]
                ?: byId[track.id]

        /** La canción con el estado de descarga real (en cola, descargando, descargada...). */
        fun sync(track: TrackItem): TrackItem {
            val saved = match(track)
            if (saved == null || saved.downloadStatus == DownloadStatus.NONE) {
                return if (track.id in resolving) {
                    track.copy(downloadStatus = DownloadStatus.QUEUED, downloadProgress = 0)
                } else track
            }
            return track.copy(
                downloadStatus = saved.downloadStatus,
                downloadProgress = saved.downloadProgress,
                localUri = saved.localUri,
                localFilePath = saved.localFilePath,
                hdCoverUrl = track.hdCoverUrl.ifBlank { saved.hdCoverUrl }
            )
        }
    }

    private val savedIndex: StateFlow<SavedIndex> = combine(
        allSavedTracksMap,
        _resolvedIds,
        _resolvingIds
    ) { map, aliases, resolving ->
        SavedIndex(
            byId = map,
            byNormalized = map.values
                .filter { it.downloadStatus != DownloadStatus.NONE }
                .associateBy { normalizedKey(it) },
            aliases = aliases,
            resolving = resolving
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SavedIndex(emptyMap(), emptyMap(), emptyMap(), emptySet()))

    val downloadedTracks: StateFlow<List<TrackItem>> = dao.observeDownloadedTracks()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeDownloads: StateFlow<List<TrackItem>> = dao.observeActiveAndFailedDownloads()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val localPlaylists: StateFlow<List<LocalPlaylist>> = dao.observePlaylistsWithTracks()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Tus canciones más escuchadas, con el estado de descarga al día. */
    val topTracks: StateFlow<List<TrackItem>> = combine(
        container.listeningHistory.entries,
        savedIndex
    ) { entries, index ->
        entries
            .sortedWith(compareByDescending<com.marea.music.data.history.PlayedTrack> { it.plays }.thenByDescending { it.lastPlayed })
            .take(10)
            .map { index.sync(it.track) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Lo último que escuchaste, de lo más reciente a lo más antiguo. */
    val recentTracks: StateFlow<List<TrackItem>> = combine(
        container.listeningHistory.entries,
        allSavedTracksMap
    ) { entries, savedMap ->
        entries.sortedByDescending { it.lastPlayed }.take(15).map { savedMap[it.track.id] ?: it.track }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Tus canciones más escuchadas de este mes. */
    val monthTopTracks: StateFlow<List<TrackItem>> = combine(
        container.listeningHistory.entries,
        allSavedTracksMap
    ) { entries, savedMap ->
        val month = com.marea.music.data.history.currentMonthKey()
        entries
            .filter { it.monthKey == month && it.monthPlays > 0 }
            .sortedWith(compareByDescending<com.marea.music.data.history.PlayedTrack> { it.monthPlays }.thenByDescending { it.lastPlayed })
            .take(10)
            .map { savedMap[it.track.id] ?: it.track }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * "Tu mezcla de la mañana / tarde / noche": lo que más escuchas, lo reciente y las
     * recomendaciones, revueltos de forma estable durante cada parte del día.
     */
    val dayMix: StateFlow<List<TrackItem>> = combine(
        container.listeningHistory.entries,
        _rawRecommendations,
        allSavedTracksMap
    ) { entries, recs, savedMap ->
        val top = entries.sortedByDescending { it.plays }.take(12).map { it.track }
        val recent = entries.sortedByDescending { it.lastPlayed }.take(8).map { it.track }
        val pool = com.marea.music.data.metadata.SongFilter.distinctSongs((top + recent + recs.take(12)).distinctBy { it.id })
        if (pool.size < 4) return@combine emptyList()
        val c = java.util.Calendar.getInstance()
        val seed = c.get(java.util.Calendar.DAY_OF_YEAR) * 10 + dayPartIndex(c.get(java.util.Calendar.HOUR_OF_DAY))
        pool.shuffled(java.util.Random(seed.toLong())).take(20).map { savedMap[it.id] ?: it }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Canciones nuevas de los artistas que más escuchas. */
    val artistMix: StateFlow<List<TrackItem>> = combine(_artistMix, savedIndex) { mix, index ->
        mix.map { index.sync(it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Syncs recommendation download status with Room (matching by ID or normalized artist+title).
     */
    val recommendations: StateFlow<List<TrackItem>> = combine(
        _rawRecommendations,
        savedIndex
    ) { recs, index ->
        recs.map { rec -> index.syncKeepingSource(rec) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Tus canciones más escuchadas de esta semana (base de "Tu radio semanal"). */
    val weekTopTracks: StateFlow<List<TrackItem>> = combine(
        container.listeningHistory.entries,
        savedIndex
    ) { entries, index ->
        val week = com.marea.music.data.history.currentWeekKey()
        entries
            .filter { it.weekKey == week && it.weekPlays > 0 }
            .sortedWith(compareByDescending<com.marea.music.data.history.PlayedTrack> { it.weekPlays }.thenByDescending { it.lastPlayed })
            .take(10)
            .map { index.sync(it.track) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Artistas parecidos a los que más escuchas (para "Artistas similares" en Inicio). */
    private val _similarArtists = MutableStateFlow<List<TopArtist>>(emptyList())
    val similarArtists: StateFlow<List<TopArtist>> = _similarArtists.asStateFlow()

    /** Artistas parecidos al de la página de artista abierta. */
    private val _artistSimilar = MutableStateFlow<List<TopArtist>>(emptyList())
    val artistSimilar: StateFlow<List<TopArtist>> = _artistSimilar.asStateFlow()

    /** Fotos oficiales de artistas (Deezer, 1000×1000): nítidas en vez de miniaturas de video. */
    private val _artistPhotos = MutableStateFlow<Map<String, String>>(emptyMap())
    val artistPhotos: StateFlow<Map<String, String>> = _artistPhotos.asStateFlow()
    private val photoRequests = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Pide (una sola vez) la foto de cada artista que aún no la tenga. */
    fun ensureArtistPhotos(names: List<String>) {
        names.forEach { raw ->
            val key = TitleCleaner.normalizeForMatching(TitleCleaner.extractPrimaryArtist(raw).ifBlank { raw })
            if (key.isBlank() || !photoRequests.add(key)) return@forEach
            viewModelScope.launch {
                val photo = runCatching { container.recommendationEngine.findDeezerArtist(raw)?.picture }.getOrNull()
                if (!photo.isNullOrBlank()) _artistPhotos.update { it + (key to photo) }
            }
        }
    }

    /** La foto nítida de [name] si ya la tenemos. */
    fun artistPhotoKey(name: String): String =
        TitleCleaner.normalizeForMatching(TitleCleaner.extractPrimaryArtist(name).ifBlank { name })

    private val similarCache = java.util.concurrent.ConcurrentHashMap<String, List<TopArtist>>()
    /** Canciones con las que se descubrió cada artista similar (respaldo para su radio). */
    private val similarSongs = java.util.concurrent.ConcurrentHashMap<String, List<TrackItem>>()
    private var similarJob: Job? = null
    private var radioPrepJob: Job? = null

    val artistState: StateFlow<ArtistUiState?> = combine(
        _selectedArtistName,
        downloadedTracks,
        _rawArtistRecs,
        _isLoadingArtistRecs,
        savedIndex
    ) { artistName, downloaded, rawRecs, loadingRecs, index ->
        if (artistName.isNullOrBlank()) return@combine null

        val downloadedOfArtist = downloaded.filter { track ->
            TitleCleaner.isExplicitArtistMatch(
                targetArtist = artistName,
                candidateArtist = track.artist,
                candidateTitle = track.title
            )
        }
        val syncedRecs = rawRecs.map { rec -> index.syncKeepingSource(rec) }

        ArtistUiState(
            artistName = artistName,
            downloadedTracks = downloadedOfArtist,
            recommendedTracks = syncedRecs,
            isLoadingRecommendations = loadingRecs
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // La letra sigue a la canción que suena, también con siguiente/anterior y audífonos.
        viewModelScope.launch {
            container.playerController.uiState
                .map { state -> state.currentTrack?.takeIf { !state.isAd && !it.isPodcast } }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collect { track -> loadLyricsFor(track) }
        }
        // "De tus artistas" se actualiza cuando cambian tus artistas más escuchados.
        viewModelScope.launch {
            topArtists
                .map { list -> list.take(3).map { it.name } }
                .distinctUntilChanged()
                .collect {
                    refreshArtistMix()
                    refreshSimilarArtists()
                    ensureArtistPhotos(topArtists.value.take(10).map { a -> a.name })
                }
        }
    }

    init {
        viewModelScope.launch {
            downloadedTracks
                .map { list -> list.map { it.id }.toSet() }
                .distinctUntilChanged()
                .collect {
                    if (_rawRecommendations.value.isEmpty() || downloadedTracks.value.isNotEmpty()) {
                        refreshRecommendations()
                    }
                }
        }
    }

    /** Mezcla canciones de tus 3 artistas más escuchados que todavía no están en tu top. */
    fun refreshArtistMix() {
        val artists = topArtists.value.take(3).map { it.name }
        if (artists.isEmpty()) {
            _artistMix.value = emptyList()
            return
        }
        artistMixJob?.cancel()
        artistMixJob = viewModelScope.launch {
            _isLoadingArtistMix.value = true
            val known = container.listeningHistory.entries.value.map { it.track } + downloadedTracks.value
            val perArtist = artists.map { name ->
                async {
                    runCatching {
                        container.recommendationEngine.recommendStrictForArtist(
                            rawArtist = name,
                            downloadedTracks = known,
                            limit = 8
                        )
                    }.getOrDefault(emptyList())
                }
            }.awaitAll()
            // Intercala: una de cada artista por turno.
            val mixed = mutableListOf<TrackItem>()
            val maxLen = perArtist.maxOfOrNull { it.size } ?: 0
            for (i in 0 until maxLen) perArtist.forEach { list -> list.getOrNull(i)?.let(mixed::add) }
            _artistMix.value = mixed.distinctBy { it.id }.take(18)
            _isLoadingArtistMix.value = false
        }
    }

    // --- Radios (estilo Spotify) ---

    /**
     * "Tu radio semanal" / "Tu radio mensual": tus favoritas de ese periodo intercaladas con
     * canciones parecidas; al terminar sigue la radio infinita.
     */
    fun playPersonalRadio(weekly: Boolean) {
        val seeds = (if (weekly) weekTopTracks.value else monthTopTracks.value)
            .ifEmpty { monthTopTracks.value }
            .ifEmpty { topTracks.value }
        if (seeds.isEmpty()) {
            _uiMessage.value = "Escucha algunas canciones y aquí aparecerá tu radio."
            return
        }
        radioPrepJob?.cancel()
        radioPrepJob = viewModelScope.launch {
            _uiMessage.value = if (weekly) "Preparando tu radio semanal…" else "Preparando tu radio mensual…"
            val seedArtists = seeds.map { TitleCleaner.extractPrimaryArtist(it.artist).ifBlank { it.artist } }
                .distinctBy { TitleCleaner.normalizeForMatching(it) }
                .take(3)
            // Radio oficial de YouTube Music de tus 3 favoritas (Deezer si alguna no la tiene).
            val similar = seeds.take(3).mapIndexed { i, seed ->
                async {
                    runCatching { container.radioQueue.similarTo(seed, seeds, 8) }
                        .getOrDefault(emptyList())
                        .ifEmpty {
                            runCatching {
                                container.recommendationEngine.similarArtistsTracks(seedArtists.getOrElse(i) { seed.artist }, artists = 4, perArtist = 2)
                            }.getOrDefault(emptyList())
                        }
                        .filter { com.marea.music.data.metadata.SongFilter.isSong(it) }
                }
            }.awaitAll()
            val queue = com.marea.music.data.metadata.SongFilter.distinctSongs(
                interleave(listOf(seeds.shuffled()) + similar).distinctBy { it.id }
            )
            if (!container.playerController.uiState.value.autoRadio) container.playerController.setAutoRadio(true)
            playTrack(queue.first(), queue)
        }
    }

    /** Un ánimo o género abierto desde los chips del Inicio: primero se muestran las canciones. */
    data class MoodState(val label: String, val loading: Boolean, val tracks: List<TrackItem>)

    private val _mood = MutableStateFlow<MoodState?>(null)
    val mood: StateFlow<MoodState?> = _mood.asStateFlow()
    private var moodJob: Job? = null

    fun openMood(label: String, query: String) {
        moodJob?.cancel()
        _mood.value = MoodState(label, loading = true, tracks = emptyList())
        moodJob = viewModelScope.launch {
            val songs = runCatching { container.extractorRepo.searchMusic(query, originalsOnly = true) }
                .getOrDefault(emptyList())
                .let { com.marea.music.data.metadata.SongFilter.songsOnly(it) }
                .let { com.marea.music.data.metadata.SongFilter.distinctSongs(it) }
                .take(30)
            if (_mood.value?.label == label) _mood.value = MoodState(label, loading = false, tracks = songs)
        }
    }

    fun closeMood() {
        moodJob?.cancel()
        _mood.value = null
    }

    /** Radio de un artista: sus canciones mezcladas con las de artistas parecidos. */
    fun playArtistRadio(rawArtist: String) {
        val primary = TitleCleaner.extractPrimaryArtist(rawArtist).ifBlank { rawArtist }
        if (primary.isBlank()) return
        radioPrepJob?.cancel()
        radioPrepJob = viewModelScope.launch {
            _uiMessage.value = "Preparando la radio de $primary…"
            val own = songsForArtistRadio(primary).shuffled()
            if (own.isEmpty()) {
                _uiMessage.value = "No encontramos canciones de $primary"
                return@launch
            }
            // La radio oficial de YouTube Music de sus canciones (RadioQueue la pide primero);
            // si no alcanza, artistas relacionados de Deezer.
            val fromRadio = own.take(2).map { seed ->
                async { runCatching { container.radioQueue.similarTo(seed, own, 15) }.getOrDefault(emptyList()) }
            }.awaitAll().flatten()
            val similar = (if (fromRadio.size >= 8) fromRadio else fromRadio + runCatching {
                container.recommendationEngine.similarArtistsTracks(primary, artists = 8, perArtist = 2)
            }.getOrDefault(emptyList()))
                .filter { !TitleCleaner.isExplicitArtistMatch(primary, it.artist, it.title) }
                .filter { com.marea.music.data.metadata.SongFilter.isSong(it) }
            // Dos del artista por cada una parecida.
            val queue = mutableListOf<TrackItem>()
            var si = 0
            own.forEachIndexed { i, t ->
                queue += t
                if (i % 2 == 1) similar.getOrNull(si++)?.let(queue::add)
            }
            queue += similar.drop(si)
            if (!container.playerController.uiState.value.autoRadio) container.playerController.setAutoRadio(true)
            val finalQueue = com.marea.music.data.metadata.SongFilter.distinctSongs(queue.distinctBy { it.id })
            playTrack(finalQueue.first(), finalQueue)
        }
    }

    private fun refreshSimilarArtists() {
        val artists = topArtists.value.take(3)
        if (artists.isEmpty()) {
            _similarArtists.value = emptyList()
            return
        }
        similarJob?.cancel()
        similarJob = viewModelScope.launch {
            val own = artists.map { TitleCleaner.normalizeForMatching(it.name) }.toSet()
            val all = artists.map { a ->
                async { runCatching { similarArtistsOf(a.name, emptyList()) }.getOrDefault(emptyList()) }
            }.awaitAll()
            _similarArtists.value = interleave(all)
                .filter { TitleCleaner.normalizeForMatching(it.name) !in own }
                .distinctBy { TitleCleaner.normalizeForMatching(it.name) }
                .take(12)
            ensureArtistPhotos(_similarArtists.value.map { it.name })
        }
    }

    /** Artistas que aparecen junto a [artist] en las canciones relacionadas de YouTube Music. */
    private suspend fun similarArtistsOf(artist: String, knownSongs: List<TrackItem>): List<TopArtist> {
        val key = TitleCleaner.normalizeForMatching(artist)
        similarCache[key]?.let { return it }
        // Artistas relacionados de Deezer: parecidos de verdad, con su foto.
        val deezer = runCatching { container.recommendationEngine.relatedArtists(artist, 12) }.getOrDefault(emptyList())
        if (deezer.size >= 3) {
            val result = deezer.map { TopArtist(name = it.name, coverUrl = it.picture, plays = 0) }
            similarCache[key] = result
            return result
        }
        val seeds = knownSongs.take(2).ifEmpty {
            runCatching {
                container.recommendationEngine.recommendStrictForArtist(
                    rawArtist = artist,
                    downloadedTracks = emptyList(),
                    limit = 2
                )
            }.getOrDefault(emptyList())
        }
        val related = seeds.map { seed ->
            viewModelScope.async { runCatching { container.radioQueue.similarTo(seed, seeds, 25) }.getOrDefault(emptyList()) }
        }.awaitAll().flatten()
        val result = related
            .filter { com.marea.music.data.metadata.SongFilter.isSong(it) }
            .groupBy { cleanArtistName(it.artist) }
            .filterKeys { it.isNotBlank() && TitleCleaner.normalizeForMatching(it) != key }
            .onEach { (name, songs) -> similarSongs[TitleCleaner.normalizeForMatching(name)] = songs }
            .map { (name, songs) ->
                TopArtist(
                    name = name,
                    coverUrl = songs.firstOrNull { it.bestCoverUrl.isNotBlank() }?.bestCoverUrl.orEmpty(),
                    plays = songs.size
                )
            }
            .sortedByDescending { it.plays }
            .take(10)
        if (result.isNotEmpty()) similarCache[key] = result
        return result
    }

    /** Nombre de artista sin "- Topic", "VEVO", "Oficial", "Official" ni colaboraciones. */
    private fun cleanArtistName(raw: String): String =
        TitleCleaner.extractPrimaryArtist(raw)
            .replace(Regex("""\s*-\s*topic$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(oficial|official|music|musica|música|tv|channel|canal)$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(x|y|&|con|with)\s+.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { raw.trim() }

    /**
     * Canciones de un artista para su radio: primero la búsqueda estricta; si no da nada, las
     * canciones con las que se le encontró como similar y una búsqueda más flexible.
     */
    private suspend fun songsForArtistRadio(primary: String): List<TrackItem> {
        val strict = runCatching {
            container.recommendationEngine.recommendStrictForArtist(
                rawArtist = primary,
                downloadedTracks = downloadedTracks.value,
                limit = 12
            )
        }.getOrDefault(emptyList())
        if (strict.size >= 4) return strict
        val norm = TitleCleaner.normalizeForMatching(primary)
        val known = similarSongs[norm].orEmpty()
        val loose = runCatching {
            container.extractorRepo.searchMusic(primary, originalsOnly = true)
        }.getOrDefault(emptyList()).filter { t ->
            val a = TitleCleaner.normalizeForMatching(cleanArtistName(t.artist))
            a.isNotBlank() && (a.contains(norm) || norm.contains(a)) &&
                com.marea.music.data.metadata.SongFilter.isSong(t)
        }
        return (strict + known + loose).distinctBy { TitleCleaner.matchKey(it.artist, it.cleanTitle.ifBlank { it.title }) }
    }

    private fun <T> interleave(lists: List<List<T>>): List<T> {
        val out = mutableListOf<T>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) lists.forEach { l -> l.getOrNull(i)?.let(out::add) }
        return out
    }

    /** Reproduce las canciones de un artista: primero las descargadas y luego las más populares. */
    fun playArtist(rawArtist: String) {
        val primary = TitleCleaner.extractPrimaryArtist(rawArtist).ifBlank { rawArtist }
        if (primary.isBlank()) return
        viewModelScope.launch {
            _uiMessage.value = "Preparando canciones de $primary…"
            val downloaded = downloadedTracks.value.filter { track ->
                TitleCleaner.isExplicitArtistMatch(
                    targetArtist = primary,
                    candidateArtist = track.artist,
                    candidateTitle = track.title
                )
            }
            val popular = runCatching {
                container.recommendationEngine.recommendStrictForArtist(
                    rawArtist = primary,
                    downloadedTracks = downloaded,
                    limit = 25
                )
            }.getOrDefault(emptyList())
            val queue = (downloaded.shuffled() + popular).distinctBy { it.id }
            if (queue.isEmpty()) {
                _uiMessage.value = "No encontramos canciones de $primary"
                return@launch
            }
            playTrack(queue.first(), queue)
        }
    }

    fun refreshRecommendations() {
        recommendJob?.cancel()
        recommendJob = viewModelScope.launch {
            _isLoadingRecommendations.value = true
            // Tu biblioteca más lo que más escuchas: así las recomendaciones siguen tus gustos.
            val seeds = (downloadedTracks.value + container.listeningHistory.topTracks(12).map { it.track })
                .distinctBy { it.id }
            val recs = container.recommendationEngine.recommendForLibrary(
                downloadedTracks = seeds,
                limit = 16
            )
            _rawRecommendations.value = com.marea.music.data.metadata.SongFilter.distinctSongs(
                com.marea.music.data.metadata.SongFilter.songsOnly(recs)
            )
            _isLoadingRecommendations.value = false
            prefetchRecommendationsAsync(recs.take(4))
        }
    }

    private fun prefetchRecommendationsAsync(tracks: List<TrackItem>) {
        viewModelScope.launch(Dispatchers.IO) {
            tracks.map { track ->
                async {
                    val resolved = resolveTrackIfNeeded(track) ?: return@async
                    if (resolved.id != track.id || resolved.sourceUrl != track.sourceUrl) {
                        _rawRecommendations.update { list ->
                            list.map { if (it.id == track.id) resolved else it }
                        }
                    }
                    container.extractorRepo.prefetchStreamUrl(resolved.sourceUrl)
                }
            }.awaitAll()
        }
    }

    val mergedSearchState: StateFlow<SearchUiState> = combine(
        _searchState,
        savedIndex
    ) { state, index ->
        val mergedResults = state.results.map { track -> index.sync(track) }
        val mergedPlaylist = state.playlistPreview?.let { pl ->
            pl.copy(tracks = pl.tracks.map { track -> index.sync(track) })
        }
        state.copy(results = mergedResults, playlistPreview = mergedPlaylist)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    fun updateQuery(newQuery: String) {
        _searchState.update { it.copy(query = newQuery, error = null, infoMessage = null) }
    }

    fun setOriginalsOnly(originalsOnly: Boolean) {
        _searchState.update { it.copy(originalsOnly = originalsOnly) }
        if (_searchState.value.query.isNotBlank() && _searchState.value.playlistPreview == null) {
            submitSearchOrLink(_searchState.value.query)
        }
    }

    fun submitSearchOrLink(input: String = _searchState.value.query) {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return

        searchJob?.cancel()
        enrichJob?.cancel()
        val generation = ++searchGeneration
        val originalsOnly = _searchState.value.originalsOnly

        _searchState.update {
            it.copy(
                query = trimmed,
                isLoading = true,
                error = null,
                infoMessage = null
            )
        }

        searchJob = viewModelScope.launch {
            try {
                when (val parsed = YouTubeUrlParser.parse(trimmed)) {
                    is ParsedYouTubeInput.PlaylistUrl -> {
                        val preview = container.extractorRepo.extractPlaylist(parsed.url)
                        if (generation != searchGeneration) return@launch
                        val savedMap = allSavedTracksMap.value
                        val selectableIds = preview.tracks
                            .filter { savedMap[it.id]?.isDownloaded != true }
                            .map { it.id }
                            .toSet()
                        _searchState.update {
                            it.copy(
                                isLoading = false,
                                playlistPreview = preview,
                                results = emptyList(),
                                playlists = emptyList(),
                                selectedPlaylistIds = selectableIds
                            )
                        }
                        enrichTopCoversAsync(preview.tracks.take(10), isPlaylist = true, generation = generation)
                    }

                    is ParsedYouTubeInput.VideoUrl -> {
                        val track = container.extractorRepo.getTrackInfo(parsed.url)
                        if (generation != searchGeneration) return@launch
                        _searchState.update {
                            it.copy(
                                isLoading = false,
                                results = listOf(track),
                                playlists = emptyList(),
                                playlistPreview = null
                            )
                        }
                        enrichTopCoversAsync(listOf(track), isPlaylist = false, generation = generation)
                    }

                    is ParsedYouTubeInput.SearchQuery -> {
                        val playlistsAsync = async {
                            runCatching { container.extractorRepo.searchPlaylists(parsed.query) }
                                .getOrDefault(emptyList())
                        }
                        val results = container.extractorRepo.searchMusic(
                            query = parsed.query,
                            originalsOnly = originalsOnly
                        )
                        if (generation != searchGeneration) return@launch
                        _searchState.update {
                            it.copy(
                                isLoading = false,
                                results = results,
                                playlists = emptyList(),
                                playlistPreview = null
                            )
                        }
                        launch {
                            val found = playlistsAsync.await()
                            if (generation == searchGeneration) {
                                _searchState.update { it.copy(playlists = found) }
                            }
                        }
                        enrichTopCoversAsync(results.take(8), isPlaylist = false, generation = generation)
                        prefetchTopSearchStreamsAsync(results.take(3))
                    }
                }
            } catch (e: Exception) {
                if (generation != searchGeneration) return@launch
                _searchState.update {
                    it.copy(
                        isLoading = false,
                        error = e.message ?: "Error al buscar o analizar el enlace"
                    )
                }
            }
        }
    }

    private fun prefetchTopSearchStreamsAsync(tracks: List<TrackItem>) {
        viewModelScope.launch(Dispatchers.IO) {
            tracks.forEach { track ->
                if (track.sourceUrl.isNotBlank()) {
                    launch { container.extractorRepo.prefetchStreamUrl(track.sourceUrl) }
                }
            }
        }
    }

    private fun enrichTopCoversAsync(
        tracks: List<TrackItem>,
        isPlaylist: Boolean,
        generation: Long
    ) {
        enrichJob = viewModelScope.launch {
            val enrichedPairs = tracks.map { track ->
                async {
                    val meta = container.metadataEnricher.enrich(
                        rawTitle = track.cleanTitle.ifBlank { track.title },
                        rawArtist = track.artist
                    )
                    track.id to meta
                }
            }.awaitAll().toMap()

            if (generation != searchGeneration) return@launch

            _searchState.update { state ->
                if (isPlaylist) {
                    val updatedPl = state.playlistPreview?.let { pl ->
                        pl.copy(
                            tracks = pl.tracks.map { t ->
                                val meta = enrichedPairs[t.id]
                                if (meta != null && meta.coverUrl.isNotBlank()) {
                                    t.copy(
                                        hdCoverUrl = meta.coverUrl,
                                        album = meta.album.ifBlank { t.album }
                                    )
                                } else t
                            }
                        )
                    }
                    state.copy(playlistPreview = updatedPl)
                } else {
                    state.copy(
                        results = state.results.map { t ->
                            val meta = enrichedPairs[t.id]
                            if (meta != null && meta.coverUrl.isNotBlank()) {
                                t.copy(
                                    hdCoverUrl = meta.coverUrl,
                                    album = meta.album.ifBlank { t.album }
                                )
                            } else t
                        }
                    )
                }
            }
        }
    }

    fun togglePlaylistSelection(trackId: String) {
        if (allSavedTracksMap.value[trackId]?.isDownloaded == true) return
        _searchState.update { state ->
            val current = state.selectedPlaylistIds
            val next = if (trackId in current) current - trackId else current + trackId
            state.copy(selectedPlaylistIds = next)
        }
    }

    fun selectAllPlaylistTracks(selectAll: Boolean) {
        val savedMap = allSavedTracksMap.value
        _searchState.update { state ->
            val allIds = if (selectAll) {
                state.playlistPreview?.tracks
                    ?.filter { savedMap[it.id]?.isDownloaded != true }
                    ?.map { it.id }
                    ?.toSet()
                    .orEmpty()
            } else emptySet()
            state.copy(selectedPlaylistIds = allIds)
        }
    }

    /** Las descargas son solo para Premium; en el plan gratis se avisa y no se descarga. */
    private fun canDownload(): Boolean {
        if (container.playerController.uiState.value.isPremium) return true
        _uiMessage.value = PREMIUM_DOWNLOAD_MESSAGE
        return false
    }

    fun downloadSingleTrack(track: TrackItem) {
        val current = savedIndex.value.sync(track)
        if (current.downloadStatus == DownloadStatus.COMPLETED && savedIndex.value.byId[track.id]?.isDownloaded != true) {
            // Es la misma canción que ya descargaste desde otro video.
            _uiMessage.value = "Ya tienes esta canción descargada"
            return
        }
        if (current.downloadStatus == DownloadStatus.COMPLETED ||
            current.downloadStatus == DownloadStatus.QUEUED ||
            current.downloadStatus == DownloadStatus.DOWNLOADING ||
            current.downloadStatus == DownloadStatus.TAGGING
        ) {
            return
        }
        if (!canDownload()) return

        // La animación de descarga aparece al instante, aunque todavía se busque la fuente.
        _resolvingIds.update { it + current.id }
        viewModelScope.launch {
          try {
            val resolved = if (current.sourceUrl.isBlank()) {
                val ytMatch = runCatching {
                    container.extractorRepo.searchMusic(
                        query = "${current.artist} ${current.cleanTitle}",
                        originalsOnly = true
                    ).firstOrNull()
                }.getOrNull()

                if (ytMatch == null) {
                    _uiMessage.value = "No se encontró fuente descargable para ${current.cleanTitle}"
                    return@launch
                }

                val merged = ytMatch.copy(
                    cleanTitle = current.cleanTitle,
                    artist = current.artist,
                    album = current.album,
                    hdCoverUrl = current.bestCoverUrl
                )
                // Update recommendation entry with resolved YouTube ID so progress shows on card
                _rawRecommendations.update { list ->
                    list.map { if (it.id == current.id) merged else it }
                }
                merged
            } else {
                current
            }

            if (resolved.id != current.id) {
                _resolvedIds.update { it + (current.id to resolved.id) }
            }
            if ((allSavedTracksMap.value[resolved.id]?.downloadStatus) == DownloadStatus.COMPLETED) {
                return@launch
            }
            container.downloadOrchestrator.enqueueSingleTrack(resolved)
          } finally {
            _resolvingIds.update { it - current.id }
          }
        }
    }

    fun downloadSelectedPlaylist() {
        val state = _searchState.value
        val preview = state.playlistPreview ?: return
        if (!canDownload()) return
        val index = savedIndex.value
        val selected = preview.tracks
            .filter { it.id in state.selectedPlaylistIds }
            .filter { index.sync(it).downloadStatus == DownloadStatus.NONE }
            .distinctBy { normalizedKey(it) }
        if (selected.isEmpty()) {
            _searchState.update {
                it.copy(infoMessage = "Las canciones seleccionadas ya están descargadas")
            }
            return
        }

        viewModelScope.launch {
            container.downloadOrchestrator.enqueuePlaylist(preview, selected)
            _searchState.update {
                it.copy(infoMessage = "Cola iniciada: ${selected.size} canciones en descarga")
            }
        }
    }

    /** Abre una playlist encontrada en la búsqueda; al cerrarla vuelves a los resultados. */
    fun openSearchPlaylist(playlist: PlaylistResult) {
        searchJob?.cancel()
        enrichJob?.cancel()
        val generation = ++searchGeneration
        _searchState.update { it.copy(isLoading = true, error = null, infoMessage = null) }
        searchJob = viewModelScope.launch {
            try {
                val preview = container.extractorRepo.extractPlaylist(playlist.url)
                if (generation != searchGeneration) return@launch
                val savedMap = allSavedTracksMap.value
                val selectableIds = preview.tracks
                    .filter { savedMap[it.id]?.isDownloaded != true }
                    .map { it.id }
                    .toSet()
                _searchState.update {
                    it.copy(
                        isLoading = false,
                        playlistPreview = preview,
                        selectedPlaylistIds = selectableIds
                    )
                }
                enrichTopCoversAsync(preview.tracks.take(10), isPlaylist = true, generation = generation)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != searchGeneration) return@launch
                _searchState.update {
                    it.copy(isLoading = false, error = e.message ?: "No se pudo abrir la playlist")
                }
            }
        }
    }

    fun clearPlaylistPreview() {
        _searchState.update { it.copy(playlistPreview = null, infoMessage = null) }
    }

    fun cancelOrRemoveQueuedDownload(trackId: String) {
        viewModelScope.launch {
            container.downloadOrchestrator.cancelOrRemoveTrack(trackId)
        }
    }

    fun openArtistPage(rawArtist: String) {
        val primary = TitleCleaner.extractPrimaryArtist(rawArtist)
        if (primary.isBlank()) return
        _selectedArtistName.value = primary
        _rawArtistRecs.value = emptyList()
        _artistSimilar.value = emptyList()
        ensureArtistPhotos(listOf(primary))
        artistJob?.cancel()
        artistJob = viewModelScope.launch {
            _isLoadingArtistRecs.value = true
            val recs = runCatching {
                container.recommendationEngine.recommendStrictForArtist(
                    rawArtist = primary,
                    downloadedTracks = downloadedTracks.value,
                    limit = 20
                )
            }.getOrDefault(emptyList())
            _rawArtistRecs.value = recs
            _isLoadingArtistRecs.value = false
            _artistSimilar.value = runCatching { similarArtistsOf(primary, recs) }.getOrDefault(emptyList())
            ensureArtistPhotos(_artistSimilar.value.map { it.name })
        }
    }

    fun closeArtistPage() {
        artistJob?.cancel()
        _selectedArtistName.value = null
        _rawArtistRecs.value = emptyList()
    }

    // --- Custom Playlist Management ---

    fun createPlaylist(name: String, initialTrack: TrackItem? = null) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val playlistId = dao.insertPlaylist(
                PlaylistEntity(
                    name = trimmed,
                    coverUrl = initialTrack?.bestCoverUrl.orEmpty(),
                    sourceUrl = null
                )
            )
            if (initialTrack != null) {
                val trackToSave = resolveTrackIfNeeded(initialTrack) ?: initialTrack
                dao.insertTrackIgnore(TrackEntity.fromDomain(trackToSave))
                dao.insertPlaylistRefs(
                    listOf(PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackToSave.id, position = 0))
                )
            }
            _uiMessage.value = "Playlist \"$trimmed\" creada"
        }
    }

    fun addTrackToPlaylist(playlistId: Long, track: TrackItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val trackToSave = resolveTrackIfNeeded(track) ?: track
            dao.insertTrackIgnore(TrackEntity.fromDomain(trackToSave))
            dao.insertPlaylistRefs(
                listOf(PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackToSave.id, position = 0))
            )
            if (trackToSave.bestCoverUrl.isNotBlank()) {
                dao.updatePlaylistCoverIfEmpty(playlistId, trackToSave.bestCoverUrl)
            }
            _uiMessage.value = "Agregada a la playlist"
        }
    }

    private suspend fun resolveTrackIfNeeded(track: TrackItem): TrackItem? {
        if (track.sourceUrl.isNotBlank()) return track
        val found = runCatching {
            container.extractorRepo.searchMusic("${track.artist} ${track.cleanTitle}", originalsOnly = true)
                .firstOrNull()
        }.getOrNull() ?: return null
        return found.copy(
            cleanTitle = track.cleanTitle,
            artist = track.artist,
            album = track.album,
            hdCoverUrl = track.bestCoverUrl
        )
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.removeTrackFromPlaylist(playlistId, trackId)
        }
    }

    /** Descarga todas las canciones de una playlist que aún no estén en el teléfono (Premium). */
    fun downloadPlaylist(tracks: List<TrackItem>) {
        if (!canDownload()) return
        val pending = tracks.filter { t ->
            val st = (allSavedTracksMap.value[t.id] ?: t).downloadStatus
            st != DownloadStatus.COMPLETED && st != DownloadStatus.QUEUED &&
                st != DownloadStatus.DOWNLOADING && st != DownloadStatus.TAGGING
        }
        if (pending.isEmpty()) {
            _uiMessage.value = "Esta playlist ya está descargada"
            return
        }
        pending.forEach { downloadSingleTrack(it) }
        _uiMessage.value = "Descargando ${pending.size} canciones"
    }

    /** Detiene las descargas en cola o en curso de una playlist. */
    fun stopPlaylistDownload(tracks: List<TrackItem>) {
        tracks.filter { t ->
            val st = (allSavedTracksMap.value[t.id] ?: t).downloadStatus
            st == DownloadStatus.QUEUED || st == DownloadStatus.DOWNLOADING
        }.forEach { cancelOrRemoveQueuedDownload(it.id) }
    }

    // --- Respaldo ---

    // ---------- Respaldo en la nube (por cuenta) ----------

    /** Cuándo se guardó por última vez el respaldo en tu cuenta (0 = nunca). */
    val lastCloudSync: StateFlow<Long> = container.cloudSync.lastSync

    init {
        // Al entrar con una cuenta en este teléfono: se recupera su respaldo y se junta con lo local.
        viewModelScope.launch {
            container.accessRepository.state
                .map { st -> (st as? com.marea.music.data.access.AccessState.SignedIn)?.takeIf { !it.offline }?.email }
                .distinctUntilChanged()
                .collect { email ->
                    if (email == null) {
                        if (container.accessRepository.state.value is com.marea.music.data.access.AccessState.SignedOut) {
                            container.cloudSync.onSignedOut()
                        }
                        return@collect
                    }
                    val summary = runCatching { container.cloudSync.onSignedIn() }.getOrNull()
                    if (summary != null && (summary.playlists > 0 || summary.tracks > 0)) {
                        _uiMessage.value = "Recuperamos tus playlists y tus me gusta de tu cuenta"
                    }
                }
        }
        // Cada cambio en playlists o me gusta se sube solo (agrupado unos segundos).
        viewModelScope.launch {
            localPlaylists
                .map { lists -> lists.sumOf { it.tracks.size } to lists.size }
                .distinctUntilChanged()
                .drop(1)
                .debounce(8_000)
                .collect { runCatching { container.cloudSync.push() } }
        }
    }

    /** Sube el respaldo ahora (al salir de la app o con "Guardar ahora"). */
    fun pushCloudBackup(showResult: Boolean = false) {
        container.appScopeLaunch {
            val ok = runCatching { container.cloudSync.push() }.getOrDefault(false)
            if (showResult) {
                _uiMessage.value = if (ok) "Respaldo guardado en tu cuenta" else "No se pudo guardar el respaldo. Revisa tu conexión."
            }
        }
    }

    /** Trae el respaldo de la cuenta y lo junta con lo de este teléfono. */
    fun pullCloudBackup() {
        viewModelScope.launch {
            _uiMessage.value = "Recuperando tu respaldo…"
            val summary = runCatching { container.cloudSync.pull() }.getOrNull()
            _uiMessage.value = when {
                summary == null -> "No se pudo recuperar el respaldo. Revisa tu conexión."
                summary.playlists == 0 && summary.tracks == 0 && summary.historyEntries == 0 -> "Tu cuenta aún no tiene respaldo guardado"
                else -> "Recuperado: ${summary.playlists} playlists nuevas y ${summary.tracks} canciones"
            }
        }
    }

    fun exportBackup(uri: android.net.Uri) {
        viewModelScope.launch {
            _uiMessage.value = runCatching { container.backupManager.export(uri) }
                .fold({ "Respaldo guardado" }, { "No se pudo guardar el respaldo: ${it.message}" })
        }
    }

    fun importBackup(uri: android.net.Uri) {
        viewModelScope.launch {
            _uiMessage.value = runCatching { container.backupManager.import(uri) }.fold(
                { s ->
                    "Respaldo importado: ${s.playlists} playlists, ${s.tracks} canciones y " +
                        "${s.historyEntries} del historial. Los ajustes de sonido se aplican al reabrir la app."
                },
                { "No se pudo importar: ${it.message}" }
            )
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearPlaylistRefs(playlistId)
            dao.deletePlaylist(playlistId)
        }
    }

    fun deleteDownloadedTrack(trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.getTrackById(trackId)?.let { saved ->
                runCatching { saved.localFilePath?.let { java.io.File(it).delete() } }
                runCatching {
                    saved.localUri?.takeIf { it.startsWith("content://") }?.let {
                        container.appContext.contentResolver.delete(android.net.Uri.parse(it), null, null)
                    }
                }
            }
            dao.removeTrackFromAllPlaylists(trackId)
            dao.deleteTrack(trackId)
        }
    }

    // --- Playback Controls (Sequential / Shuffle / Repeat) ---

    fun playTrack(track: TrackItem, queue: List<TrackItem> = listOf(track)) {
        // Usa el archivo descargado aunque la canción venga con otro id (búsqueda, radio...).
        val index = savedIndex.value
        val saved = allSavedTracksMap.value
        val synced = index.sync(saved[track.id] ?: track)
        val syncedQueue = queue.map { index.sync(saved[it.id] ?: it) }
        container.playerController.playTrack(synced, syncedQueue)
    }

    fun togglePlayPause() = container.playerController.togglePlayPause()
    fun playNext(): Boolean = container.playerController.playNext()
    fun playPrevious(): Boolean = container.playerController.playPrevious()

    /** Deslizar la portada a la derecha: siempre pasa a la canción anterior. */
    fun swipeToPrevious(): Boolean = container.playerController.playPrevious(restartFirst = false)

    fun jumpToQueueIndex(index: Int) = container.playerController.jumpTo(index)
    fun removeFromQueue(index: Int) = container.playerController.removeFromQueue(index)
    fun setAutoRadio(enabled: Boolean) = container.playerController.setAutoRadio(enabled)

    // --- Me gusta (una playlist propia llamada "Me gusta") ---

    /**
     * Canciones que te gustan: sus ids y también "k:artista|título", porque la misma canción puede
     * llegar con otro id (por ejemplo, desde recomendaciones sin enlace de YouTube).
     */
    private val _likedOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val likedIds: StateFlow<Set<String>> = combine(localPlaylists, _likedOverrides) { lists, overrides ->
        val tracks = lists.firstOrNull { it.name == LIKED_PLAYLIST }?.tracks.orEmpty()
        val base = tracks.flatMap { listOf(it.id, likeKey(it)) }.toMutableSet()
        // Lo que acabas de tocar se ve al instante, sin esperar a la base de datos.
        overrides.forEach { (key, liked) -> if (liked) base += key else base -= key }
        base
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun isLiked(track: TrackItem, liked: Set<String>): Boolean = track.id in liked || likeKey(track) in liked

    fun toggleLike(track: TrackItem) {
        val nowLiked = !isLiked(track, likedIds.value)
        _likedOverrides.update { it + (track.id to nowLiked) + (likeKey(track) to nowLiked) }
        viewModelScope.launch(Dispatchers.IO) {
            val liked = dao.observePlaylistsWithTracks().first().firstOrNull { it.playlist.name == LIKED_PLAYLIST }
            if (!nowLiked) {
                if (liked != null) {
                    liked.tracks
                        .filter { it.id == track.id || likeKey(it.toDomain()) == likeKey(track) }
                        .forEach { dao.removeTrackFromPlaylist(liked.playlist.id, it.id) }
                }
                _uiMessage.value = "Quitada de Me gusta"
            } else {
                val playlistId = liked?.playlist?.id ?: dao.insertPlaylist(
                    PlaylistEntity(name = LIKED_PLAYLIST, coverUrl = track.bestCoverUrl, sourceUrl = null)
                )
                // Se guarda con el id que tiene ahora, así coincide con la que suena.
                dao.insertTrackIgnore(TrackEntity.fromDomain(track))
                dao.insertPlaylistRefs(
                    listOf(
                        PlaylistTrackCrossRef(
                            playlistId = playlistId,
                            trackId = track.id,
                            position = -(System.currentTimeMillis() / 1000L).toInt()
                        )
                    )
                )
                _uiMessage.value = "Agregada a Me gusta"
            }
            // La base de datos ya refleja el cambio: se suelta el estado provisional.
            kotlinx.coroutines.delay(800L)
            _likedOverrides.update { it - track.id - likeKey(track) }
        }
    }

    private fun likeKey(track: TrackItem): String =
        "k:" + TitleCleaner.matchKey(track.artist, track.cleanTitle.ifBlank { track.title })

    fun setSleepTimer(minutes: Int) = container.playerController.setSleepTimer(minutes)
    fun setSleepAtTrackEnd() = container.playerController.setSleepAtTrackEnd()
    fun cancelSleepTimer() = container.playerController.cancelSleepTimer()
    fun seekTo(posMs: Long) = container.playerController.seekTo(posMs)
    fun toggleShuffle() = container.playerController.toggleShuffle()
    fun cycleRepeatMode() = container.playerController.cycleRepeatMode()

    /** Carga la letra de [track]; la de la canción anterior se borra al instante. */
    fun loadLyricsFor(track: TrackItem?) {
        lyricsJob?.cancel()
        translateJob?.cancel()
        _lyricsState.value = null
        _lyricsTranslation.value = null
        _isTranslating.value = false
        lyricsTrackId = track?.id
        _lyricsOffsetMs.value = track?.let { lyricsPrefs.getLong("offset_${it.id}", 0L) } ?: 0L
        if (track == null) {
            _isLoadingLyrics.value = false
            return
        }
        lyricsJob = viewModelScope.launch {
            _isLoadingLyrics.value = true
            // Con la duración real del audio se elige la letra de esa misma versión (si no, una
            // versión con intro o en vivo queda desfasada). Se espera un momento a que el
            // reproductor la conozca.
            val realSeconds = if (track.durationSeconds > 0) track.durationSeconds
            else kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                container.playerController.uiState
                    .first { it.currentTrack?.id == track.id && !it.isBuffering && it.durationMs > 0 }
                    .durationMs / 1000L
            }
            val durationSeconds = realSeconds?.takeIf { it > 0 } ?: track.durationSeconds
            val result = container.lyricsRepository.fetchLyrics(
                artist = track.artist,
                title = track.cleanTitle.ifBlank { track.title },
                durationSeconds = durationSeconds,
                // La letra guardada al descargar se encuentra también por el id de la descarga.
                trackIds = listOfNotNull(track.id, savedIndex.value.match(track)?.id)
            )
            _lyricsState.value = result
            _isLoadingLyrics.value = false
            if (_showTranslation.value) translateLyrics()
        }
    }

    /** Mueve la letra [deltaMs] (±100 ms por toque); se recuerda para esta canción. */
    fun adjustLyricsOffset(deltaMs: Long) {
        val id = lyricsTrackId ?: return
        val value = (_lyricsOffsetMs.value + deltaMs).coerceIn(-10_000L, 10_000L)
        _lyricsOffsetMs.value = value
        lyricsPrefs.edit().apply {
            if (value == 0L) remove("offset_$id") else putLong("offset_$id", value)
        }.apply()
    }

    fun resetLyricsOffset() = adjustLyricsOffset(-_lyricsOffsetMs.value)

    fun toggleLyricsTranslation() {
        val show = !_showTranslation.value
        _showTranslation.value = show
        if (show && _lyricsTranslation.value == null) translateLyrics()
    }

    private fun translateLyrics() {
        val lyrics = _lyricsState.value ?: return
        val synced = lyrics.lines
        val texts = if (synced.isNotEmpty()) synced.map { it.text } else lyrics.plainLyrics.orEmpty().lines()
        if (texts.all { it.isBlank() }) return
        translateJob?.cancel()
        translateJob = viewModelScope.launch {
            _isTranslating.value = true
            val target = java.util.Locale.getDefault().language.ifBlank { "es" }
            val result = container.lyricsTranslator.translate(texts, target)
            _lyricsTranslation.value = result ?: emptyList()
            _isTranslating.value = false
            if (result == null) _uiMessage.value = "No se pudo traducir la letra. Revisa tu conexión."
            else if (result.all { it.isBlank() }) _uiMessage.value = "La letra ya está en tu idioma."
        }
    }

    fun clearUiMessage() {
        _uiMessage.value = null
    }

    /** Igual que sync, pero si ya existe en la biblioteca usa su id y fuente (para recomendaciones). */
    private fun SavedIndex.syncKeepingSource(rec: TrackItem): TrackItem {
        val match = match(rec)?.takeIf { it.downloadStatus != DownloadStatus.NONE }
            ?: return sync(rec)
        return sync(rec).copy(
            id = match.id,
            sourceUrl = match.sourceUrl.ifBlank { rec.sourceUrl }
        )
    }

    companion object {
        /** Nombre de la playlist de canciones que te gustan. */
        const val LIKED_PLAYLIST = "Me gusta"
        private fun normalizedKey(track: TrackItem): String =
            TitleCleaner.matchKey(track.artist, track.cleanTitle.ifBlank { track.title })

        const val PREMIUM_DOWNLOAD_MESSAGE =
            "Las descargas son de Premium. Activa tu plan en Cuenta para escuchar sin conexión."

        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MareaViewModel(container) as T
                }
            }
    }
}

/** 0 = mañana, 1 = tarde, 2 = noche. */
fun dayPartIndex(hour: Int): Int = when (hour) {
    in 5..11 -> 0
    in 12..18 -> 1
    else -> 2
}
