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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val originalsOnly: Boolean = true,
    val isLoading: Boolean = false,
    val error: String? = null,
    val results: List<TrackItem> = emptyList(),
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
        allSavedTracksMap
    ) { entries, savedMap ->
        entries
            .sortedWith(compareByDescending<com.marea.music.data.history.PlayedTrack> { it.plays }.thenByDescending { it.lastPlayed })
            .take(10)
            .map { savedMap[it.track.id] ?: it.track }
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
        val pool = (top + recent + recs.take(12)).distinctBy { it.id }
        if (pool.size < 4) return@combine emptyList()
        val c = java.util.Calendar.getInstance()
        val seed = c.get(java.util.Calendar.DAY_OF_YEAR) * 10 + dayPartIndex(c.get(java.util.Calendar.HOUR_OF_DAY))
        pool.shuffled(java.util.Random(seed.toLong())).take(20).map { savedMap[it.id] ?: it }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Canciones nuevas de los artistas que más escuchas. */
    val artistMix: StateFlow<List<TrackItem>> = combine(_artistMix, allSavedTracksMap) { mix, savedMap ->
        mix.map { savedMap[it.id] ?: it }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Syncs recommendation download status with Room (matching by ID or normalized artist+title).
     */
    val recommendations: StateFlow<List<TrackItem>> = combine(
        _rawRecommendations,
        allSavedTracksMap
    ) { recs, savedMap ->
        val byNormalized = savedMap.values.associateBy {
            TitleCleaner.normalizeForMatching("${it.artist} ${it.cleanTitle.ifBlank { it.title }}")
        }
        recs.map { rec ->
            val match = savedMap[rec.id]
                ?: byNormalized[TitleCleaner.normalizeForMatching("${rec.artist} ${rec.cleanTitle}")]
            if (match != null) {
                rec.copy(
                    id = match.id,
                    sourceUrl = match.sourceUrl.ifBlank { rec.sourceUrl },
                    downloadStatus = match.downloadStatus,
                    downloadProgress = match.downloadProgress,
                    localUri = match.localUri,
                    localFilePath = match.localFilePath,
                    hdCoverUrl = rec.hdCoverUrl.ifBlank { match.hdCoverUrl }
                )
            } else rec
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val artistState: StateFlow<ArtistUiState?> = combine(
        _selectedArtistName,
        downloadedTracks,
        _rawArtistRecs,
        _isLoadingArtistRecs,
        allSavedTracksMap
    ) { artistName, downloaded, rawRecs, loadingRecs, savedMap ->
        if (artistName.isNullOrBlank()) return@combine null

        val downloadedOfArtist = downloaded.filter { track ->
            TitleCleaner.isExplicitArtistMatch(
                targetArtist = artistName,
                candidateArtist = track.artist,
                candidateTitle = track.title
            )
        }
        val byNormalized = savedMap.values.associateBy {
            TitleCleaner.normalizeForMatching("${it.artist} ${it.cleanTitle.ifBlank { it.title }}")
        }
        val syncedRecs = rawRecs.map { rec ->
            val match = savedMap[rec.id]
                ?: byNormalized[TitleCleaner.normalizeForMatching("${rec.artist} ${rec.cleanTitle}")]
            if (match != null) {
                rec.copy(
                    id = match.id,
                    sourceUrl = match.sourceUrl.ifBlank { rec.sourceUrl },
                    downloadStatus = match.downloadStatus,
                    downloadProgress = match.downloadProgress,
                    localUri = match.localUri,
                    localFilePath = match.localFilePath,
                    hdCoverUrl = rec.hdCoverUrl.ifBlank { match.hdCoverUrl }
                )
            } else rec
        }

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
                .map { state -> state.currentTrack?.takeIf { !state.isAd } }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collect { track -> loadLyricsFor(track) }
        }
        // "De tus artistas" se actualiza cuando cambian tus artistas más escuchados.
        viewModelScope.launch {
            topArtists
                .map { list -> list.take(3).map { it.name } }
                .distinctUntilChanged()
                .collect { refreshArtistMix() }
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
            _rawRecommendations.value = recs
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
        allSavedTracksMap
    ) { state, savedMap ->
        val mergedResults = state.results.map { track ->
            savedMap[track.id]?.let { saved ->
                track.copy(
                    downloadStatus = saved.downloadStatus,
                    downloadProgress = saved.downloadProgress,
                    localUri = saved.localUri,
                    localFilePath = saved.localFilePath,
                    hdCoverUrl = saved.hdCoverUrl.ifBlank { track.hdCoverUrl }
                )
            } ?: track
        }
        val mergedPlaylist = state.playlistPreview?.let { pl ->
            pl.copy(
                tracks = pl.tracks.map { track ->
                    savedMap[track.id]?.let { saved ->
                        track.copy(
                            downloadStatus = saved.downloadStatus,
                            downloadProgress = saved.downloadProgress,
                            localUri = saved.localUri,
                            localFilePath = saved.localFilePath,
                            hdCoverUrl = saved.hdCoverUrl.ifBlank { track.hdCoverUrl }
                        )
                    } ?: track
                }
            )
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
                                playlistPreview = null
                            )
                        }
                        enrichTopCoversAsync(listOf(track), isPlaylist = false, generation = generation)
                    }

                    is ParsedYouTubeInput.SearchQuery -> {
                        val results = container.extractorRepo.searchMusic(
                            query = parsed.query,
                            originalsOnly = originalsOnly
                        )
                        if (generation != searchGeneration) return@launch
                        _searchState.update {
                            it.copy(
                                isLoading = false,
                                results = results,
                                playlistPreview = null
                            )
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
        val current = allSavedTracksMap.value[track.id] ?: track
        if (current.downloadStatus == DownloadStatus.COMPLETED ||
            current.downloadStatus == DownloadStatus.QUEUED ||
            current.downloadStatus == DownloadStatus.DOWNLOADING ||
            current.downloadStatus == DownloadStatus.TAGGING
        ) {
            return
        }
        if (!canDownload()) return

        viewModelScope.launch {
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

            if ((allSavedTracksMap.value[resolved.id]?.downloadStatus) == DownloadStatus.COMPLETED) {
                return@launch
            }
            container.downloadOrchestrator.enqueueSingleTrack(resolved)
        }
    }

    fun downloadSelectedPlaylist() {
        val state = _searchState.value
        val preview = state.playlistPreview ?: return
        if (!canDownload()) return
        val savedMap = allSavedTracksMap.value
        val selected = preview.tracks.filter {
            it.id in state.selectedPlaylistIds && savedMap[it.id]?.isDownloaded != true
        }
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
            dao.removeTrackFromAllPlaylists(trackId)
            dao.deleteTrack(trackId)
        }
    }

    // --- Playback Controls (Sequential / Shuffle / Repeat) ---

    fun playTrack(track: TrackItem, queue: List<TrackItem> = listOf(track)) {
        val synced = allSavedTracksMap.value[track.id] ?: track
        val syncedQueue = queue.map { allSavedTracksMap.value[it.id] ?: it }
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

    /** Ids de las canciones que te gustan. */
    val likedIds: StateFlow<Set<String>> = localPlaylists
        .map { lists -> lists.firstOrNull { it.name == LIKED_PLAYLIST }?.tracks?.map { it.id }?.toSet().orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun toggleLike(track: TrackItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val liked = dao.observePlaylistsWithTracks().first().firstOrNull { it.playlist.name == LIKED_PLAYLIST }
            if (liked != null && liked.tracks.any { it.id == track.id }) {
                dao.removeTrackFromPlaylist(liked.playlist.id, track.id)
                _uiMessage.value = "Quitada de Me gusta"
                return@launch
            }
            val playlistId = liked?.playlist?.id ?: dao.insertPlaylist(
                PlaylistEntity(name = LIKED_PLAYLIST, coverUrl = track.bestCoverUrl, sourceUrl = null)
            )
            val trackToSave = resolveTrackIfNeeded(track) ?: track
            dao.insertTrackIgnore(TrackEntity.fromDomain(trackToSave))
            dao.insertPlaylistRefs(
                listOf(PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackToSave.id, position = 0))
            )
            _uiMessage.value = "Agregada a Me gusta"
        }
    }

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
            val result = container.lyricsRepository.fetchLyrics(
                artist = track.artist,
                title = track.cleanTitle.ifBlank { track.title },
                durationSeconds = track.durationSeconds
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

    companion object {
        /** Nombre de la playlist de canciones que te gustan. */
        const val LIKED_PLAYLIST = "Me gusta"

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
