package com.example.web

import com.example.data.local.RoomStatus
import com.example.ui.components.QrCodeEncoder
import com.example.data.local.PlayerRanking
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LanProtocolValidatorTest {

    private fun baseStateJson(status: String = "QUESTION"): JSONObject = JSONObject().apply {
        put("ok", true)
        put("code", "K7M9P2")
        put("hostUid", "host_1")
        put("hostName", "Host\u202EEvil")
        put("status", status)
        put("roundCount", 5)
        put("timeLimitSec", 15)
        put("currentQuestionIndex", 0)
        put("remainingMs", 12_000)
        put("players", JSONArray().apply {
            put(JSONObject().apply {
                put("uid", "app_me")
                put("displayName", "Lina\u0007")
                put("score", 500)
                put("answered", true)
                put("lastAnswerIndex", 2)
                put("lastAnswerCorrect", true)
                put("lastRoundPoints", 900)
            })
            put(JSONObject().apply {
                put("uid", "app_other")
                put("displayName", "Axe")
                put("score", 400)
                put("answered", true)
                put("lastAnswerIndex", 1)
                put("lastAnswerCorrect", true)
                put("lastRoundPoints", 850)
            })
        })
        put("voteCounts", JSONArray(listOf(0, 1, 1, 0)))
        put("question", JSONObject().apply {
            put("quote", "Axe brings the axe!")
            put("choices", JSONArray(listOf("Axe", "Lina", "Pudge", "Invoker")))
            // Older host omits choiceIds and phaseMs
            if (status == "REVEAL") {
                put("correctIndex", 0)
            }
        })
    }

    @Test
    fun `soundOn defaults to on for older hosts and must be a strict boolean`() {
        assertEquals(true, LanProtocolValidator.sanitizeSnapshot(baseStateJson("LOBBY"), "app_me")!!.room.soundOn)
        val silent = baseStateJson("LOBBY").apply { put("soundOn", false) }
        assertEquals(false, LanProtocolValidator.sanitizeSnapshot(silent, "app_me")!!.room.soundOn)
        val bad = baseStateJson("LOBBY").apply { put("soundOn", "false") }
        assertNull(LanProtocolValidator.sanitizeSnapshot(bad, "app_me"))
    }

    @Test
    fun `sanitizes question snapshot, strips bidi and hides leaked answers`() {
        val raw = baseStateJson("QUESTION").apply {
            getJSONObject("question").put("correctIndex", 0) // Simulate older/leaky host
        }
        val snap = LanProtocolValidator.sanitizeSnapshot(raw, requesterUid = "app_me")
        assertNotNull(snap)
        snap!!
        assertEquals(RoomStatus.QUESTION, snap.room.status)
        assertEquals("HostEvil", snap.room.hostName)
        assertEquals(0L, snap.room.phaseMs) // Backward-compatible missing phaseMs
        assertNull(snap.question?.correctIndex)
        assertNull(snap.question?.correctHero)
        assertEquals(listOf(0, 0, 0, 0), snap.room.voteCounts)
        // Hero-name fallback works when choiceIds are omitted
        assertEquals("axe", snap.question?.choices?.get(0)?.id)

        val me = snap.players.first { it.uid == "app_me" }
        val other = snap.players.first { it.uid == "app_other" }
        assertEquals("Lina", me.displayName)
        assertEquals(2, me.lastAnswerIndex)
        assertEquals(0, me.lastRoundPoints)
        assertEquals(-1, other.lastAnswerIndex)
        assertEquals(0, other.lastRoundPoints)
    }

    @Test
    fun `rejects reveal snapshot missing correctIndex instead of defaulting to zero`() {
        val raw = baseStateJson("REVEAL")
        raw.getJSONObject("question").remove("correctIndex")
        assertNull(LanProtocolValidator.sanitizeSnapshot(raw, requesterUid = "app_me"))
    }

    @Test
    fun `rejects out-of-bounds player count and round count`() {
        val tooManyRounds = baseStateJson("LOBBY").apply { put("roundCount", 25) }
        assertNull(LanProtocolValidator.sanitizeSnapshot(tooManyRounds, null))

        val tooManyPlayers = baseStateJson("LOBBY").apply {
            val arr = JSONArray()
            repeat(41) { i ->
                arr.put(JSONObject().apply {
                    put("uid", "p_$i")
                    put("displayName", "Hero $i")
                })
            }
            put("players", arr)
        }
        assertNull(LanProtocolValidator.sanitizeSnapshot(tooManyPlayers, null))
    }

    @Test
    fun `icon url validator only accepts strict host-local minimap icon paths`() {
        assertEquals("/hero-minimap-icons/anti_mage.png", LanProtocolValidator.sanitizeIconUrl("/hero-minimap-icons/anti_mage.png"))
        assertNull(LanProtocolValidator.sanitizeIconUrl("https://evil.example/a.png"))
        assertNull(LanProtocolValidator.sanitizeIconUrl("/hero-minimap-icons/../secret.png"))
        assertNull(LanProtocolValidator.sanitizeIconUrl("javascript:alert(1)"))
    }

    @Test
    fun `parses full lan join urls and plain ip ports`() {
        val full = LanProtocolValidator.parseLanAddress("http://192.168.1.42:8080/?code=k7m9p2")
        assertNotNull(full)
        assertEquals("http://192.168.1.42:8080", full!!.baseUrl)
        assertEquals("K7M9P2", full.roomCode)

        val plain = LanProtocolValidator.parseLanAddress("10.0.0.5:8081")
        assertNotNull(plain)
        assertEquals("http://10.0.0.5:8081", plain!!.baseUrl)
        assertNull(plain.roomCode)
    }

    @Test
    fun `qr encoder generates valid matrix with finder patterns for lan url`() {
        val matrix = QrCodeEncoder.encode("http://192.168.1.42:8080/?code=K7M9P2")
        assertNotNull(matrix)
        matrix!!
        assertTrue(matrix.size >= 21)
        // Top-left finder pattern center (3,3) and border (0,0) must be dark
        assertTrue(matrix.isDark(0, 0))
        assertTrue(matrix.isDark(3, 3))
        assertTrue(matrix.isDark(0, matrix.size - 1))
        assertTrue(matrix.isDark(matrix.size - 1, 0))
    }

    /** Renders the matrix with a quiet zone at [scale] pixels per module and decodes it with ZXing. */
    private fun decodeQr(text: String, scale: Int, pure: Boolean): String? {
        val matrix = QrCodeEncoder.encode(text)!!
        val quiet = QrCodeEncoder.QUIET_ZONE_MODULES
        val side = (matrix.size + quiet * 2) * scale
        val pixels = ByteArray(side * side) { 0xFF.toByte() }
        for (r in 0 until matrix.size) for (c in 0 until matrix.size) {
            if (!matrix.isDark(r, c)) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                pixels[((r + quiet) * scale + dy) * side + (c + quiet) * scale + dx] = 0
            }
        }
        val source = object : LuminanceSource(side, side) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray =
                (row?.takeIf { it.size >= side } ?: ByteArray(side)).also { System.arraycopy(pixels, y * side, it, 0, side) }
            override fun getMatrix(): ByteArray = pixels
        }
        val hints = if (pure) mapOf(DecodeHintType.PURE_BARCODE to true) else mapOf(DecodeHintType.TRY_HARDER to true)
        return runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), hints).text }.getOrNull()
    }

    /** The symbol must be located by ZXing's camera-style detector and decode to [text]. */
    private fun scan(text: String): String =
        (3..8).firstNotNullOfOrNull { decodeQr(text, it, pure = false) } ?: "not locatable"

    @Test
    fun `qr codes decode back to the exact invite url`() {
        // 192.168.43.1 is the usual Android hotspot address; it was unscannable before the mask fix.
        val fixed = listOf(
            "http://192.168.43.1:8080/?code=K7M9P2",
            "http://10.0.0.23:8090/?code=ZZ9ZZ9",
            "http://172.20.10.1:8085/?code=ABC123"
        )
        val random = kotlin.random.Random(7)
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val swept = List(300) {
            val ip = when (it % 3) {
                0 -> "192.168.${random.nextInt(256)}.${random.nextInt(1, 255)}"
                1 -> "10.${random.nextInt(256)}.${random.nextInt(256)}.${random.nextInt(1, 255)}"
                else -> "172.${random.nextInt(16, 32)}.${random.nextInt(256)}.${random.nextInt(1, 255)}"
            }
            val code = String(CharArray(6) { alphabet[random.nextInt(alphabet.length)] })
            "http://$ip:${8080 + random.nextInt(11)}/?code=$code"
        }
        // Locating a symbol in a perfect synthetic image is a ZXing detector heuristic that also misses a
        // few of ZXing's own symbols, so the sweep checks the payload with the pure decoder and
        // QrCodeEncoderTest checks the matrix is identical to ZXing's encoder output.
        for (url in fixed) assertEquals(url, scan(url))
        for (url in fixed + swept) assertEquals(url, decodeQr(url, scale = 4, pure = true))
    }

    private fun reply(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

    @Test
    fun `join replies are validated against the requested room`() {
        val good = reply(
            "ok" to true, "playerId" to "app_1234", "token" to "tok_abcdefgh1234",
            "roomCode" to "K7M9P2", "matchGeneration" to 1
        )
        val parsed = LocalLanClient.parseJoinResponse(good, "K7M9P2")!!
        assertEquals("app_1234", parsed.playerId)
        assertEquals("tok_abcdefgh1234", parsed.token)
        assertNull(LocalLanClient.parseJoinResponse(JSONObject(good.toString()).put("roomCode", "OTHER1"), "K7M9P2"))
        assertNull(LocalLanClient.parseJoinResponse(JSONObject(good.toString()).put("token", "short"), "K7M9P2"))
        assertNull(LocalLanClient.parseJoinResponse(JSONObject(good.toString()).put("playerId", "<x>"), "K7M9P2"))
        assertNull(LocalLanClient.parseJoinResponse(JSONObject(good.toString()).put("matchGeneration", "1"), "K7M9P2"))
        // Older hosts sent no separate token; the playerId doubles as the credential.
        val legacy = LocalLanClient.parseJoinResponse(JSONObject(good.toString()).apply { remove("token") }, "K7M9P2")!!
        assertEquals("app_1234", legacy.token)
    }

    @Test
    fun `responses over the size cap are refused`() {
        val cap = LocalLanClient.MAX_RESPONSE_BYTES
        val small = "{\"ok\":true}"
        assertEquals(small, LocalLanClient.readBounded(small.byteInputStream(), small.length.toLong()))
        val over = ByteArray(cap + 1) { 'x'.code.toByte() }
        assertTrue(runCatching { LocalLanClient.readBounded(over.inputStream(), -1L) }.isFailure)
        assertTrue(runCatching { LocalLanClient.readBounded(small.byteInputStream(), cap + 1L) }.isFailure)
    }

    @Test
    fun `snapshot validator is strict about types, ranges and identity`() {
        fun valid(json: JSONObject, code: String? = "K7M9P2") = LanProtocolValidator.sanitizeSnapshot(json, "app_me", code)
        val base = baseStateJson("LOBBY").apply { remove("question") }
        assertNotNull(valid(base))
        assertNull("round == roundCount", valid(JSONObject(base.toString()).put("currentQuestionIndex", 5)))
        assertNull("string boolean", valid(JSONObject(base.toString()).apply {
            getJSONArray("players").getJSONObject(0).put("connected", "false")
        }))
        assertNull("string int", valid(JSONObject(base.toString()).apply {
            getJSONArray("players").getJSONObject(0).put("score", "500")
        }))
        assertNull("foreign room", valid(base, code = "OTHER1"))
        assertNull("bad generation", valid(JSONObject(base.toString()).put("matchGeneration", "2")))
        assertNull("duplicate uid", valid(JSONObject(base.toString()).apply {
            getJSONArray("players").getJSONObject(1).put("uid", "app_me")
        }))
        val question = baseStateJson("QUESTION")
        assertNull("three choices", valid(JSONObject(question.toString()).apply {
            getJSONObject("question").put("choices", JSONArray(listOf("Axe", "Lina", "Pudge")))
        }))
        assertNull("duplicate choices", valid(JSONObject(question.toString()).apply {
            getJSONObject("question").put("choices", JSONArray(listOf("Axe", "Axe", "Pudge", "Invoker")))
        }))
        assertNull("invented hero", valid(JSONObject(question.toString()).apply {
            getJSONObject("question").put("choices", JSONArray(listOf("Axe", "Lina", "Pudge", "Totally Real Hero")))
        }))
    }

    @Test
    fun `older hosts that send avatarKey keep the crest`() {
        val json = baseStateJson("LOBBY").apply {
            remove("question")
            getJSONArray("players").getJSONObject(0).put("avatarKey", "AGILITY")
        }
        val snap = LanProtocolValidator.sanitizeSnapshot(json, "app_me")!!
        assertEquals(com.example.data.dota.HeroAttribute.AGILITY, snap.players.first { it.uid == "app_me" }.avatar)
    }

    @Test
    fun `question snapshots never carry the quote id or another player's pick`() {
        val json = baseStateJson("QUESTION").apply {
            getJSONObject("question").put("id", "axe_3").put("correctIndex", 0)
        }
        val snap = LanProtocolValidator.sanitizeSnapshot(json, "app_me")!!
        assertFalse(snap.question!!.id.contains("axe"))
        assertEquals(-1, snap.players.first { it.uid == "app_other" }.lastAnswerIndex)
        assertEquals(0, snap.players.first { it.uid == "app_other" }.lastRoundPoints)
    }

    @Test
    fun `host ranks drive the podium and a broken rank list falls back to the shared policy`() {
        val fixture = JSONObject(javaClass.classLoader!!.getResource("fixtures/rank-ties.json")!!.readText())
        val expected = fixture.getJSONArray("expectedOrder").let { a -> List(a.length()) { a.getString(it) } }
        val src = fixture.getJSONArray("players")
        val hostOrder = listOf("p1", "a", "p2", "zz", "b1", "b2", "z2")
        fun snapshotWith(rankOf: (String) -> Int) = baseStateJson("FINISHED").apply {
            remove("question")
            put("roundCount", 5)
            put("players", JSONArray().apply {
                for (i in 0 until src.length()) {
                    val p = src.getJSONObject(i)
                    put(JSONObject(p.toString()).put("rank", rankOf(p.getString("uid"))))
                }
            })
        }
        val ranked = LanProtocolValidator.sanitizeSnapshot(snapshotWith { hostOrder.indexOf(it) + 1 }, null)!!
        assertEquals(hostOrder, PlayerRanking.standings(ranked.players).map { it.uid })
        val broken = LanProtocolValidator.sanitizeSnapshot(snapshotWith { 1 }, null)!!
        assertEquals(expected, PlayerRanking.standings(broken.players).map { it.uid })
    }
}
