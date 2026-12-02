package com.example.web

import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaHero
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.local.ClientType
import com.example.data.local.DisplayQuestion
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.MAX_ROOM_PLAYERS
import com.example.data.local.MAX_ROOM_ROUNDS
import com.example.data.local.RoomProbeInfo
import com.example.data.local.RoomStatus
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

data class ParsedLanTarget(
    val baseUrl: String,
    val roomCode: String?
)

data class ValidatedLanSnapshot(
    val room: LocalRoomState,
    val players: List<LocalPlayer>,
    val remainingMs: Long,
    val question: DisplayQuestion?
)

/**
 * Bounded, phase-aware validator for untrusted Host LAN payloads, mirroring website/peer-schema.js.
 * Strips control/bidi characters, enforces ranges/counts, validates icon paths, and keeps
 * older-host backward compatibility where safe (e.g. optional phaseMs, hero-name fallback).
 */
object LanProtocolValidator {
    private val UNSAFE_CHARS = Regex("[\\u0000-\\u001F\\u007F-\\u009F\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F\\u061C]")
    private val ROOM_CODE_REGEX = Regex("^[A-Z0-9]{6}$")
    private val ICON_PATH_REGEX = Regex("^/hero-minimap-icons/[a-z0-9_]{1,48}\\.png$")
    private val HERO_ID_REGEX = Regex("^[a-z0-9_]{1,48}$")
    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_\\-:.]{1,80}$")

    private val heroesById: Map<String, DotaHero> by lazy {
        DotaQuizEngine.allHeroes.associateBy { it.id }
    }
    private val heroesByNameLower: Map<String, DotaHero> by lazy {
        DotaQuizEngine.allHeroes.associateBy { it.name.lowercase() }
    }

    fun stripUnsafeChars(raw: String): String = UNSAFE_CHARS.replace(raw, "")

    fun peerText(raw: String?, fallback: String = "", maxLen: Int = 200): String {
        if (raw == null) return fallback
        val cleaned = stripUnsafeChars(raw).trim().take(maxLen)
        return cleaned.ifEmpty { fallback }
    }

    fun sanitizeIconUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = stripUnsafeChars(raw).trim()
        return if (ICON_PATH_REGEX.matches(cleaned)) cleaned else null
    }

    /**
     * Parses a user-entered LAN address or pasted join link such as:
     * - "192.168.1.5:8080"
     * - "http://192.168.1.5:8080/?code=K7M9P2"
     * - "192.168.1.5"
     */
    fun parseLanAddress(rawInput: String): ParsedLanTarget? {
        val trimmed = stripUnsafeChars(rawInput).trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }
        return try {
            val uri = URI(withScheme)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            val port = if (uri.port in 1..65535) uri.port else 8080
            val code = extractQueryParam(uri.rawQuery, "code")
                ?.uppercase()
                ?.filter { it in 'A'..'Z' || it in '0'..'9' }
                ?.takeIf { ROOM_CODE_REGEX.matches(it) }
            ParsedLanTarget(
                baseUrl = "$scheme://$host:$port",
                roomCode = code
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            val k = if (eq >= 0) pair.substring(0, eq) else pair
            if (k.equals(key, ignoreCase = true)) {
                val v = if (eq >= 0) pair.substring(eq + 1) else ""
                return runCatching { URLDecoder.decode(v, Charsets.UTF_8.name()) }.getOrNull()
            }
        }
        return null
    }

    fun sanitizeProbeInfo(json: JSONObject): RoomProbeInfo? {
        if (!json.optBoolean("ok", false)) return null
        val code = stripUnsafeChars(json.optString("code", "")).trim().uppercase()
        if (!ROOM_CODE_REGEX.matches(code)) return null
        val status = stripUnsafeChars(json.optString("status", "")).trim().uppercase()
        if (status != "LOBBY" && status != "IN_PROGRESS") return null
        val maxPlayers = json.optInt("maxPlayers", MAX_ROOM_PLAYERS)
        if (maxPlayers !in 1..MAX_ROOM_PLAYERS) return null
        val playerCount = json.optInt("playerCount", -1)
        if (playerCount !in 0..maxPlayers) return null
        val hostName = peerText(json.optString("hostName", ""), fallback = "Host", maxLen = 28)
        return RoomProbeInfo(
            code = code,
            status = status,
            playerCount = playerCount,
            maxPlayers = maxPlayers,
            hostName = hostName
        )
    }

    fun sanitizeSnapshot(
        json: JSONObject,
        requesterUid: String?
    ): ValidatedLanSnapshot? {
        if (!json.optBoolean("ok", false)) return null
        val status = RoomStatus.fromWireStrict(json.optString("status", "")) ?: return null
        val code = stripUnsafeChars(json.optString("code", "")).trim().uppercase()
        if (!ROOM_CODE_REGEX.matches(code)) return null

        val roundCount = json.optInt("roundCount", -1)
        if (roundCount !in 1..MAX_ROOM_ROUNDS) return null

        val timeLimitSec = json.optInt("timeLimitSec", -1)
        if (timeLimitSec !in 1..120) return null

        val currentQuestionIndex = json.optInt("currentQuestionIndex", -1)
        if (currentQuestionIndex !in 0..roundCount) return null

        val remainingMs = json.optLong("remainingMs", 0L).coerceIn(0L, 600_000L)
        val phaseMs = if (json.has("phaseMs") && !json.isNull("phaseMs")) {
            json.optLong("phaseMs", 0L).coerceIn(0L, 600_000L)
        } else {
            0L
        }
        val matchGeneration = json.optInt("matchGeneration", 1).coerceAtLeast(1)
        val hostName = peerText(json.optString("hostName", ""), fallback = "Host", maxLen = 28)
        val hostUid = peerText(json.optString("hostUid", ""), fallback = "", maxLen = 80)
        val hostParticipating = json.optBoolean("hostParticipating", true)
        val attributeFilter = AttributeFilter.fromKey(json.optString("attributeFilter", "ALL"))

        val playersArr = json.optJSONArray("players") ?: return null
        if (playersArr.length() > MAX_ROOM_PLAYERS) return null

        val showAnswers = status == RoomStatus.REVEAL ||
            status == RoomStatus.LEADERBOARD ||
            status == RoomStatus.FINISHED

        val players = mutableListOf<LocalPlayer>()
        val seenUids = HashSet<String>(playersArr.length())
        for (i in 0 until playersArr.length()) {
            val pObj = playersArr.optJSONObject(i) ?: return null
            val uid = stripUnsafeChars(pObj.optString("uid", "")).trim()
            if (!SAFE_ID_REGEX.matches(uid) || !seenUids.add(uid)) return null

            val displayName = peerText(pObj.optString("displayName", ""), fallback = "Player", maxLen = 28)
            val avatar = HeroAttribute.fromKey(pObj.optString("avatar", "STRENGTH"))
            val clientType = ClientType.fromWire(pObj.optString("clientType", "APP"))
            val score = pObj.optInt("score", 0).coerceIn(0, 1_000_000)
            val streak = pObj.optInt("streak", 0).coerceIn(0, MAX_ROOM_ROUNDS)
            val bestStreak = pObj.optInt("bestStreak", 0).coerceIn(0, MAX_ROOM_ROUNDS)
            val correctCount = pObj.optInt("correctCount", 0).coerceIn(0, MAX_ROOM_ROUNDS)
            val connected = pObj.optBoolean("connected", true)
            val rawLastRound = pObj.optInt("lastRoundIndex", -1).coerceIn(-1, MAX_ROOM_ROUNDS)
            val answered = if (pObj.has("answered") && !pObj.isNull("answered")) {
                pObj.optBoolean("answered", false)
            } else {
                rawLastRound == currentQuestionIndex
            }
            val isRequester = requesterUid != null && uid == requesterUid

            val lastAnswerIndex = if (showAnswers || isRequester) {
                pObj.optInt("lastAnswerIndex", -1).coerceIn(-1, 3)
            } else {
                -1
            }
            val lastAnswerCorrect = if (showAnswers) pObj.optBoolean("lastAnswerCorrect", false) else false
            val lastRoundPoints = if (showAnswers) pObj.optInt("lastRoundPoints", 0).coerceIn(0, 10_000) else 0
            val lastAnswerMs = if (showAnswers) pObj.optLong("lastAnswerMs", -1L).coerceIn(-1L, 600_000L) else -1L
            val lastStreakBroken = if (showAnswers) pObj.optBoolean("lastStreakBroken", false) else false
            val lastBasePoints = if (showAnswers) pObj.optInt("lastBasePoints", 0).coerceIn(0, 2_000) else 0
            val lastSpeedPoints = if (showAnswers) pObj.optInt("lastSpeedPoints", 0).coerceIn(0, 2_000) else 0
            val lastStreakPoints = if (showAnswers) pObj.optInt("lastStreakPoints", 0).coerceIn(0, 2_000) else 0

            players += LocalPlayer(
                uid = uid,
                displayName = displayName,
                avatar = avatar,
                clientType = clientType,
                score = score,
                streak = streak,
                bestStreak = bestStreak,
                correctCount = correctCount,
                answered = answered,
                connected = connected,
                lastRoundIndex = if (showAnswers || isRequester) rawLastRound else if (answered) currentQuestionIndex else -1,
                lastAnswerIndex = lastAnswerIndex,
                lastAnswerCorrect = lastAnswerCorrect,
                lastRoundPoints = lastRoundPoints,
                lastAnswerMs = lastAnswerMs,
                lastStreakBroken = lastStreakBroken,
                lastBasePoints = lastBasePoints,
                lastSpeedPoints = lastSpeedPoints,
                lastStreakPoints = lastStreakPoints
            )
        }

        val voteCounts = if (status == RoomStatus.REVEAL) {
            sanitizeVoteCounts(json.optJSONArray("voteCounts")) ?: listOf(0, 0, 0, 0)
        } else {
            listOf(0, 0, 0, 0)
        }

        val answeredCount = if (json.has("answeredCount") && !json.isNull("answeredCount")) {
            json.optInt("answeredCount", 0).coerceIn(0, MAX_ROOM_PLAYERS)
        } else {
            players.count { it.answered }
        }
        val activeCount = if (json.has("activeCount") && !json.isNull("activeCount")) {
            json.optInt("activeCount", players.size).coerceIn(0, MAX_ROOM_PLAYERS)
        } else {
            players.count { it.connected }.coerceAtLeast(if (players.isNotEmpty()) 1 else 0)
        }

        val needsQuestion = status == RoomStatus.QUESTION || status == RoomStatus.REVEAL
        val questionObj = json.optJSONObject("question")
        val displayQuestion = if (needsQuestion) {
            sanitizeQuestion(questionObj, requireAnswer = status == RoomStatus.REVEAL) ?: return null
        } else {
            null
        }

        val room = LocalRoomState(
            code = code,
            hostUid = hostUid,
            hostName = hostName,
            hostParticipating = hostParticipating,
            isSolo = false,
            status = status,
            roundCount = roundCount,
            timeLimitSec = timeLimitSec,
            attributeFilter = attributeFilter,
            currentQuestionIndex = currentQuestionIndex,
            matchGeneration = matchGeneration,
            questionIds = List(roundCount) { "q_$it" },
            phaseMs = phaseMs,
            answeredCount = answeredCount,
            activeCount = activeCount,
            voteCounts = voteCounts
        )

        return ValidatedLanSnapshot(
            room = room,
            players = players,
            remainingMs = remainingMs,
            question = displayQuestion
        )
    }

    private fun sanitizeVoteCounts(arr: JSONArray?): List<Int>? {
        if (arr == null || arr.length() != 4) return null
        return List(4) { i ->
            val v = arr.optInt(i, -1)
            if (v !in 0..MAX_ROOM_PLAYERS) return null
            v
        }
    }

    private fun sanitizeQuestion(qObj: JSONObject?, requireAnswer: Boolean): DisplayQuestion? {
        if (qObj == null) return null
        val quote = peerText(qObj.optString("quote", ""), fallback = "", maxLen = 400)
        if (quote.isEmpty()) return null
        val choicesArr = qObj.optJSONArray("choices") ?: return null
        if (choicesArr.length() != 4) return null

        val choiceIdsArr = qObj.optJSONArray("choiceIds")
        val iconUrlsArr = qObj.optJSONArray("choiceIconUrls")

        val choices = mutableListOf<DotaHero>()
        for (i in 0 until 4) {
            val name = peerText(choicesArr.optString(i, ""), fallback = "", maxLen = 60)
            if (name.isEmpty()) return null
            val rawId = choiceIdsArr?.optString(i, "")?.let { stripUnsafeChars(it).trim() }.orEmpty()
            val validId = rawId.takeIf { HERO_ID_REGEX.matches(it) }
            // Validate optional icon URL if provided; ignore unsafe paths safely.
            val iconUrl = iconUrlsArr?.optString(i, null)
            val iconHeroId = sanitizeIconUrl(iconUrl)
                ?.removePrefix("/hero-minimap-icons/")
                ?.removeSuffix(".png")

            val catalogHero = (validId?.let { heroesById[it] })
                ?: (iconHeroId?.let { heroesById[it] })
                ?: heroesByNameLower[name.lowercase()]

            choices += catalogHero?.copy(name = name) ?: DotaHero(
                id = validId ?: iconHeroId ?: "choice_$i",
                name = name,
                title = "",
                attribute = HeroAttribute.STRENGTH
            )
        }

        if (!requireAnswer) {
            return DisplayQuestion(
                id = peerText(qObj.optString("id", "remote"), fallback = "remote", maxLen = 80),
                quote = quote,
                choices = choices,
                correctIndex = null,
                correctHero = null
            )
        }

        if (!qObj.has("correctIndex") || qObj.isNull("correctIndex")) return null
        val correctIndex = qObj.optInt("correctIndex", -1)
        if (correctIndex !in 0..3) return null

        val baseCorrect = choices[correctIndex]
        val correctName = peerText(qObj.optString("correctHeroName", baseCorrect.name), fallback = baseCorrect.name, maxLen = 60)
        val correctTitle = peerText(qObj.optString("correctHeroTitle", baseCorrect.title), fallback = baseCorrect.title, maxLen = 80)
        val correctAttr = HeroAttribute.fromKey(qObj.optString("correctHeroAttribute", baseCorrect.attribute.name))

        return DisplayQuestion(
            id = peerText(qObj.optString("id", "remote"), fallback = "remote", maxLen = 80),
            quote = quote,
            choices = choices,
            correctIndex = correctIndex,
            correctHero = baseCorrect.copy(
                name = correctName,
                title = correctTitle,
                attribute = correctAttr
            )
        )
    }
}
