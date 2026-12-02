package com.example.web

import java.io.EOFException
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Bounds for the Host's embedded HTTP listener. The defaults leave plenty of room for the
 * bundled browser client and [LocalLanClient], whose requests are a few hundred bytes.
 */
data class LanHttpLimits(
    /** Longest accepted request line (`GET /api/state?... HTTP/1.1`), in bytes. Longer → 414. */
    val maxRequestLineBytes: Int = 2 * 1024,
    /** Longest accepted single header line, in bytes. Longer → 431. */
    val maxHeaderLineBytes: Int = 4 * 1024,
    /** Most header lines accepted per request. More → 431. */
    val maxHeaderCount: Int = 64,
    /** Total header bytes accepted per request. More → 431. */
    val maxHeaderBytes: Int = 16 * 1024,
    /** Largest accepted `Content-Length`. Larger → 413. */
    val maxBodyBytes: Int = 16 * 1024,
    /** Longest silence while reading a request before the Host answers 408. */
    val idleReadTimeoutMs: Int = 5_000,
    /** Absolute lifetime of one connection, from accept to close, including the response. */
    val requestDeadlineMs: Long = 15_000,
    /** Sockets served at once. Extra connections get an immediate 503 and are closed. */
    val maxConcurrentConnections: Int = 64
)

internal class LanHttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val body: String,
    val headers: Map<String, String> = emptyMap()
)

/** A request the Host refuses with [status] before routing it. */
internal class LanHttpException(val status: Int, message: String) : Exception(message)

internal object LanHttpRequestReader {

    /**
     * Reads one HTTP/1.x request from [input] within [limits].
     *
     * Returns `null` when the peer closed the connection before sending anything.
     * Throws [LanHttpException] for a malformed or oversized request and [EOFException]
     * when the peer disconnects part way through one.
     */
    fun read(input: InputStream, limits: LanHttpLimits): LanHttpRequest? {
        val requestLine = readLine(
            input,
            maxBytes = limits.maxRequestLineBytes,
            overflowStatus = 414,
            overflowMessage = "Request line too long."
        ) ?: return null

        val parts = requestLine.split(' ')
        if (parts.size != 3) throw LanHttpException(400, "Malformed request line.")
        val (rawMethod, target, version) = parts
        if (rawMethod.isEmpty() || !rawMethod.all { it in 'A'..'Z' || it in 'a'..'z' }) {
            throw LanHttpException(400, "Malformed request method.")
        }
        if (!target.startsWith("/")) throw LanHttpException(400, "Malformed request target.")
        if (!version.startsWith("HTTP/1.")) throw LanHttpException(400, "Unsupported HTTP version.")

        var headerCount = 0
        var headerBytes = 0
        var contentLength: Int? = null
        val headers = linkedMapOf<String, String>()
        while (true) {
            val header = readLine(
                input,
                maxBytes = limits.maxHeaderLineBytes,
                overflowStatus = 431,
                overflowMessage = "Request header too long."
            ) ?: throw EOFException("Connection closed inside the request headers.")
            if (header.isEmpty()) break

            headerCount++
            headerBytes += header.length
            if (headerCount > limits.maxHeaderCount || headerBytes > limits.maxHeaderBytes) {
                throw LanHttpException(431, "Too many request headers.")
            }

            val colon = header.indexOf(':')
            if (colon <= 0) throw LanHttpException(400, "Malformed request header.")
            val name = header.substring(0, colon).trim()
            val value = header.substring(colon + 1).trim()
            headers[name.lowercase()] = value
            when {
                name.equals("Content-Length", ignoreCase = true) -> {
                    val parsed = value.takeIf { it.isNotEmpty() && it.length <= 10 && it.all { c -> c in '0'..'9' } }
                        ?.toLongOrNull()
                        ?: throw LanHttpException(400, "Invalid Content-Length.")
                    if (parsed > limits.maxBodyBytes) throw LanHttpException(413, "Request body too large.")
                    if (contentLength != null && contentLength != parsed.toInt()) {
                        throw LanHttpException(400, "Conflicting Content-Length headers.")
                    }
                    contentLength = parsed.toInt()
                }

                name.equals("Transfer-Encoding", ignoreCase = true) ->
                    throw LanHttpException(411, "Send the request body with a Content-Length.")
            }
        }

        val body = readBody(input, contentLength ?: 0)
        return LanHttpRequest(
            method = rawMethod.uppercase(),
            path = target.substringBefore('?'),
            query = parseQuery(target.substringAfter('?', "")),
            body = body,
            headers = headers
        )
    }

    /**
     * Reads one CRLF- or LF-terminated line as ISO-8859-1, without its terminator.
     * Returns `null` on EOF before any byte; throws [EOFException] on EOF mid-line.
     */
    private fun readLine(
        input: InputStream,
        maxBytes: Int,
        overflowStatus: Int,
        overflowMessage: String
    ): String? {
        val sb = StringBuilder()
        var sawAnyByte = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                if (!sawAnyByte) return null
                throw EOFException("Connection closed mid-line.")
            }
            sawAnyByte = true
            if (b == '\n'.code) break
            if (b == '\r'.code) continue
            if (sb.length >= maxBytes) throw LanHttpException(overflowStatus, overflowMessage)
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readBody(input: InputStream, length: Int): String {
        if (length == 0) return ""
        val buf = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buf, read, length - read)
            if (n < 0) throw EOFException("Connection closed inside the request body.")
            read += n
        }
        return String(buf, StandardCharsets.UTF_8)
    }

    fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return try {
            query.split('&').mapNotNull { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) {
                    null
                } else {
                    URLDecoder.decode(pair.substring(0, eq), "UTF-8") to
                        URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                }
            }.toMap()
        } catch (_: IllegalArgumentException) {
            throw LanHttpException(400, "Malformed query string.")
        }
    }
}
