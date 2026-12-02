package com.example.web

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.dota.HeroAttribute
import com.example.data.local.ClientType
import com.example.data.local.LobbyRoster
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.MAX_ROOM_PLAYERS
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.Socket
import java.util.Collections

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

    private fun startServer(limits: LanHttpLimits = LanHttpLimits()): LocalLanWebServer {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val s = LocalLanWebServer(context, scope, delegate, limits, 0..0)
        s.start().getOrThrow()
        server = s
        port = s.activePort!!
        return s
    }

    private val baseUrl get() = "http://127.0.0.1:$port"

    /** Sends [request], half-closes, and returns everything the Host wrote back. */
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

    /** True once the Host has closed [socket] (EOF or reset). */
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
    fun `android client can join, poll, and answer`() = runBlocking {
        startServer()
        val join = LocalLanClient.joinRoom(baseUrl, "ABC123", "Lina", HeroAttribute.INTELLIGENCE).getOrThrow()
        assertEquals("ABC123", join.roomCode)
        assertTrue(join.playerId.startsWith("app_"))
        val snapshot = LocalLanClient.fetchState(baseUrl, "ABC123", join.playerId)
        assertTrue(snapshot.isSuccess)
        assertTrue(LocalLanClient.submitAnswer(baseUrl, "ABC123", join.playerId, 0, 2).isSuccess)
        assertEquals(listOf(join.playerId to 2), delegate.answers)
    }

    @Test
    fun `browser client can join and answer`() {
        startServer()
        val joinBody = """{"code":"ABC123","displayName":"Pudge","avatarKey":"STRENGTH"}"""
        val join = raw(
            "POST /api/join HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n" +
                "Origin: http://x\r\nUser-Agent: Mozilla/5.0\r\nContent-Length: ${joinBody.length}\r\n\r\n$joinBody"
        )
        assertEquals(200, statusOf(join))
        val playerId = bodyOf(join).getString("playerId")
        assertTrue(playerId.startsWith("web_"))

        val answerBody = """{"code":"ABC123","playerId":"$playerId","roundIndex":0,"answerIndex":1}"""
        val answer = raw("POST /api/answer HTTP/1.1\r\nContent-Length: ${answerBody.length}\r\n\r\n$answerBody")
        assertTrue(bodyOf(answer).getBoolean("ok"))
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
            socket.setSoLinger(true, 0) // abortive close: the Host sees a reset mid-request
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
                // The Host closed the socket at its deadline.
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

        // The same instance can host again with its full connection budget.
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
        assertEquals(MAX_ROOM_PLAYERS, delegate.currentPlayers().size)
    }

    private class FakeDelegate : LanBridgeDelegate {
        private val lock = Any()
        private var players = emptyList<LocalPlayer>()
        val answers: MutableList<Pair<String, Int>> = Collections.synchronizedList(mutableListOf())

        @Volatile
        var failState = false
        private val room = LocalRoomState(code = "ABC123", hostUid = "host", hostName = "Host")

        override fun currentRoom(): LocalRoomState? = if (failState) error("boom") else room
        override fun currentPlayers(): List<LocalPlayer> = synchronized(lock) { players }
        override fun currentRemainingMs(): Long = 0L

        override suspend fun onRemotePlayerJoin(
            roomCode: String,
            playerId: String,
            displayName: String,
            avatar: HeroAttribute,
            clientType: ClientType
        ): Result<Unit> = synchronized(lock) {
            LobbyRoster.admit(room, roomCode, players, LocalPlayer(playerId, displayName, avatar, clientType))
                .map { players = it }
        }

        override suspend fun onRemotePlayerAnswer(
            roomCode: String,
            playerId: String,
            roundIndex: Int,
            answerIndex: Int
        ): Result<Unit> {
            answers += playerId to answerIndex
            return Result.success(Unit)
        }

        override suspend fun onRemotePlayerLeave(roomCode: String, playerId: String) = Unit
    }
}
