package com.marea.music.player

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.EnvironmentalReverb
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.pow
import kotlin.math.roundToInt

/** Un ajuste de un toque: "slowed + reverb", nightcore, karaoke… */
data class EffectPreset(
    val name: String,
    val speed: Float = 1f,
    val semitones: Int = 0,
    val reverb: Float = 0f,
    val karaoke: Float = 0f
)

data class AudioEffectsState(
    val premium: Boolean = false,
    /** 0.5 – 2.0 */
    val speed: Float = 1f,
    /** Tono en semitonos, −6 … +6 (independiente de la velocidad). */
    val semitones: Int = 0,
    /** Reverberación 0 – 1. */
    val reverb: Float = 0f,
    /** Karaoke: cuánto se baja la voz, 0 – 1. */
    val karaoke: Float = 0f,
    /** Volumen parejo entre canciones (compresor + limitador del sistema). */
    val normalize: Boolean = false,
    /** El teléfono permite volumen parejo (Android 9+). */
    val normalizeAvailable: Boolean = Build.VERSION.SDK_INT >= 28,
    /** Saltar los silencios del principio, del final y entre partes (idea de Sonora). */
    val skipSilence: Boolean = false
) {
    val anyActive: Boolean
        get() = speed != 1f || semitones != 0 || reverb > 0f || karaoke > 0f || normalize || skipSilence

    fun matches(preset: EffectPreset): Boolean =
        speed == preset.speed && semitones == preset.semitones &&
            reverb == preset.reverb && karaoke == preset.karaoke
}

/**
 * Efectos de sonido de Premium, sobre el reproductor del servicio:
 * - velocidad y tono por separado (PlaybackParameters de ExoPlayer);
 * - reverberación con el EnvironmentalReverb del sistema como efecto auxiliar;
 * - karaoke con [KaraokeAudioProcessor] dentro de la cadena de audio;
 * - volumen parejo con DynamicsProcessing (Android 9+).
 *
 * En los anuncios y sin Premium todo vuelve a normal. Los ajustes se guardan en el teléfono.
 * Afinación de la reverberación adaptada de Square (https://github.com/Lelonio/Square,
 * `playback/ReverbTuning.kt` y `PlayerReverb.kt`), GPL-3.0.
 */
@OptIn(UnstableApi::class)
object AudioEffectsManager {
    private const val PREFS = "marea_effects"

    val PRESETS = listOf(
        EffectPreset("Normal"),
        EffectPreset("Slowed + reverb", speed = 0.85f, semitones = -3, reverb = 0.6f),
        EffectPreset("Acelerado", speed = 1.2f, semitones = 3),
        EffectPreset("Nightcore", speed = 1.25f, semitones = 4),
        EffectPreset("Concierto", reverb = 0.4f),
        EffectPreset("Karaoke", karaoke = 1f)
    )

    /** Procesador de karaoke; el servicio lo pone en la cadena de audio del reproductor. */
    val karaoke = KaraokeAudioProcessor()

    private var prefs: SharedPreferences? = null
    private var player: ExoPlayer? = null
    private var sessionId = 0
    private var adPlaying = false
    private var reverbEffect: EnvironmentalReverb? = null
    private var dynamics: DynamicsProcessing? = null

