package com.marea.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marea.music.player.AudioEffectsManager
import com.marea.music.player.AudioEffectsState
import com.marea.music.ui.theme.BricolageGrotesque
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaOnAccent
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary
import kotlin.math.roundToInt

/** Efectos de sonido (Premium): preajustes, velocidad, tono, reverberación, karaoke y volumen parejo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EffectsSheet(onDismiss: () -> Unit) {
    val state by AudioEffectsManager.state.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0E1C27),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .background(Glass.accentHorizontal, RoundedCornerShape(2.dp))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Blueprint: cuadrícula de plano técnico, como una consola de sonido.
                .blueprintGrid()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MareaCyan,
                    modifier = Modifier.glow(MareaAccent, spread = 8.dp, alpha = 0.45f)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Efectos",
                    color = MareaText,
                    fontSize = 24.sp,
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(Modifier.width(8.dp))
                NeonTag("Premium")
            }
            Spacer(Modifier.height(14.dp))

            if (!state.premium) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = MareaCyan)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Los efectos son parte de Premium.",
                        color = MareaText,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Slowed + reverb, nightcore, karaoke, velocidad y tono para cualquier canción. " +
                            "Activa tu código en Cuenta.",
                        color = MareaTextSecondary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                EffectsControls(state)
            }
        }
    }
}

@Composable
private fun EffectsControls(state: AudioEffectsState) {
        Column {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AudioEffectsManager.PRESETS.forEach { preset ->
                    GlassChip(
                        text = preset.name,
                        selected = state.matches(preset),
                        onClick = { AudioEffectsManager.usePreset(preset) }
                    )
                }
            }
            Spacer(Modifier.height(18.dp))

            EffectSlider(
                label = "Velocidad",
                valueText = "%.2fx".format(state.speed),
                value = state.speed,
                range = 0.5f..2f,
                steps = 29,
                onChange = AudioEffectsManager::setSpeed
            )
            EffectSlider(
                label = "Tono",
                valueText = when {
                    state.semitones == 0 -> "Original"
                    else -> "%+d semitonos".format(state.semitones)
                },
                value = state.semitones.toFloat(),
                range = -6f..6f,
                steps = 11,
                onChange = { AudioEffectsManager.setSemitones(it.roundToInt()) }
            )
            EffectSlider(
                label = "Reverberación",
                valueText = "${(state.reverb * 100).roundToInt()} %",
                value = state.reverb,
                range = 0f..1f,
                onChange = AudioEffectsManager::setReverb
            )
            EffectSlider(
                label = "Karaoke (bajar la voz)",
                valueText = if (state.karaoke == 0f) "Apagado" else "${(state.karaoke * 100).roundToInt()} %",
                value = state.karaoke,
                range = 0f..1f,
                onChange = AudioEffectsManager::setKaraoke
            )
            Text(
                "Funciona mejor en canciones con la voz al centro; algunas grabaciones no cambian.",
                color = MareaTextSecondary,
                style = MaterialTheme.typography.bodySmall
            )

            if (state.normalizeAvailable) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Volumen parejo",
                            color = MareaText,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            "Las canciones suenan con un volumen parecido entre sí",
                            color = MareaTextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = state.normalize,
                        onCheckedChange = AudioEffectsManager::setNormalize,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MareaOnAccent,
                            checkedTrackColor = MareaAccent,
                            uncheckedTrackColor = Color.White.copy(alpha = 0.08f),
                            uncheckedBorderColor = Color.White.copy(alpha = 0.2f)
                        )
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Saltar silencios",
                        color = MareaText,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        "Quita los silencios al inicio, al final y entre partes",
                        color = MareaTextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = state.skipSilence,
                    onCheckedChange = AudioEffectsManager::setSkipSilence,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MareaOnAccent,
                        checkedTrackColor = MareaAccent,
                        uncheckedTrackColor = Color.White.copy(alpha = 0.08f),
                        uncheckedBorderColor = Color.White.copy(alpha = 0.2f)
                    )
                )
            }

            if (state.anyActive) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = {
                    AudioEffectsManager.usePreset(AudioEffectsManager.PRESETS.first())
                    AudioEffectsManager.setNormalize(false)
                    AudioEffectsManager.setSkipSilence(false)
                }) {
                    Text("Quitar todos los efectos", color = MareaCyan, fontWeight = FontWeight.SemiBold)
                }
            }
        }
}

@Composable
private fun EffectSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    steps: Int = 0
) {
    Column(modifier = Modifier.padding(bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                color = MareaText,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            Text(valueText, color = MareaCyan, style = MaterialTheme.typography.labelLarge)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = MareaCyan,
                activeTrackColor = MareaAccent,
                inactiveTrackColor = Color.White.copy(alpha = 0.10f),
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent
            )
        )
    }
}
