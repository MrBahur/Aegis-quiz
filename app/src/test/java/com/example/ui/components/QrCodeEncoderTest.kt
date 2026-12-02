package com.example.ui.components

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The in-app encoder must produce exactly what ZXing's reference encoder produces for the same
 * byte-mode payload at level M: same version, same data/EC layout, same format bits and the same mask.
 */
class QrCodeEncoderTest {

    private fun assertSameAsZxing(text: String) {
        val ours = QrCodeEncoder.encode(text) ?: error("no matrix for ${text.length} bytes")
        val ref = Encoder.encode(text, ErrorCorrectionLevel.M)
        val m = ref.matrix
        assertEquals("version for ${text.length} bytes", m.width, ours.size)
        val diffs = (0 until ours.size * ours.size).count { i ->
            val r = i / ours.size
            val c = i % ours.size
            (m.get(c, r).toInt() == 1) != ours.isDark(r, c)
        }
        assertEquals("modules differing from ZXing (mask ${ref.maskPattern}) for ${text.length} bytes: $text", 0, diffs)
    }

    @Test
    fun `matches the reference encoder for every supported length`() {
        val random = kotlin.random.Random(11)
        // Lowercase letters keep ZXing in byte mode, like every invite URL.
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789:/.?="
        for (len in 2..213) {
            repeat(3) {
                val text = "h" + String(CharArray(len - 1) { alphabet[random.nextInt(alphabet.length)] })
                assertSameAsZxing(text)
            }
        }
    }

    @Test
    fun `matches the reference encoder for hotspot invite urls`() {
        for (port in 8080..8090) {
            assertSameAsZxing("http://192.168.43.1:$port/?code=K7M9P2")
            assertSameAsZxing("http://255.255.255.255:$port/?code=ZZZZZZ")
        }
    }
}
