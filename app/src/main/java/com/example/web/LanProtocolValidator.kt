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
        if (LanJson.optStrictBoolean(json, "ok") != LanJson.Field.Value(true)) return null
        val code = (json.opt("code") as? String)?.trim()?.uppercase() ?: return null
        if (!ROOM_CODE_REGEX.matches(code)) return null
        val status = (json.opt("status") as? String)?.trim()?.uppercase() ?: return null
        if (status != "LOBBY" && status != "IN_PROGRESS") return null
        val maxPlayers = boundedInt(json, "maxPlayers", 1..MAX_ROOM_PLAYERS, default = MAX_ROOM_PLAYERS) ?: return null
        val playerCount = boundedInt(json, "playerCount", 0..maxPlayers, default = null) ?: return null
        val hostName = peerText(json.opt("hostName") as? String, fallback = "Host", maxLen = 28)
        return RoomProbeInfo(
            code = code,
            status = status,
            playerCount = playerCount,
            maxPlayers = maxPlayers,
            hostName = hostName
        )
    }

    /** A strict integer in [range]; [default] when absent. Wrong type or out of range is null. */
    private fun boundedInt(json: JSONObject, key: String, range: IntRange, default: Int?): Int? =
        when (val f = LanJson.optStrictInt(json, key)) {
            is LanJson.Field.Missing -> default
            is LanJson.Field.Value -> f.value.takeIf { it in range }
            is LanJson.Field.Invalid -> null
        }

    private fun boundedLong(json: JSONObject, key: String, range: LongRange, default: Long?): Long? =
        when (val f = LanJson.optStrictLong(json, key)) {
            is LanJson.Field.Missing -> default
            is LanJson.Field.Value -> f.value.takeIf { it in range }
            is LanJson.Field.Invalid -> null
        }

    /** A real JSON boolean; [default] when absent. `"false"` or `0` are rejected (null). */
    private fun strictBoolean(json: JSONObject, key: String, default: Boolean): Boolean? =
        when (val f = LanJson.optStrictBoolean(json, key)) {
            is LanJson.Field.Missing -> default
            is LanJson.Field.Value -> f.value
            is LanJson.Field.Invalid -> null
        }

    /** Optional string field: absent is [default], a non-string is rejected (null). */
    private fun optionalString(json: JSONObject, key: String, default: String): String? =
        if (!json.has(key)) default else json.opt(key) as? String

    /**
     * Validates one `/api/state` reply before any of it is committed. Returns null for anything
     * malformed: wrong types (no string/number/boolean coercion), out-of-range integers, a round index
     * outside `0 until roundCount`, a different room than [expectedCode], duplicate players, or a
     * question without four distinct legitimate heroes. Answer-derived fields are only read in the
     * phases that may carry them; documented optional fields fall back to safe defaults.
     */
    fun sanitizeSnapshot(
        json: JSONObject,
        requesterUid: String?,
        expectedCode: String? = null
    ): ValidatedLanSnapshot? {
        if (LanJson.optStrictBoolean(json, "ok") != LanJson.Field.Value(true)) return null
        val status = RoomStatus.fromWireStrict(json.opt("status") as? String) ?: return null
        val code = (json.opt("code") as? String)?.trim()?.uppercase() ?: return null
        if (!ROOM_CODE_REGEX.matches(code)) return null
        if (expectedCode != null && code != expectedCode.trim().uppercase()) return null

        val roundCount = boundedInt(json, "roundCount", 1..MAX_ROOM_ROUNDS, default = null) ?: return null
        val timeLimitSec = boundedInt(json, "timeLimitSec", 1..120, default = null) ?: return null
        val currentQuestionIndex = boundedInt(json, "currentQuestionIndex", 0 until roundCount, default = null) ?: return null
        val remainingMs = boundedLong(json, "remainingMs", 0L..600_000L, default = 0L) ?: return null
        val phaseMs = if (json.isNull("phaseMs") && json.has("phaseMs")) {
            0L
        } else {
            boundedLong(json, "phaseMs", 0L..600_000L, default = 0L) ?: return null
        }
        val matchGeneration = boundedInt(json, "matchGeneration", 1..Int.MAX_VALUE, default = 1) ?: return null
        val hostName = peerText(optionalString(json, "hostName", "") ?: return null, fallback = "Host", maxLen = 28)
        val hostUid = optionalString(json, "hostUid", "")?.trim() ?: return null
        if (hostUid.isNotEmpty() && !SAFE_ID_REGEX.matches(hostUid)) return null
        val hostParticipating = strictBoolean(json, "hostParticipating", default = true) ?: return null
        val attributeFilter = AttributeFilter.fromKey(optionalString(json, "attributeFilter", "ALL") ?: return null)

        val playersArr = json.opt("players") as? JSONArray ?: return null
        if (playersArr.length() > MAX_ROOM_PLAYERS) return null

        val showAnswers = status == RoomStatus.REVEAL ||
            status == RoomStatus.LEADERBOARD ||
            status == RoomStatus.FINISHED

        val players = mutableListOf<LocalPlayer>()
        val seenUids = HashSet<String>(playersArr.length())
        for (i in 0 until playersArr.length()) {
            val pObj = playersArr.opt(i) as? JSONObject ?: return null
            val uid = (pObj.opt("uid") as? String)?.trim() ?: return null
            if (!SAFE_ID_REGEX.matches(uid) || !seenUids.add(uid)) return null

            val displayName = peerText(optionalString(pObj, "displayName", "") ?: return null, fallback = "Player", maxLen = 28)
            // Protocol 2 sends "avatar"; older hosts only "avatarKey".
            val avatarRaw = (pObj.opt("avatar") as? String) ?: (pObj.opt("avatarKey") as? String) ?: "STRENGTH"
            val avatar = HeroAttribute.fromKey(avatarRaw)
            val clientType = ClientType.fromWire(optionalString(pObj, "clientType", "APP") ?: return null)
            val score = boundedInt(pObj, "score", 0..1_000_000, default = 0) ?: return null
            val streak = boundedInt(pObj, "streak", 0..MAX_ROOM_ROUNDS, default = 0) ?: return null
            val bestStreak = boundedInt(pObj, "bestStreak", 0..MAX_ROOM_ROUNDS, default = 0) ?: return null
            val correctCount = boundedInt(pObj, "correctCount", 0..MAX_ROOM_ROUNDS, default = 0) ?: return null
            val connected = strictBoolean(pObj, "connected", default = true) ?: return null
            val rawLastRound = boundedInt(pObj, "lastRoundIndex", -1 until MAX_ROOM_ROUNDS, default = -1) ?: return null
            val answered = when (val f = LanJson.optStrictBoolean(pObj, "answered")) {
                is LanJson.Field.Missing -> rawLastRound == currentQuestionIndex
                is LanJson.Field.Value -> f.value
                is LanJson.Field.Invalid -> return null
            }
            val rank = boundedInt(pObj, "rank", 0..MAX_ROOM_PLAYERS, default = 0) ?: return null
            val prevRank = boundedInt(pObj, "prevRank", 0..MAX_ROOM_PLAYERS, default = 0) ?: return null
            val isRequester = requesterUid != null && uid == requesterUid

            val rawPick = boundedInt(pObj, "lastAnswerIndex", -1..3, default = -1) ?: return null
            val lastAnswerIndex = if (showAnswers || (isRequester && status == RoomStatus.QUESTION)) rawPick else -1
            var lastAnswerCorrect = false
            var lastRoundPoints = 0
            var lastAnswerMs = -1L
            var lastStreakBroken = false
            var lastBasePoints = 0
            var lastSpeedPoints = 0
            var lastStreakPoints = 0
            if (showAnswers) {
                lastAnswerCorrect = strictBoolean(pObj, "lastAnswerCorrect", default = false) ?: return null
                lastRoundPoints = boundedInt(pObj, "lastRoundPoints", 0..10_000, default = 0) ?: return null
                lastAnswerMs = boundedLong(pObj, "lastAnswerMs", -1L..600_000L, default = -1L) ?: return null
                lastStreakBroken = strictBoolean(pObj, "lastStreakBroken", default = false) ?: return null
                lastBasePoints = boundedInt(pObj, "lastBasePoints", 0..2_000, default = 0) ?: return null
                lastSpeedPoints = boundedInt(pObj, "lastSpeedPoints", 0..2_000, default = 0) ?: return null
                lastStreakPoints = boundedInt(pObj, "lastStreakPoints", 0..2_000, default = 0) ?: return null
            }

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
                lastStreakPoints = lastStreakPoints,
                rank = rank,
                prevRank = prevRank
            )
        }
        // Ranks are only trusted when they form a permutation of 1..n.
        val ranked = if (players.isNotEmpty() && players.all { it.rank > 0 } &&
            players.map { it.rank }.toSet() == (1..players.size).toSet()
        ) {
            players
        } else {
            players.map { it.copy(rank = 0, prevRank = 0) }
        }

        val voteCounts = if (status == RoomStatus.REVEAL && json.has("voteCounts")) {
            sanitizeVoteCounts(json.opt("voteCounts") as? JSONArray) ?: return null
        } else {
            listOf(0, 0, 0, 0)
        }

        val answeredCount = boundedInt(json, "answeredCount", 0..MAX_ROOM_PLAYERS, default = players.count { it.answered }) ?: return null
        val activeCount = boundedInt(
            json,
            "activeCount",
            0..MAX_ROOM_PLAYERS,
            default = players.count { it.connected }.coerceAtLeast(if (players.isNotEmpty()) 1 else 0)
        ) ?: return null

        val needsQuestion = status == RoomStatus.QUESTION || status == RoomStatus.REVEAL
        val displayQuestion = if (needsQuestion) {
            sanitizeQuestion(
                json.opt("question") as? JSONObject,
                requireAnswer = status == RoomStatus.REVEAL,
                displayId = "lan_${matchGeneration}_$currentQuestionIndex"
            ) ?: return null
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
            players = ranked,
            remainingMs = remainingMs,
            question = displayQuestion
        )
    }

    private fun sanitizeVoteCounts(arr: JSONArray?): List<Int>? {
        if (arr == null || arr.length() != 4) return null
        return List(4) { i ->
            val raw = arr.opt(i)
            val v = when (raw) {
                is Int -> raw
                is Long -> raw.toInt().takeIf { it.toLong() == raw } ?: return null
                is Double -> if (raw % 1.0 == 0.0) raw.toInt() else return null
                else -> return null
            }
            if (v !in 0..MAX_ROOM_PLAYERS) return null
            v
        }
    }

    /**
     * Four distinct, non-empty choices that each name a real catalog hero (by a valid id, or by name
     * for hosts that send no ids). The wire `id` is ignored: clients use the opaque [displayId].
     */
    private fun sanitizeQuestion(qObj: JSONObject?, requireAnswer: Boolean, displayId: String): DisplayQuestion? {
        if (qObj == null) return null
        val quote = peerText(qObj.opt("quote") as? String ?: return null, fallback = "", maxLen = 400)
        if (quote.isEmpty()) return null
        val choicesArr = qObj.opt("choices") as? JSONArray ?: return null
        if (choicesArr.length() != 4) return null

        val choiceIdsArr = when {
            !qObj.has("choiceIds") || qObj.isNull("choiceIds") -> null
            else -> (qObj.opt("choiceIds") as? JSONArray)?.takeIf { it.length() == 4 } ?: return null
        }

        val choices = mutableListOf<DotaHero>()
        for (i in 0 until 4) {
            val name = peerText(choicesArr.opt(i) as? String ?: return null, fallback = "", maxLen = 60)
            if (name.isEmpty()) return null
            val catalogHero = if (choiceIdsArr != null) {
                val rawId = (choiceIdsArr.opt(i) as? String)?.trim() ?: return null
                if (!HERO_ID_REGEX.matches(rawId)) return null
                heroesById[rawId] ?: return null
            } else {
                heroesByNameLower[name.lowercase()] ?: return null
            }
            choices += catalogHero.copy(name = name)
        }
        if (choices.map { it.id }.toSet().size != 4) return null

        if (!requireAnswer) {
            // Even if a host leaked correctIndex during QUESTION, it is never read here.
            return DisplayQuestion(
                id = displayId,
                quote = quote,
                choices = choices,
                correctIndex = null,
                correctHero = null
            )
        }

        val correctIndex = (LanJson.optStrictInt(qObj, "correctIndex") as? LanJson.Field.Value)?.value ?: return null
        if (correctIndex !in 0..3) return null

        val baseCorrect = choices[correctIndex]
        val correctName = peerText(qObj.opt("correctHeroName") as? String, fallback = baseCorrect.name, maxLen = 60)
        val correctTitle = peerText(qObj.opt("correctHeroTitle") as? String, fallback = baseCorrect.title, maxLen = 80)
        val correctAttr = (qObj.opt("correctHeroAttribute") as? String)
            ?.let { label -> HeroAttribute.entries.firstOrNull { it.label.equals(label, ignoreCase = true) || it.name.equals(label, ignoreCase = true) } }
            ?: baseCorrect.attribute

        return DisplayQuestion(
            id = displayId,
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
