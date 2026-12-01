package com.example.audio

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ResolvedVoiceAudio(
    val mp3Url: String,
    val source: String
)

private data class WikiVoiceEntry(
    val filename: String,
    val transcript: String,
    val normalizedTokens: Set<String>
)

private enum class WikiSource(
    val label: String,
    val parseApiBase: String,
    val fileInfoApiBase: String,
    val filePathBase: String
) {
    FANDOM(
        label = "Dota 2 Wiki",
        parseApiBase = "https://dota2.fandom.com/api.php",
        fileInfoApiBase = "https://dota2.fandom.com/api.php",
        filePathBase = "https://dota2.fandom.com/wiki/Special:FilePath/"
    ),
    LIQUIPEDIA(
        label = "Liquipedia",
        parseApiBase = "https://liquipedia.net/dota2/api.php",
        fileInfoApiBase = "https://liquipedia.net/commons/api.php",
        filePathBase = "https://liquipedia.net/commons/Special:FilePath/"
    )
}

/**
 * Resolves authentic Dota 2 hero voice response .mp3 stream URLs from MediaWiki
 * hero response pages and caches results in memory for instant replays.
 */
object DotaVoiceResolver {
    private const val TAG = "DotaVoiceResolver"
    private const val USER_AGENT = "AegisQuizAndroid/1.0 (https://github.com/aegis-quiz)"
    private const val CONNECT_TIMEOUT_MS = 4500
    private const val READ_TIMEOUT_MS = 5500

    private val heroEntriesCache = ConcurrentHashMap<String, Pair<WikiSource, List<WikiVoiceEntry>>>()
    private val resolvedQuoteCache = ConcurrentHashMap<String, ResolvedVoiceAudio>()
    private val failedQuotes = ConcurrentHashMap.newKeySet<String>()

    private val sm2TagRegex = Regex(
        """(?:<sm2>|\{\{sm2\|)\s*([^<}|]+\.(?:mp3|ogg|wav))\s*(?:</sm2>|\}\})([^\n]*)""",
        RegexOption.IGNORE_CASE
    )

    private val nonVerbalHeroes = setOf("io", "marci", "phoenix", "primal beast")

    suspend fun resolveAudioForQuote(
        quoteId: String,
        heroName: String,
        quoteText: String
    ): ResolvedVoiceAudio? {
        resolvedQuoteCache[quoteId]?.let { return it }
        if (failedQuotes.contains(quoteId)) return null

        return withContext(Dispatchers.IO) {
            try {
                val (source, entries) = fetchHeroVoiceEntries(heroName)
                    ?: return@withContext null
                if (entries.isEmpty()) {
                    failedQuotes.add(quoteId)
                    return@withContext null
                }

                val matchedEntry = findBestEntry(heroName, quoteText, quoteId, entries)
                    ?: run {
                        failedQuotes.add(quoteId)
                        return@withContext null
                    }

                val mp3Url = resolveDirectFileUrl(source, matchedEntry.filename)
                    ?: (source.filePathBase + urlEncodePathSegment(matchedEntry.filename))

                val resolved = ResolvedVoiceAudio(mp3Url = mp3Url, source = source.label)
                resolvedQuoteCache[quoteId] = resolved
                resolved
            } catch (e: Exception) {
                Log.w(TAG, "Failed to resolve voice audio for $heroName ($quoteId): ${e.message}")
                null
            }
        }
    }

    private fun fetchHeroVoiceEntries(heroName: String): Pair<WikiSource, List<WikiVoiceEntry>>? {
        val cacheKey = heroName.lowercase(Locale.US)
        heroEntriesCache[cacheKey]?.let { return it }

        val pageTitle = "${heroName.replace(" ", "_")}/Responses"
        for (source in listOf(WikiSource.FANDOM, WikiSource.LIQUIPEDIA)) {
            val wikitext = fetchResponsesWikitext(source, pageTitle) ?: continue
            val entries = parseVoiceEntries(wikitext)
            if (entries.isNotEmpty()) {
                val result = source to entries
                heroEntriesCache[cacheKey] = result
                return result
            }
        }
        return null
    }

    private fun fetchResponsesWikitext(source: WikiSource, pageTitle: String): String? {
        val encodedPage = URLEncoder.encode(pageTitle, "UTF-8")
        val url = "${source.parseApiBase}?action=parse&page=$encodedPage&prop=wikitext&redirects=1&format=json"
        val body = httpGetString(url) ?: return null
        return try {
            val root = JSONObject(body)
            val parse = root.optJSONObject("parse") ?: return null
            val wikitextObj = parse.optJSONObject("wikitext") ?: return null
            wikitextObj.optString("*", "").takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.w(TAG, "Error parsing wikitext from ${source.label} for $pageTitle: ${e.message}")
            null
        }
    }

