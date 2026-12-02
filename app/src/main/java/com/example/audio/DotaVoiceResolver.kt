package com.example.audio

import android.content.Context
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
import java.net.URLDecoder

sealed class ResolvedHeroVoice {
    data class BundledAsset(val assetPath: String) : ResolvedHeroVoice()
    data class RemoteUrl(val url: String) : ResolvedHeroVoice()
}

internal object DotaVoiceResolver {
    private const val TAG = "DotaVoiceResolver"
    private const val SITE = "https://mrbahur.github.io/Aegis-quiz/"
    private const val BUNDLED_ROOT = "quiz-voices/"
    private const val BUNDLED_MANIFEST = "${BUNDLED_ROOT}quiz-voices.json"
    private const val REMOTE_MANIFEST = "assets/audio/quiz-voices.json"
    // Must stay in sync with website/scripts/verify-voice-audio.mjs.
    private val clipPath = Regex("""assets/audio/(?:dota-plus|hero-responses)/[A-Za-z0-9_.%()-]+\.mp3""")

    private val manifestMutex = Mutex()
    private var bundledManifest: JSONObject? = null
    private var bundledAttempted = false
    private var remoteManifest: JSONObject? = null

    suspend fun resolveVoiceForQuote(
        context: Context,
        quoteId: String,
        quoteText: String
    ): ResolvedHeroVoice? {
        val localManifest = loadBundledManifest(context)
        if (localManifest != null) {
            val localPath = extractSafePath(localManifest, quoteId, quoteText)
            if (localPath != null) {
                val decodedAssetPath = BUNDLED_ROOT + decodeClipPath(localPath)
                if (assetExists(context, decodedAssetPath)) {
                    return ResolvedHeroVoice.BundledAsset(decodedAssetPath)
                }
            }
            // Bundled manifest is authoritative offline: if this quote has no entry (e.g. Kez/Ringmaster),
            // do not stall waiting on a network call before falling back to spoken TTS.
            if (localManifest.optJSONObject(quoteId) == null) {
                return null
            }
        }

        // Fallback to hosted clip only if bundled asset was unavailable.
        val hostedManifest = loadRemoteManifest() ?: return null
        val hostedPath = extractSafePath(hostedManifest, quoteId, quoteText) ?: return null
        return ResolvedHeroVoice.RemoteUrl(SITE + hostedPath)
    }

    suspend fun prefetch(context: Context) {
        val local = loadBundledManifest(context)
        if (local == null) {
            loadRemoteManifest()
        }
    }

    internal fun resetCacheForTests() {
        bundledManifest = null
        bundledAttempted = false
        remoteManifest = null
    }

    private fun extractSafePath(manifest: JSONObject, quoteId: String, quoteText: String): String? {
        val entry = manifest.optJSONObject(quoteId) ?: return null
        if (entry.optString("quote") != quoteText) return null
        return entry.optString("path").takeIf(clipPath::matches)
    }

    private fun decodeClipPath(rawPath: String): String =
        runCatching { URLDecoder.decode(rawPath, Charsets.UTF_8.name()) }.getOrDefault(rawPath)

    private suspend fun assetExists(context: Context, assetPath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            context.assets.open(assetPath).use { true }
        } catch (_: IOException) {
            false
        }
    }

    /** Reads the bundled manifest. Replaceable in tests to simulate a slow or cancelled load. */
    internal var bundledManifestLoader: suspend (Context) -> JSONObject? = { context ->
        withContext(Dispatchers.IO) {
            try {
                context.assets.open(BUNDLED_MANIFEST).bufferedReader(Charsets.UTF_8).use {
                    JSONObject(it.readText())
                }
            } catch (e: IOException) {
                Log.w(TAG, "Bundled quiz-voices.json not found in APK assets; will try remote fallback", e)
                null
            } catch (e: JSONException) {
                Log.w(TAG, "Invalid bundled quiz-voices.json", e)
                null
            }
        }
    }

    private suspend fun loadBundledManifest(context: Context): JSONObject? = manifestMutex.withLock {
        if (bundledAttempted) return@withLock bundledManifest
        // Commit the one-time flag only after the attempt finishes: a cancelled load (the session
        // closed mid-read) throws here and leaves the next session free to try again.
        val loaded = bundledManifestLoader(context)
        bundledManifest = loaded
        bundledAttempted = true
        loaded
    }

    private suspend fun loadRemoteManifest(): JSONObject? = manifestMutex.withLock {
        remoteManifest?.let { return@withLock it }
        val loaded = withContext(Dispatchers.IO) {
            try {
                val connection = URL(SITE + REMOTE_MANIFEST).openConnection() as HttpURLConnection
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
        remoteManifest = loaded
        loaded
    }
}
