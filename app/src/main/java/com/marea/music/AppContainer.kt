package com.marea.music

import android.content.Context
import com.marea.music.core.network.OkHttpDownloader
import com.marea.music.data.access.AccessMonitor
import com.marea.music.data.access.AccessRepository
import com.marea.music.data.history.ListeningHistory
import com.marea.music.data.download.DownloadOrchestrator
import com.marea.music.data.download.DownloadStorageMigration
import kotlinx.coroutines.launch
import com.marea.music.data.extractor.YouTubeExtractorRepository
import com.marea.music.data.local.MareaDatabase
import com.marea.music.data.metadata.LyricsRepository
import com.marea.music.data.podcast.PodcastRepository
import com.marea.music.data.metadata.MetadataEnricher
import com.marea.music.data.recommend.RecommendationEngine
import com.marea.music.data.tagger.AudioTagger
import com.marea.music.player.PlayerController
import com.marea.music.player.RadioQueue
import okhttp3.OkHttpClient

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val httpClient: OkHttpClient = OkHttpDownloader.getInstance().client
    val database: MareaDatabase = MareaDatabase.getInstance(appContext)
    val extractorRepo = YouTubeExtractorRepository()
    val metadataEnricher = MetadataEnricher(httpClient)
    val lyricsRepository = LyricsRepository(httpClient, java.io.File(appContext.filesDir, "lyrics"))
    val lyricsTranslator = com.marea.music.data.metadata.LyricsTranslator(httpClient)
    val recommendationEngine = RecommendationEngine(httpClient, extractorRepo)
    val audioTagger = AudioTagger(appContext)
    val downloadOrchestrator = DownloadOrchestrator(appContext, database.mareaDao())
    val listeningHistory = ListeningHistory(appContext)
    val backupManager = com.marea.music.data.backup.BackupManager(appContext, database.mareaDao(), listeningHistory)
    val youTubeMusicRadio = com.marea.music.data.extractor.YouTubeMusicRadio(httpClient)
    val radioQueue = RadioQueue(extractorRepo, database.mareaDao(), recommendationEngine, youTubeMusicRadio)
    val playerController = PlayerController(appContext, extractorRepo, listeningHistory, radioQueue)
    val podcastRepository = PodcastRepository(appContext, httpClient)

    init {
        // Mueve las descargas viejas de Música/Marea a la carpeta privada de la app.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            DownloadStorageMigration(appContext, database.mareaDao()).run()
        }
    }
    val accessRepository = AccessRepository(appContext, httpClient, BuildConfig.ACCESS_SERVER_URL)
    val accessMonitor = AccessMonitor(accessRepository, playerController).also { it.start() }
    /** Respaldo en la nube por cuenta (playlists, me gusta, historial y ajustes). */
    val cloudSync = com.marea.music.data.backup.CloudSync(appContext, backupManager, accessRepository)

    /** Trabajos que deben terminar aunque se cierre la pantalla (p. ej. subir el respaldo). */
    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    fun appScopeLaunch(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        appScope.launch(block = block)
    }
    val updateChecker = com.marea.music.data.update.UpdateChecker(httpClient, BuildConfig.ACCESS_SERVER_URL)

    init {
        // El widget de pantalla de inicio sigue a lo que suena.
        com.marea.music.widget.MareaWidget.bind(appContext, playerController)
    }
}
