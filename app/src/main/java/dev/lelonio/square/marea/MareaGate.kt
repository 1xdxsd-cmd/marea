package dev.lelonio.square.marea

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.lelonio.square.BuildConfig
import dev.lelonio.square.ui.components.SquareWordmark
import dev.lelonio.square.ui.onboarding.AppIcon
import dev.lelonio.square.ui.onboarding.Note
import dev.lelonio.square.ui.onboarding.PrimaryButton
import dev.lelonio.square.ui.onboarding.ProseText
import dev.lelonio.square.ui.onboarding.QuietButton
import dev.lelonio.square.ui.onboarding.SetupScaffold
import dev.lelonio.square.ui.onboarding.StepHeader
import dev.lelonio.square.ui.onboarding.setupCard
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Las cuentas de Marea (servidor propio): inicio de sesión, planes y códigos. */
object MareaAccess {
    @Volatile private var instance: AccessRepository? = null

    fun get(context: Context): AccessRepository = instance ?: synchronized(this) {
        instance ?: AccessRepository(
            context.applicationContext,
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build(),
            BuildConfig.ACCESS_SERVER_URL
        ).also { instance = it }
    }
}

/**
 * La entrada de Marea: hasta que la cuenta tiene un plan activo se muestra el inicio de sesión
 * (o los planes y el código); después, [content], la app.
 */
@Composable
fun MareaGate(context: Context, content: @Composable () -> Unit) {
    val access = remember { MareaAccess.get(context) }
    val state by access.state.collectAsState()
    LaunchedEffect(Unit) { access.verify(force = true) }

    when (val st = state) {
        is AccessState.Checking -> MareaSplash()
        is AccessState.SignedOut -> MareaLogin(access, st.message)
        // Como en la Marea anterior: con sesión se entra (Gratis o Premium); el plan y el código
        // están en Ajustes (MareaAccountCard).
        is AccessState.SignedIn -> content()
    }
}

@Composable
private fun MareaSplash() {
    Box(Modifier.fillMaxSize().background(Color(0xFF08121B)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AppIcon(84.dp)
            Spacer(Modifier.height(18.dp))
            SquareWordmark(height = 26.dp, color = Color.White)
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(color = Color.White.copy(alpha = 0.7f), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun MareaLogin(access: AccessRepository, notice: String?) {
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(notice) }

    fun submit() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            error = if (creating) access.register(name.trim(), email.trim(), password)
            else access.login(email.trim(), password)
            busy = false
        }
    }

    SetupScaffold(
        top = {},
        primary = {
            PrimaryButton(
                text = when {
                    busy -> "Un momento…"
                    creating -> "Crear cuenta"
                    else -> "Entrar"
                },
                onClick = ::submit,
                enabled = !busy && email.isNotBlank() && password.length >= 6 && (!creating || name.isNotBlank())
            )
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QuietButton(
                    text = if (creating) "Ya tengo cuenta" else "Crear una cuenta nueva",
                    onClick = { creating = !creating; error = null }
                )
            }
        }
    ) {
        Spacer(Modifier.height(24.dp))
        AppIcon(84.dp)
        Spacer(Modifier.height(20.dp))
        SquareWordmark(height = 26.dp, color = Color.White)
        Spacer(Modifier.height(28.dp))
        StepHeader(title = if (creating) "Crea tu cuenta" else "Entra a Marea")
        ProseText(
            if (creating) "Con tu cuenta, tus playlists y tus me gusta te siguen a cualquier teléfono."
            else "Usa el correo y la contraseña de tu cuenta de Marea."
        )
        Spacer(Modifier.height(22.dp))
        if (creating) {
            MareaField(value = name, onValue = { name = it }, label = "Tu nombre")
            Spacer(Modifier.height(10.dp))
        }
        MareaField(value = email, onValue = { email = it }, label = "Correo", keyboard = KeyboardType.Email)
        Spacer(Modifier.height(10.dp))
        MareaField(value = password, onValue = { password = it }, label = "Contraseña", password = true)
        error?.let {
            Text(
                it,
                color = Color(0xFFFF8A94),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 14.dp)
            )
        }
    }
}

