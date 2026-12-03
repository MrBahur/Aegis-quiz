package com.example.data.local

import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaHero
import com.example.data.dota.HeroAttribute
import com.example.data.dota.ResolvedQuestion
import java.util.Locale

const val MAX_ROOM_PLAYERS = 40
const val MAX_ROOM_ROUNDS = 20
const val STALE_PLAYER_MS = 12_000L

/** Vote counts for the four choices before anything is revealed. */
val NO_VOTES: List<Int> = listOf(0, 0, 0, 0)

enum class RoomStatus {
    LOBBY,
    GET_READY,
    QUESTION,
    REVEAL,
    LEADERBOARD,
    FINISHED;

    /** Phases that show the round's question. */
    val showsQuestion: Boolean get() = this == QUESTION || this == REVEAL

    /** Phases whose state may carry the round's answers and per-player results. */
    val showsResults: Boolean get() = this == REVEAL || this == LEADERBOARD || this == FINISHED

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
    /** False in a silent match: no hero voices on the Host and no streak cues on any device. */
    val soundOn: Boolean = true,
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
    val voteCounts: List<Int> = NO_VOTES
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
    val lastStreakPoints: Int = 0,
    /** 1-based standing published by the host after the first reveal; 0 when not ranked yet. */
    val rank: Int = 0,
    /** Standing before the latest reveal, captured by the host with the same tie policy; 0 if unknown. */
    val prevRank: Int = 0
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
        val hostParticipating: Boolean,
        /** False starts the match with hero voices and announcer cues muted. */
        val soundEnabled: Boolean = true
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
        val attributeFilter: AttributeFilter,
        /** False starts the practice with hero voices and announcer cues muted. */
        val soundEnabled: Boolean = true
    ) : RoomSessionConfig()
}

object PlayerRanking {
    /**
     * The single tie policy shared by the host, native clients and the bundled browser page:
     * score DESC, correctCount DESC, lowercased displayName by UTF-16 code unit (no locale collation),
     * then uid by code unit. The host publishes the resulting order with `rank`/`prevRank`, so clients
     * only use this as a fallback for older hosts.
     */
    val comparator: Comparator<LocalPlayer> =
        compareByDescending<LocalPlayer> { it.score }
            .thenByDescending { it.correctCount }
            .thenBy { it.displayName.lowercase(Locale.ROOT) }
            .thenBy { it.uid }

    fun sortPlayers(players: List<LocalPlayer>): List<LocalPlayer> = players.sortedWith(comparator)

    /** 1-based positions of [players] under [comparator]. */
    fun ranksOf(players: List<LocalPlayer>): Map<String, Int> =
        sortPlayers(players).mapIndexed { idx, p -> p.uid to idx + 1 }.toMap()

    /**
     * Sorts [players] and stamps `rank`, plus `prevRank` from [previous] (ranks captured before the
     * round was applied). Players missing from [previous] keep their new rank as the previous one.
     */
    fun rankPlayers(players: List<LocalPlayer>, previous: Map<String, Int>?): List<LocalPlayer> =
        sortPlayers(players).mapIndexed { idx, p ->
            val rank = idx + 1
            p.copy(rank = rank, prevRank = previous?.get(p.uid) ?: rank)
        }

    /** Display order: the host's published ranks when every player has one, else [comparator]. */
    fun standings(players: List<LocalPlayer>): List<LocalPlayer> =
        if (players.isNotEmpty() && players.all { it.rank > 0 }) {
            players.sortedBy { it.rank }
        } else {
            sortPlayers(players)
        }

    /**
     * Rank movement per uid for the latest round (positive = moved up). Uses the host's `prevRank`
     * when present; for older hosts without ranks it falls back to score minus the points just earned.
     */
    fun moves(players: List<LocalPlayer>): Map<String, Int> {
        val ordered = standings(players)
        if (ordered.isNotEmpty() && ordered.all { it.rank > 0 && it.prevRank > 0 }) {
            return ordered.associate { it.uid to (it.prevRank - it.rank) }
        }
        val before = ranksOf(
            ordered.map { it.copy(score = (it.score - it.lastRoundPoints).coerceAtLeast(0), correctCount = it.correctCount - if (it.lastAnswerCorrect) 1 else 0) }
        )
        return ordered.mapIndexed { idx, p -> p.uid to ((before[p.uid] ?: (idx + 1)) - (idx + 1)) }.toMap()
    }
}