    private val _state = MutableStateFlow(AudioEffectsState())
    val state: StateFlow<AudioEffectsState> = _state.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _state.value = _state.value.copy(
            speed = p.getFloat("speed", 1f),
            semitones = p.getInt("semitones", 0),
            reverb = p.getFloat("reverb", 0f),
            karaoke = p.getFloat("karaoke", 0f),
            normalize = p.getBoolean("normalize", false),
            skipSilence = p.getBoolean("skipSilence", false)
        )
    }

    /** Lo llama el servicio al crear el reproductor. */
    fun bindPlayer(context: Context, exoPlayer: ExoPlayer) {
        init(context)
        player = exoPlayer
        exoPlayer.addListener(object : Player.Listener {
            // La reverberación se suelta en pausa y se crea de nuevo al tocar: así la cola del eco
            // no suena encima de la siguiente reproducción.
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = applyReverb()

            // Los fundidos de Marea bajan el volumen del reproductor; el eco baja con ellos.
            override fun onVolumeChanged(volume: Float) = updateReverbSend()
        })
        applyAll()
    }

    fun attachSession(audioSessionId: Int) {
        if (audioSessionId <= 0 || audioSessionId == sessionId) return
        releaseDynamics()
        sessionId = audioSessionId
        applyNormalize()
    }

    fun release() {
        releaseReverb()
        releaseDynamics()
        player = null
        sessionId = 0
    }

    fun setPremium(value: Boolean) {
        if (_state.value.premium == value) return
        _state.value = _state.value.copy(premium = value)
        applyAll()
    }

    /** Durante un anuncio no se aplica ningún efecto. */
    fun setAdPlaying(value: Boolean) {
        if (adPlaying == value) return
        adPlaying = value
        applyAll()
    }

    fun setSpeed(value: Float) = update { it.copy(speed = (value * 20).roundToInt() / 20f) }
    fun setSemitones(value: Int) = update { it.copy(semitones = value.coerceIn(-6, 6)) }
    fun setReverb(value: Float) = update { it.copy(reverb = value.coerceIn(0f, 1f)) }
    fun setKaraoke(value: Float) = update { it.copy(karaoke = value.coerceIn(0f, 1f)) }
    fun setNormalize(value: Boolean) = update { it.copy(normalize = value) }
    fun setSkipSilence(value: Boolean) = update { it.copy(skipSilence = value) }

    fun usePreset(preset: EffectPreset) = update {
        it.copy(speed = preset.speed, semitones = preset.semitones, reverb = preset.reverb, karaoke = preset.karaoke)
    }

    private inline fun update(change: (AudioEffectsState) -> AudioEffectsState) {
        val next = change(_state.value).let { it.copy(speed = it.speed.coerceIn(0.5f, 2f)) }
        _state.value = next
        prefs?.edit()
            ?.putFloat("speed", next.speed)
            ?.putInt("semitones", next.semitones)
            ?.putFloat("reverb", next.reverb)
            ?.putFloat("karaoke", next.karaoke)
            ?.putBoolean("normalize", next.normalize)
            ?.putBoolean("skipSilence", next.skipSilence)
            ?.apply()
        applyAll()
    }

    private val active: Boolean get() = _state.value.premium && !adPlaying

    private fun applyAll() {
        val s = _state.value
        val p = player ?: return
        val speed = if (active) s.speed else 1f
        val pitch = if (active) 2f.pow(s.semitones / 12f) else 1f
        runCatching { p.playbackParameters = PlaybackParameters(speed, pitch) }
        karaoke.amount = if (active) s.karaoke else 0f
        runCatching { p.skipSilenceEnabled = active && s.skipSilence }
        applyReverb()
        applyNormalize()
    }

    // ---------- Reverberación ----------

    private fun applyReverb() {
        val p = player ?: return
        val amount = if (active) _state.value.reverb else 0f
        if (amount <= 0f || !p.playWhenReady) {
            releaseReverb()
            return
        }
        val reverb = reverbEffect ?: runCatching { EnvironmentalReverb(0, 0) }.getOrNull() ?: return
        reverbEffect = reverb
        runCatching {
            tuneReverb(reverb, amount)
            reverb.enabled = true
        }
        updateReverbSend()
    }

    private fun updateReverbSend() {
        val p = player ?: return
        val reverb = reverbEffect ?: return
        val amount = if (active) _state.value.reverb else 0f
        runCatching {
            p.setAuxEffectInfo(AuxEffectInfo(reverb.id, sendLevel(amount) * p.volume.coerceIn(0f, 1f)))
        }
    }

    private fun releaseReverb() {
        runCatching { player?.setAuxEffectInfo(AuxEffectInfo(AuxEffectInfo.NO_AUX_EFFECT_ID, 0f)) }
        reverbEffect?.runCatching {
            enabled = false
            release()
        }
        reverbEffect = null
    }

    private fun tuneReverb(effect: EnvironmentalReverb, amount: Float) {
        val level = amount.coerceIn(0f, 1f)
        effect.decayTime = (500f + level * 5_500f).toInt()
        effect.reverbLevel = (-1600f + level * 2_600f).toInt().toShort()
        effect.roomLevel = (-2000f + level * 2_000f).toInt().toShort()
        effect.reflectionsLevel = (-2000f + level * 1_800f).toInt().toShort()
        effect.reflectionsDelay = 20
        effect.roomHFLevel = (-400).toShort()
        effect.decayHFRatio = 700
        effect.density = 1000
        effect.diffusion = 1000
    }

    private fun sendLevel(amount: Float): Float {
        val level = amount.coerceIn(0f, 1f)
        return level * level * 0.85f + level * 0.15f
    }

    // ---------- Volumen parejo ----------

    private fun applyNormalize() {
        if (Build.VERSION.SDK_INT < 28 || sessionId <= 0) return
        val wanted = active && _state.value.normalize
        if (!wanted) {
            runCatching { dynamics?.enabled = false }
            return
        }
        val dp = dynamics ?: runCatching { buildDynamics(sessionId) }.getOrNull() ?: return
        dynamics = dp
        runCatching { dp.enabled = true }
    }

    @androidx.annotation.RequiresApi(28)
    private fun buildDynamics(session: Int): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            false, 0,
            true, 1,
            false, 0,
            true
        ).build()
        val dp = DynamicsProcessing(0, session, config)
        // Sube lo bajito y comprime lo fuerte: canciones de distintos discos suenan parecido.
        dp.setInputGainAllChannelsTo(3f)
        dp.setMbcBandAllChannelsTo(
            0,
            DynamicsProcessing.MbcBand(
                true, 20_000f,
                10f, 250f,
                3f, -22f, 6f,
                -90f, 1f,
                0f, 5f
            )
        )
        dp.setLimiterAllChannelsTo(
            DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1.5f, 0f)
        )
        return dp
    }

    private fun releaseDynamics() {
        dynamics?.runCatching {
            enabled = false
            release()
        }
        dynamics = null
    }
}