@Composable
private fun MareaPlans(access: AccessRepository, state: AccessState.SignedIn) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(state.message) }
    var plans by remember { mutableStateOf<List<PlanOption>>(emptyList()) }
    LaunchedEffect(Unit) { plans = runCatching { access.fetchPlans() }.getOrDefault(emptyList()) }

    SetupScaffold(
        top = {},
        primary = {
            PrimaryButton(
                text = if (busy) "Activando…" else "Activar código",
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        scope.launch {
                            error = access.redeem(code.trim())
                            busy = false
                        }
                    }
                },
                enabled = !busy && code.isNotBlank()
            )
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QuietButton(text = "Cerrar sesión", onClick = { scope.launch { access.logout() } })
            }
        }
    ) {
        Spacer(Modifier.height(24.dp))
        AppIcon(72.dp)
        Spacer(Modifier.height(24.dp))
        StepHeader(title = "Hola, ${state.name.substringBefore(' ')}", overline = "Tu plan")
        ProseText(
            state.subscription?.takeIf { it.expired }?.let { "Tu plan ${it.planLabel} venció. Activa un código para seguir escuchando." }
                ?: "Para escuchar en Marea activa un plan con el código que te dieron."
        )
        Spacer(Modifier.height(22.dp))
        if (plans.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().setupCard().padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                plans.forEach { plan ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(plan.label, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (plan.seats == 1) "1 persona" else "Hasta ${plan.seats} personas",
                                color = Color.White.copy(alpha = 0.6f),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Text(
                            "$${plan.price} ${plan.currency}/mes",
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
        }
        MareaField(value = code, onValue = { code = it.uppercase() }, label = "Código (MAREA-XXXX-XXXX)")
        Note("Pídele tu código a quien administra Marea. Al activarlo, la app se abre sola.")
        error?.let {
            Text(it, color = Color(0xFFFF8A94), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 14.dp))
        }
    }
}

/** Campo de texto con el vidrio de las tarjetas de configuración de Square. */
@Composable
private fun MareaField(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    keyboard: KeyboardType = KeyboardType.Text,
    password: Boolean = false
) {
    Box(
        Modifier
            .fillMaxWidth()
            .setupCard()
            .padding(horizontal = 16.dp, vertical = 16.dp)
    ) {
        if (value.isEmpty()) {
            Text(label, color = Color.White.copy(alpha = 0.45f), style = MaterialTheme.typography.bodyLarge)
        }
        BasicTextField(
            value = value,
            onValueChange = onValue,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
            cursorBrush = SolidColor(Color(0xFF5CD6FF)),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * Tu cuenta de Marea dentro de Ajustes: plan (Premium o Gratis), activar un código y cerrar sesión.
 */
@Composable
fun MareaAccountCard(context: Context, modifier: Modifier = Modifier) {
    val access = remember { MareaAccess.get(context) }
    val state by access.state.collectAsState()
    val signedIn = state as? AccessState.SignedIn ?: return
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val sub = signedIn.subscription
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .setupCard()
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(signedIn.name, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(signedIn.email, color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)
            }
            Text(
                if (signedIn.hasAccess) "PREMIUM" else "GRATIS",
                color = if (signedIn.hasAccess) Color(0xFF5CD6FF) else Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            when {
                sub?.active == true -> "Plan ${sub.planLabel}" + (sub.expiresAt?.let { " · vence el " + java.text.DateFormat.getDateInstance().format(java.util.Date(it)) } ?: " · sin vencimiento")
                sub?.expired == true -> "Tu plan ${sub.planLabel} venció. Activa un código para renovarlo."
                else -> "Con Premium descargas para escuchar sin internet. Activa tu código aquí."
            },
            color = Color.White.copy(alpha = 0.75f),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 10.dp)
        )
        if (sub?.active != true) {
            Spacer(Modifier.height(12.dp))
            MareaField(value = code, onValue = { code = it.uppercase() }, label = "Código (MAREA-XXXX-XXXX)")
            Spacer(Modifier.height(10.dp))
            QuietButton(
                text = if (busy) "Activando…" else "Activar código",
                onClick = {
                    if (!busy && code.isNotBlank()) {
                        busy = true
                        scope.launch {
                            message = access.redeem(code.trim()) ?: "¡Listo! Ya tienes Premium."
                            busy = false
                        }
                    }
                }
            )
        }
        message?.let { Text(it, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
        // Dúo / Familiar: quién está en el plan y, si eres el dueño, invitar o quitar personas.
        val details = sub?.details
        if (sub?.active == true && details != null && details.seats > 1) {
            MareaFamilySection(access, details)
        }
        Spacer(Modifier.height(12.dp))
        // Renovar o contratar: abre WhatsApp con un mensaje ya escrito.
        Text(
            "¿Quieres renovar o contratar?",
            color = Color.White.copy(alpha = 0.75f),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        QuietButton(
            text = "Escríbenos por WhatsApp",
            onClick = {
                val plan = when {
                    sub?.active == true -> "plan ${sub.planLabel} activo"
                    sub?.expired == true -> "plan ${sub.planLabel} vencido"
                    else -> "plan Gratis"
                }
                val text = "Hola, quiero ${if (sub?.active == true) "renovar" else "contratar"} Marea Premium. " +
                    "Mi cuenta: ${signedIn.name} (${signedIn.email}), $plan."
                val uri = android.net.Uri.parse(
                    "https://wa.me/$MAREA_WHATSAPP?text=" + android.net.Uri.encode(text),
                )
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure { message = "No se pudo abrir WhatsApp." }
            }
        )
        Spacer(Modifier.height(10.dp))
        QuietButton(text = "Cerrar sesión", onClick = { scope.launch { access.logout() } })
    }
}

/**
 * Personas del plan Dúo / Familiar. El dueño ve los correos, invita a nuevas personas
 * (si ya tienen cuenta de Marea entran al momento; si no, cuando la creen con ese correo)
 * y puede quitar a alguien o cancelar una invitación. Los demás solo ven quién comparte el plan.
 */
@Composable
private fun MareaFamilySection(access: AccessRepository, details: FamilyDetails) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, suspend () -> String?>?>(null) }
    val used = details.members.size + details.pendingEmails.size
    val dim = Color.White.copy(alpha = 0.6f)

    Spacer(Modifier.height(14.dp))
    Text(
        "Personas en tu plan · $used de ${details.seats}",
        color = Color.White,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
    )
    if (!details.isOwner) {
        Text(
            "Este plan lo comparte ${details.ownerName ?: "otra persona"}. Solo quien lo contrató puede invitar o quitar personas.",
            color = dim,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    details.members.forEach { m ->
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                val tag = when {
                    m.isYou && m.isOwner -> " · Tú (dueño)"
                    m.isYou -> " · Tú"
                    m.isOwner -> " · Dueño"
                    else -> ""
                }
                Text(m.name + tag, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                m.email?.let { Text(it, color = dim, style = MaterialTheme.typography.bodySmall) }
            }
            if (details.isOwner && !m.isOwner) {
                Text(
                    "Quitar",
                    color = Color(0xFF5CD6FF),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .clickable { confirm = Pair<String, suspend () -> String?>("¿Quitar a ${m.name} de tu plan? Dejará de tener Premium.") { access.removeFamilyMember(m.id) } }
                        .padding(8.dp),
                )
            }
        }
    }
    details.pendingEmails.forEach { p ->
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(p.email, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Text("Invitado · entra al crear su cuenta con este correo", color = dim, style = MaterialTheme.typography.bodySmall)
            }
            if (details.isOwner) {
                Text(
                    "Cancelar",
                    color = Color(0xFF5CD6FF),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .clickable { confirm = Pair<String, suspend () -> String?>("¿Cancelar la invitación a ${p.email}?") { access.removePendingEmail(p.id) } }
                        .padding(8.dp),
                )
            }
        }
    }
    if (details.isOwner) {
        if (details.seatsFree > 0) {
            Spacer(Modifier.height(12.dp))
            MareaField(
                value = email,
                onValue = { email = it.trim() },
                label = "Correo de la persona a invitar",
                keyboard = KeyboardType.Email,
            )
            Spacer(Modifier.height(10.dp))
            QuietButton(
                text = if (busy) "Invitando…" else "Invitar (${details.seatsFree} ${if (details.seatsFree == 1) "lugar libre" else "lugares libres"})",
                onClick = {
                    if (!busy && email.isNotBlank()) {
                        busy = true
                        val invited = email
                        scope.launch {
                            val err = access.addFamilyEmail(invited)
                            note = err ?: "Listo. Si $invited ya tiene cuenta de Marea, ya tiene Premium; si no, lo tendrá en cuanto se registre con ese correo."
                            if (err == null) email = ""
                            busy = false
                        }
                    }
                },
            )
        } else {
            Text(
                "Tu plan ya no tiene lugares libres. Quita a alguien para invitar a otra persona.",
                color = dim,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
    note?.let { Text(it, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }

    confirm?.let { (question, action) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Plan compartido") },
            text = { Text(question) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirm = null
                    scope.launch { note = action() ?: "Listo." }
                }) { Text("Sí") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirm = null }) { Text("No") }
            },
        )
    }
}

/** WhatsApp de Anthony para renovar o contratar Premium. */
private const val MAREA_WHATSAPP = "5213344800814"
