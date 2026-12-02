package com.example.web

import android.content.Context
import android.util.Log
import com.example.data.dota.HeroAttribute
import com.example.data.dota.ResolvedQuestion
import com.example.data.local.ClientType
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.MAX_ROOM_PLAYERS
import com.example.data.local.RoomProbeInfo
import com.example.data.local.RoomStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.Semaphore

data class LanStateSnapshot(
    val room: LocalRoomState,
    val players: List<LocalPlayer>,
    val question: ResolvedQuestion?,
    val remainingMs: Long,
    val phaseMs: Long,
    val voteCounts: List<Int>,
    val answeredCount: Int,
    val activeCount: Int,
    val requesterUid: String? = null,
    val requesterPickedIndex: Int? = null
)

sealed class LanStateOutcome {
    data class Snapshot(val data: LanStateSnapshot) : LanStateOutcome()
    data class Removed(val message: String = "The host removed you from the room.") : LanStateOutcome()
    data class WrongRoom(val message: String = "Room code does not match this Host.") : LanStateOutcome()
    data class Closed(val message: String = "The host closed this room.") : LanStateOutcome()
}

sealed class LanJoinOutcome {
    data class Joined(
        val playerId: String,
        val token: String,
        val roomCode: String,
        val matchGeneration: Int
    ) : LanJoinOutcome()

    data class Removed(val message: String = "The host removed you from the room.") : LanJoinOutcome()
    data class Rejected(val message: String, val reason: String = "rejected") : LanJoinOutcome()
}

sealed class LanAnswerOutcome {
    data object Accepted : LanAnswerOutcome()
    data class Removed(val message: String = "The host removed you from the room.") : LanAnswerOutcome()
    data class Rejected(val message: String, val reason: String = "rejected", val statusCode: Int = 400) : LanAnswerOutcome()
}

interface LanBridgeDelegate {
    suspend fun buildStateSnapshot(
        requestedCode: String?,
        requesterToken: String?
    ): LanStateOutcome

    suspend fun probeRoom(): RoomProbeInfo?

    suspend fun onRemotePlayerJoin(
        roomCode: String,
        displayName: String,
        avatar: HeroAttribute,
        clientType: ClientType,
        resumeToken: String?
    ): LanJoinOutcome

    suspend fun onRemotePlayerAnswer(
        roomCode: String,
        token: String,
        roundIndex: Int,
        answerIndex: Int,
        matchGeneration: Int?
    ): LanAnswerOutcome

    suspend fun onRemotePlayerLeave(
        roomCode: String,
        token: String
    )
}

/**
 * Lightweight embedded HTTP server running on the Host device for same-Wi-Fi LAN multiplayer.
 * Serves both native Android clients (LocalLanClient) and zero-install browser guests (assets/web/index.html).
 * Preserves bounded LanHttpRequestReader parsing, connection caps, and adds rate-limited /api/probe
 * and private-token authorization with privacy-preserving QUESTION snapshots.
 */
class LocalLanWebServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val delegate: LanBridgeDelegate,
    private val limits: LanHttpLimits = LanHttpLimits(),
    private val portRange: IntRange = DEFAULT_PORTS,
    private val probeMaxPerWindow: Int = DEFAULT_PROBE_MAX,
    private val probeWindowMs: Long = DEFAULT_PROBE_WINDOW_MS
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var connections = Semaphore(limits.maxConcurrentConnections)
    private val activeSockets: MutableSet<Socket> = Collections.synchronizedSet(mutableSetOf())
    private val probeTimestamps = ArrayDeque<Long>()

    @Volatile
    var activePort: Int? = null
        private set

    internal val activeConnectionCount: Int
        get() = activeSockets.size

    private val webIndexBytes: ByteArray by lazy {
        context.assets.open("web/index.html").use { it.readBytes() }
    }

    fun start(): Result<String> {
        stop()
        connections = Semaphore(limits.maxConcurrentConnections)
        synchronized(probeTimestamps) { probeTimestamps.clear() }
        var boundSocket: ServerSocket? = null
        for (port in portRange) {
            try {
                boundSocket = ServerSocket(port).apply { reuseAddress = true }
                break
            } catch (_: Exception) {
                // Try next port
            }
        }
        val socket = boundSocket ?: return Result.failure(
            IllegalStateException("Could not open local Wi-Fi port on this device.")
        )
        serverSocket = socket
        activePort = socket.localPort

        acceptJob = scope.launch(Dispatchers.IO) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    if (socket.isClosed) break
                    continue
                }
                if (!connections.tryAcquire()) {
                    rejectBusy(client)
                    continue
                }
                launch(Dispatchers.IO) {
                    activeSockets.add(client)
                    val deadlineJob = launch {
                        kotlinx.coroutines.delay(limits.requestDeadlineMs)
                        runCatching { client.close() }
                    }
                    try {
                        handleClient(client)
                    } finally {
                        deadlineJob.cancel()
                        activeSockets.remove(client)
                        runCatching { client.close() }
                        connections.release()
                    }
                }
            }
        }

        val ip = detectLocalLanIp() ?: "127.0.0.1"
        return Result.success("http://$ip:${socket.localPort}")
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        val open = synchronized(activeSockets) {
            val copy = activeSockets.toList()
            activeSockets.clear()
            copy
        }
        open.forEach { runCatching { it.close() } }
        activePort = null
    }

    private fun rejectBusy(client: Socket) {
        scope.launch(Dispatchers.IO) {
            try {
                client.soTimeout = 1_000
                writeJson(
                    client.getOutputStream(),
                    503,
                    """{"ok":false,"error":"Host is busy. Try again."}""",
                    extraHeaders = listOf("Retry-After: 1")
                )
                drainBeforeClose(client)
            } catch (_: Exception) {
                // Best-effort rejection
            } finally {
                runCatching { client.close() }
            }
        }
    }

    private fun drainBeforeClose(socket: Socket) {
        runCatching { socket.shutdownOutput() }
        runCatching {
            socket.soTimeout = 100
            val input = socket.getInputStream()
            val buf = ByteArray(4096)
            var drained = 0
            while (drained < 64 * 1024) {
                val n = input.read(buf)
                if (n <= 0) break
                drained += n
            }
        }
    }

    private suspend fun handleClient(socket: Socket) {
        val output = try {
            socket.getOutputStream()
        } catch (_: IOException) {
            return
        }
        val request = try {
            socket.soTimeout = limits.idleReadTimeoutMs
            LanHttpRequestReader.read(socket.getInputStream(), limits) ?: return
        } catch (e: LanHttpException) {
            runCatching {
                writeJson(output, e.status, errorJson(e.message ?: "Bad request."))
                drainBeforeClose(socket)
            }
            return
        } catch (_: SocketTimeoutException) {
            runCatching {
                writeJson(output, 408, errorJson("Request timed out."))
                drainBeforeClose(socket)
            }
            return
        } catch (_: EOFException) {
            return
        } catch (_: IOException) {
            return
        }

        try {
            dispatch(request, output)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.d(TAG, "Peer closed while writing response: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Unhandled error serving ${request.method} ${request.path}", e)
            runCatching { writeJson(output, 500, errorJson("Host error while processing request.")) }
        }
    }

    private suspend fun dispatch(request: LanHttpRequest, output: OutputStream) {
        when {
            request.method == "OPTIONS" -> {
                writeResponse(output, 204, "text/plain; charset=utf-8", ByteArray(0))
            }

            request.method == "GET" && (request.path == "/" || request.path == "/index.html") -> {
                writeResponse(output, 200, "text/html; charset=utf-8", webIndexBytes)
            }

            request.method == "GET" && request.path.startsWith(HERO_MINIMAP_ICON_PREFIX) -> {
                serveHeroMinimapIcon(request.path.removePrefix(HERO_MINIMAP_ICON_PREFIX), output)
            }

            request.method == "GET" && request.path == "/api/probe" -> {
                if (!allowProbeNow()) {
                    writeJson(
                        output,
                        429,
                        errorJson("Too many room checks. Wait a moment.", reason = "rate_limited"),
                        extraHeaders = listOf("Retry-After: 2")
                    )
                    return
                }
                val info = delegate.probeRoom()
                if (info == null) {
                    writeJson(output, 404, errorJson("Room is no longer active.", reason = "closed"))
                } else {
                    val payload = JSONObject().apply {
                        put("ok", true)
                        put("code", info.code)
                        put("status", info.status)
                        put("playerCount", info.playerCount)
                        put("maxPlayers", info.maxPlayers)
                        put("hostName", info.hostName)
                    }.toString()
                    writeJson(output, 200, payload)
                }
            }

            request.method == "GET" && request.path == "/api/state" -> {
                val requestedCode = request.query["code"]
                val token = request.headers["x-aegis-token"]
                    ?.takeIf { it.isNotBlank() }
                    ?: request.query["token"]?.takeIf { it.isNotBlank() }
                when (val outcome = delegate.buildStateSnapshot(requestedCode, token)) {
                    is LanStateOutcome.Snapshot -> writeJson(output, 200, buildStateJson(outcome.data))
                    is LanStateOutcome.Removed -> writeJson(output, 403, errorJson(outcome.message, reason = "removed"))
                    is LanStateOutcome.WrongRoom -> writeJson(output, 404, errorJson(outcome.message, reason = "wrong_room"))
                    is LanStateOutcome.Closed -> writeJson(output, 404, errorJson(outcome.message, reason = "closed"))
                }
            }

            request.method == "POST" && request.path == "/api/join" -> {
                val json = parseJsonObject(request.body) ?: run {
                    writeJson(output, 400, errorJson("Invalid join request."))
                    return
                }
                val code = json.optString("code", "").trim().uppercase()
                val rawName = LanProtocolValidator.peerText(json.optString("displayName", ""), fallback = "Player", maxLen = 24)
                val avatar = HeroAttribute.fromKey(json.optString("avatarKey", "STRENGTH"))
                val resumeToken = json.optString("token", "").trim().ifBlank {
                    request.headers["x-aegis-token"]?.trim().orEmpty()
                }.ifBlank { null }
                val explicitClientType = json.optString("clientType", "").trim()
                val isBrowser = explicitClientType.equals("WEB", ignoreCase = true) ||
                    (explicitClientType.isEmpty() && (
                        request.headers["origin"] != null ||
                            request.headers["user-agent"]?.contains("Mozilla", ignoreCase = true) == true
                        ))
                val clientType = if (isBrowser) ClientType.WEB else ClientType.APP

                when (val outcome = delegate.onRemotePlayerJoin(code, rawName, avatar, clientType, resumeToken)) {
                    is LanJoinOutcome.Joined -> {
                        val payload = JSONObject().apply {
                            put("ok", true)
                            put("playerId", outcome.playerId)
                            put("token", outcome.token)
                            put("roomCode", outcome.roomCode)
                            put("matchGeneration", outcome.matchGeneration)
                        }.toString()
                        writeJson(output, 200, payload)
                    }

                    is LanJoinOutcome.Removed -> {
                        writeJson(output, 403, errorJson(outcome.message, reason = "removed"))
                    }

                    is LanJoinOutcome.Rejected -> {
                        writeJson(output, 400, errorJson(outcome.message, reason = outcome.reason))
                    }
                }
            }

            request.method == "POST" && request.path == "/api/answer" -> {
                val json = parseJsonObject(request.body) ?: run {
                    writeJson(output, 400, errorJson("Invalid answer request."))
                    return
                }
                val code = json.optString("code", "").trim().uppercase()
                val token = json.optString("token", "").trim().ifBlank {
                    request.headers["x-aegis-token"]?.trim().orEmpty()
                }
                val roundIndex = json.optInt("roundIndex", -1)
                val answerIndex = json.optInt("answerIndex", -1)
                val matchGeneration = if (json.has("matchGeneration") && !json.isNull("matchGeneration")) {
                    json.optInt("matchGeneration", -1).takeIf { it > 0 }
                } else {
                    null
                }
                if (token.isBlank()) {
                    writeJson(output, 401, errorJson("Session token required.", reason = "unauthorized"))
                    return
                }
                when (val outcome = delegate.onRemotePlayerAnswer(code, token, roundIndex, answerIndex, matchGeneration)) {
                    LanAnswerOutcome.Accepted -> writeJson(output, 200, """{"ok":true}""")
                    is LanAnswerOutcome.Removed -> writeJson(output, 403, errorJson(outcome.message, reason = "removed"))
                    is LanAnswerOutcome.Rejected -> writeJson(
                        output,
                        outcome.statusCode,
                        errorJson(outcome.message, reason = outcome.reason)
                    )
                }
            }

            request.method == "POST" && request.path == "/api/leave" -> {
                val json = parseJsonObject(request.body) ?: run {
                    writeJson(output, 400, errorJson("Invalid leave request."))
                    return
                }
                val code = json.optString("code", "").trim().uppercase()
                val token = json.optString("token", "").trim().ifBlank {
                    request.headers["x-aegis-token"]?.trim().orEmpty()
                }
                if (token.isNotBlank()) {
                    delegate.onRemotePlayerLeave(code, token)
                }
                writeJson(output, 200, """{"ok":true}""")
            }

            else -> {
                writeJson(output, 404, errorJson("Not found."))
            }
        }
    }

    private fun allowProbeNow(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(probeTimestamps) {
            while (probeTimestamps.isNotEmpty() && now - probeTimestamps.first() > probeWindowMs) {
                probeTimestamps.removeFirst()
            }
            if (probeTimestamps.size >= probeMaxPerWindow) return false
            probeTimestamps.addLast(now)
            return true
        }
    }

    private fun parseJsonObject(raw: String): JSONObject? =
        runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrNull()

    private fun errorJson(message: String, reason: String? = null): String = JSONObject().apply {
        put("ok", false)
        put("error", message)
        if (!reason.isNullOrBlank()) put("reason", reason)
    }.toString()

    /**
     * Builds the wire JSON from a single coherent host snapshot.
     * During QUESTION:
     * - omits correctIndex and correctHero metadata,
     * - zeros voteCounts,
     * - keeps other players' picks, correctness, elapsed time, and round points private
     *   (only exposing the authenticated requester's own picked index).
     */
    private fun buildStateJson(snapshot: LanStateSnapshot): String {
        val room = snapshot.room
        val showAnswers = room.status == RoomStatus.REVEAL ||
            room.status == RoomStatus.LEADERBOARD ||
            room.status == RoomStatus.FINISHED

        val root = JSONObject()
        root.put("ok", true)
        root.put("code", room.code)
        root.put("hostUid", room.hostUid)
        root.put("hostName", room.hostName)
        root.put("hostParticipating", room.hostParticipating)
        root.put("status", room.status.name)
        root.put("roundCount", room.questionIds.size.coerceAtLeast(room.roundCount))
        root.put("timeLimitSec", room.timeLimitSec)
        root.put("attributeFilter", room.attributeFilter.name)
        root.put("currentQuestionIndex", room.currentQuestionIndex)
        root.put("matchGeneration", room.matchGeneration)
        root.put("remainingMs", snapshot.remainingMs.coerceAtLeast(0L))
        root.put("phaseMs", snapshot.phaseMs.coerceAtLeast(0L))
        root.put("answeredCount", snapshot.answeredCount)
        root.put("activeCount", snapshot.activeCount)
        root.put("maxPlayers", MAX_ROOM_PLAYERS)

        val playersArr = JSONArray()
        snapshot.players.forEach { p ->
            val isRequester = snapshot.requesterUid != null && p.uid == snapshot.requesterUid
            val pickedIndex = when {
                showAnswers -> p.lastAnswerIndex
                room.status == RoomStatus.QUESTION && isRequester -> snapshot.requesterPickedIndex ?: -1
                else -> -1
            }
            val pObj = JSONObject().apply {
                put("uid", p.uid)
                put("displayName", p.displayName)
                put("avatar", p.avatar.name)
                put("clientType", p.clientType.name)
                put("score", p.score)
                put("streak", p.streak)
                put("bestStreak", p.bestStreak)
                put("correctCount", p.correctCount)
                put("connected", p.connected)
                put("answered", p.answered)
                put("lastRoundIndex", if (showAnswers || isRequester) p.lastRoundIndex else if (p.answered) room.currentQuestionIndex else -1)
                put("lastAnswerIndex", pickedIndex)
                put("lastAnswerCorrect", if (showAnswers) p.lastAnswerCorrect else false)
                put("lastRoundPoints", if (showAnswers) p.lastRoundPoints else 0)
                put("lastAnswerMs", if (showAnswers) p.lastAnswerMs else -1L)
                put("lastStreakBroken", if (showAnswers) p.lastStreakBroken else false)
                put("lastBasePoints", if (showAnswers) p.lastBasePoints else 0)
                put("lastSpeedPoints", if (showAnswers) p.lastSpeedPoints else 0)
                put("lastStreakPoints", if (showAnswers) p.lastStreakPoints else 0)
            }
            playersArr.put(pObj)
        }
        root.put("players", playersArr)

        val votesArr = JSONArray()
        val publishedVotes = if (room.status == RoomStatus.REVEAL) snapshot.voteCounts else listOf(0, 0, 0, 0)
        for (i in 0 until 4) {
            votesArr.put(publishedVotes.getOrElse(i) { 0 })
        }
        root.put("voteCounts", votesArr)

        val q = snapshot.question
        if (q != null && (room.status == RoomStatus.QUESTION || room.status == RoomStatus.REVEAL)) {
            val qObj = JSONObject().apply {
                put("id", q.quoteId)
                put("quote", q.quote)
                put("choices", JSONArray(q.choices.map { it.name }))
                put("choiceIds", JSONArray(q.choices.map { it.id }))
                val iconUrls = q.choices.map { "$HERO_MINIMAP_ICON_PREFIX${it.id}.png" }
                put("choiceIconUrls", JSONArray(iconUrls))
                put("choiceIcons", JSONArray(iconUrls))
                if (room.status == RoomStatus.REVEAL) {
                    put("correctIndex", q.correctIndex)
                    put("correctHeroName", q.correctHero.name)
                    put("correctHeroTitle", q.correctHero.title)
                    put("correctHeroAttribute", q.correctHero.attribute.label)
                }
            }
            root.put("question", qObj)
        }

        return root.toString()
    }

    private fun serveHeroMinimapIcon(filename: String, output: OutputStream) {
        if (!HERO_MINIMAP_ICON_FILENAME.matches(filename)) {
            writeJson(output, 404, errorJson("Icon not found."))
            return
        }
        val pngBytes = try {
            context.assets.open("hero-minimap-icons/$filename").use { input ->
                val out = ByteArrayOutputStream()
                input.copyTo(out)
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
        if (pngBytes == null) {
            writeJson(output, 404, errorJson("Icon not found."))
            return
        }
        writeResponse(
            output = output,
            statusCode = 200,
            contentType = "image/png",
            body = pngBytes,
            cacheControl = "public, max-age=86400"
        )
    }

    private fun writeJson(
        output: OutputStream,
        statusCode: Int,
        json: String,
        extraHeaders: List<String> = emptyList()
    ) {
        writeResponse(
            output,
            statusCode,
            "application/json; charset=utf-8",
            json.toByteArray(Charsets.UTF_8),
            extraHeaders = extraHeaders
        )
    }

    private fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        contentType: String,
        body: ByteArray,
        cacheControl: String = "no-store",
        extraHeaders: List<String> = emptyList()
    ) {
        val statusText = when (statusCode) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            408 -> "Request Timeout"
            411 -> "Length Required"
            413 -> "Payload Too Large"
            414 -> "URI Too Long"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, X-Aegis-Token\r\n")
            append("Cache-Control: $cacheControl\r\n")
            extraHeaders.forEach { append("$it\r\n") }
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    companion object {
        private const val TAG = "LocalLanWebServer"
        private const val HERO_MINIMAP_ICON_PREFIX = "/hero-minimap-icons/"
        private val HERO_MINIMAP_ICON_FILENAME = Regex("^[a-z0-9_]{1,48}\\.png$")
        private val DEFAULT_PORTS = 8080..8095
        const val DEFAULT_PROBE_MAX = 20
        const val DEFAULT_PROBE_WINDOW_MS = 10_000L

        fun detectLocalLanIp(): String? {
            return try {
                val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                val candidates = mutableListOf<Pair<Int, String>>()
                for (ni in interfaces) {
                    if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                    val priority = when {
                        ni.name.startsWith("wlan") -> 0
                        ni.name.startsWith("ap") || ni.name.startsWith("swlan") -> 1
                        ni.name.startsWith("eth") -> 2
                        else -> 3
                    }
                    for (addr in Collections.list(ni.inetAddresses)) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            val ip = addr.hostAddress ?: continue
                            if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                                candidates += priority to ip
                            }
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.second
            } catch (_: Exception) {
                null
            }
        }
    }
}
