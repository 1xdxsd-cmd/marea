package dev.lelonio.square.marea

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Ajustes → Información: "Enviar comentarios". Reportar un error, dar una idea o dejar un
 * comentario; llega al servidor de Marea y se lee en el panel /admin.
 */
@Composable
fun MareaFeedbackCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val access = remember { MareaAccess.get(context) }
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf("error") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val shape = RoundedCornerShape(22.dp)
    val kinds = listOf("error" to "Reportar un error", "idea" to "Dar una idea", "comentario" to "Comentario")

    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.75.dp, Color.White.copy(alpha = 0.10f), shape)
            .padding(16.dp),
    ) {
        Text("Enviar comentarios", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Cuéntanos qué falló o qué te gustaría ver en Marea.",
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.height(12.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        ) {
            kinds.forEach { (id, label) ->
                val selected = kind == id
                Text(
                    label,
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (selected) Color(0xFF1E90F0) else Color.White.copy(alpha = 0.08f))
                        .clickable { kind = id; result = null }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 110.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .padding(14.dp),
        ) {
            if (message.isEmpty()) {
                Text(
                    when (kind) {
                        "error" -> "¿Qué pasó? Qué estabas haciendo y qué esperabas que pasara."
                        "idea" -> "¿Qué te gustaría que tuviera Marea?"
                        else -> "Escribe tu comentario…"
                    },
                    color = Color.White.copy(alpha = 0.4f),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            BasicTextField(
                value = message,
                onValueChange = { if (it.length <= 4000) { message = it; result = null } },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                cursorBrush = SolidColor(Color(0xFF5CD6FF)),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(12.dp))
        val canSend = !busy && message.trim().length >= 3
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(50))
                .background(if (canSend) Color(0xFF1E90F0) else Color(0xFF1E90F0).copy(alpha = 0.35f))
                .clickable(enabled = canSend) {
                    busy = true
                    scope.launch {
                        val error = access.sendFeedback(kind, message.trim())
                        busy = false
                        result = if (error == null) {
                            message = ""
                            true to "¡Gracias! Tu mensaje llegó."
                        } else {
                            false to error
                        }
                    }
                }
                .padding(vertical = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (busy) "Enviando…" else "Enviar", color = Color.White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        result?.let { (ok, text) ->
            Text(
                text,
                color = if (ok) Color(0xFF5CD6FF) else Color(0xFFFF8A94),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

/** El pie de Información. */
@Composable
fun MareaRightsFooter(modifier: Modifier = Modifier) {
    Text(
        "© 2027 Anthony Mendivil · Todos los derechos reservados",
        color = Color.White.copy(alpha = 0.5f),
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 18.dp),
    )
}
