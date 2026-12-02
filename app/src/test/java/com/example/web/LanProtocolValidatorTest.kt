package com.example.web

import com.example.data.local.RoomStatus
import com.example.ui.components.QrCodeEncoder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
