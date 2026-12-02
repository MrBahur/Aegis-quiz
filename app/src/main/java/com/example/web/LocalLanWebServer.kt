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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID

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

class LocalLanWebServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val delegate: LanBridgeDelegate
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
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

    fun start(): Result<String> {
        stop()
        var boundSocket: ServerSocket? = null
        for (port in 8080..8090) {
            try {
                boundSocket = ServerSocket(port)
                activePort = port
                break
            } catch (_: Exception) {
                // Try next port
            }
        }
        val socket = boundSocket ?: return Result.failure(
            IllegalStateException("Could not open a local Wi-Fi port (8080–8090).")
        )
        serverSocket = socket

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    launch(Dispatchers.IO) {
                        handleClient(client)
                    }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }

        val ip = resolveLocalIpv4Address() ?: "127.0.0.1"
        val port = activePort ?: 8080
        return Result.success("http://$ip:$port")
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        activePort = null
    }

    private suspend fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 5000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            val path = fullTarget.substringBefore("?")
            val queryString = fullTarget.substringAfter("?", "")

            var contentLength = 0
            while (true) {
                val header = readLine(input) ?: break
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            val bodyStr = if (contentLength in 1..65_536) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read, StandardCharsets.UTF_8)
            } else ""

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    writeResponse(output, 200, "text/html; charset=utf-8", cachedHtml)
                }

                method == "GET" && path.startsWith(ICON_ROUTE) && path.endsWith(".png") -> {
                    val heroId = path.removePrefix(ICON_ROUTE).removeSuffix(".png")
                    val icon = HeroMinimapIcons.readBytes(context.assets, heroId)
                    if (icon != null) {
                        // Icons never change while the app runs; caching stops 450 ms polling re-downloads.
                        writeResponse(output, 200, "image/png", icon, cacheControl = "public, max-age=86400")
                    } else {
                        writeResponse(output, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
                    }
                }

                method == "GET" && path == "/api/state" -> {
                    val params = parseQuery(queryString)
                    val code = params["code"].orEmpty().uppercase().trim()
                    val json = buildStateJson(code)
                    writeResponse(output, 200, "application/json; charset=utf-8", json.toByteArray())
                }

                method == "POST" && path == "/api/join" -> {
                    val responseJson = handleJoin(bodyStr)
                    writeResponse(output, 200, "application/json; charset=utf-8", responseJson.toByteArray())
                }

                method == "POST" && path == "/api/answer" -> {
                    val responseJson = handleAnswer(bodyStr)
                    writeResponse(output, 200, "application/json; charset=utf-8", responseJson.toByteArray())
                }

                method == "POST" && path == "/api/leave" -> {
                    val responseJson = handleLeave(bodyStr)
                    writeResponse(output, 200, "application/json; charset=utf-8", responseJson.toByteArray())
                }

                else -> {
                    writeResponse(
                        output,
                        404,
                        "application/json; charset=utf-8",
                        """{"ok":false,"error":"Not found"}""".toByteArray()
                    )
                }
            }
        }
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

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) null else {
                val key = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                key to value
            }
        }.toMap()
    }

    private fun writeResponse(
        output: BufferedOutputStream,
        code: Int,
        contentType: String,
        body: ByteArray,
        cacheControl: String = "no-store"
    ) {
        val statusText = if (code == 200) "OK" else "Not Found"
        val headers = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: $cacheControl\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        output.write(body)
        output.flush()
    }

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
    }
}
