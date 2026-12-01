package com.example.data.firestore

import androidx.annotation.Keep
import com.example.data.dota.AttributeFilter
import com.example.data.dota.HeroAttribute
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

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

@Keep
@IgnoreExtraProperties
data class RoomDoc(
    @DocumentId val id: String = "",
    val code: String = "",
    val hostUid: String = "",
    val hostName: String = "",
    val hostParticipating: Boolean = true,
    val status: String = RoomStatus.LOBBY.name,
    val roundCount: Long = 10L,
    val timeLimitSec: Long = 15L,
    val attributeFilter: String = AttributeFilter.ALL.name,
    val currentQuestionIndex: Long = 0L,
    val questionIds: List<String> = emptyList(),
    val matchSeed: Long = 0L,
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val phaseStartedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedStatus(): RoomStatus = RoomStatus.fromRaw(status)
    fun parsedFilter(): AttributeFilter = AttributeFilter.fromRaw(attributeFilter)
}

@Keep
@IgnoreExtraProperties
data class RoomPlayerDoc(
    @DocumentId val id: String = "",
    val uid: String = "",
    val roomCode: String = "",
    val hostUid: String = "",
    val displayName: String = "",
    val avatarKey: String = HeroAttribute.STRENGTH.name,
    val clientType: String = ClientType.ANDROID.name,
    val score: Long = 0L,
    val streak: Long = 0L,
    val bestStreak: Long = 0L,
    val correctCount: Long = 0L,
    val lastRoundIndex: Long = -1L,
    val lastAnswerIndex: Long = -1L,
    val lastAnswerCorrect: Boolean = false,
    val lastRoundPoints: Long = 0L,
    @ServerTimestamp val joinedAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedAvatar(): HeroAttribute = HeroAttribute.fromRaw(avatarKey)
    fun parsedClientType(): ClientType = ClientType.fromRaw(clientType)
}

@Keep
@IgnoreExtraProperties
data class MatchHistoryDoc(
    @DocumentId val id: String = "",
    val roomCode: String = "",
    val rank: Long = 1L,
    val totalPlayers: Long = 1L,
    val score: Long = 0L,
    val correctCount: Long = 0L,
    val totalRounds: Long = 10L,
    val bestStreak: Long = 0L,
    val attributeFilter: String = AttributeFilter.ALL.name,
    @ServerTimestamp val playedAt: Timestamp? = null
) {
    fun parsedFilter(): AttributeFilter = AttributeFilter.fromRaw(attributeFilter)
}
