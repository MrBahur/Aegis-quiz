package com.example.audio

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal object DotaVoiceResolver {
    private const val TAG = "DotaVoiceResolver"
    private const val SITE = "https://mrbahur.github.io/Aegis-quiz/"
    private const val MANIFEST = "assets/audio/quiz-voices.json"
    private val clipPath = Regex("""assets/audio/(?:dota-plus|hero-responses)/[A-Za-z0-9_.%()-]+\.mp3""")
    private val manifestMutex = Mutex()
    private var manifest: JSONObject? = null

    suspend fun resolveAudioForQuote(quoteId: String, quoteText: String): String? {
        val entry = loadManifest()?.optJSONObject(quoteId) ?: return null
        if (entry.optString("quote") != quoteText) return null
        val path = entry.optString("path").takeIf(clipPath::matches) ?: return null
        return SITE + path
    }

    suspend fun prefetch() {
        loadManifest()
    }

    private suspend fun loadManifest(): JSONObject? = manifestMutex.withLock {
        manifest?.let { return@withLock it }
        val loaded = withContext(Dispatchers.IO) {
            try {
                val connection = URL(SITE + MANIFEST).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 3_000
                    connection.readTimeout = 3_000
                    connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                        JSONObject(it.readText())
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (e: IOException) {
                Log.w(TAG, "Could not load the hosted voice manifest", e)
                null
            } catch (e: JSONException) {
                Log.w(TAG, "Invalid hosted voice manifest", e)
                null
            }
        }
        manifest = loaded
        loaded
    }
}
