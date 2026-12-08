package com.marea.music.core

import android.content.Context
import java.io.File

/**
 * Guarda el último error que cerró la app. Al abrirla de nuevo, MainActivity lo muestra para poder
 * copiarlo y mandarlo, y esa apertura no intenta actualizarse (por si la actualización fue la causa).
 */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = buildString {
                    append("Marea ").append(com.marea.music.BuildConfig.VERSION_NAME)
                    append(" (").append(com.marea.music.BuildConfig.VERSION_CODE).append(")\n")
                    append("Android ").append(android.os.Build.VERSION.RELEASE)
                    append(" · ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n')
                    append("Hilo: ").append(thread.name).append("\n\n")
                    append(error.stackTraceToString().take(12_000))
                }
                File(app.filesDir, FILE).writeText(text)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** El error de la vez pasada, si lo hubo y no se ha visto. */
    fun pending(context: Context): String? =
        runCatching { File(context.filesDir, FILE).takeIf { it.exists() }?.readText() }.getOrNull()

    fun crashedLastTime(context: Context): Boolean = File(context.filesDir, FILE).exists()

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }
}
