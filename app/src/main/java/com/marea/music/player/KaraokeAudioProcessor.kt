package com.marea.music.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.exp

/**
 * Karaoke: baja la voz quitando lo que suena igual en los dos canales (el centro, donde casi
 * siempre está la voz). Los graves del centro (bombo, bajo) se conservan con un filtro, para que
 * la canción no quede hueca. [amount] va de 0 (sin cambio) a 1 (voz al mínimo).
 *
 * Idea tomada de Square (https://github.com/Lelonio/Square, `playback/CentreExtractor.kt`), GPL-3.0.
 */
@OptIn(UnstableApi::class)
class KaraokeAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var amount: Float = 0f

    private var lowAlpha = 0f
    private var midLow = 0f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) {
            // Mono o formatos raros: no hay centro que quitar, el audio pasa tal cual.
            return AudioFormat.NOT_SET
        }
        // Filtro paso bajo de un polo a ~180 Hz.
        val dt = 1f / inputAudioFormat.sampleRate
        val rc = 1f / (2f * PI.toFloat() * CUTOFF_HZ)
        lowAlpha = 1f - exp(-dt / rc)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        val a = amount
        while (inputBuffer.remaining() >= 4) {
            val l = inputBuffer.short.toFloat()
            val r = inputBuffer.short.toFloat()
            val mid = (l + r) * 0.5f
            midLow += lowAlpha * (mid - midLow)
            val vocal = (mid - midLow) * a
            out.putShort(clip(l - vocal))
            out.putShort(clip(r - vocal))
        }
        // Bytes sueltos (no debería pasar en estéreo de 16 bits): se descartan.
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    override fun onFlush() {
        midLow = 0f
    }

    override fun onReset() {
        midLow = 0f
        lowAlpha = 0f
    }

    private fun clip(value: Float): Short =
        value.coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat()).toInt().toShort()

    private companion object {
        const val CUTOFF_HZ = 180f
    }
}