    private fun parseVoiceEntries(wikitext: String): List<WikiVoiceEntry> {
        val results = mutableListOf<WikiVoiceEntry>()
        for (match in sm2TagRegex.findAll(wikitext)) {
            val rawFile = match.groupValues[1].trim()
            if (rawFile.isBlank()) continue
            val normalizedFile = rawFile.replace(" ", "_")
            // Clean wiki markup from the spoken line following the audio tag
            val rawLine = match.groupValues[2]
                .replace(Regex("""\[\[(?:[^|\]]*\|)?([^\]]+)\]\]"""), "$1")
                .replace(Regex("""\{\{[^}]+\}\}"""), " ")
                .replace(Regex("""<[^>]+>"""), " ")
                .replace("''", "")
                .trim()
            val tokens = normalizeToTokens(rawLine)
            results.add(
                WikiVoiceEntry(
                    filename = normalizedFile,
                    transcript = rawLine,
                    normalizedTokens = tokens
                )
            )
        }
        return results
    }

    private fun findBestEntry(
        heroName: String,
        quoteText: String,
        quoteId: String,
        entries: List<WikiVoiceEntry>
    ): WikiVoiceEntry? {
        // Non-verbal heroes (Io, Marci, Phoenix, Primal Beast) have sound clips instead of speech text
        if (quoteText.trim().startsWith("*") || heroName.lowercase(Locale.US) in nonVerbalHeroes) {
            val preferred = entries.filter {
                val f = it.filename.lowercase(Locale.US)
                !f.contains("death") && !f.contains("pain") && !f.contains("hurt")
            }.ifEmpty { entries }
            val idx = (quoteId.hashCode() and Int.MAX_VALUE) % preferred.size
            return preferred[idx]
        }

        val targetNorm = normalizeText(quoteText)
        val targetTokens = normalizeToTokens(quoteText)
        if (targetTokens.isEmpty()) return null

        var bestEntry: WikiVoiceEntry? = null
        var bestScore = 0.0

        for (entry in entries) {
            if (entry.normalizedTokens.isEmpty()) continue
            val candidateNorm = normalizeText(entry.transcript)
            if (candidateNorm == targetNorm) {
                return entry
            }

            val overlap = targetTokens.intersect(entry.normalizedTokens).size
            if (overlap == 0) continue

            // Dice coefficient + substring bonus for crisp exact-line matching
            val dice = (2.0 * overlap) / (targetTokens.size + entry.normalizedTokens.size)
            val substringBonus = if (
                candidateNorm.length >= 8 &&
                (candidateNorm.contains(targetNorm) || targetNorm.contains(candidateNorm))
            ) 0.25 else 0.0

            val score = (dice + substringBonus).coerceAtMost(1.0)
            if (score > bestScore) {
                bestScore = score
                bestEntry = entry
            }
        }

        // Only play an MP3 when we have a genuine match for the displayed line
        return if (bestScore >= 0.45) bestEntry else null
    }

    private fun resolveDirectFileUrl(source: WikiSource, filename: String): String? {
        val cleanName = filename.removePrefix("File:").removePrefix("file:").trim()
        val encodedTitle = URLEncoder.encode("File:$cleanName", "UTF-8")
        val apiUrl =
            "${source.fileInfoApiBase}?action=query&titles=$encodedTitle&prop=imageinfo&iiprop=url&format=json"
        val body = httpGetString(apiUrl) ?: return null
        return try {
            val pages = JSONObject(body)
                .optJSONObject("query")
                ?.optJSONObject("pages") ?: return null
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val imageInfo = page.optJSONArray("imageinfo") ?: continue
                if (imageInfo.length() > 0) {
                    val directUrl = imageInfo.optJSONObject(0)?.optString("url", "")
                    if (!directUrl.isNullOrBlank() && directUrl.startsWith("http")) {
                        return directUrl
                    }
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Error resolving file URL for $cleanName: ${e.message}")
            null
        }
    }

    private fun httpGetString(urlString: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun urlEncodePathSegment(segment: String): String {
        return URLEncoder.encode(segment.replace(" ", "_"), "UTF-8").replace("+", "%20")
    }

    private fun normalizeText(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace("’", "'")
            .replace("don't", "do not")
            .replace("can't", "cannot")
            .replace("won't", "will not")
            .replace("you'll", "you will")
            .replace("you're", "you are")
            .replace("aren't", "are not")
            .replace("weren't", "were not")
            .replace("isn't", "is not")
            .replace("it's", "it is")
            .replace("that's", "that is")
            .replace("i'm", "i am")
            .replace("i'd", "i would")
            .replace("i've", "i have")
            .replace("i'll", "i will")
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun normalizeToTokens(raw: String): Set<String> {
        val norm = normalizeText(raw)
        if (norm.isBlank()) return emptySet()
        return norm.split(" ").filter { it.isNotBlank() }.toSet()
    }
}
