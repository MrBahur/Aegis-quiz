package com.example.data.local

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Shares `fixtures/rank-ties.json` with the browser page test, so both clients rank ties alike. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayerRankingTest {

    private fun fixture(): Pair<List<LocalPlayer>, List<String>> {
        val json = JSONObject(javaClass.classLoader!!.getResource("fixtures/rank-ties.json")!!.readText())
        val arr = json.getJSONArray("players")
        val players = List(arr.length()) { i ->
            val p = arr.getJSONObject(i)
            LocalPlayer(
                uid = p.getString("uid"),
                displayName = p.getString("displayName"),
                score = p.getInt("score"),
                correctCount = p.getInt("correctCount")
            )
        }
        val order = json.getJSONArray("expectedOrder").let { a -> List(a.length()) { a.getString(it) } }
        return players to order
    }

    @Test
    fun `ties break on correct count, then accented names by code unit, then uid`() {
        val (players, expected) = fixture()
        assertEquals(expected, PlayerRanking.sortPlayers(players).map { it.uid })
        assertEquals(expected, PlayerRanking.sortPlayers(players.reversed()).map { it.uid })
    }

    @Test
    fun `published ranks and movement come from the order before the round`() {
        val (players, expected) = fixture()
        // Before the round "zz" (Zoë) led alone; this round everyone else caught up.
        val before = mapOf("zz" to 1, "a" to 2, "p2" to 3, "p1" to 4, "b1" to 5, "b2" to 6, "z2" to 7)
        val ranked = PlayerRanking.rankPlayers(players, before)
        assertEquals(expected, PlayerRanking.standings(ranked).map { it.uid })
        assertEquals((1..players.size).toList(), PlayerRanking.standings(ranked).map { it.rank })
        val moves = PlayerRanking.moves(ranked)
        assertEquals(1, moves["a"])
        assertEquals(1, moves["p2"])
        assertEquals(-3, moves["zz"])
        assertEquals(0, moves["z2"])
    }
}
