package com.example.data.local

import com.example.data.dota.AttributeFilter
import com.example.data.dota.HeroAttribute
import com.example.data.dota.ResolvedQuestion

enum class RoomStatus {
    LOBBY,
    GET_READY,
    QUESTION,
    REVEAL,
    LEADERBOARD,
    FINISHED;

    companion object {
        fun fromRaw(raw: String): RoomStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOBBY
    }
}

enum class ClientType {
    ANDROID,
    WEB;

    companion object {
        fun fromRaw(raw: String): ClientType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ANDROID
    }
}

data class LocalPlayer(
    val uid: String,
    val displayName: String,
    val avatar: HeroAttribute = HeroAttribute.STRENGTH,
    val clientType: ClientType = ClientType.ANDROID,
    val score: Int = 0,
    val streak: Int = 0,
    val bestStreak: Int = 0,
    val correctCount: Int = 0,
    val lastRoundIndex: Int = -1,
    val lastAnswerIndex: Int = -1,
    val lastAnswerCorrect: Boolean = false,
    val lastRoundPoints: Int = 0
)

data class LocalRoomState(
    val code: String,
    val hostUid: String,
    val hostName: String,
    val status: RoomStatus = RoomStatus.LOBBY,
    val roundCount: Int = 10,
    val timeLimitSec: Int = 15,
    val attributeFilter: AttributeFilter = AttributeFilter.ALL,
    val hostParticipating: Boolean = true,
    val matchSeed: Long = 0L,
    val questionIds: List<String> = emptyList(),
    val currentQuestionIndex: Int = 0,
    val phaseStartedAtMs: Long = 0L
)

data class DiscoveredLanRoom(
    val serviceName: String,
    val roomCode: String,
    val hostName: String,
    val hostAddress: String,
    val port: Int
) {
    val baseUrl: String get() = "http://$hostAddress:$port"
}

sealed interface RoomSessionConfig {
    data class HostSession(
        val hostName: String,
        val hostAvatar: HeroAttribute,
        val roundCount: Int,
        val timeLimitSec: Int,
        val attributeFilter: AttributeFilter,
        val hostParticipating: Boolean
    ) : RoomSessionConfig

    data class JoinSession(
        val serverBaseUrl: String,
        val roomCode: String?,
        val playerName: String,
        val playerAvatar: HeroAttribute
    ) : RoomSessionConfig
}

data class RemoteLanSnapshot(
    val room: LocalRoomState,
    val players: List<LocalPlayer>,
    val remainingMs: Long,
    val question: ResolvedQuestion?
)
