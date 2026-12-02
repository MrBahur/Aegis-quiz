package com.example.data.local

import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaHero
import com.example.data.dota.HeroAttribute
import com.example.data.dota.ResolvedQuestion

const val MAX_ROOM_PLAYERS = 40
const val MAX_ROOM_ROUNDS = 20
const val STALE_PLAYER_MS = 12_000L

enum class RoomStatus {
    LOBBY,
    GET_READY,
    QUESTION,
    REVEAL,
    LEADERBOARD,
    FINISHED;

    companion object {
        fun fromWire(value: String?): RoomStatus =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: LOBBY

        fun fromWireStrict(value: String?): RoomStatus? =
            entries.firstOrNull { it.name == value }
    }
}

enum class ClientType {
    HOST,
    APP,
    WEB;

    companion object {
        fun fromWire(value: String?): ClientType =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: APP
    }
}

/**
 * Centralized phase timing durations in milliseconds.
 * A duration of 0L disables auto-advance for that phase (manual host advance only).
 */
data class PhaseTimingConfig(
    val getReadyMs: Long = 3_000L,
    val revealMs: Long = 6_000L,
    val soloRevealMs: Long = 4_000L,
    val leaderboardMs: Long = 5_000L,
    val soloLeaderboardMs: Long = 3_000L,
    val fastRevealMs: Long = 650L
) {
    fun revealDuration(isSolo: Boolean): Long = if (isSolo) soloRevealMs else revealMs
    fun leaderboardDuration(isSolo: Boolean): Long = if (isSolo) soloLeaderboardMs else leaderboardMs
}

/**
 * Queued answer recorded on the host during QUESTION and applied once at REVEAL.
 */
data class PendingAnswer(
    val roundIndex: Int,
    val answerIndex: Int,
    val answerMs: Long,
    val isCorrect: Boolean,
    val newStreak: Int,
    val basePoints: Int,
    val speedPoints: Int,
    val streakPoints: Int,
    val totalPoints: Int
)

/**
 * Display model for a round's question.
 * [correctIndex] and [correctHero] are null until REVEAL so unrevealed client state
 * never fabricates a placeholder answer index.
 */
data class DisplayQuestion(
    val id: String,
    val quote: String,
    val choices: List<DotaHero>,
    val correctIndex: Int? = null,
    val correctHero: DotaHero? = null
)

fun ResolvedQuestion.toDisplayQuestion(revealAnswer: Boolean): DisplayQuestion = DisplayQuestion(
    id = quoteId,
    quote = quote,
    choices = choices,
    correctIndex = if (revealAnswer) correctIndex else null,
    correctHero = if (revealAnswer) correctHero else null
)

data class LocalRoomState(
    val code: String = "",
    val hostUid: String = "",
    val hostName: String = "Host",
    val hostParticipating: Boolean = true,
    val isSolo: Boolean = false,
    val status: RoomStatus = RoomStatus.LOBBY,
    val roundCount: Int = 10,
    val timeLimitSec: Int = 15,
    val attributeFilter: AttributeFilter = AttributeFilter.ALL,
    val currentQuestionIndex: Int = 0,
    val matchSeed: Long = 0L,
    val matchGeneration: Int = 1,
    val questionIds: List<String> = emptyList(),
    val phaseMs: Long = 0L,
    val answeredCount: Int = 0,
    val activeCount: Int = 0,
    val voteCounts: List<Int> = listOf(0, 0, 0, 0)
)

data class LocalPlayer(
    val uid: String = "",
    val displayName: String = "Arena Hero",
    val avatar: HeroAttribute = HeroAttribute.STRENGTH,
    val clientType: ClientType = ClientType.APP,
    val score: Int = 0,
    val streak: Int = 0,
    val bestStreak: Int = 0,
    val correctCount: Int = 0,
    val answered: Boolean = false,
    val connected: Boolean = true,
    val lastRoundIndex: Int = -1,
    val lastAnswerIndex: Int = -1,
    val lastAnswerCorrect: Boolean = false,
    val lastRoundPoints: Int = 0,
    val lastAnswerMs: Long = -1L,
    val lastStreakBroken: Boolean = false,
    val lastBasePoints: Int = 0,
    val lastSpeedPoints: Int = 0,
    val lastStreakPoints: Int = 0
)

data class DiscoveredLanRoom(
    val serviceName: String,
    val roomCode: String,
    val hostName: String,
    val hostAddress: String,
    val port: Int
) {
    val baseUrl: String get() = "http://$hostAddress:$port"
    val joinUrl: String get() = "$baseUrl/?code=$roomCode"
}

data class RoomProbeInfo(
    val code: String,
    val status: String,
    val playerCount: Int,
    val maxPlayers: Int,
    val hostName: String
) {
    val isLobby: Boolean get() = status == "LOBBY"
    val isFull: Boolean get() = playerCount >= maxPlayers
}

sealed class RoomSessionConfig {
    data class HostSession(
        val hostName: String,
        val hostAvatar: HeroAttribute,
        val roundCount: Int,
        val timeLimitSec: Int,
        val attributeFilter: AttributeFilter,
        val hostParticipating: Boolean
    ) : RoomSessionConfig()

    data class JoinSession(
        val serverBaseUrl: String,
        val roomCode: String?,
        val playerName: String,
        val playerAvatar: HeroAttribute
    ) : RoomSessionConfig()

    data class SoloSession(
        val playerName: String,
        val playerAvatar: HeroAttribute,
        val roundCount: Int,
        val timeLimitSec: Int,
        val attributeFilter: AttributeFilter
    ) : RoomSessionConfig()
}

object PlayerRanking {
    /**
     * Deterministic leaderboard sort shared across Reveal, Standings, and Podium:
     * score DESC, correctCount DESC, displayName ASC (case-insensitive), uid ASC.
     */
    fun sortPlayers(players: List<LocalPlayer>): List<LocalPlayer> =
        players.sortedWith(
            compareByDescending<LocalPlayer> { it.score }
                .thenByDescending { it.correctCount }
                .thenBy { it.displayName.lowercase() }
                .thenBy { it.uid }
        )

    /**
     * Computes 1-based ranks prior to the latest round using score minus lastRoundPoints,
     * keeping tie order consistent with the current sorted player order.
     */
    fun previousRanks(sortedPlayers: List<LocalPlayer>): Map<String, Int> {
        val beforeOrder = sortedPlayers.mapIndexed { idx, player ->
            Triple(player.uid, (player.score - player.lastRoundPoints).coerceAtLeast(0), idx)
        }.sortedWith(
            compareByDescending<Triple<String, Int, Int>> { it.second }
                .thenBy { it.third }
        )
        return buildMap(beforeOrder.size) {
            beforeOrder.forEachIndexed { idx, entry ->
                put(entry.first, idx + 1)
            }
        }
    }
}
