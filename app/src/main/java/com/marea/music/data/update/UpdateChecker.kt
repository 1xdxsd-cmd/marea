package com.marea.music.data.update

import com.marea.music.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Una versión de Marea más nueva que la instalada. */
data class AppUpdate(val version: String, val versionCode: Int, val apkUrl: String, val notes: String)

/**
 * Pregunta al servidor de Marea si hay un APK más nuevo (`/v1/app-version`, que lee
 * public/site/config.js). Así el aviso lo controla el dueño desde su panel, sin tiendas.
 */
class UpdateChecker(private val http: OkHttpClient, private val serverUrl: String) {

    suspend fun check(): AppUpdate? = withContext(Dispatchers.IO) {
        if (serverUrl.isBlank()) return@withContext null
        runCatching {
            val request = Request.Builder().url("$serverUrl/v1/app-version").get().build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val json = JSONObject(response.body?.string().orEmpty())
                val code = json.optInt("versionCode", 0)
                if (!json.optBoolean("ok") || code <= BuildConfig.VERSION_CODE) return@runCatching null
                val rawUrl = json.optString("apkUrl").ifBlank { "/downloads/marea.apk" }
                AppUpdate(
                    version = json.optString("version"),
                    versionCode = code,
                    apkUrl = if (rawUrl.startsWith("http")) rawUrl else serverUrl + "/" + rawUrl.trimStart('/'),
                    notes = json.optString("notes")
                )
            }
        }.getOrNull()
    }
}
