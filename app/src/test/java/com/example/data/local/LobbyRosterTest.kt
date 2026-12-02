package com.example.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LobbyRosterTest {

    private val lobby = LocalRoomState(code = "ABC123", hostUid = "host", hostName = "Host")

    private fun roster(size: Int) = List(size) { LocalPlayer(uid = "p$it", displayName = "P$it") }

    @Test
    fun `admits a player below the cap`() {
        val result = LobbyRoster.admit(lobby, "abc123", roster(3), LocalPlayer("new", "New"))
        assertEquals(4, result.getOrThrow().size)
    }

    @Test
    fun `refuses the player after the cap`() {
        val full = roster(MAX_ROOM_PLAYERS)
        val result = LobbyRoster.admit(lobby, "ABC123", full, LocalPlayer("new", "New"))
        assertEquals("This room is full.", result.exceptionOrNull()?.message)
        val almost = roster(MAX_ROOM_PLAYERS - 1)
        assertEquals(MAX_ROOM_PLAYERS, LobbyRoster.admit(lobby, "ABC123", almost, LocalPlayer("new", "New")).getOrThrow().size)
    }

    @Test
    fun `re-admitting the same uid replaces it even when full`() {
        val full = roster(MAX_ROOM_PLAYERS)
        val result = LobbyRoster.admit(lobby, "ABC123", full, LocalPlayer("p0", "Renamed"))
        val players = result.getOrThrow()
        assertEquals(MAX_ROOM_PLAYERS, players.size)
        assertTrue(players.any { it.uid == "p0" && it.displayName == "Renamed" })
    }

    @Test
    fun `existing uid can resume mid-match preserving score and streak`() {
        val started = lobby.copy(status = RoomStatus.QUESTION)
        val existing = listOf(
            LocalPlayer(uid = "p1", displayName = "Lina", score = 1450, streak = 3, connected = false)
        )
        val result = LobbyRoster.admit(started, "ABC123", existing, LocalPlayer("p1", "ChangedName"))
        val resumed = result.getOrThrow().single()
        assertEquals("Lina", resumed.displayName)
        assertEquals(1450, resumed.score)
        assertEquals(3, resumed.streak)
        assertTrue(resumed.connected)
    }

    @Test
    fun `refuses closed, foreign, and fresh joins in started rooms`() {
        val joining = LocalPlayer("new", "New")
        assertTrue(LobbyRoster.admit(null, "ABC123", emptyList(), joining).isFailure)
        assertTrue(LobbyRoster.admit(lobby, "ZZZ999", emptyList(), joining).isFailure)
        val started = lobby.copy(status = RoomStatus.QUESTION)
        assertTrue(LobbyRoster.admit(started, "ABC123", emptyList(), joining).isFailure)
    }

    @Test
    fun `host kick removes guest in lobby but refuses host self-kick and mid-match kick`() {
        val players = listOf(
            LocalPlayer(uid = "host", displayName = "Host"),
            LocalPlayer(uid = "guest1", displayName = "Guest")
        )
        val afterKick = LobbyRoster.kick(lobby, players, "guest1").getOrThrow()
        assertEquals(listOf("host"), afterKick.map { it.uid })

        assertTrue(LobbyRoster.kick(lobby, players, "host").isFailure)
        assertTrue(LobbyRoster.kick(lobby.copy(status = RoomStatus.QUESTION), players, "guest1").isFailure)
    }
}
