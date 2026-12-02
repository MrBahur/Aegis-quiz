package com.example.web

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.local.ClientType
import com.example.data.local.LobbyRoster
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.MAX_ROOM_PLAYERS
import com.example.data.local.RoomProbeInfo
import com.example.data.local.RoomStatus
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.Socket
import java.util.Collections
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalLanWebServerTest {

    private val escapedErrors: MutableList<Throwable> = Collections.synchronizedList(mutableListOf())
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> escapedErrors += e }
    )
    private val delegate = FakeDelegate()
    private var server: LocalLanWebServer? = null
    private var port = 0

    @After
    fun tearDown() {
        server?.stop()
        scope.cancel()
        assertTrue("Errors escaped a connection: $escapedErrors", escapedErrors.isEmpty())
    }

    private fun startServer(
        limits: LanHttpLimits = LanHttpLimits(),
        probeMax: Int = LocalLanWebServer.DEFAULT_PROBE_MAX
    ): LocalLanWebServer {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val s = LocalLanWebServer(context, scope, delegate, limits, 0..0, probeMaxPerWindow = probeMax)
        s.start().getOrThrow()
        server = s
        port = s.activePort!!
        return s
    }

    private val baseUrl get() = "http://127.0.0.1:$port"

    private fun raw(request: String): String = Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = 5_000
        socket.getOutputStream().apply {
            write(request.toByteArray(Charsets.UTF_8))
            flush()
        }
        socket.shutdownOutput()
        socket.getInputStream().readBytes().toString(Charsets.UTF_8)
    }

    private fun statusOf(response: String): Int = response.substringAfter(' ').substringBefore(' ').toInt()

    private fun bodyOf(response: String): JSONObject = JSONObject(response.substringAfter("\r\n\r\n"))

    private fun assertHealthy() {
        val response = raw("GET /api/state?code=ABC123 HTTP/1.1\r\nHost: x\r\n\r\n")
        assertEquals(200, statusOf(response))
        assertTrue(bodyOf(response).getBoolean("ok"))
    }

    private fun awaitTrue(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Condition not met in ${timeoutMs}ms")
            Thread.sleep(20)
        }
    }

    private fun closedByHost(socket: Socket): Boolean = try {
        socket.soTimeout = 5_000
        socket.getInputStream().read() == -1
    } catch (_: IOException) {
        true
    }

    @Test
    fun `serves the browser client page`() {
        startServer()
        val response = raw("GET / HTTP/1.1\r\nHost: x\r\n\r\n")
        assertEquals(200, statusOf(response))
        assertTrue(response.contains("text/html"))
    }

    @Test
    fun `android client can probe, join, poll, and answer with private token`() = runBlocking {
        startServer()
        val probe = LocalLanClient.probeRoom(baseUrl, "ABC123").getOrThrow()
        assertEquals("ABC123", probe.code)
        assertEquals("LOBBY", probe.status)
        assertEquals(0, probe.playerCount)

        val join = LocalLanClient.joinRoom(baseUrl, "ABC123", "Lina", HeroAttribute.INTELLIGENCE).getOrThrow()
        assertEquals("ABC123", join.roomCode)
        assertTrue(join.playerId.startsWith("app_"))
        assertTrue(join.token.isNotBlank())
        assertTrue(join.token != join.playerId)

        val snapshot = LocalLanClient.fetchState(baseUrl, "ABC123", join.token, join.playerId)
        assertTrue(snapshot.isSuccess)
        assertTrue(LocalLanClient.submitAnswer(baseUrl, "ABC123", join.token, join.playerId, 0, 2, 1).isSuccess)
        assertEquals(listOf(join.playerId to 2), delegate.answers)
    }

    @Test
    fun `answer without valid session token is rejected and public uid cannot spoof`() {
        startServer()
        val joinBody = """{"code":"ABC123","displayName":"Pudge","avatarKey":"STRENGTH"}"""
        val join = raw(
            "POST /api/join HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n" +
                "Origin: http://x\r\nUser-Agent: Mozilla/5.0\r\nContent-Length: ${joinBody.length}\r\n\r\n$joinBody"
        )
        assertEquals(200, statusOf(join))
        val joinJson = bodyOf(join)
        val playerId = joinJson.getString("playerId")
        val token = joinJson.getString("token")
        assertTrue(playerId.startsWith("web_"))

        // Missing token -> 401
        val noTokenBody = """{"code":"ABC123","playerId":"$playerId","roundIndex":0,"answerIndex":1}"""
        assertEquals(401, statusOf(raw("POST /api/answer HTTP/1.1\r\nContent-Length: ${noTokenBody.length}\r\n\r\n$noTokenBody")))

        // Passing public uid as token -> 401
        val spoofBody = """{"code":"ABC123","token":"$playerId","roundIndex":0,"answerIndex":1}"""
        assertEquals(401, statusOf(raw("POST /api/answer HTTP/1.1\r\nContent-Length: ${spoofBody.length}\r\n\r\n$spoofBody")))

        // Passing valid private token -> 200
        val okBody = """{"code":"ABC123","token":"$token","roundIndex":0,"answerIndex":1}"""
        val answer = raw("POST /api/answer HTTP/1.1\r\nContent-Length: ${okBody.length}\r\n\r\n$okBody")
        assertEquals(200, statusOf(answer))
        assertTrue(bodyOf(answer).getBoolean("ok"))
    }

    @Test
    fun `question state keeps other players picks and vote distribution private`() {
        startServer()
        val p1 = delegate.addPlayer("app_1", "tok_1", "Lina")
        val p2 = delegate.addPlayer("app_2", "tok_2", "Axe")
        delegate.setQuestionState(pickedByUid = mapOf(p1 to 2, p2 to 3))

        // Anonymous poll sees zero picks, zero votes, no correctIndex
        val anonJson = bodyOf(raw("GET /api/state?code=ABC123 HTTP/1.1\r\n\r\n"))
        assertFalse(anonJson.getJSONObject("question").has("correctIndex"))
        val anonVotes = anonJson.getJSONArray("voteCounts")
        for (i in 0..3) assertEquals(0, anonVotes.getInt(i))
        val anonPlayers = anonJson.getJSONArray("players")
        for (i in 0 until anonPlayers.length()) {
            assertEquals(-1, anonPlayers.getJSONObject(i).getInt("lastAnswerIndex"))
            assertEquals(0, anonPlayers.getJSONObject(i).getInt("lastRoundPoints"))
        }

        // Player 1 sees ONLY their own pick (2), never Player 2's pick (3)
        val p1Json = bodyOf(raw("GET /api/state?code=ABC123&token=tok_1 HTTP/1.1\r\n\r\n"))
        val p1Players = p1Json.getJSONArray("players")
        val map = (0 until p1Players.length()).associate {
            val o = p1Players.getJSONObject(it)
            o.getString("uid") to o.getInt("lastAnswerIndex")
        }
        assertEquals(2, map[p1])
        assertEquals(-1, map[p2])
    }

    @Test
    fun `probe endpoint is rate limited and does not join the room`() {
        startServer(probeMax = 3)
        repeat(3) {
            val resp = raw("GET /api/probe HTTP/1.1\r\n\r\n")
            assertEquals(200, statusOf(resp))
            val json = bodyOf(resp)
            assertEquals("ABC123", json.getString("code"))
            assertFalse(json.has("question"))
        }
        val limited = raw("GET /api/probe HTTP/1.1\r\n\r\n")
        assertEquals(429, statusOf(limited))
        assertEquals(0, delegate.playerCount())
    }

    @Test
    fun `invalid and interrupted connections do not stop the host`() {
        startServer()
        raw("GARBAGE\r\n\r\n").also { assertEquals(400, statusOf(it)) }
        raw("GET /api/state?code=%zz HTTP/1.1\r\n\r\n").also { assertEquals(400, statusOf(it)) }
        raw("").also { assertEquals("", it) }
        raw("GET /api/sta").also { assertEquals("", it) }
        raw("POST /api/join HTTP/1.1\r\nContent-Length: 500\r\n\r\n{").also { assertEquals("", it) }
        Socket("127.0.0.1", port).use { socket ->
            socket.setSoLinger(true, 0)
            socket.getOutputStream().write("GET / HTTP/1.1\r\n".toByteArray())
        }
        assertHealthy()
        awaitTrue { server!!.activeConnectionCount == 0 }
    }

    @Test
    fun `failure while building a response is contained`() {
        startServer()
        delegate.failState = true
        assertEquals(500, statusOf(raw("GET /api/state HTTP/1.1\r\n\r\n")))
        delegate.failState = false
        assertHealthy()
    }

    @Test
    fun `oversized requests get predictable responses`() {
        val limits = LanHttpLimits()
        startServer(limits)
        val longTarget = "/" + "a".repeat(limits.maxRequestLineBytes)
        assertEquals(414, statusOf(raw("GET $longTarget HTTP/1.1\r\n\r\n")))
        val longHeader = "X: " + "a".repeat(limits.maxHeaderLineBytes)
        assertEquals(431, statusOf(raw("GET / HTTP/1.1\r\n$longHeader\r\n\r\n")))
        val manyHeaders = (0..limits.maxHeaderCount).joinToString("") { "X-$it: 1\r\n" }
        assertEquals(431, statusOf(raw("GET / HTTP/1.1\r\n$manyHeaders\r\n")))
        val big = "x".repeat(limits.maxBodyBytes + 1)
        val tooLarge = raw("POST /api/join HTTP/1.1\r\nContent-Length: ${big.length}\r\n\r\n$big")
        assertEquals(413, statusOf(tooLarge))
        assertEquals(false, bodyOf(tooLarge).getBoolean("ok"))
        assertEquals(411, statusOf(raw("POST /api/join HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n")))
        assertHealthy()
    }

    @Test
    fun `idle client gets 408 and slow drip is cut at the deadline`() {
        startServer(LanHttpLimits(idleReadTimeoutMs = 200, requestDeadlineMs = 800))
        Socket("127.0.0.1", port).use { idle ->
            idle.soTimeout = 5_000
            idle.getOutputStream().write("GET / HTTP/1.1\r\n".toByteArray())
            val response = idle.getInputStream().readBytes().toString(Charsets.UTF_8)
            assertEquals(408, statusOf(response))
        }

        Socket("127.0.0.1", port).use { drip ->
            val started = System.currentTimeMillis()
            val out = drip.getOutputStream()
            try {
                repeat(100) {
                    out.write("X-Drip: 1\r\n".toByteArray())
                    out.flush()
                    Thread.sleep(100)
                    if (System.currentTimeMillis() - started > 3_000) throw AssertionError("Deadline not enforced")
                }
                throw AssertionError("Deadline not enforced")
            } catch (_: IOException) {
                // Expected deadline close
            }
            assertTrue(System.currentTimeMillis() - started < 3_000)
        }
        awaitTrue { server!!.activeConnectionCount == 0 }
        assertHealthy()
    }

    @Test
    fun `connections above the cap get 503 and capacity returns`() {
        val s = startServer(LanHttpLimits(maxConcurrentConnections = 2))
        val held = List(2) { Socket("127.0.0.1", port) }
        try {
            awaitTrue { s.activeConnectionCount == 2 }
            val busy = raw("GET /api/state HTTP/1.1\r\n\r\n")
            assertEquals(503, statusOf(busy))
            assertTrue(busy.contains("Retry-After: 1"))
        } finally {
            held.forEach { it.close() }
        }
        awaitTrue { s.activeConnectionCount == 0 }
        assertHealthy()
    }

    @Test
    fun `stop releases active sockets`() {
        val s = startServer()
        val held = List(3) { Socket("127.0.0.1", port) }
        try {
            awaitTrue { s.activeConnectionCount == 3 }
            s.stop()
            held.forEach { assertTrue(closedByHost(it)) }
            awaitTrue { s.activeConnectionCount == 0 }
        } finally {
            held.forEach { it.close() }
        }

        s.start().getOrThrow()
        port = s.activePort!!
        assertHealthy()
    }

    @Test
    fun `joins above the room cap are refused`() {
        startServer()
        val body = """{"code":"ABC123","displayName":"Hero","avatarKey":"AGILITY"}"""
        val request = "POST /api/join HTTP/1.1\r\nContent-Length: ${body.length}\r\n\r\n$body"
        repeat(MAX_ROOM_PLAYERS) { assertTrue(bodyOf(raw(request)).getBoolean("ok")) }
        val refused = bodyOf(raw(request))
        assertEquals(false, refused.getBoolean("ok"))
        assertEquals("This room is full.", refused.getString("error"))
        assertEquals(MAX_ROOM_PLAYERS, delegate.playerCount())
    }

    private class FakeDelegate : LanBridgeDelegate {
        private val lock = Any()
        private var players = emptyList<LocalPlayer>()
        private val tokens = mutableMapOf<String, String>()
        private var picks = emptyMap<String, Int>()
        val answers: MutableList<Pair<String, Int>> = Collections.synchronizedList(mutableListOf())

        @Volatile
        var failState = false
        private var room = LocalRoomState(
            code = "ABC123",
            hostUid = "host",
            hostName = "Host",
            roundCount = 5,
            questionIds = List(5) { DotaQuizEngine.allQuotes[it].id }
        )

        fun playerCount(): Int = synchronized(lock) { players.size }

        fun addPlayer(uid: String, token: String, name: String): String = synchronized(lock) {
            players = players + LocalPlayer(uid = uid, displayName = name, answered = true)
            tokens[token] = uid
            uid
        }

        fun setQuestionState(pickedByUid: Map<String, Int>) = synchronized(lock) {
            room = room.copy(status = RoomStatus.QUESTION, currentQuestionIndex = 0)
            picks = pickedByUid
        }

        override suspend fun buildStateSnapshot(requestedCode: String?, requesterToken: String?): LanStateOutcome {
            if (failState) error("boom")
            return synchronized(lock) {
                val uid = requesterToken?.let { tokens[it] }
                val q = if (room.status == RoomStatus.QUESTION || room.status == RoomStatus.REVEAL) {
                    DotaQuizEngine.resolveQuestion(
                        questionId = room.questionIds.first(),
                        matchSeed = 42L,
                        roundIndex = 0
                    )
                } else {
                    null
                }
                LanStateOutcome.Snapshot(
                    LanStateSnapshot(
                        room = room,
                        players = players,
                        question = q,
                        remainingMs = 10_000L,
                        phaseMs = 15_000L,
                        voteCounts = listOf(1, 2, 0, 0),
                        answeredCount = picks.size,
                        activeCount = players.size,
                        requesterUid = uid,
                        requesterPickedIndex = uid?.let { picks[it] }
                    )
                )
            }
        }

        override suspend fun probeRoom(): RoomProbeInfo = synchronized(lock) {
            RoomProbeInfo(
                code = room.code,
                status = if (room.status == RoomStatus.LOBBY) "LOBBY" else "IN_PROGRESS",
                playerCount = players.size,
                maxPlayers = MAX_ROOM_PLAYERS,
                hostName = room.hostName
            )
        }

        override suspend fun onRemotePlayerJoin(
            roomCode: String,
            displayName: String,
            avatar: HeroAttribute,
            clientType: ClientType,
            resumeToken: String?
        ): LanJoinOutcome = synchronized(lock) {
            val uid = resumeToken?.let { tokens[it] }
                ?: "${if (clientType == ClientType.WEB) "web_" else "app_"}${UUID.randomUUID().toString().take(8)}"
            val tok = resumeToken?.takeIf { tokens.containsKey(it) } ?: "tok_${UUID.randomUUID().toString().take(12)}"
            val admitted = LobbyRoster.admit(room, roomCode, players, LocalPlayer(uid, displayName, avatar, clientType))
            admitted.fold(
                onSuccess = {
                    players = it
                    tokens[tok] = uid
                    LanJoinOutcome.Joined(uid, tok, room.code, room.matchGeneration)
                },
                onFailure = { LanJoinOutcome.Rejected(it.message ?: "Rejected") }
            )
        }

        override suspend fun onRemotePlayerAnswer(
            roomCode: String,
            token: String,
            roundIndex: Int,
            answerIndex: Int,
            matchGeneration: Int?
        ): LanAnswerOutcome = synchronized(lock) {
            val uid = tokens[token] ?: return LanAnswerOutcome.Rejected("Unauthorized", "unauthorized", 401)
            answers += uid to answerIndex
            LanAnswerOutcome.Accepted
        }

        override suspend fun onRemotePlayerLeave(roomCode: String, token: String) = Unit
    }
}
