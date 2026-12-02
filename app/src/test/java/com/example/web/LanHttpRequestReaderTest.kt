package com.example.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException

class LanHttpRequestReaderTest {

    private val limits = LanHttpLimits()

    private fun read(raw: String, limits: LanHttpLimits = this.limits): LanHttpRequest? =
        LanHttpRequestReader.read(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)), limits)

    private fun assertRejected(raw: String, status: Int, limits: LanHttpLimits = this.limits) {
        try {
            read(raw, limits)
            fail("Expected HTTP $status")
        } catch (e: LanHttpException) {
            assertEquals(status, e.status)
        }
    }

    @Test
    fun `parses a browser poll`() {
        val request = read(
            "GET /api/state?code=ABC123&playerId=web_1%202 HTTP/1.1\r\n" +
                "Host: 192.168.1.5:8080\r\nAccept: */*\r\nUser-Agent: Mozilla/5.0\r\n\r\n"
        )!!
        assertEquals("GET", request.method)
        assertEquals("/api/state", request.path)
        assertEquals("ABC123", request.query["code"])
        assertEquals("web_1 2", request.query["playerId"])
        assertEquals("", request.body)
    }

    @Test
    fun `parses a JSON post with a UTF-8 body`() {
        val body = """{"displayName":"Crystal Maiden ❄"}"""
        val bytes = body.toByteArray(Charsets.UTF_8).size
        val request = read("POST /api/join HTTP/1.1\r\nContent-Length: $bytes\r\n\r\n$body")!!
        assertEquals("POST", request.method)
        assertEquals(body, request.body)
    }

    @Test
    fun `accepts bare LF line endings`() {
        assertEquals("/", read("GET / HTTP/1.1\nHost: x\n\n")!!.path)
    }

    @Test
    fun `returns null when the peer sends nothing`() {
        assertNull(read(""))
    }

    @Test(expected = EOFException::class)
    fun `interrupted request line is an EOF`() {
        read("GET /api/sta")
    }

    @Test(expected = EOFException::class)
    fun `interrupted headers are an EOF`() {
        read("GET / HTTP/1.1\r\nHost: x\r\n")
    }

    @Test(expected = EOFException::class)
    fun `short body is an EOF`() {
        read("POST /api/join HTTP/1.1\r\nContent-Length: 50\r\n\r\n{}")
    }

    @Test
    fun `rejects malformed request lines`() {
        assertRejected("GARBAGE\r\n\r\n", 400)
        assertRejected("GET /\r\n\r\n", 400)
        assertRejected("GET / HTTP/1.1 extra\r\n\r\n", 400)
        assertRejected("G€T / HTTP/1.1\r\n\r\n", 400)
        assertRejected("GET http://evil/ HTTP/1.1\r\n\r\n", 400)
        assertRejected("GET / SPDY/3\r\n\r\n", 400)
    }

    @Test
    fun `rejects malformed headers`() {
        assertRejected("GET / HTTP/1.1\r\nNoColonHere\r\n\r\n", 400)
        assertRejected("POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n", 400)
        assertRejected("POST / HTTP/1.1\r\nContent-Length: 12abc\r\n\r\n", 400)
        assertRejected("POST / HTTP/1.1\r\nContent-Length: 2\r\nContent-Length: 3\r\n\r\n{}", 400)
    }

    @Test
    fun `rejects a malformed query string instead of throwing`() {
        assertRejected("GET /api/state?code=%zz HTTP/1.1\r\n\r\n", 400)
    }

    @Test
    fun `enforces request line limit`() {
        val ok = "GET /" + "a".repeat(limits.maxRequestLineBytes - 14) + " HTTP/1.1"
        assertEquals(limits.maxRequestLineBytes, ok.length)
        read("$ok\r\n\r\n")
        assertRejected("GET /" + "a".repeat(limits.maxRequestLineBytes) + " HTTP/1.1\r\n\r\n", 414)
    }

    @Test
    fun `enforces header limits`() {
        assertRejected("GET / HTTP/1.1\r\nX: " + "a".repeat(limits.maxHeaderLineBytes) + "\r\n\r\n", 431)
        val many = (0..limits.maxHeaderCount).joinToString("") { "X-$it: 1\r\n" }
        assertRejected("GET / HTTP/1.1\r\n$many\r\n", 431)
        val small = LanHttpLimits(maxHeaderBytes = 100)
        val big = (0 until 5).joinToString("") { "X-$it: " + "b".repeat(30) + "\r\n" }
        assertRejected("GET / HTTP/1.1\r\n$big\r\n", 431, small)
    }

    @Test
    fun `enforces body limit before reading the body`() {
        read("POST / HTTP/1.1\r\nContent-Length: ${limits.maxBodyBytes}\r\n\r\n" + "x".repeat(limits.maxBodyBytes))
        assertRejected("POST / HTTP/1.1\r\nContent-Length: ${limits.maxBodyBytes + 1}\r\n\r\n", 413)
        assertRejected("POST / HTTP/1.1\r\nContent-Length: 99999999999999\r\n\r\n", 400)
    }

    @Test
    fun `rejects chunked bodies`() {
        assertRejected("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n", 411)
    }
}
