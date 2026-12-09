package dev.lelonio.square.marea

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.Player
import dev.lelonio.square.R

/**
 * El plan Gratis de Marea, como en la Marea anterior:
 *  - un anuncio de audio cada [SONGS_BETWEEN_ADS] canciones (los 5 de Marea, por turnos); mientras
 *    suena no se puede reanudar ni saltar la música;
 *  - [FREE_SKIPS_PER_HOUR] saltos por hora.
 * Con Premium no hay anuncios ni límites. Lo usa [dev.lelonio.square.playback.PlayNextPlayer], así
 * aplica a los botones de la app, la notificación, el Bluetooth y Android Auto.
 */
object MareaFreePlan {
    private const val SONGS_BETWEEN_ADS = 3
    private const val FREE_SKIPS_PER_HOUR = 6
    private const val HOUR_MS = 60L * 60L * 1000L
    private const val PREFS = "marea_free"
    private const val KEY_SKIPS = "skips"
    private val ADS = intArrayOf(R.raw.marea_ad_1, R.raw.marea_ad_2, R.raw.marea_ad_3, R.raw.marea_ad_4, R.raw.marea_ad_5)

    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var songsSinceAd = 0
    private var nextAd = (ADS.indices).random()
    private var adPlayer: MediaPlayer? = null
    private var lastSongId: String? = null

    /** Está sonando un anuncio. */
    @Volatile var adPlaying = false
        private set

    fun init(context: Context) {
        if (app == null) app = context.applicationContext
    }

    fun premium(): Boolean {
        val ctx = app ?: return true
        return (MareaAccess.get(ctx).state.value as? AccessState.SignedIn)?.hasAccess == true
    }

    private fun toast(text: String) {
        val ctx = app ?: return
        main.post { Toast.makeText(ctx, text, Toast.LENGTH_LONG).show() }
    }

    /** Aviso de algo que es solo para Premium ("El ecualizador", "Los efectos de sonido"…). */
    fun premiumOnly(message: String) = toast("$message Activa tu código en Ajustes.")

    /** Durante un anuncio la música no se reanuda ni se salta. Devuelve true si se bloqueó. */
    fun blockedByAd(): Boolean {
        if (!adPlaying) return false
        toast("Tu música sigue después del anuncio")
        return true
    }

    /** Un salto (siguiente/anterior). Devuelve false si el plan Gratis ya no tiene saltos esta hora. */
    fun consumeSkip(): Boolean {
        if (blockedByAd()) return false
        if (premium()) return true
        val ctx = app ?: return true
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val recent = prefs.getString(KEY_SKIPS, "").orEmpty().split(',')
            .mapNotNull { it.toLongOrNull() }
            .filter { now - it < HOUR_MS }
        if (recent.size >= FREE_SKIPS_PER_HOUR) {
            val minutes = ((HOUR_MS - (now - recent.min())) / 60_000L).coerceAtLeast(1)
            toast(
                "Llegaste al límite de $FREE_SKIPS_PER_HOUR saltos por hora. Podrás saltar de nuevo en " +
                    "$minutes min, o hazte Premium para saltar sin límite."
            )
            return false
        }
        prefs.edit().putString(KEY_SKIPS, (recent + now).joinToString(",")).apply()
        return true
    }

    /**
     * Empezó otra canción: cada [SONGS_BETWEEN_ADS], en el plan Gratis, suena antes un anuncio.
     */
    fun onSongStarted(player: Player, songId: String?) {
        if (songId == null || songId == lastSongId) return
        lastSongId = songId
        if (premium()) {
            songsSinceAd = 0
            return
        }
        songsSinceAd += 1
        if (songsSinceAd > SONGS_BETWEEN_ADS) {
            songsSinceAd = 1
            playAd(player)
        }
    }

    private fun playAd(player: Player) {
        val ctx = app ?: return
        if (adPlaying) return
        adPlaying = true
        player.pause()
        val res = ADS[nextAd]
        nextAd = (nextAd + 1) % ADS.size
        toast("Anuncio · tu música sigue en un momento. Con Premium no hay anuncios.")
        val mp = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                val afd = ctx.resources.openRawResourceFd(res)
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                setOnCompletionListener { finishAd(player) }
                setOnErrorListener { _, _, _ -> finishAd(player); true }
                prepare()
                start()
            }
        }.getOrNull()
        if (mp == null) {
            finishAd(player)
            return
        }
        adPlayer = mp
    }

    private fun finishAd(player: Player) {
        adPlayer?.runCatching { release() }
        adPlayer = null
        adPlaying = false
        main.post { runCatching { player.play() } }
    }

    /** Al hacerse Premium (o cerrar sesión) se corta el anuncio que esté sonando. */
    fun stopAd() {
        adPlayer?.runCatching { stop(); release() }
        adPlayer = null
        adPlaying = false
    }
}
