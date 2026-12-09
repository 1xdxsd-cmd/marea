package dev.lelonio.square.marea

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.LoudnessEnhancer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Volumen extra, como en la Marea anterior: sube el volumen por encima del máximo del
 * teléfono para canciones que suenan bajito (LoudnessEnhancer, que limita solo y evita
 * saturar). Se engancha a la sesión de audio del mezclador de Square. Para todos los planes.
 */
object MareaVolumeBoost {
    val LEVELS_DB = listOf(0, 3, 6, 9)

    private const val PREFS = "marea_volume"
    private const val KEY_DB = "boost_db"

    private var prefs: SharedPreferences? = null
    private var enhancer: LoudnessEnhancer? = null
    private var sessionId = 0

    private val _boostDb = MutableStateFlow(0)
    val boostDb: StateFlow<Int> = _boostDb.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _boostDb.value = prefs?.getInt(KEY_DB, 0)?.takeIf { it in LEVELS_DB } ?: 0
    }

    @Synchronized
    fun attach(context: Context, audioSessionId: Int) {
        init(context)
        if (audioSessionId <= 0 || (audioSessionId == sessionId && enhancer != null)) return
        release()
        sessionId = audioSessionId
        enhancer = runCatching { LoudnessEnhancer(audioSessionId) }.getOrNull()
        apply()
    }

    @Synchronized
    fun setBoost(db: Int) {
        val value = db.takeIf { it in LEVELS_DB } ?: 0
        _boostDb.value = value
        prefs?.edit()?.putInt(KEY_DB, value)?.apply()
        apply()
    }

    @Synchronized
    fun release() {
        runCatching { enhancer?.release() }
        enhancer = null
        sessionId = 0
    }

    private fun apply() {
        val fx = enhancer ?: return
        runCatching {
            val db = _boostDb.value
            fx.setTargetGain(db * 100)
            fx.enabled = db > 0
        }
    }
}

private val Navy = Color(0xFF0E1E2B)
private val Accent = Color(0xFF1E90F0)
private val Cyan = Color(0xFF5CD6FF)
private val Dim = Color(0xFF9FB3C4)

/** El diálogo de la Marea anterior: Normal, +3, +6 y +9 dB. */
@Composable
fun MareaVolumeBoostDialog(onDismiss: () -> Unit) {
    val current by MareaVolumeBoost.boostDb.collectAsState()
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .clip(RoundedCornerShape(28.dp))
                .background(Navy)
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(28.dp))
                .padding(24.dp),
        ) {
            Text("Subir volumen", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(6.dp))
            Text(
                "Para canciones que se escuchan muy bajito. Se aplica a todas las canciones hasta que lo regreses a Normal.",
                color = Dim,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MareaVolumeBoost.LEVELS_DB.forEach { db ->
                    val selected = current == db
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(if (selected) Accent else Color.White.copy(alpha = 0.06f))
                            .clickable { MareaVolumeBoost.setBoost(db) }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (db == 0) "Normal" else "+$db dB",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("En niveles altos algunas canciones pueden distorsionar.", color = Dim, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(
                    "Listo",
                    color = Cyan,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}
