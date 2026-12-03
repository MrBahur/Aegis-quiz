package com.example.web

import android.content.Context
import android.util.Log
import com.example.audio.KillstreakAnnouncer
import com.example.data.dota.HeroAttribute
import com.example.data.dota.HeroMinimapIcons
import com.example.data.dota.ResolvedQuestion
import com.example.data.local.ClientType
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.MAX_ROOM_PLAYERS
import com.example.data.local.RoomProbeInfo
import com.example.data.local.RoomStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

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

    /** The private token is unknown to this room, or its player is no longer on the roster. */
    data class SessionExpired(val message: String = "Your session in this room has expired.") : LanStateOutcome()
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

/** Where the started server can be reached. [inviteBaseUrl] is null when no LAN address fits. */
data class LanServerAddress(
    val port: Int,
    val inviteBaseUrl: String?
)

/**
 * Embedded HTTP/1.1 server running on the Host device for same-Wi-Fi/hotspot multiplayer.
 * Serves native Android clients ([LocalLanClient]) and browser guests (`assets/web/index.html`).
 *
 * Wire protocol version [PROTOCOL_VERSION] separates the public roster id (`playerId`/`uid`) from the
 * private session `token`. Older APKs (protocol 1, `clientType: "ANDROID"`, no `protocol` field) only
 * know a single `playerId`; for them the host hands out the private token *as* their `playerId` and
 * aliases it back only in that requester's own `/api/state` reply. A public roster id never
 * authorizes anything.
 */
class LocalLanWebServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val delegate: LanBridgeDelegate,
    private val limits: LanHttpLimits = LanHttpLimits(),
    private val portRange: IntRange = DEFAULT_PORTS,
    private val probeMaxPerWindow: Int = DEFAULT_PROBE_MAX,
    private val probeWindowMs: Long = DEFAULT_PROBE_WINDOW_MS,
    private val handlerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val addressProvider: () -> String? = ::detectLocalLanIp,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val rejectingSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val connectionPermits = Semaphore(limits.maxConcurrentConnections)
    private val rejectionPermits = Semaphore(MAX_PARALLEL_REJECTIONS)
    private val probeTimestamps = ArrayDeque<Long>()

    @Volatile
    var activePort: Int? = null
        private set

    /** Sockets currently being served. Exposed for tests. */
    internal val activeConnectionCount: Int get() = activeSockets.size

    /** Over-capacity sockets currently receiving a 503. Never exceeds [MAX_PARALLEL_REJECTIONS]. */
    internal val rejectingConnectionCount: Int get() = rejectingSockets.size

    private val webIndexBytes: ByteArray by lazy {
        try {
            context.assets.open("web/index.html").use { it.readBytes() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load web/index.html asset", e)
            "<html><body><h1>Aegis Quiz web client unavailable</h1></body></html>".toByteArray()
        }
    }

    fun start(): Result<LanServerAddress> {
        stop()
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
            IllegalStateException("Could not open a local Wi-Fi port (${portRange.first}–${portRange.last}).")
        )
        serverSocket = socket
        activePort = socket.localPort

        acceptJob = scope.launch(handlerDispatcher) {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    if (socket.isClosed) break
                    // Transient accept failure (for example, out of file descriptors): back off, keep hosting.
                    delay(ACCEPT_RETRY_DELAY_MS)
                    continue
                }
                if (!connectionPermits.tryAcquire()) {
                    rejectBusy(client)
                    continue
                }
                // Register before launching so stop() can always see and close this socket.
                activeSockets.add(client)
                if (socket.isClosed) {
                    // stop() ran between accept() and add(); it could not see this socket.
                    releaseConnection(client)
                    break
                }
                launch(handlerDispatcher) {
                    serveConnection(client)
                }.invokeOnCompletion {
                    // Also covers a handler cancelled by stop() before it started running.
                    releaseConnection(client)
                }
            }
        }

        val ip = addressProvider()
        return Result.success(
            LanServerAddress(
                port = socket.localPort,
                inviteBaseUrl = ip?.let { "http://$it:${socket.localPort}" }
            )
        )
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        closeQuietly(serverSocket)
        serverSocket = null
        activePort = null
        // Blocking socket I/O ignores coroutine cancellation; closing unblocks each handler.
        // Iterate the concurrent sets directly: their iterators tolerate handlers removing sockets
        // meanwhile, whereas copying with toList() can throw if the size changes mid-copy.
        for (socket in activeSockets) closeQuietly(socket)
        for (socket in rejectingSockets) closeQuietly(socket)
    }

    private fun releaseConnection(client: Socket) {
        if (activeSockets.remove(client)) {
            connectionPermits.release()
        }
        closeQuietly(client)
    }

    /**
     * Answers an over-capacity connection with 503. At most [MAX_PARALLEL_REJECTIONS] rejections run
     * at once, each bounded by a short timeout; beyond that the socket is simply closed.
     */
    private fun CoroutineScope.rejectBusy(client: Socket) {
        if (!rejectionPermits.tryAcquire()) {
            closeQuietly(client)
            return
        }
        rejectingSockets.add(client)
        launch(handlerDispatcher) {
            try {
                client.soTimeout = BUSY_REJECT_TIMEOUT_MS
                val output = BufferedOutputStream(client.getOutputStream())
                writeJson(
                    output,
                    503,
                    errorJson("The Host is busy. Try again in a moment.", reason = "busy"),
                    extraHeaders = listOf("Retry-After: 1")
                )
                lingerClose(client, client.getInputStream(), maxBytes = BUSY_DRAIN_BYTES)
            } catch (_: IOException) {
                // The client is gone already; nothing to tell it.
            }
        }.invokeOnCompletion {
            if (rejectingSockets.remove(client)) rejectionPermits.release()
            closeQuietly(client)
        }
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
        }
    }

    private suspend fun exchange(client: Socket) {
        client.soTimeout = limits.idleReadTimeoutMs
        val input = BufferedInputStream(client.getInputStream())
        val output = BufferedOutputStream(client.getOutputStream())

        val request = try {
            LanHttpRequestReader.read(input, limits) ?: return
        } catch (e: LanHttpException) {
            writeJson(output, e.status, errorJson(e.message ?: "Bad request."))
            lingerClose(client, input)
            return
        } catch (_: SocketTimeoutException) {
            writeJson(output, 408, errorJson("Request timed out."))
            lingerClose(client, input)
            return
        }

        try {
            dispatch(request, output)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.d(TAG, "Peer closed while writing response: ${e.message}")
            return
        } catch (e: Exception) {
            Log.w(TAG, "Unhandled error serving ${request.method} ${request.path}", e)
            runCatching { writeJson(output, 500, errorJson("Host error while processing request.")) }
        }
        runCatching { client.shutdownOutput() }
    }

    /**
     * After an early error response, discards a bounded amount of unread request bytes so the
     * close is graceful and the client reads the response instead of a connection reset.
     */
    private fun lingerClose(client: Socket, input: InputStream, maxBytes: Int = MAX_LINGER_DRAIN_BYTES) {
        try {
            client.shutdownOutput()
            val sink = ByteArray(4096)
            var drained = 0
            while (drained < maxBytes) {
                val n = input.read(sink)
                if (n < 0) break
                drained += n
            }
        } catch (_: IOException) {
            // Peer reset or timed out; the socket is closed by the caller either way.
        }
    }

    private suspend fun dispatch(request: LanHttpRequest, output: OutputStream) {
        if (request.method == "POST" && !isSameOriginOrNative(request)) {
            writeJson(output, 403, errorJson("Cross-origin requests are not allowed.", reason = "forbidden"))
            return
        }
        when {
            request.method == "GET" && (request.path == "/" || request.path == "/index.html") -> {
                writeResponse(
                    output,
                    200,
                    "text/html; charset=utf-8",
                    webIndexBytes,
                    extraHeaders = listOf(
                        "X-Content-Type-Options: nosniff",
                        "Referrer-Policy: no-referrer",
                        "Content-Security-Policy: default-src 'self'; script-src 'unsafe-inline'; " +
                            "style-src 'unsafe-inline'; img-src 'self'; connect-src 'self'; " +
                            // The streak cue comes from /announcer/; data: is the silent tap-to-unlock clip.
                            "media-src 'self' data:; " +
                            "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
                    )
                )
            }

            request.method == "GET" && request.path.startsWith(HERO_MINIMAP_ICON_PREFIX) -> {
                serveHeroMinimapIcon(request.path.removePrefix(HERO_MINIMAP_ICON_PREFIX), output)
            }

            request.method == "GET" && request.path.startsWith(ANNOUNCER_PREFIX) -> {
                serveAnnouncerClip(request.path.removePrefix(ANNOUNCER_PREFIX), request.headers["range"], output)
            }

            request.method == "GET" && request.path == "/api/probe" -> handleProbe(output)
            request.method == "GET" && request.path == "/api/state" -> handleState(request, output)
            request.method == "POST" && request.path == "/api/join" -> handleJoin(request, output)
            request.method == "POST" && request.path == "/api/answer" -> handleAnswer(request, output)
            request.method == "POST" && request.path == "/api/leave" -> handleLeave(request, output)
            else -> writeJson(output, 404, errorJson("Not found."))
        }
    }

    /**
     * The bundled page is served by this host, so its requests are same-origin. Native clients send
     * no `Origin`. Anything else is a page on another site posting into the LAN host.
     */
    private fun isSameOriginOrNative(request: LanHttpRequest): Boolean {
        val origin = request.headers["origin"]?.trim() ?: return true
        val host = request.headers["host"]?.trim()?.lowercase() ?: return false
        return origin.lowercase() == "http://$host"
    }

    private suspend fun handleProbe(output: OutputStream) {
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
            return
        }
        val payload = JSONObject().apply {
            put("ok", true)
            put("protocol", PROTOCOL_VERSION)
            put("code", info.code)
            put("status", info.status)
            put("playerCount", info.playerCount)
            put("maxPlayers", info.maxPlayers)
            put("hostName", info.hostName)
        }.toString()
        writeJson(output, 200, payload)
    }

    private fun headerToken(request: LanHttpRequest): String? =
        request.headers[TOKEN_HEADER]?.trim()?.takeIf { it.isNotEmpty() }

    private suspend fun handleState(request: LanHttpRequest, output: OutputStream) {
        val requestedCode = request.query["code"]
        val headerToken = headerToken(request)
        // Protocol 1 (older APKs) identifies itself with ?playerId=, which for them is the private token
        // the host issued at join. It is only ever looked up as a token, never as a public roster id.
        val legacyToken = if (headerToken == null) {
            request.query["playerId"]?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val token = headerToken ?: legacyToken
        when (val outcome = delegate.buildStateSnapshot(requestedCode, token)) {
            is LanStateOutcome.Snapshot -> writeJson(
                output,
                200,
                buildStateJson(outcome.data, requesterAlias = legacyToken?.takeIf { outcome.data.requesterUid != null })
            )
            is LanStateOutcome.Removed -> writeJson(output, 403, errorJson(outcome.message, reason = "removed"))
            is LanStateOutcome.WrongRoom -> writeJson(output, 404, errorJson(outcome.message, reason = "wrong_room"))
            is LanStateOutcome.Closed -> writeJson(output, 404, errorJson(outcome.message, reason = "closed"))
            is LanStateOutcome.SessionExpired -> writeJson(output, 401, errorJson(outcome.message, reason = "session_expired"))
        }
    }

    private suspend fun handleJoin(request: LanHttpRequest, output: OutputStream) {
        val json = parseJsonObject(request.body) ?: run {
            writeJson(output, 400, errorJson("Invalid join request."))
            return
        }
        val protocol = LanJson.optStrictInt(json, "protocol")
        if (protocol is LanJson.Field.Invalid) {
            writeJson(output, 400, errorJson("Invalid protocol version.", reason = "invalid"))
            return
        }
        val code = LanJson.optString(json, "code").trim().uppercase()
        val rawName = LanProtocolValidator.peerText(LanJson.optString(json, "displayName"), fallback = "Player", maxLen = 24)
        val avatar = HeroAttribute.fromKey(LanJson.optString(json, "avatarKey").ifEmpty { "STRENGTH" })
        val explicitClientType = LanJson.optString(json, "clientType").trim()
        val isLegacy = protocol is LanJson.Field.Missing && explicitClientType.equals("ANDROID", ignoreCase = true)
        val resumeToken = headerToken(request) ?: bodyToken(json)
        val isBrowser = explicitClientType.equals("WEB", ignoreCase = true) ||
            (explicitClientType.isEmpty() && request.headers["origin"] != null)
        val clientType = if (isBrowser) ClientType.WEB else ClientType.APP

        when (val outcome = delegate.onRemotePlayerJoin(code, rawName, avatar, clientType, resumeToken)) {
            is LanJoinOutcome.Joined -> {
                val payload = JSONObject().apply {
                    put("ok", true)
                    put("protocol", PROTOCOL_VERSION)
                    // Protocol 1 clients use playerId for everything, so they receive the private token there.
                    put("playerId", if (isLegacy) outcome.token else outcome.playerId)
                    put("token", outcome.token)
                    put("roomCode", outcome.roomCode)
                    put("matchGeneration", outcome.matchGeneration)
                }.toString()
                writeJson(output, 200, payload)
            }

            is LanJoinOutcome.Removed -> writeJson(output, 403, errorJson(outcome.message, reason = "removed"))

            is LanJoinOutcome.Rejected -> writeJson(
                output,
                if (outcome.reason == "closed" || outcome.reason == "wrong_room") 404 else 400,
                errorJson(outcome.message, reason = outcome.reason)
            )
        }
    }

    private fun bodyToken(json: JSONObject): String? =
        LanJson.optString(json, "token").trim().takeIf { it.isNotEmpty() }

    /** Private token from the header, then the body. Protocol 1 sends its token as `playerId`. */
    private fun requestToken(request: LanHttpRequest, json: JSONObject): String? =
        headerToken(request)
            ?: bodyToken(json)
            ?: if (!json.has("protocol")) LanJson.optString(json, "playerId").trim().takeIf { it.isNotEmpty() } else null

    /** A parsed, authenticated `/api/answer` or `/api/leave` body. */
    private data class SessionRequest(val json: JSONObject, val code: String, val token: String)

    /**
     * Parses a session-bound POST body and its token, or writes the 400/401 refusal and returns
     * null. [invalidMessage] is the error for a body that isn't a JSON object.
     */
    private fun readSessionRequest(
        request: LanHttpRequest,
        output: OutputStream,
        invalidMessage: String
    ): SessionRequest? {
        val json = parseJsonObject(request.body) ?: run {
            writeJson(output, 400, errorJson(invalidMessage))
            return null
        }
        if (LanJson.optStrictInt(json, "protocol") is LanJson.Field.Invalid) {
            writeJson(output, 400, errorJson("Invalid protocol version.", reason = "invalid"))
            return null
        }
        val code = LanJson.optString(json, "code").trim().uppercase()
        val token = requestToken(request, json) ?: run {
            writeJson(output, 401, errorJson("Session token required.", reason = "unauthorized"))
            return null
        }
        return SessionRequest(json, code, token)
    }

    private suspend fun handleAnswer(request: LanHttpRequest, output: OutputStream) {
        val (json, code, token) = readSessionRequest(request, output, "Invalid answer request.") ?: return
        val roundIndex = (LanJson.optStrictInt(json, "roundIndex") as? LanJson.Field.Value)?.value
        val answerIndex = (LanJson.optStrictInt(json, "answerIndex") as? LanJson.Field.Value)?.value
        val matchGeneration = when (val gen = LanJson.optStrictInt(json, "matchGeneration")) {
            is LanJson.Field.Missing -> null
            is LanJson.Field.Value -> gen.value.takeIf { it >= 1 }
            is LanJson.Field.Invalid -> -1
        }
        if (roundIndex == null || roundIndex < 0 || answerIndex == null || answerIndex !in 0..3 || matchGeneration == -1) {
            writeJson(output, 400, errorJson("Invalid answer request.", reason = "invalid"))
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

    private suspend fun handleLeave(request: LanHttpRequest, output: OutputStream) {
        val session = readSessionRequest(request, output, "Invalid leave request.") ?: return
        delegate.onRemotePlayerLeave(session.code, session.token)
        writeJson(output, 200, """{"ok":true}""")
    }

    private fun allowProbeNow(): Boolean {
        val now = monotonicMs()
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
     *
     * Before REVEAL nothing derived from the answer leaves the host: no question id (the internal quote
     * id names the speaking hero), no `correct*` fields, no `voteCounts`, and no per-round result fields
     * (`lastAnswerCorrect`, `lastRoundPoints`, `lastAnswerMs`, `last*Points`, `lastStreakBroken`). Those
     * fields are omitted rather than sent as placeholders. Players see each other's `answered` flag and
     * the aggregate `answeredCount`/`activeCount`; only the authenticated requester gets its own pick.
     *
     * [requesterAlias] is set for protocol-1 clients: their own roster entry carries the private id they
     * were issued instead of the public uid. It is only ever sent back to the client that presented it.
     */
    internal fun buildStateJson(snapshot: LanStateSnapshot, requesterAlias: String? = null): String {
        val room = snapshot.room
        val showAnswers = room.status.showsResults

        val root = JSONObject()
        root.put("ok", true)
        root.put("protocol", PROTOCOL_VERSION)
        root.put("code", room.code)
        root.put("hostUid", room.hostUid)
        root.put("hostName", room.hostName)
        root.put("hostParticipating", room.hostParticipating)
        root.put("soundOn", room.soundOn)
        root.put("status", room.status.name)
        root.put("roundCount", room.questionIds.size.coerceAtLeast(1))
        root.put("timeLimitSec", room.timeLimitSec)
        root.put("attributeFilter", room.attributeFilter.name)
        root.put("currentQuestionIndex", room.currentQuestionIndex)
        root.put("matchGeneration", room.matchGeneration)
        root.put("remainingMs", snapshot.remainingMs.coerceAtLeast(0L))
        root.put("phaseMs", snapshot.phaseMs.coerceAtLeast(0L))
        root.put("answeredCount", snapshot.answeredCount)
        root.put("activeCount", snapshot.activeCount)
        root.put("maxPlayers", MAX_ROOM_PLAYERS)

        // Players are already in host-ranked order; rank/prevRank let every client show the same podium.
        val playersArr = JSONArray()
        snapshot.players.forEach { p ->
            val isRequester = snapshot.requesterUid != null && p.uid == snapshot.requesterUid
            val pObj = JSONObject().apply {
                put("uid", if (isRequester && requesterAlias != null) requesterAlias else p.uid)
                put("displayName", p.displayName)
                put("avatar", p.avatar.name)
                put("avatarKey", p.avatar.name)
                put("clientType", p.clientType.name)
                put("score", p.score)
                put("streak", p.streak)
                put("bestStreak", p.bestStreak)
                put("correctCount", p.correctCount)
                put("connected", p.connected)
                put("answered", p.answered)
                if (p.rank > 0) put("rank", p.rank)
                if (p.prevRank > 0) put("prevRank", p.prevRank)
                when {
                    showAnswers -> {
                        put("lastRoundIndex", p.lastRoundIndex)
                        put("lastAnswerIndex", p.lastAnswerIndex)
                        put("lastAnswerCorrect", p.lastAnswerCorrect)
                        put("lastRoundPoints", p.lastRoundPoints)
                        put("lastAnswerMs", p.lastAnswerMs)
                        put("lastStreakBroken", p.lastStreakBroken)
                        put("lastBasePoints", p.lastBasePoints)
                        put("lastSpeedPoints", p.lastSpeedPoints)
                        put("lastStreakPoints", p.lastStreakPoints)
                    }
                    room.status == RoomStatus.QUESTION -> {
                        val ownPick = if (isRequester) snapshot.requesterPickedIndex else null
                        put("lastRoundIndex", if (p.answered) room.currentQuestionIndex else -1)
                        put("lastAnswerIndex", ownPick ?: -1)
                    }
                    else -> {
                        put("lastRoundIndex", -1)
                        put("lastAnswerIndex", -1)
                    }
                }
            }
            playersArr.put(pObj)
        }
        root.put("players", playersArr)

        if (room.status == RoomStatus.REVEAL) {
            val votesArr = JSONArray()
            for (i in 0 until 4) votesArr.put(snapshot.voteCounts.getOrElse(i) { 0 })
            root.put("voteCounts", votesArr)
        }

        val q = snapshot.question
        if (q != null && room.status.showsQuestion) {
            val qObj = JSONObject().apply {
                put("quote", q.quote)
                put("choices", JSONArray(q.choices.map { it.name }))
                put("choiceIds", JSONArray(q.choices.map { it.id }))
                val iconUrls = q.choices.map { hero ->
                    if (HeroMinimapIcons.hasIcon(context.assets, hero.id)) {
                        "$HERO_MINIMAP_ICON_PREFIX${hero.id}.png"
                    } else {
                        JSONObject.NULL
                    }
                }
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
        val heroId = filename.takeIf { HERO_MINIMAP_ICON_FILENAME.matches(it) }?.removeSuffix(".png")
        val pngBytes = HeroMinimapIcons.readBytes(context.assets, heroId)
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

    /**
     * Serves a bundled streak announcer cue to the browser page, which plays its own player's streak.
     * Honors a single `Range: bytes=a-b` request, since Safari only plays media from servers that do.
     */
    private fun serveAnnouncerClip(filename: String, rangeHeader: String?, output: OutputStream) {
        val clip = ANNOUNCER_FILENAME.matchEntire(filename)?.groupValues?.get(1)?.let(KillstreakAnnouncer::clipNamed)
        val bytes = clip?.let { c -> runCatching { context.resources.openRawResource(c.resId).use { it.readBytes() } }.getOrNull() }
        if (bytes == null) {
            writeJson(output, 404, errorJson("Clip not found."))
            return
        }
        val range = parseByteRange(rangeHeader, bytes.size)
        if (range == null) {
            writeResponse(output, 200, "audio/mpeg", bytes, ANNOUNCER_CACHE, listOf("Accept-Ranges: bytes"))
        } else {
            writeResponse(
                output,
                206,
                "audio/mpeg",
                bytes.copyOfRange(range.first, range.last + 1),
                ANNOUNCER_CACHE,
                listOf("Accept-Ranges: bytes", "Content-Range: bytes ${range.first}-${range.last}/${bytes.size}")
            )
        }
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
        val headers = buildString {
            append("HTTP/1.1 $statusCode ${statusText(statusCode)}\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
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
        const val PROTOCOL_VERSION = 2
        const val TOKEN_HEADER = "x-aegis-token"
        private const val HERO_MINIMAP_ICON_PREFIX = "/hero-minimap-icons/"
        private const val ANNOUNCER_PREFIX = "/announcer/"
        private val ANNOUNCER_FILENAME = Regex("^([a-z_]{1,40})\\.mp3$")
        private const val ANNOUNCER_CACHE = "public, max-age=86400"
        private val BYTE_RANGE = Regex("^bytes=(\\d{0,12})-(\\d{0,12})$")

        /**
         * One satisfiable range of a [size]-byte body, or null to send the whole body: no header, a
         * malformed or multi-part one, or a range that can't be satisfied.
         */
        internal fun parseByteRange(header: String?, size: Int): IntRange? {
            val m = BYTE_RANGE.matchEntire(header?.trim() ?: return null) ?: return null
            val (startRaw, endRaw) = m.destructured
            if (size <= 0 || (startRaw.isEmpty() && endRaw.isEmpty())) return null
            val last = size - 1
            return if (startRaw.isEmpty()) {
                // Suffix range: the final N bytes.
                val n = endRaw.toLong().coerceAtMost(size.toLong()).toInt()
                if (n <= 0) null else (size - n)..last
            } else {
                val start = startRaw.toLong()
                val end = if (endRaw.isEmpty()) last.toLong() else endRaw.toLong().coerceAtMost(last.toLong())
                if (start > last || end < start) null else start.toInt()..end.toInt()
            }
        }
        private val HERO_MINIMAP_ICON_FILENAME = Regex("^[a-z0-9_]{1,48}\\.png$")
        internal val DEFAULT_PORTS = 8080..8090
        const val DEFAULT_PROBE_MAX = 20
        const val DEFAULT_PROBE_WINDOW_MS = 10_000L
        private const val ACCEPT_RETRY_DELAY_MS = 50L
        private const val BUSY_REJECT_TIMEOUT_MS = 250
        private const val BUSY_DRAIN_BYTES = 8 * 1024
        private const val MAX_LINGER_DRAIN_BYTES = 64 * 1024
        internal const val MAX_PARALLEL_REJECTIONS = 8

        private fun closeQuietly(closeable: AutoCloseable?) {
            try {
                closeable?.close()
            } catch (_: Exception) {
                // Already closed or reset.
            }
        }

        private fun statusText(status: Int): String = when (status) {
            200 -> "OK"
            204 -> "No Content"
            206 -> "Partial Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            408 -> "Request Timeout"
            411 -> "Length Required"
            413 -> "Content Too Large"
            414 -> "URI Too Long"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Error"
        }

        /** The device's address on the Wi-Fi/hotspot segment guests can reach, or null if there is none. */
        fun detectLocalLanIp(): String? = try {
            val candidates = Collections.list(NetworkInterface.getNetworkInterfaces() ?: return null)
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .map { ni -> ni.name to Collections.list(ni.inetAddresses) }
            selectLanIpv4(candidates)
        } catch (_: Exception) {
            null
        }

        private val EXCLUDED_INTERFACE_PREFIXES = listOf(
            "rmnet", "ccmni", "pdp", "v4-", "clat", "tun", "ppp", "ipsec", "dummy", "ims", "radio", "lo"
        )

        /**
         * Picks the IPv4 address guests on the host's Wi-Fi or hotspot can reach. Only private (RFC 1918)
         * addresses qualify; cellular, VPN and loopback interfaces are skipped, and Wi-Fi/hotspot
         * interfaces win over USB/Ethernet tethering.
         */
        fun selectLanIpv4(interfaces: List<Pair<String, List<InetAddress>>>): String? {
            val candidates = mutableListOf<Pair<Int, String>>()
            for ((rawName, addresses) in interfaces) {
                val name = rawName.lowercase()
                if (EXCLUDED_INTERFACE_PREFIXES.any { name.startsWith(it) }) continue
                val priority = when {
                    name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("ap") ||
                        name.startsWith("softap") || name.startsWith("wifi") || name.startsWith("en") -> 0
                    name.startsWith("eth") || name.startsWith("usb") || name.startsWith("rndis") ||
                        name.startsWith("ncm") || name.startsWith("bt-pan") -> 1
                    else -> 2
                }
                for (addr in addresses) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    if (!addr.isSiteLocalAddress) continue
                    val ip = addr.hostAddress ?: continue
                    candidates += priority to ip
                }
            }
            return candidates.minByOrNull { it.first }?.second
        }
    }
}

/** Strict JSON field reads for untrusted LAN payloads: no string-to-number or truthy coercion. */
object LanJson {
    sealed class Field<out T> {
        data object Missing : Field<Nothing>()
        data object Invalid : Field<Nothing>()
        data class Value<T>(val value: T) : Field<T>()
    }

    fun optString(json: JSONObject, key: String): String =
        (json.opt(key) as? String).orEmpty()

    /** True only for a reply whose `ok` is the JSON boolean `true`. */
    fun isOk(json: JSONObject): Boolean = optStrictBoolean(json, "ok") == Field.Value(true)

    /** An integral JSON number in Int range. `"3"`, `3.5`, `true` and `null` are [Field.Invalid]. */
    fun optStrictInt(json: JSONObject, key: String): Field<Int> {
        if (!json.has(key)) return Field.Missing
        return when (val raw = json.opt(key)) {
            is Int -> Field.Value(raw)
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) Field.Value(raw.toInt()) else Field.Invalid
            is Number -> {
                val d = raw.toDouble()
                if (d % 1.0 == 0.0 && d >= Int.MIN_VALUE && d <= Int.MAX_VALUE) Field.Value(d.toInt()) else Field.Invalid
            }
            else -> Field.Invalid
        }
    }

    fun optStrictLong(json: JSONObject, key: String): Field<Long> {
        if (!json.has(key)) return Field.Missing
        return when (val raw = json.opt(key)) {
            is Int -> Field.Value(raw.toLong())
            is Long -> Field.Value(raw)
            is Number -> {
                val d = raw.toDouble()
                if (d % 1.0 == 0.0 && d >= -9.0e15 && d <= 9.0e15) Field.Value(d.toLong()) else Field.Invalid
            }
            else -> Field.Invalid
        }
    }

    /** A real JSON boolean. `"false"`, `0` and `null` are [Field.Invalid]. */
    fun optStrictBoolean(json: JSONObject, key: String): Field<Boolean> {
        if (!json.has(key)) return Field.Missing
        return when (val raw = json.opt(key)) {
            is Boolean -> Field.Value(raw)
            else -> Field.Invalid
        }
    }
}
