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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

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
    private var lastAddress: LanServerAddress? = null

    @After
    fun tearDown() {
        server?.stop()
        scope.cancel()
        assertTrue("Errors escaped a connection: $escapedErrors", escapedErrors.isEmpty())
    }

    private fun startServer(
        limits: LanHttpLimits = LanHttpLimits(),
        probeMax: Int = LocalLanWebServer.DEFAULT_PROBE_MAX,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        address: () -> String? = { "192.168.43.1" }
    ): LocalLanWebServer {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val s = LocalLanWebServer(
            context, scope, delegate, limits, 0..0,
            probeMaxPerWindow = probeMax,
            handlerDispatcher = dispatcher,
            addressProvider = address
        )
        lastAddress = s.start().getOrThrow()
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

    /** True once the host has closed [socket]; any reply it sent first (such as a 503) is drained. */
    private fun closedByHost(socket: Socket): Boolean = try {
        socket.soTimeout = 5_000
        val input = socket.getInputStream()
        while (input.read() != -1) Unit
        true
    } catch (_: java.net.SocketTimeoutException) {
        false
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
    fun `serves streak announcer clips to the browser page, with byte ranges`() {
        startServer()
        val full = raw("GET /announcer/double_kill.mp3 HTTP/1.1\r\nHost: x\r\n\r\n")
        assertEquals(200, statusOf(full))
        assertTrue(full.contains("Content-Type: audio/mpeg"))
        assertTrue(full.contains("Accept-Ranges: bytes"))
        val size = Regex("Content-Length: (\\d+)").find(full)!!.groupValues[1].toInt()
        assertTrue(size > 1_000)

        val part = raw("GET /announcer/double_kill.mp3 HTTP/1.1\r\nHost: x\r\nRange: bytes=0-1\r\n\r\n")
        assertEquals(206, statusOf(part))
        assertTrue(part.contains("Content-Range: bytes 0-1/$size"))
        assertTrue(part.contains("Content-Length: 2\r\n"))

        for (path in listOf("/announcer/dota_plus.mp3", "/announcer/../index.html", "/announcer/Double_Kill.mp3")) {
            assertEquals(path, 404, statusOf(raw("GET $path HTTP/1.1\r\nHost: x\r\n\r\n")))
        }
        val page = raw("GET / HTTP/1.1\r\nHost: x\r\n\r\n")
        assertTrue(page.contains("media-src 'self' data:"))
        assertHealthy()
    }

    @Test
    fun `byte range parsing accepts one satisfiable range only`() {
        assertEquals(0..1, LocalLanWebServer.parseByteRange("bytes=0-1", 10))
        assertEquals(5..9, LocalLanWebServer.parseByteRange("bytes=5-", 10))
        assertEquals(7..9, LocalLanWebServer.parseByteRange("bytes=-3", 10))
        assertEquals(0..9, LocalLanWebServer.parseByteRange("bytes=-30", 10))
        assertEquals(2..9, LocalLanWebServer.parseByteRange("bytes=2-99", 10))
        for (bad in listOf(null, "", "bytes=10-12", "bytes=5-2", "bytes=-0", "bytes=-", "bytes=0-1,3-4", "items=0-1")) {
            assertNull(bad, LocalLanWebServer.parseByteRange(bad, 10))
        }
    }

    @Test
    fun `state snapshot carries soundOn`() {
        startServer()
        assertEquals(true, stateFor().getBoolean("soundOn"))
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

    private fun stateFor(token: String? = null, query: String = ""): JSONObject {
        val header = token?.let { "X-Aegis-Token: $it\r\n" }.orEmpty()
        return bodyOf(raw("GET /api/state?code=ABC123$query HTTP/1.1\r\nHost: x\r\n$header\r\n"))
    }

    private fun assertNoAnswerData(json: JSONObject, ownUid: String? = null, ownPick: Int = -1) {
        assertFalse("voteCounts leaked", json.has("voteCounts"))
        val q = json.getJSONObject("question")
        for (key in listOf("id", "quoteId", "correctIndex", "correctHeroName", "correctHeroTitle", "correctHeroAttribute")) {
            assertFalse("question.$key leaked", q.has(key))
        }
        val players = json.getJSONArray("players")
        for (i in 0 until players.length()) {
            val p = players.getJSONObject(i)
            for (key in listOf(
                "lastAnswerCorrect", "lastRoundPoints", "lastAnswerMs", "lastStreakBroken",
                "lastBasePoints", "lastSpeedPoints", "lastStreakPoints"
            )) {
                assertFalse("players[$i].$key leaked", p.has(key))
            }
            val expected = if (ownUid != null && p.getString("uid") == ownUid) ownPick else -1
            assertEquals("players[$i] pick", expected, p.getInt("lastAnswerIndex"))
        }
    }

    @Test
    fun `question state omits answer-derived data for anonymous and authenticated players`() {
        startServer()
        val p1 = delegate.addPlayer("app_1", "tok_1_secret", "Lina")
        val p2 = delegate.addPlayer("app_2", "tok_2_secret", "Axe")
        delegate.setQuestionState(pickedByUid = mapOf(p1 to 2, p2 to 3))

        val anon = stateFor()
        assertNoAnswerData(anon)
        // The quote id names the speaking hero, so neither it nor anything carrying it is sent.
        val quoteId = delegate.currentQuoteId()
        assertFalse(anon.toString().contains(quoteId))

        val own = stateFor(token = "tok_1_secret")
        assertNoAnswerData(own, ownUid = p1, ownPick = 2)
        assertFalse(own.toString().contains(quoteId))

        // A token in the query string is not a credential.
        assertNoAnswerData(stateFor(query = "&token=tok_1_secret"))
        // A public roster id is not a credential either, even in the legacy ?playerId= slot.
        val publicIdAsToken = raw("GET /api/state?code=ABC123&playerId=$p1 HTTP/1.1\r\nHost: x\r\n\r\n")
        assertEquals(401, statusOf(publicIdAsToken))
        assertEquals("session_expired", bodyOf(publicIdAsToken).getString("reason"))
    }

    @Test
    fun `reveal publishes the answer, vote counts and results`() {
        startServer()
        delegate.addPlayer("app_1", "tok_1_secret", "Lina")
        delegate.setStatus(RoomStatus.REVEAL)
        val json = stateFor()
        assertEquals(4, json.getJSONArray("voteCounts").length())
        val q = json.getJSONObject("question")
        assertTrue(q.has("correctIndex"))
        assertFalse(q.has("id"))
        assertTrue(json.getJSONArray("players").getJSONObject(0).has("lastRoundPoints"))
    }

    @Test
    fun `protocol 1 clients join, poll, answer and leave with the private id they were issued`() {
        startServer()
        delegate.addPlayer("app_other", "tok_other_secret", "Axe")
        val joinBody = """{"code":"ABC123","displayName":"Old","avatarKey":"AGILITY","clientType":"ANDROID"}"""
        val join = bodyOf(raw("POST /api/join HTTP/1.1\r\nContent-Length: ${joinBody.length}\r\n\r\n$joinBody"))
        assertTrue(join.getBoolean("ok"))
        val legacyId = join.getString("playerId")
        assertEquals("legacy clients get the private token as playerId", join.getString("token"), legacyId)
        val publicUid = delegate.uidForToken(legacyId)!!
        assertNotEquals(publicUid, legacyId)

        // The requester finds itself under the id it was issued; everyone else sees only public ids.
        val own = stateFor(query = "&playerId=$legacyId")
        val uids = (0 until own.getJSONArray("players").length()).map { own.getJSONArray("players").getJSONObject(it).getString("uid") }
        assertTrue(legacyId in uids)
        assertFalse(publicUid in uids)
        val anon = stateFor()
        val anonUids = (0 until anon.getJSONArray("players").length()).map { anon.getJSONArray("players").getJSONObject(it).getString("uid") }
        assertTrue(publicUid in anonUids)
        assertFalse("the private id never reaches other clients", legacyId in anonUids)

        delegate.setQuestionState(emptyMap())
        val answerBody = """{"code":"ABC123","playerId":"$legacyId","roundIndex":0,"answerIndex":1}"""
        assertEquals(200, statusOf(raw("POST /api/answer HTTP/1.1\r\nContent-Length: ${answerBody.length}\r\n\r\n$answerBody")))
        assertEquals(publicUid to 1, delegate.answers.last())

        // Someone who only knows the public roster id cannot act for the player.
        val spoof = """{"code":"ABC123","playerId":"$publicUid","roundIndex":0,"answerIndex":3}"""
        assertEquals(401, statusOf(raw("POST /api/answer HTTP/1.1\r\nContent-Length: ${spoof.length}\r\n\r\n$spoof")))
        // Protocol 2 requests never fall back to the body playerId.
        val v2spoof = """{"protocol":2,"code":"ABC123","playerId":"$legacyId","roundIndex":0,"answerIndex":3}"""
        assertEquals(401, statusOf(raw("POST /api/answer HTTP/1.1\r\nContent-Length: ${v2spoof.length}\r\n\r\n$v2spoof")))

        val leaveBody = """{"code":"ABC123","playerId":"$legacyId"}"""
        assertEquals(200, statusOf(raw("POST /api/leave HTTP/1.1\r\nContent-Length: ${leaveBody.length}\r\n\r\n$leaveBody")))
        assertEquals(listOf(legacyId), delegate.leaves)
    }

    @Test
    fun `unknown token gets an explicit session expired reply`() {
        startServer()
        val response = raw("GET /api/state?code=ABC123 HTTP/1.1\r\nHost: x\r\nX-Aegis-Token: tok_gone_123456\r\n\r\n")
        assertEquals(401, statusOf(response))
        assertEquals("session_expired", bodyOf(response).getString("reason"))
    }

    @Test
    fun `malformed answer fields are rejected, not coerced`() {
        startServer()
        delegate.addPlayer("app_1", "tok_1_secret", "Lina")
        delegate.setQuestionState(emptyMap())
        for (body in listOf(
            """{"protocol":2,"code":"ABC123","roundIndex":"0","answerIndex":1}""",
            """{"protocol":2,"code":"ABC123","roundIndex":0,"answerIndex":1.5}""",
            """{"protocol":2,"code":"ABC123","roundIndex":0,"answerIndex":4}""",
            """{"protocol":2,"code":"ABC123","roundIndex":0,"answerIndex":1,"matchGeneration":"1"}""",
            """{"protocol":"2","code":"ABC123","roundIndex":0,"answerIndex":1}"""
        )) {
            val response = raw(
                "POST /api/answer HTTP/1.1\r\nX-Aegis-Token: tok_1_secret\r\nContent-Length: ${body.length}\r\n\r\n$body"
            )
            assertEquals(body, 400, statusOf(response))
        }
        assertTrue(delegate.answers.isEmpty())
    }

    @Test
    fun `cross-origin writes are refused and no CORS headers are sent`() {
        startServer()
        val body = """{"protocol":2,"code":"ABC123","displayName":"Evil","avatarKey":"STRENGTH","clientType":"WEB"}"""
        val foreign = raw(
            "POST /api/join HTTP/1.1\r\nHost: 192.168.43.1:8080\r\nOrigin: http://evil.example\r\n" +
                "Content-Length: ${body.length}\r\n\r\n$body"
        )
        assertEquals(403, statusOf(foreign))
        assertEquals(0, delegate.playerCount())
        val same = raw(
            "POST /api/join HTTP/1.1\r\nHost: 192.168.43.1:8080\r\nOrigin: http://192.168.43.1:8080\r\n" +
                "Content-Length: ${body.length}\r\n\r\n$body"
        )
        assertEquals(200, statusOf(same))
        assertFalse(same.lowercase().contains("access-control-allow-origin"))
        val preflight = raw("OPTIONS /api/join HTTP/1.1\r\nHost: x\r\nOrigin: http://evil.example\r\n\r\n")
        assertFalse(preflight.lowercase().contains("access-control-allow"))
        val page = raw("GET / HTTP/1.1\r\nHost: x\r\n\r\n")
        assertTrue(page.contains("Content-Security-Policy:"))
        assertTrue(page.contains("connect-src 'self'"))
    }

    @Test
    fun `start reports no invite address when no LAN address fits`() {
        startServer(address = { null })
        assertNull(lastAddress!!.inviteBaseUrl)
        assertEquals(port, lastAddress!!.port)
        server!!.stop()
        startServer(address = { "192.168.43.1" })
        assertEquals("http://192.168.43.1:$port", lastAddress!!.inviteBaseUrl)
    }

    @Test
    fun `lan address selection prefers wifi and hotspot and never loopback or cellular`() {
        fun ip(s: String) = InetAddress.getByName(s)
        assertNull(LocalLanWebServer.selectLanIpv4(listOf("lo" to listOf(ip("127.0.0.1")))))
        assertNull(LocalLanWebServer.selectLanIpv4(listOf("rmnet_data0" to listOf(ip("10.12.0.5")))))
        assertNull(LocalLanWebServer.selectLanIpv4(listOf("wlan0" to listOf(ip("169.254.3.4"), ip("8.8.8.8")))))
        assertNull(LocalLanWebServer.selectLanIpv4(listOf("tun0" to listOf(ip("10.8.0.2")))))
        assertEquals(
            "192.168.43.1",
            LocalLanWebServer.selectLanIpv4(
                listOf(
                    "rndis0" to listOf(ip("192.168.42.129")),
                    "rmnet0" to listOf(ip("10.0.0.9")),
                    "ap0" to listOf(ip("192.168.43.1"))
                )
            )
        )
        assertEquals(
            "10.0.0.23",
            LocalLanWebServer.selectLanIpv4(listOf("wlan0" to listOf(ip("fe80::1"), ip("10.0.0.23"))))
        )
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

    /** Runs tasks on a real pool while open; while closed, tasks wait in a queue (handlers "in dispatch"). */
    private class GatedExecutor : Executor {
        private val pool = Executors.newCachedThreadPool()
        private val queued = ConcurrentLinkedQueue<Runnable>()

        @Volatile
        var open = true

        override fun execute(command: Runnable) {
            if (open) pool.execute(command) else queued.add(command)
        }

        fun release() {
            open = true
            while (true) pool.execute(queued.poll() ?: break)
        }

        val pending: Int get() = queued.size

        fun shutdown() = pool.shutdownNow()
    }

    @Test
    fun `stop while handlers wait for dispatch releases every socket and permit`() {
        val gate = GatedExecutor()
        try {
            val s = startServer(LanHttpLimits(maxConcurrentConnections = 3), dispatcher = gate.asCoroutineDispatcher())
            gate.open = false // the accept loop is already running; new handlers queue up
            val held = List(3) { Socket("127.0.0.1", port) }
            try {
                awaitTrue { s.activeConnectionCount == 3 && gate.pending == 3 }
                s.stop()
                held.forEach { assertTrue("stop() must close a socket whose handler never ran", closedByHost(it)) }
                gate.release()
                awaitTrue { s.activeConnectionCount == 0 }
            } finally {
                held.forEach { it.close() }
            }

            // All three permits came back: a full set of connections is served again after restart.
            s.start().getOrThrow()
            port = s.activePort!!
            val again = List(3) { Socket("127.0.0.1", port) }
            try {
                awaitTrue { s.activeConnectionCount == 3 }
            } finally {
                again.forEach { it.close() }
            }
            awaitTrue { s.activeConnectionCount == 0 }
            assertHealthy()
        } finally {
            server?.stop()
            gate.shutdown()
        }
    }

    @Test
    fun `repeated busy connections are rejected with bounded work`() {
        val s = startServer(LanHttpLimits(maxConcurrentConnections = 1))
        val held = Socket("127.0.0.1", port)
        val peak = AtomicInteger(0)
        val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
        val sampler = Thread {
            while (sampling.get()) {
                peak.accumulateAndGet(s.rejectingConnectionCount, ::maxOf)
                Thread.sleep(1)
            }
        }.apply { start() }
        val burst = mutableListOf<Socket>()
        try {
            awaitTrue { s.activeConnectionCount == 1 }
            // Silent clients that never read hold a rejection open until its drain timeout.
            repeat(60) { burst += Socket("127.0.0.1", port) }
            Thread.sleep(100)
            assertTrue("peak ${peak.get()}", peak.get() <= LocalLanWebServer.MAX_PARALLEL_REJECTIONS)
            awaitTrue { s.rejectingConnectionCount == 0 }
            burst.forEach { assertTrue(closedByHost(it)) }
        } finally {
            sampling.set(false)
            sampler.join()
            burst.forEach { it.close() }
            held.close()
        }
        assertTrue("peak ${peak.get()}", peak.get() <= LocalLanWebServer.MAX_PARALLEL_REJECTIONS)
        awaitTrue { s.activeConnectionCount == 0 }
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
        val leaves: MutableList<String> = Collections.synchronizedList(mutableListOf())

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

        fun setStatus(status: RoomStatus) = synchronized(lock) {
            room = room.copy(status = status, currentQuestionIndex = 0)
        }

        fun uidForToken(token: String): String? = synchronized(lock) { tokens[token] }

        fun currentQuoteId(): String = synchronized(lock) { room.questionIds.first() }

        override suspend fun buildStateSnapshot(requestedCode: String?, requesterToken: String?): LanStateOutcome {
            if (failState) error("boom")
            return synchronized(lock) {
                val uid = requesterToken?.let { tokens[it] }
                if (requesterToken != null && uid == null) return@synchronized LanStateOutcome.SessionExpired()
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

        override suspend fun onRemotePlayerLeave(roomCode: String, token: String) {
            leaves += token
        }
    }
}
