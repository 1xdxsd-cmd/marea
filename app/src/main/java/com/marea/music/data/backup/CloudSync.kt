package com.marea.music.data.backup

import android.content.Context
import com.marea.music.data.access.AccessRepository
import com.marea.music.data.access.AccessState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Respaldo en la nube por cuenta: playlists (incluida "Me gusta"), historial y ajustes viven en el
 * servidor. Al iniciar sesión en un teléfono se recupera y se junta con lo que haya; después, cada
 * cambio se sube solo. Las canciones descargadas no se suben: en otro teléfono se descargan de nuevo.
 */
class CloudSync(
    context: Context,
    private val backup: BackupManager,
    private val access: AccessRepository
) {
    private val prefs = context.getSharedPreferences("marea_cloud", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    private val _lastSync = MutableStateFlow(prefs.getLong(KEY_LAST_SYNC, 0L))
    /** Cuándo se guardó por última vez en la nube (0 = nunca). */
    val lastSync: StateFlow<Long> = _lastSync.asStateFlow()

    private fun signedInEmail(): String? =
        (access.state.value as? AccessState.SignedIn)?.takeIf { !it.offline }?.email?.lowercase()

    /**
     * Al iniciar sesión: la primera vez de esa cuenta en este teléfono se recupera el respaldo del
     * servidor y se junta con lo local; luego se sube el resultado. Devuelve lo recuperado o null.
     */
    suspend fun onSignedIn(): BackupSummary? = mutex.withLock {
        val email = signedInEmail() ?: return@withLock null
        if (prefs.getString(KEY_RESTORED_FOR, null) == email) return@withLock null
        val (data, _) = access.fetchCloudBackup() ?: return@withLock null
        val summary = data?.let { runCatching { backup.restore(it) }.getOrNull() }
        prefs.edit().putString(KEY_RESTORED_FOR, email).apply()
        uploadLocked()
        summary
    }

    /** Sube lo que hay en el teléfono. */
    suspend fun push(): Boolean = mutex.withLock { uploadLocked() }

    /** Trae el respaldo del servidor y lo junta con lo local (botón "Recuperar"). */
    suspend fun pull(): BackupSummary? = mutex.withLock {
        signedInEmail() ?: return@withLock null
        val (data, _) = access.fetchCloudBackup() ?: return@withLock null
        data?.let { backup.restore(it) } ?: BackupSummary(0, 0, 0)
    }

    private suspend fun uploadLocked(): Boolean {
        signedInEmail() ?: return false
        val json = runCatching { backup.buildJson() }.getOrNull() ?: return false
        val savedAt = access.uploadCloudBackup(json) ?: return false
        prefs.edit().putLong(KEY_LAST_SYNC, savedAt).apply()
        _lastSync.value = savedAt
        return true
    }

    /** Al cerrar sesión: la próxima cuenta que entre recupera su propio respaldo. */
    fun onSignedOut() {
        prefs.edit().remove(KEY_RESTORED_FOR).apply()
    }

    private companion object {
        const val KEY_RESTORED_FOR = "restored_for"
        const val KEY_LAST_SYNC = "last_sync"
    }
}
