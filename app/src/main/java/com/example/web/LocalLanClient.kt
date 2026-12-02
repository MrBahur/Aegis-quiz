package com.example.web

import com.example.data.dota.HeroAttribute
import com.example.data.local.RoomProbeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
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

    /** The host no longer recognizes this phone's private session token. */
    data class SessionExpired(val reason: String = "Your session in this room has expired.") : LanClientError(reason)

    /** An older host without `/api/probe`; joining still works. */
    data class ProbeUnsupported(val reason: String = "This host can't preview rooms.") : LanClientError(reason)

    /** Refused by the host. [reason] is the wire reason code (`started`, `full`, `time_up`, …). */
    data class Rejected(val message: String, val reason: String = "rejected") : LanClientError(message)
    data class Unreachable(val reason: String = "Couldn't reach the Host on local Wi-Fi.") : LanClientError(reason)
}

class LanClientException(val error: LanClientError) : Exception(error.userMessage)

/**
 * Pure Kotlin HTTP client for Android guest phones connecting to a Host's LocalLanWebServer
 * over local Wi-Fi / Hotspot. Validates every Host payload through [LanProtocolValidator] before
 * the caller sees it, caps response size, and sends the private token only in the
 * `X-Aegis-Token` header (never in a URL).
 */
object LocalLanClient {
    private const val CONNECT_TIMEOUT_MS = 3500
    private const val READ_TIMEOUT_MS = 3500
    private const val PROBE_TIMEOUT_MS = 2500
    const val MAX_RESPONSE_BYTES = 128 * 1024
    private const val TOKEN_HEADER = "X-Aegis-Token"
    private val TOKEN_REGEX = Regex("^[A-Za-z0-9_\\-]{8,128}$")
    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_\\-:.]{1,80}$")
    private val ROOM_CODE_REGEX = Regex("^[A-Z0-9]{6}$")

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
            val json = parseJson(body)
            val reason = LanJson.optString(json, "reason").trim().lowercase()
            if (httpCode == 404 && reason.isEmpty()) {
                // Hosts before protocol 2 have no probe route.
                throw LanClientException(LanClientError.ProbeUnsupported())
            }
            if (httpCode == 404) {
                val msg = LanProtocolValidator.peerText(LanJson.optString(json, "error"), "Room is no longer active.")
                throw LanClientException(LanClientError.RoomClosed(msg))
            }
            if (httpCode == 429 || httpCode == 503) {
                val msg = LanProtocolValidator.peerText(LanJson.optString(json, "error"), "Too many room checks.")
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
            val expectedCode = roomCode.orEmpty().trim().uppercase().takeIf { it.isNotEmpty() }
            val payload = JSONObject().apply {
                put("protocol", LocalLanWebServer.PROTOCOL_VERSION)
                put("code", expectedCode.orEmpty())
                put("displayName", LanProtocolValidator.peerText(displayName, "Dota Hero", maxLen = 24))
                put("avatarKey", avatar.name)
                put("clientType", "APP")
            }
            val (httpCode, body) = postJsonRaw("$normalized/api/join", payload, token = resumeToken)
            val json = parseJson(body)
            if (LanJson.optStrictBoolean(json, "ok") != LanJson.Field.Value(true)) {
                throw classifyErrorResponse(httpCode, json, fallback = "Unable to join Host room.")
            }
            parseJoinResponse(json, expectedCode)
                ?: throw LanClientException(LanClientError.IncompatibleProtocol())
        }.recoverCatching { throw mapThrowable(it) }
    }

    /**
     * Validates a successful join reply. A malformed reply fails the join immediately. Hosts before
     * protocol 2 return only `playerId`, which then doubles as the session id they expect back.
     */
    internal fun parseJoinResponse(json: JSONObject, expectedCode: String?): LanJoinResponse? {
        val playerId = (json.opt("playerId") as? String)?.takeIf { SAFE_ID_REGEX.matches(it) } ?: return null
        val token = when (val raw = json.opt("token")) {
            null -> playerId
            is String -> raw.takeIf { TOKEN_REGEX.matches(it) } ?: return null
            else -> return null
        }
        val returnedCode = (json.opt("roomCode") as? String)?.takeIf { ROOM_CODE_REGEX.matches(it) } ?: return null
        if (expectedCode != null && returnedCode != expectedCode) return null
        val matchGen = when (val gen = LanJson.optStrictInt(json, "matchGeneration")) {
            is LanJson.Field.Missing -> 1
            is LanJson.Field.Value -> gen.value.takeIf { it >= 1 } ?: return null
            is LanJson.Field.Invalid -> return null
        }
        return LanJoinResponse(
            playerId = playerId,
            token = token,
            roomCode = returnedCode,
            matchGeneration = matchGen
        )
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
            val (httpCode, body) = getRaw("$normalized/api/state?code=$encodedCode", token = token)
            val json = parseJson(body)
            if (LanJson.optStrictBoolean(json, "ok") != LanJson.Field.Value(true)) {
                if (httpCode == 200 && LanJson.optString(json, "reason").isBlank()) {
                    // Hosts before protocol 2 answer a closed or replaced room with a bare ok:false.
                    val msg = LanProtocolValidator.peerText(LanJson.optString(json, "error"), "The host closed this room.")
                    throw LanClientException(LanClientError.RoomClosed(msg))
                }
                throw classifyErrorResponse(httpCode, json, fallback = "Host room is no longer active.")
            }
            LanProtocolValidator.sanitizeSnapshot(json, requesterUid = expectedUid, expectedCode = roomCode.ifBlank { null })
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
                put("protocol", LocalLanWebServer.PROTOCOL_VERSION)
                put("code", roomCode)
                // Hosts before protocol 2 identify the player by this body field.
                put("playerId", playerId)
                put("roundIndex", roundIndex)
                put("answerIndex", answerIndex)
                put("matchGeneration", matchGeneration)
            }
            val (httpCode, body) = postJsonRaw("$normalized/api/answer", payload, token = token)
            val json = parseJson(body)
            if (LanJson.optStrictBoolean(json, "ok") != LanJson.Field.Value(true)) {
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
                put("protocol", LocalLanWebServer.PROTOCOL_VERSION)
                put("code", roomCode)
                put("playerId", playerId)
            }
            postJsonRaw("$normalized/api/leave", payload, token = token)
        }
    }

    private fun parseJson(body: String): JSONObject =
        runCatching { JSONObject(body) }.getOrNull()
            ?: throw LanClientException(LanClientError.IncompatibleProtocol())

    private fun classifyErrorResponse(
        httpCode: Int,
        json: JSONObject,
        fallback: String
    ): LanClientException {
        val reason = LanJson.optString(json, "reason").trim().lowercase()
        val message = LanProtocolValidator.peerText(LanJson.optString(json, "error"), fallback)
        return when {
            reason == "removed" || (httpCode == 403 && reason.isEmpty()) -> LanClientException(LanClientError.RemovedByHost(message))
            reason == "closed" -> LanClientException(LanClientError.RoomClosed(message))
            reason == "wrong_room" -> LanClientException(LanClientError.WrongRoom(message))
            reason == "session_expired" || (httpCode == 401 && reason != "unauthorized") ->
                LanClientException(LanClientError.SessionExpired(message))
            reason == "unauthorized" -> LanClientException(LanClientError.SessionExpired(message))
            reason == "busy" || httpCode == 503 -> LanClientException(LanClientError.Unreachable(message))
            httpCode == 404 -> LanClientException(LanClientError.RoomClosed(message))
            else -> LanClientException(LanClientError.Rejected(message, reason.ifEmpty { "rejected" }))
        }
    }

    private fun mapThrowable(t: Throwable): Throwable = when (t) {
        is LanClientException -> t
        is IOException -> LanClientException(LanClientError.Unreachable())
        else -> LanClientException(LanClientError.Unreachable(t.message ?: "Connection failed."))
    }

    /** Reads at most [MAX_RESPONSE_BYTES]; a larger or over-declared body is a protocol error. */
    internal fun readBounded(stream: InputStream?, declaredLength: Long): String {
        if (declaredLength > MAX_RESPONSE_BYTES) throw LanClientException(LanClientError.IncompatibleProtocol())
        if (stream == null) return "{}"
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_RESPONSE_BYTES) throw LanClientException(LanClientError.IncompatibleProtocol())
                out.write(buf, 0, n)
            }
            return out.toString(Charsets.UTF_8.name())
        }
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
            useCaches = false
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                setRequestProperty(TOKEN_HEADER, token)
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            code to readBounded(stream, conn.contentLengthLong)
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
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                setRequestProperty(TOKEN_HEADER, token)
            }
            setFixedLengthStreamingMode(bytes.size)
        }
        return try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            code to readBounded(stream, conn.contentLengthLong)
        } finally {
            conn.disconnect()
        }
    }
}
