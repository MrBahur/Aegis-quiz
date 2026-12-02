package com.example.web

import com.example.data.dota.HeroAttribute
import com.example.data.local.RoomProbeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class LanJoinResponse(
    val playerId: String,
    val token: String,
    val roomCode: String,
    val matchGeneration: Int
)

sealed class LanClientError(val userMessage: String) {
    data class RemovedByHost(val reason: String = "The host removed you from the room.") : LanClientError(reason)
    data class RoomClosed(val reason: String = "The host closed this room.") : LanClientError(reason)
    data class WrongRoom(val reason: String = "Room code does not match this Host.") : LanClientError(reason)
    data class IncompatibleProtocol(
        val reason: String = "The host sent room data this app couldn't read. Ask the host to update or restart the room."
    ) : LanClientError(reason)

    data class Rejected(val reason: String) : LanClientError(reason)
    data class Unreachable(val reason: String = "Couldn't reach the Host on local Wi-Fi.") : LanClientError(reason)
}

class LanClientException(val error: LanClientError) : Exception(error.userMessage)

/**
 * Pure Kotlin HTTP client for Android guest phones connecting to a Host's LocalLanWebServer
 * over local Wi-Fi / Hotspot. Validates all Host payloads through LanProtocolValidator.
 */
object LocalLanClient {
    private const val CONNECT_TIMEOUT_MS = 3500
    private const val READ_TIMEOUT_MS = 3500
    private const val PROBE_TIMEOUT_MS = 2500

