package com.marea.music.data.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Actualiza Marea sola: descarga el APK nuevo en segundo plano y lo instala con el instalador del
 * sistema. En Android 12+ pide `USER_ACTION_NOT_REQUIRED`: la primera vez Android muestra
 * "Actualizar" una sola vez (porque Marea aún no es la instaladora de sí misma); de ahí en
 * adelante las actualizaciones se instalan sin preguntar.
 */
object UpdateInstaller {

    enum class Result { STARTED, NEEDS_PERMISSION, FAILED, SKIPPED }

    private const val PREFS = "marea_update"
    private const val RETRY_MS = 6L * 60 * 60 * 1000

    /**
     * ¿Se puede intentar esa versión? Una sola vez cada 6 horas por versión, guardado en disco:
     * así, aunque el servidor anuncie mal un número, la app nunca se reinstala en bucle al abrir.
     */
    fun mayTry(context: Context, versionCode: Int): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastCode = prefs.getInt("last_code", -1)
        val lastAt = prefs.getLong("last_at", 0L)
        return !(lastCode == versionCode && System.currentTimeMillis() - lastAt < RETRY_MS)
    }

    private fun markTried(context: Context, versionCode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("last_code", versionCode)
            .putLong("last_at", System.currentTimeMillis())
            .apply()
    }

    /** El usuario ya permitió que Marea instale apps ("Instalar apps desconocidas"). */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Pantalla de ajustes para permitirlo (una sola vez). */
    fun permissionIntent(context: Context): Intent =
        Intent(
            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            android.net.Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    suspend fun downloadAndInstall(context: Context, http: OkHttpClient, update: AppUpdate): Result =
        withContext(Dispatchers.IO) {
            if (!canInstall(context)) return@withContext Result.NEEDS_PERMISSION
            if (!mayTry(context, update.versionCode)) return@withContext Result.SKIPPED
            markTried(context, update.versionCode)
            runCatching {
                val file = download(context, http, update) ?: return@runCatching Result.FAILED
                // Se mira la versión DENTRO del APK descargado: si no es más nueva que la instalada,
                // no se instala (reinstalar la misma cerraría la app cada vez que se abre).
                val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
                val realCode = info?.longVersionCode ?: -1L
                if (info == null || info.packageName != context.packageName ||
                    realCode <= com.marea.music.BuildConfig.VERSION_CODE.toLong()
                ) {
                    Log.w(TAG, "APK del servidor no es más nuevo (trae $realCode, instalada ${com.marea.music.BuildConfig.VERSION_CODE})")
                    file.delete()
                    return@runCatching Result.SKIPPED
                }
                install(context, file, realCode.toInt())
                Result.STARTED
            }.getOrElse {
                Log.w(TAG, "No se pudo actualizar: ${it.message}")
                Result.FAILED
            }
        }

    private fun download(context: Context, http: OkHttpClient, update: AppUpdate): File? {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        // Se borran descargas de versiones anteriores.
        dir.listFiles()?.filter { !it.name.contains("-${update.versionCode}.") }?.forEach { it.delete() }
        val file = File(dir, "marea-${update.versionCode}.apk")
        if (file.exists() && file.length() > 1_000_000L) return file
        val tmp = File(dir, "marea-${update.versionCode}.part")
        val request = Request.Builder().url(update.apkUrl).get().build()
        http.newBuilder()
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(10, java.util.concurrent.TimeUnit.MINUTES)
            .build()
            .newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                tmp.outputStream().use { out -> body.byteStream().use { it.copyTo(out) } }
            }
        if (tmp.length() < 1_000_000L) {
            tmp.delete()
            return null
        }
        tmp.renameTo(file)
        return file
    }

    private fun install(context: Context, apk: File, versionCode: Int) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("marea.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
                .putExtra(EXTRA_VERSION, versionCode)
            val pending = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(pending.intentSender)
        }
    }

    const val EXTRA_VERSION = "marea_update_version"
    private const val TAG = "MareaUpdate"
}

/** Recibe el resultado de la instalación; si Android pide confirmar, muestra su pantalla. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { context.startActivity(it) } }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                Log.w("MareaUpdate", "Instalación fallida: $message")
                Toast.makeText(
                    context,
                    "No se pudo instalar la actualización. Descárgala desde la página de Marea.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
