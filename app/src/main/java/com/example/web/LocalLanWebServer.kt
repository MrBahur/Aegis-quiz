package com.example.web

import android.content.Context
import android.util.Log
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.dota.HeroMinimapIcons
import com.example.data.local.ClientType
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.RoomStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

interface LanBridgeDelegate {
    fun currentRoom(): LocalRoomState?
    fun currentPlayers(): List<LocalPlayer>
    fun currentRemainingMs(): Long
    suspend fun onRemotePlayerJoin(
        roomCode: String,
        playerId: String,
        displayName: String,
        avatar: HeroAttribute,
        clientType: ClientType
    ): Result<Unit>

    suspend fun onRemotePlayerAnswer(
        roomCode: String,
        playerId: String,
        roundIndex: Int,
        answerIndex: Int
    ): Result<Unit>

    suspend fun onRemotePlayerLeave(
        roomCode: String,
        playerId: String
    )
}

class LocalLanWebServer internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val delegate: LanBridgeDelegate,
    private val limits: LanHttpLimits,
    private val ports: IntRange
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        delegate: LanBridgeDelegate
    ) : this(context, scope, delegate, LanHttpLimits(), DEFAULT_PORTS)

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val connectionPermits = Semaphore(limits.maxConcurrentConnections)
    private val cachedHtml: ByteArray by lazy {
        try {
            context.assets.open("web/index.html").use { it.readBytes() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load web/index.html asset", e)
            "<html><body><h1>Aegis Quiz Web Client Unavailable</h1></body></html>".toByteArray()
        }
    }

    var activePort: Int? = null
        private set

    /** Sockets currently being served. Exposed for tests. */
    internal val activeConnectionCount: Int get() = activeSockets.size

    fun start(): Result<String> {
        stop()
        var boundSocket: ServerSocket? = null
        for (port in ports) {
            try {
                boundSocket = ServerSocket(port)
                break
            } catch (_: Exception) {
                // Try next port
            }
        }
        val socket = boundSocket ?: return Result.failure(
            IllegalStateException("Could not open a local Wi-Fi port (${ports.first}–${ports.last}).")
        )
        serverSocket = socket
        activePort = socket.localPort

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    if (socket.isClosed) break
                    // Transient accept failure (e.g. out of file descriptors): back off, keep hosting.
                    delay(ACCEPT_RETRY_DELAY_MS)
                    continue
                }
                if (!connectionPermits.tryAcquire()) {
                    rejectBusy(client)
                    continue
                }
                activeSockets.add(client)
                if (socket.isClosed) {
                    // stop() ran between accept() and add(); it could not see this socket.
                    releaseConnection(client)
                    break
                }
                launch(Dispatchers.IO) {
                    serveConnection(client)
                }.invokeOnCompletion {
                    // Also covers a handler cancelled by stop() before it started running.
                    releaseConnection(client)
                }
            }
        }

        val ip = resolveLocalIpv4Address() ?: "127.0.0.1"
        return Result.success("http://$ip:${socket.localPort}")
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        closeQuietly(serverSocket)
        serverSocket = null
        activePort = null
        // Blocking socket I/O ignores coroutine cancellation; closing unblocks each handler.
        activeSockets.toList().forEach { closeQuietly(it) }
    }

    /**
     * Serves one connection. Every failure stays inside this function (cancellation excepted),
     * so one bad or interrupted client never stops the accept loop or the room.
     */
    private suspend fun serveConnection(client: Socket) {
        try {
            coroutineScope {
                // soTimeout only bounds each read; this bounds the whole exchange (slow drips included).
                val deadline = launch {
                    delay(limits.requestDeadlineMs)
                    closeQuietly(client)
                }
                try {
                    exchange(client)
                } finally {
                    deadline.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "LAN connection ended early: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            releaseConnection(client)
        }
    }

    private suspend fun exchange(client: Socket) {
        client.soTimeout = limits.idleReadTimeoutMs
        val input = BufferedInputStream(client.getInputStream())
        val output = BufferedOutputStream(client.getOutputStream())

        val request = try {
            LanHttpRequestReader.read(input, limits) ?: return
        } catch (e: LanHttpException) {
            writeResponse(output, errorResponse(e.status, e.message ?: "Bad request."))
            lingerClose(client, input)
            return
        } catch (_: SocketTimeoutException) {
            writeResponse(output, errorResponse(408, "Request timed out."))
            lingerClose(client, input)
            return
        }

        val response = try {
            route(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "LAN request ${request.method} ${request.path} failed", e)
            errorResponse(500, "The Host could not handle this request.")
        }
        writeResponse(output, response)
        client.shutdownOutput()
    }

    private suspend fun route(request: LanHttpRequest): LanHttpResponse {
        val method = request.method
        val path = request.path
        return when {
            method == "GET" && (path == "/" || path == "/index.html") ->
                LanHttpResponse(200, "text/html; charset=utf-8", cachedHtml)

            method == "GET" && path.startsWith(ICON_ROUTE) && path.endsWith(".png") -> {
                val heroId = path.removePrefix(ICON_ROUTE).removeSuffix(".png")
                val icon = HeroMinimapIcons.readBytes(context.assets, heroId)
                if (icon != null) {
                    // Icons never change while the app runs; caching stops 450 ms polling re-downloads.
                    LanHttpResponse(200, "image/png", icon, cacheControl = "public, max-age=86400")
                } else {
                    LanHttpResponse(404, "text/plain; charset=utf-8", "Not found".toByteArray())
                }
            }

            method == "GET" && path == "/api/state" -> {
                val code = request.query["code"].orEmpty().uppercase().trim()
                jsonResponse(buildStateJson(code))
            }

            method == "POST" && path == "/api/join" -> jsonResponse(handleJoin(request.body))
            method == "POST" && path == "/api/answer" -> jsonResponse(handleAnswer(request.body))
            method == "POST" && path == "/api/leave" -> jsonResponse(handleLeave(request.body))
            else -> errorResponse(404, "Not found")
        }
    }

    private fun rejectBusy(client: Socket) {
        try {
            client.soTimeout = BUSY_REJECT_TIMEOUT_MS
            val output = BufferedOutputStream(client.getOutputStream())
            writeResponse(output, errorResponse(503, "The Host is busy. Try again in a moment."))
            client.shutdownOutput()
        } catch (_: IOException) {
            // The client is gone already; nothing to tell it.
        } finally {
            closeQuietly(client)
        }
    }

    /**
     * After an early error response, discards a bounded amount of unread request bytes so the
     * close is graceful and the client reads the response instead of a connection reset.
     */
    private fun lingerClose(client: Socket, input: BufferedInputStream) {
        try {
            client.shutdownOutput()
            val sink = ByteArray(4096)
            var drained = 0
            while (drained < MAX_LINGER_DRAIN_BYTES) {
                val n = input.read(sink)
                if (n < 0) break
                drained += n
            }
        } catch (_: IOException) {
            // Peer reset or timed out; the socket is closed by the caller either way.
        }
    }

    private fun releaseConnection(client: Socket) {
        if (activeSockets.remove(client)) {
            connectionPermits.release()
        }
        closeQuietly(client)
    }

    private suspend fun handleJoin(bodyStr: String): String {
        return try {
            val json = JSONObject(bodyStr)
            val requestedCode = json.optString("code", "").uppercase().trim()
            val displayName = json.optString("displayName", "Arena Hero").trim().take(28).ifBlank { "Arena Hero" }
            val avatar = HeroAttribute.fromRaw(json.optString("avatarKey", "STRENGTH"))
            val clientType = ClientType.fromRaw(json.optString("clientType", "WEB"))

            val room = delegate.currentRoom()
                ?: return JSONObject().put("ok", false).put("error", "No active room on this Host.").toString()

            if (requestedCode.isNotEmpty() && !room.code.equals(requestedCode, ignoreCase = true)) {
                return JSONObject().put("ok", false).put("error", "Room $requestedCode is not active on this Host.").toString()
            }
            if (room.status != RoomStatus.LOBBY) {
                return JSONObject().put("ok", false).put("error", "Match ${room.code} has already started.").toString()
            }

            val prefix = if (clientType == ClientType.WEB) "web" else "app"
            val token = UUID.randomUUID().toString().replace("-", "").take(12)
            val playerId = "${prefix}_$token"
            val result = delegate.onRemotePlayerJoin(room.code, playerId, displayName, avatar, clientType)
            if (result.isSuccess) {
                JSONObject()
                    .put("ok", true)
                    .put("playerId", playerId)
                    .put("roomCode", room.code)
                    .toString()
            } else {
                JSONObject()
                    .put("ok", false)
                    .put("error", result.exceptionOrNull()?.localizedMessage ?: "Unable to join lobby.")
                    .toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.localizedMessage ?: "Invalid join payload.").toString()
        }
    }

    private suspend fun handleAnswer(bodyStr: String): String {
        return try {
            val json = JSONObject(bodyStr)
            val code = json.optString("code", "").uppercase().trim()
            val playerId = json.optString("playerId", "").trim()
            val roundIndex = json.optInt("roundIndex", -1)
            val answerIndex = json.optInt("answerIndex", -1)

            val result = delegate.onRemotePlayerAnswer(code, playerId, roundIndex, answerIndex)
            if (result.isSuccess) {
                JSONObject().put("ok", true).toString()
            } else {
                JSONObject()
                    .put("ok", false)
                    .put("error", result.exceptionOrNull()?.localizedMessage ?: "Could not lock in answer.")
                    .toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.localizedMessage ?: "Invalid answer payload.").toString()
        }
    }

    private suspend fun handleLeave(bodyStr: String): String {
        return try {
            val json = JSONObject(bodyStr)
            val code = json.optString("code", "").uppercase().trim()
            val playerId = json.optString("playerId", "").trim()
            if (playerId.isNotBlank()) {
                delegate.onRemotePlayerLeave(code, playerId)
            }
            JSONObject().put("ok", true).toString()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            JSONObject().put("ok", true).toString()
        }
    }

    private fun buildStateJson(requestedCode: String): String {
        val room = delegate.currentRoom()
        if (room == null || (requestedCode.isNotEmpty() && !room.code.equals(requestedCode, ignoreCase = true))) {
            return JSONObject().put("ok", false).put("error", "Room is no longer active.").toString()
        }
        val players = delegate.currentPlayers().sortedByDescending { it.score }
        val roundIdx = room.currentQuestionIndex
        val qId = room.questionIds.getOrNull(roundIdx)
        val resolved = if (qId != null) {
            DotaQuizEngine.resolveQuestion(qId, room.matchSeed, roundIdx)
        } else null

        val status = room.status
        val playersArray = JSONArray()
        var answeredCount = 0
        val voteCounts = IntArray(4)

        players.forEach { p ->
            if (p.lastRoundIndex == roundIdx) {
                answeredCount++
                val ansIdx = p.lastAnswerIndex
                if (ansIdx in 0..3) voteCounts[ansIdx]++
            }
            playersArray.put(
                JSONObject().apply {
                    put("uid", p.uid)
                    put("displayName", p.displayName)
                    put("avatarKey", p.avatar.name)
                    put("clientType", p.clientType.name)
                    put("score", p.score)
                    put("streak", p.streak)
                    put("bestStreak", p.bestStreak)
                    put("correctCount", p.correctCount)
                    put("lastRoundIndex", p.lastRoundIndex)
                    put("lastAnswerIndex", p.lastAnswerIndex)
                    put("lastAnswerCorrect", p.lastAnswerCorrect)
                    put("lastRoundPoints", p.lastRoundPoints)
                }
            )
        }

        val root = JSONObject().apply {
            put("ok", true)
            put("code", room.code)
            put("hostUid", room.hostUid)
            put("hostName", room.hostName)
            put("status", status.name)
            put("roundCount", room.roundCount)
            put("timeLimitSec", room.timeLimitSec)
            put("attributeFilter", room.attributeFilter.name)
            put("hostParticipating", room.hostParticipating)
            put("currentQuestionIndex", roundIdx)
            put("remainingMs", delegate.currentRemainingMs())
            put("answeredCount", answeredCount)
            put("players", playersArray)
            put("voteCounts", JSONArray(voteCounts.toList()))
            if (resolved != null && status != RoomStatus.LOBBY && status != RoomStatus.GET_READY) {
                put(
                    "question",
                    JSONObject().apply {
                        put("quote", resolved.quote)
                        put("choices", JSONArray(resolved.choices.map { it.name }))
                        put("choiceIds", JSONArray(resolved.choices.map { it.id }))
                        // Browser players load icons from this Host; null means "show initials".
                        put(
                            "choiceIcons",
                            JSONArray(
                                resolved.choices.map { hero ->
                                    if (HeroMinimapIcons.hasIcon(context.assets, hero.id)) {
                                        "$ICON_ROUTE${hero.id}.png"
                                    } else {
                                        JSONObject.NULL
                                    }
                                }
                            )
                        )
                        if (status == RoomStatus.REVEAL || status == RoomStatus.LEADERBOARD || status == RoomStatus.FINISHED) {
                            put("correctIndex", resolved.correctIndex)
                            put("correctHeroName", resolved.correctHero.name)
                            put("correctHeroTitle", resolved.correctHero.title)
                            put("correctHeroAttribute", resolved.correctHero.attribute.label)
                        }
                    }
                )
            }
        }
        return root.toString()
    }

    private fun jsonResponse(json: String): LanHttpResponse =
        LanHttpResponse(200, "application/json; charset=utf-8", json.toByteArray(StandardCharsets.UTF_8))

    private fun errorResponse(status: Int, message: String): LanHttpResponse =
        LanHttpResponse(
            status,
            "application/json; charset=utf-8",
            JSONObject().put("ok", false).put("error", message).toString().toByteArray(StandardCharsets.UTF_8)
        )

    private fun writeResponse(output: BufferedOutputStream, response: LanHttpResponse) {
        val headers = buildString {
            append("HTTP/1.1 ${response.status} ${statusText(response.status)}\r\n")
            append("Content-Type: ${response.contentType}\r\n")
            append("Content-Length: ${response.body.size}\r\n")
            append("Cache-Control: ${response.cacheControl}\r\n")
            if (response.status == 503) append("Retry-After: 1\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        output.write(response.body)
        output.flush()
    }

    private class LanHttpResponse(
        val status: Int,
        val contentType: String,
        val body: ByteArray,
        val cacheControl: String = "no-store"
    )

    private fun resolveLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            val candidates = mutableListOf<String>()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val hostAddr = addr.hostAddress ?: continue
                        if (nif.name.startsWith("wlan") || nif.name.startsWith("ap")) {
                            return hostAddr
                        }
                        candidates.add(hostAddr)
                    }
                }
            }
            candidates.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val TAG = "LocalLanWebServer"
        private const val ICON_ROUTE = "/${HeroMinimapIcons.ASSET_DIR}/"
        private val DEFAULT_PORTS = 8080..8090
        private const val ACCEPT_RETRY_DELAY_MS = 50L
        private const val BUSY_REJECT_TIMEOUT_MS = 1_000
        private const val MAX_LINGER_DRAIN_BYTES = 64 * 1024

        private fun statusText(status: Int): String = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            408 -> "Request Timeout"
            411 -> "Length Required"
            413 -> "Content Too Large"
            414 -> "URI Too Long"
            431 -> "Request Header Fields Too Large"
            503 -> "Service Unavailable"
            else -> "Internal Server Error"
        }

        private fun closeQuietly(closeable: java.io.Closeable?) {
            try {
                closeable?.close()
            } catch (_: IOException) {
            }
        }
    }
}