    fun normalizeBaseUrl(rawInput: String): String {
        val parsed = LanProtocolValidator.parseLanAddress(rawInput)
        if (parsed != null) return parsed.baseUrl
        val trimmed = rawInput.trim().trimEnd('/')
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains(":") -> "http://$trimmed"
            else -> "http://$trimmed:8080"
        }
    }

    suspend fun probeRoom(
        baseUrl: String,
        expectedCode: String? = null
    ): Result<RoomProbeInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val (httpCode, body) = getRaw("$normalized/api/probe", timeoutMs = PROBE_TIMEOUT_MS)
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: throw LanClientException(LanClientError.IncompatibleProtocol())
            if (httpCode == 404) {
                val msg = LanProtocolValidator.peerText(json.optString("error", ""), "Room is no longer active.")
                throw LanClientException(LanClientError.RoomClosed(msg))
            }
            if (httpCode == 429) {
                val msg = LanProtocolValidator.peerText(json.optString("error", ""), "Too many room checks.")
                throw LanClientException(LanClientError.Unreachable(msg))
            }
            val info = LanProtocolValidator.sanitizeProbeInfo(json)
                ?: throw LanClientException(LanClientError.IncompatibleProtocol())
            val expected = expectedCode?.trim()?.uppercase().orEmpty()
            if (expected.isNotEmpty() && info.code != expected) {
                throw LanClientException(
                    LanClientError.WrongRoom("Host is running room ${info.code}, not $expected.")
                )
            }
            info
        }.recoverCatching { throw mapThrowable(it) }
    }

    suspend fun joinRoom(
        baseUrl: String,
        roomCode: String?,
        displayName: String,
        avatar: HeroAttribute,
        resumeToken: String? = null
    ): Result<LanJoinResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val payload = JSONObject().apply {
                put("code", roomCode.orEmpty().trim().uppercase())
                put("displayName", LanProtocolValidator.peerText(displayName, "Dota Hero", maxLen = 24))
                put("avatarKey", avatar.name)
                put("clientType", "APP")
                if (!resumeToken.isNullOrBlank()) {
                    put("token", resumeToken)
                }
            }
            val (httpCode, body) = postJsonRaw("$normalized/api/join", payload, token = resumeToken)
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: throw LanClientException(LanClientError.IncompatibleProtocol())

            if (!json.optBoolean("ok", false)) {
                throw classifyErrorResponse(httpCode, json, fallback = "Unable to join Host room.")
            }
            val playerId = LanProtocolValidator.stripUnsafeChars(json.optString("playerId", "")).trim()
            val returnedToken = LanProtocolValidator.stripUnsafeChars(json.optString("token", "")).trim()
                .ifEmpty { playerId } // Backward compatibility with older hosts that omitted token
            val returnedCode = LanProtocolValidator.stripUnsafeChars(json.optString("roomCode", roomCode.orEmpty()))
                .trim().uppercase()
            val matchGen = json.optInt("matchGeneration", 1).coerceAtLeast(1)
            if (playerId.isEmpty() || returnedCode.length != 6) {
                throw LanClientException(LanClientError.IncompatibleProtocol())
            }
            LanJoinResponse(
                playerId = playerId,
                token = returnedToken,
                roomCode = returnedCode,
                matchGeneration = matchGen
            )
        }.recoverCatching { throw mapThrowable(it) }
    }

    suspend fun fetchState(
        baseUrl: String,
        roomCode: String,
        token: String,
        expectedUid: String
    ): Result<ValidatedLanSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val encodedCode = URLEncoder.encode(roomCode, "UTF-8")
            val encodedToken = URLEncoder.encode(token, "UTF-8")
            val encodedUid = URLEncoder.encode(expectedUid, "UTF-8")
            // Send token in header + query, and playerId for backward compatibility with older hosts
            val (httpCode, body) = getRaw(
                "$normalized/api/state?code=$encodedCode&token=$encodedToken&playerId=$encodedUid",
                token = token
            )
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: throw LanClientException(LanClientError.IncompatibleProtocol())

            if (!json.optBoolean("ok", false)) {
                throw classifyErrorResponse(httpCode, json, fallback = "Host room is no longer active.")
            }
            LanProtocolValidator.sanitizeSnapshot(json, requesterUid = expectedUid)
                ?: throw LanClientException(LanClientError.IncompatibleProtocol())
        }.recoverCatching { throw mapThrowable(it) }
    }

    suspend fun submitAnswer(
        baseUrl: String,
        roomCode: String,
        token: String,
        playerId: String,
        roundIndex: Int,
        answerIndex: Int,
        matchGeneration: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val payload = JSONObject().apply {
                put("code", roomCode)
                put("token", token)
                put("playerId", playerId)
                put("roundIndex", roundIndex)
                put("answerIndex", answerIndex)
                put("matchGeneration", matchGeneration)
            }
            val (httpCode, body) = postJsonRaw("$normalized/api/answer", payload, token = token)
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: throw LanClientException(LanClientError.IncompatibleProtocol())
            if (!json.optBoolean("ok", false)) {
                throw classifyErrorResponse(httpCode, json, fallback = "Answer not accepted.")
            }
        }.recoverCatching { throw mapThrowable(it) }
    }

    suspend fun leaveRoom(
        baseUrl: String,
        roomCode: String,
        token: String,
        playerId: String
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val payload = JSONObject().apply {
                put("code", roomCode)
                put("token", token)
                put("playerId", playerId)
            }
            postJsonRaw("$normalized/api/leave", payload, token = token)
        }
    }

    private fun classifyErrorResponse(
        httpCode: Int,
        json: JSONObject,
        fallback: String
    ): LanClientException {
        val reason = json.optString("reason", "").trim().lowercase()
        val message = LanProtocolValidator.peerText(json.optString("error", ""), fallback)
        return when {
            reason == "removed" || httpCode == 403 -> LanClientException(LanClientError.RemovedByHost(message))
            reason == "closed" -> LanClientException(LanClientError.RoomClosed(message))
            reason == "wrong_room" -> LanClientException(LanClientError.WrongRoom(message))
            httpCode == 404 -> LanClientException(LanClientError.RoomClosed(message))
            else -> LanClientException(LanClientError.Rejected(message))
        }
    }

    private fun mapThrowable(t: Throwable): Throwable = when (t) {
        is LanClientException -> t
        is IOException -> LanClientException(LanClientError.Unreachable())
        else -> LanClientException(LanClientError.Unreachable(t.message ?: "Connection failed."))
    }

    private fun getRaw(
        urlString: String,
        token: String? = null,
        timeoutMs: Int = READ_TIMEOUT_MS
    ): Pair<Int, String> {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = minOf(CONNECT_TIMEOUT_MS, timeoutMs)
            readTimeout = timeoutMs
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                setRequestProperty("X-Aegis-Token", token)
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun postJsonRaw(
        urlString: String,
        body: JSONObject,
        token: String? = null
    ): Pair<Int, String> {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                setRequestProperty("X-Aegis-Token", token)
            }
            setFixedLengthStreamingMode(bytes.size)
        }
        return try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"
            code to responseText
        } finally {
            conn.disconnect()
        }
    }
}
