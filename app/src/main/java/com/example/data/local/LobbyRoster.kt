package com.example.data.local

/**
 * Pure rules for admitting, re-admitting, and removing players on the Host roster.
 * Callers must hold the Host's room lock when updating the roster.
 */
object LobbyRoster {
    const val ERROR_CLOSED = "Room is no longer active."
    const val ERROR_WRONG_ROOM = "Room code does not match this Host."
    const val ERROR_STARTED = "Match has already started."
    const val ERROR_FULL = "This room is full."
    const val ERROR_NOT_LOBBY_KICK = "Players can only be removed in the lobby."
    const val ERROR_CANNOT_KICK_HOST = "The host cannot be removed."

    /**
     * Admits a new player in LOBBY, or resumes an existing player with the same [LocalPlayer.uid].
     * Re-admitting an existing player succeeds even if the room is at [MAX_ROOM_PLAYERS] or already
     * in progress, preserving their score/streak/round state while marking them connected.
     */
    fun admit(
        room: LocalRoomState?,
        roomCode: String,
        players: List<LocalPlayer>,
        joining: LocalPlayer,
        maxPlayers: Int = MAX_ROOM_PLAYERS
    ): Result<List<LocalPlayer>> {
        if (room == null) return Result.failure(IllegalStateException(ERROR_CLOSED))
        if (roomCode.isNotBlank() && !room.code.equals(roomCode.trim(), ignoreCase = true)) {
            return Result.failure(IllegalStateException(ERROR_WRONG_ROOM))
        }
        val existingIndex = players.indexOfFirst { it.uid == joining.uid }
        if (existingIndex >= 0) {
            val existing = players[existingIndex]
            val resumed = if (room.status == RoomStatus.LOBBY) {
                existing.copy(
                    displayName = joining.displayName,
                    avatar = joining.avatar,
                    clientType = joining.clientType,
                    connected = true
                )
            } else {
                existing.copy(connected = true)
            }
            val updated = players.toMutableList()
            updated[existingIndex] = resumed
            return Result.success(updated)
        }
        if (room.status != RoomStatus.LOBBY) {
            return Result.failure(IllegalStateException(ERROR_STARTED))
        }
        if (players.size >= maxPlayers) {
            return Result.failure(IllegalStateException(ERROR_FULL))
        }
        return Result.success(players + joining.copy(connected = true))
    }

    /**
     * Removes [targetUid] from the lobby roster. Refuses removing the host or removing mid-match.
     */
    fun kick(
        room: LocalRoomState?,
        players: List<LocalPlayer>,
        targetUid: String
    ): Result<List<LocalPlayer>> {
        if (room == null) return Result.failure(IllegalStateException(ERROR_CLOSED))
        if (room.status != RoomStatus.LOBBY) {
            return Result.failure(IllegalStateException(ERROR_NOT_LOBBY_KICK))
        }
        if (targetUid == room.hostUid) {
            return Result.failure(IllegalStateException(ERROR_CANNOT_KICK_HOST))
        }
        val filtered = players.filterNot { it.uid == targetUid }
        return Result.success(filtered)
    }
}
