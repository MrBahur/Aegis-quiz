package com.example.web

import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaHero
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.dota.ResolvedQuestion
import com.example.data.local.ClientType
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.RemoteLanSnapshot
import com.example.data.local.RoomStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class LanJoinResult(
    val playerId: String,
    val roomCode: String
)

/**
 * Lightweight HTTP client allowing Android phones on the same Wi-Fi network
 * to join and play live in a Host phone's embedded LocalLanWebServer.
 */
object LocalLanClient {
    private const val CONNECT_TIMEOUT_MS = 3500
    private const val READ_TIMEOUT_MS = 4000

    fun normalizeBaseUrl(rawInput: String): String {
        val trimmed = rawInput.trim().removeSuffix("/")
        if (trimmed.isBlank()) return ""
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }
        val withoutQuery = withScheme.substringBefore("?").removeSuffix("/")
        // Default to port 8080 if user typed only an IP address like 192.168.1.12
        val afterScheme = withoutQuery.substringAfter("://")
        val hostPart = afterScheme.substringBefore("/")
        return if (!hostPart.contains(":")) {
            val scheme = withoutQuery.substringBefore("://")
            "$scheme://$hostPart:8080"
        } else {
            val scheme = withoutQuery.substringBefore("://")
            "$scheme://$hostPart"
        }
    }

    suspend fun joinRoom(
        baseUrl: String,
        roomCode: String?,
        displayName: String,
        avatar: HeroAttribute
    ): Result<LanJoinResult> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                if (!roomCode.isNullOrBlank()) put("code", roomCode.trim().uppercase())
                put("displayName", displayName.trim().ifBlank { "Arena Hero" }.take(28))
                put("avatarKey", avatar.name)
                put("clientType", ClientType.ANDROID.name)
            }
            val resp = postJson("$baseUrl/api/join", payload.toString())
            val json = JSONObject(resp)
            if (json.optBoolean("ok", false)) {
                Result.success(
                    LanJoinResult(
                        playerId = json.getString("playerId"),
                        roomCode = json.getString("roomCode")
                    )
                )
            } else {
                Result.failure(IllegalStateException(json.optString("error", "Could not join local room.")))
            }
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException(
                    "Could not reach Host at $baseUrl. Check that both phones are on the same Wi-Fi."
                )
            )
        }
    }

    suspend fun fetchState(
        baseUrl: String,
        roomCode: String,
        playerId: String
    ): Result<RemoteLanSnapshot> = withContext(Dispatchers.IO) {
        try {
            val encodedCode = URLEncoder.encode(roomCode, "UTF-8")
            val encodedPlayer = URLEncoder.encode(playerId, "UTF-8")
            val resp = getString("$baseUrl/api/state?code=$encodedCode&playerId=$encodedPlayer")
            val json = JSONObject(resp)
            if (!json.optBoolean("ok", false)) {
                return@withContext Result.failure(
                    IllegalStateException(json.optString("error", "This room was closed by the Host."))
                )
            }

            val status = RoomStatus.fromRaw(json.optString("status", "LOBBY"))
            val roundCount = json.optInt("roundCount", 10)
            val roundIdx = json.optInt("currentQuestionIndex", 0)
            val questionIdsPlaceholder = List(roundCount) { "q_$it" }

            val room = LocalRoomState(
                code = json.optString("code", roomCode),
                hostUid = json.optString("hostUid", "host"),
                hostName = json.optString("hostName", "Host"),
                status = status,
                roundCount = roundCount,
                timeLimitSec = json.optInt("timeLimitSec", 15),
                attributeFilter = AttributeFilter.fromRaw(json.optString("attributeFilter", "ALL")),
                hostParticipating = json.optBoolean("hostParticipating", true),
                questionIds = questionIdsPlaceholder,
                currentQuestionIndex = roundIdx
            )

            val playersArr = json.optJSONArray("players")
            val players = buildList {
                if (playersArr != null) {
                    for (i in 0 until playersArr.length()) {
                        val p = playersArr.optJSONObject(i) ?: continue
                        add(
                            LocalPlayer(
                                uid = p.optString("uid", ""),
                                displayName = p.optString("displayName", "Hero"),
                                avatar = HeroAttribute.fromRaw(p.optString("avatarKey", "STRENGTH")),
                                clientType = ClientType.fromRaw(p.optString("clientType", "ANDROID")),
                                score = p.optInt("score", 0),
                                streak = p.optInt("streak", 0),
                                bestStreak = p.optInt("bestStreak", 0),
                                correctCount = p.optInt("correctCount", 0),
                                lastRoundIndex = p.optInt("lastRoundIndex", -1),
                                lastAnswerIndex = p.optInt("lastAnswerIndex", -1),
                                lastAnswerCorrect = p.optBoolean("lastAnswerCorrect", false),
                                lastRoundPoints = p.optInt("lastRoundPoints", 0)
                            )
                        )
                    }
                }
            }

            val qObj = json.optJSONObject("question")
            val resolvedQuestion = if (qObj != null) {
                val quote = qObj.optString("quote", "")
                val choicesArr = qObj.optJSONArray("choices")
                // Hosts on older builds only send names, so fall back to a name match.
                val choiceIdsArr = qObj.optJSONArray("choiceIds")
                val choices = buildList {
                    if (choicesArr != null) {
                        for (i in 0 until choicesArr.length()) {
                            val heroName = choicesArr.optString(i, "")
                            val heroId = choiceIdsArr?.optString(i, "").orEmpty()
                            val matchedHero = DotaQuizEngine.heroesById[heroId]
                                ?: DotaQuizEngine.allHeroes.firstOrNull {
                                    it.name.equals(heroName, ignoreCase = true)
                                }
                                ?: DotaHero(
                                    id = "h_$i",
                                    name = heroName,
                                    title = "",
                                    attribute = HeroAttribute.UNIVERSAL
                                )
                            add(matchedHero)
                        }
                    }
                }
                val correctIdx = qObj.optInt("correctIndex", 0)
                val correctHeroName = qObj.optString("correctHeroName", "")
                val correctHero = choices.getOrNull(correctIdx)
                    ?: DotaQuizEngine.allHeroes.firstOrNull { it.name.equals(correctHeroName, ignoreCase = true) }
                    ?: DotaHero(
                        id = "correct",
                        name = correctHeroName,
                        title = qObj.optString("correctHeroTitle", ""),
                        attribute = HeroAttribute.fromRaw(qObj.optString("correctHeroAttribute", "UNIVERSAL"))
                    )

                ResolvedQuestion(
                    roundIndex = roundIdx,
                    quoteId = "lan_$roundIdx",
                    quote = quote,
                    choices = choices,
                    correctIndex = correctIdx,
                    correctHero = correctHero
                )
            } else null

            Result.success(
                RemoteLanSnapshot(
                    room = room,
                    players = players,
                    remainingMs = json.optLong("remainingMs", 0L),
                    question = resolvedQuestion
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun submitAnswer(
        baseUrl: String,
        roomCode: String,
        playerId: String,
        roundIndex: Int,
        answerIndex: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("code", roomCode)
                put("playerId", playerId)
                put("roundIndex", roundIndex)
                put("answerIndex", answerIndex)
            }
            val resp = postJson("$baseUrl/api/answer", payload.toString())
            val json = JSONObject(resp)
            if (json.optBoolean("ok", false)) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException(json.optString("error", "Could not lock in answer.")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun leaveRoom(
        baseUrl: String,
        roomCode: String,
        playerId: String
    ) = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("code", roomCode)
                put("playerId", playerId)
            }
            postJson("$baseUrl/api/leave", payload.toString())
        } catch (_: Exception) {
        }
    }

    private fun getString(urlString: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            return stream?.bufferedReader()?.use { it.readText() } ?: ""
        } finally {
            conn?.disconnect()
        }
    }

    private fun postJson(urlString: String, body: String): String {
        var conn: HttpURLConnection? = null
        try {
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setFixedLengthStreamingMode(bytes.size)
            }
            conn.outputStream.use { it.write(bytes) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            return stream?.bufferedReader()?.use { it.readText() } ?: ""
        } finally {
            conn?.disconnect()
        }
    }
}
