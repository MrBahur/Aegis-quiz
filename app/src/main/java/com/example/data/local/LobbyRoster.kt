package com.example.data.local

/** Most players in one room, the host included when they play. Matches the web edition. */
const val MAX_ROOM_PLAYERS = 40

object LobbyRoster {

    /**
     * Returns the roster with [joining] admitted, or a failure whose message is shown to the
     * joining client. Re-admitting an existing uid replaces that player and never counts twice.
     */
    fun admit(
        room: LocalRoomState?,
        roomCode: String,
        players: List<LocalPlayer>,
        joining: LocalPlayer,
        maxPlayers: Int = MAX_ROOM_PLAYERS
    ): Result<List<LocalPlayer>> {
        if (room == null) return Result.failure(IllegalStateException("Room is no longer active."))
        if (!room.code.equals(roomCode, ignoreCase = true)) {
            return Result.failure(IllegalStateException("Room $roomCode not found on this Host."))
        }
        if (room.status != RoomStatus.LOBBY) {
            return Result.failure(IllegalStateException("Match has already started."))
        }
        val others = players.filterNot { it.uid == joining.uid }
        if (others.size >= maxPlayers) {
            return Result.failure(IllegalStateException("This room is full."))
        }
        return Result.success(others + joining)
    }
}
