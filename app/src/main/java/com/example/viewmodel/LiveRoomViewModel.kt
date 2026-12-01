package com.example.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.HostVoicePlayer
import com.example.audio.HostVoiceUiState
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.dota.KahootScoring
import com.example.data.dota.ResolvedQuestion
import com.example.data.firestore.AegisRepository
import com.example.data.firestore.RoomDoc
import com.example.data.firestore.RoomPlayerDoc
import com.example.data.firestore.RoomStatus
import com.example.web.LanBridgeDelegate
import com.example.web.LocalLanWebServer
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class LiveRoomUiData(
    val room: RoomDoc,
    val players: List<RoomPlayerDoc>,
    val currentQuestion: ResolvedQuestion?,
    val isHost: Boolean,
    val myPlayer: RoomPlayerDoc?,
    val remainingMs: Long,
    val lanServerUrl: String?,
    val lanServerError: String?,
    val actionBusy: Boolean,
    val actionError: String?,
    val hostVoiceState: HostVoiceUiState = HostVoiceUiState()
)

class LiveRoomViewModel(
    private val repository: AegisRepository,
    private val roomCode: String,
    private val currentUserId: String,
    appContext: Context
) : ViewModel() {

    private val _remainingMs = MutableStateFlow(15_000L)
    private val _lanServerUrl = MutableStateFlow<String?>(null)
    private val _lanServerError = MutableStateFlow<String?>(null)
    private val _actionBusy = MutableStateFlow(false)
    private val _actionError = MutableStateFlow<String?>(null)

    private var latestRoom: RoomDoc? = null
    private var latestPlayers: List<RoomPlayerDoc> = emptyList()
    private var tickerJob: Job? = null
    private var historySaved = false
    private var autoTransitionKey: String? = null
    private var lastPrefetchedAudioKey: String? = null
    private var lastPlayedAudioKey: String? = null

    private val voicePlayer = HostVoicePlayer(
        appContext = appContext.applicationContext,
        scope = viewModelScope
    )

    private val lanServer = LocalLanWebServer(
        context = appContext.applicationContext,
        scope = viewModelScope,
        delegate = object : LanBridgeDelegate {
            override fun currentRoom(): RoomDoc? = latestRoom
            override fun currentPlayers(): List<RoomPlayerDoc> = latestPlayers
            override fun currentRemainingMs(): Long = _remainingMs.value

            override suspend fun onWebPlayerJoin(
                roomCode: String,
                webPlayerId: String,
                displayName: String,
                avatar: HeroAttribute
            ): Result<Unit> {
                return repository.joinRoomAsBridgedWebPlayer(
                    roomCode = roomCode,
                    webPlayerId = webPlayerId,
                    displayName = displayName,
                    avatar = avatar
                )
            }

            override suspend fun onWebPlayerAnswer(
                roomCode: String,
                webPlayerId: String,
                roundIndex: Int,
                answerIndex: Int
            ): Result<Unit> {
                return submitAnswerForPlayer(webPlayerId, roundIndex, answerIndex)
            }
        }
    )

    private val roomAndPlayersFlow = combine(
        repository.observeRoom(roomCode),
        repository.observePlayers(roomCode)
    ) { room, players ->
        latestRoom = room
        latestPlayers = players
        if (room != null) {
            syncTimerAndAutoTransitions(room, players)
            if (room.parsedStatus() == RoomStatus.FINISHED && !historySaved) {
                persistPersonalMatchHistory(room, players)
            }
        }
        Pair(room, players)
    }

    private val auxStateFlow = combine(
        _actionBusy,
        _actionError,
        voicePlayer.state
    ) { busy, err, voice -> Triple(busy, err, voice) }

    val uiState: StateFlow<UiState<LiveRoomUiData>> = combine(
        roomAndPlayersFlow,
        _remainingMs,
        _lanServerUrl,
        _lanServerError,
        auxStateFlow
    ) { (room, players), remaining, lanUrl, lanErr, (busy, err, voice) ->
        if (room == null) {
            UiState.Error("This room has been closed by the Host.")
        } else {
            val roundIdx = room.currentQuestionIndex.toInt()
            val qId = room.questionIds.getOrNull(roundIdx)
            val resolved = if (qId != null) {
                DotaQuizEngine.resolveQuestion(qId, room.matchSeed, roundIdx)
            } else null
            val isHost = room.hostUid == currentUserId
            val myPlayer = players.firstOrNull { it.uid == currentUserId }

            UiState.Success(
                LiveRoomUiData(
                    room = room,
                    players = players,
                    currentQuestion = resolved,
                    isHost = isHost,
                    myPlayer = myPlayer,
                    remainingMs = remaining,
                    lanServerUrl = lanUrl,
                    lanServerError = lanErr,
                    actionBusy = busy,
                    actionError = err,
                    hostVoiceState = voice
                )
            )
        }
    }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing live room $roomCode", rootError)
            emit(UiState.Error(rootError.localizedMessage ?: "Lost connection to the Arena."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = UiState.Loading
        )

    private fun syncTimerAndAutoTransitions(room: RoomDoc, players: List<RoomPlayerDoc>) {
        val status = room.parsedStatus()
        val roundIdx = room.currentQuestionIndex.toInt()
        val isHost = room.hostUid == currentUserId

        when (status) {
            RoomStatus.GET_READY -> {
                if (isHost) {
                    val audioKey = "${room.matchSeed}_$roundIdx"
                    if (lastPrefetchedAudioKey != audioKey) {
                        lastPrefetchedAudioKey = audioKey
                        val qId = room.questionIds.getOrNull(roundIdx)
                        val resolved = qId?.let { DotaQuizEngine.resolveQuestion(it, room.matchSeed, roundIdx) }
                        if (resolved != null) {
                            voicePlayer.prefetch(resolved.quoteId, resolved.correctHero.name, resolved.quote)
                        }
                    }
                }
                val key = "READY_$roundIdx"
                if (autoTransitionKey != key) {
                    autoTransitionKey = key
                    startPhaseTicker(room, durationMs = 3_000L) {
                        if (isHost) {
                            advanceToQuestion(roundIdx)
                        }
                    }
                }
            }

            RoomStatus.QUESTION -> {
                if (isHost) {
                    val audioKey = "${room.matchSeed}_$roundIdx"
                    if (lastPlayedAudioKey != audioKey) {
                        lastPlayedAudioKey = audioKey
                        val qId = room.questionIds.getOrNull(roundIdx)
                        val resolved = qId?.let { DotaQuizEngine.resolveQuestion(it, room.matchSeed, roundIdx) }
                        if (resolved != null) {
                            voicePlayer.playQuestionVoice(resolved.quoteId, resolved.correctHero.name, resolved.quote)
                        }
                    }
                }
                val key = "QUESTION_$roundIdx"
                val totalMs = (room.timeLimitSec.coerceIn(10L, 30L)) * 1000L
                if (autoTransitionKey != key) {
                    autoTransitionKey = key
                    startPhaseTicker(room, durationMs = totalMs) {
                        if (isHost) {
                            revealAnswer()
                        }
                    }
                }
                // Auto-reveal quickly if every participating player has locked in
                if (isHost && players.isNotEmpty() && players.all { it.lastRoundIndex.toInt() >= roundIdx }) {
                    val fastKey = "FAST_REVEAL_$roundIdx"
                    if (autoTransitionKey != fastKey) {
                        autoTransitionKey = fastKey
                        tickerJob?.cancel()
                        viewModelScope.launch {
                            delay(650L)
                            if (latestRoom?.parsedStatus() == RoomStatus.QUESTION &&
                                latestRoom?.currentQuestionIndex?.toInt() == roundIdx
                            ) {
                                revealAnswer()
                            }
                        }
                    }
                }
            }

            else -> {
                tickerJob?.cancel()
                tickerJob = null
                _remainingMs.value = 0L
                if (isHost && status != RoomStatus.REVEAL) {
                    voicePlayer.stop()
                }
            }
        }
    }

    private fun startPhaseTicker(
        room: RoomDoc,
        durationMs: Long,
        onExpired: () -> Unit
    ) {
        tickerJob?.cancel()
        val startedMs = room.phaseStartedAt?.toDate()?.time ?: System.currentTimeMillis()
        val endMs = startedMs + durationMs
        tickerJob = viewModelScope.launch {
            while (isActive) {
                val left = (endMs - System.currentTimeMillis()).coerceIn(0L, durationMs)
                _remainingMs.value = left
                if (left <= 0L) {
                    onExpired()
                    break
                }
                delay(100L)
            }
        }
    }

    fun toggleLanWebServer(enable: Boolean) {
        _lanServerError.value = null
        if (!enable) {
            lanServer.stop()
            _lanServerUrl.value = null
            return
        }
        val result = lanServer.start(roomCode)
        result.fold(
            onSuccess = { url -> _lanServerUrl.value = url },
            onFailure = { err ->
                _lanServerUrl.value = null
                _lanServerError.value = err.localizedMessage ?: "Failed to start local Wi-Fi server."
            }
        )
    }

    fun startMatch() {
        val room = latestRoom ?: return
        if (room.hostUid != currentUserId) return
        viewModelScope.launch {
            _actionBusy.value = true
            _actionError.value = null
            val res = repository.updateRoomPhase(
                roomCode = room.code,
                newStatus = RoomStatus.GET_READY,
                questionIndex = 0,
                resetPhaseTimer = true
            )
            _actionBusy.value = false
            res.onFailure { _actionError.value = it.localizedMessage ?: "Could not start match." }
        }
    }

    private fun advanceToQuestion(roundIdx: Int) {
        val room = latestRoom ?: return
        if (room.hostUid != currentUserId) return
        viewModelScope.launch {
            repository.updateRoomPhase(
                roomCode = room.code,
                newStatus = RoomStatus.QUESTION,
                questionIndex = roundIdx,
                resetPhaseTimer = true
            )
        }
    }

    fun revealAnswer() {
        val room = latestRoom ?: return
        if (room.hostUid != currentUserId) return
        viewModelScope.launch {
            _actionBusy.value = true
            val res = repository.updateRoomPhase(
                roomCode = room.code,
                newStatus = RoomStatus.REVEAL,
                resetPhaseTimer = false
            )
            _actionBusy.value = false
            res.onFailure { _actionError.value = it.localizedMessage ?: "Could not reveal answer." }
        }
    }

    fun showStandings() {
        val room = latestRoom ?: return
        if (room.hostUid != currentUserId) return
        viewModelScope.launch {
            _actionBusy.value = true
            val isLastRound = room.currentQuestionIndex.toInt() + 1 >= room.questionIds.size
            val nextStatus = if (isLastRound) RoomStatus.FINISHED else RoomStatus.LEADERBOARD
            val res = repository.updateRoomPhase(
                roomCode = room.code,
                newStatus = nextStatus,
                resetPhaseTimer = false
            )
            _actionBusy.value = false
            res.onFailure { _actionError.value = it.localizedMessage ?: "Could not advance phase." }
        }
    }

    fun nextRound() {
        val room = latestRoom ?: return
        if (room.hostUid != currentUserId) return
        val nextIdx = room.currentQuestionIndex.toInt() + 1
        viewModelScope.launch {
            _actionBusy.value = true
            val res = if (nextIdx >= room.questionIds.size) {
                repository.updateRoomPhase(
                    roomCode = room.code,
                    newStatus = RoomStatus.FINISHED,
                    resetPhaseTimer = false
                )
            } else {
                repository.updateRoomPhase(
                    roomCode = room.code,
                    newStatus = RoomStatus.GET_READY,
                    questionIndex = nextIdx,
                    resetPhaseTimer = true
                )
            }
            _actionBusy.value = false
            res.onFailure { _actionError.value = it.localizedMessage ?: "Could not start next round." }
        }
    }

    fun submitMyAnswer(answerIndex: Int) {
        val room = latestRoom ?: return
        val roundIdx = room.currentQuestionIndex.toInt()
        viewModelScope.launch {
            _actionBusy.value = true
            _actionError.value = null
            val res = submitAnswerForPlayer(currentUserId, roundIdx, answerIndex)
            _actionBusy.value = false
            res.onFailure { _actionError.value = it.localizedMessage ?: "Could not lock in answer." }
        }
    }

    private suspend fun submitAnswerForPlayer(
        playerId: String,
        roundIndex: Int,
        answerIndex: Int
    ): Result<Unit> {
        val room = latestRoom ?: return Result.failure(IllegalStateException("Room not loaded."))
        if (room.parsedStatus() != RoomStatus.QUESTION) {
            return Result.failure(IllegalStateException("Question phase is already closed."))
        }
        if (room.currentQuestionIndex.toInt() != roundIndex) {
            return Result.failure(IllegalStateException("Round already advanced."))
        }
        val player = latestPlayers.firstOrNull { it.uid == playerId }
            ?: return Result.failure(IllegalStateException("Player is not in this room."))
        if (player.lastRoundIndex.toInt() >= roundIndex) {
            return Result.success(Unit) // Already locked in
        }
        val qId = room.questionIds.getOrNull(roundIndex)
            ?: return Result.failure(IllegalStateException("Question missing."))
        val resolved = DotaQuizEngine.resolveQuestion(qId, room.matchSeed, roundIndex)
            ?: return Result.failure(IllegalStateException("Question could not be resolved."))

        val isCorrect = answerIndex == resolved.correctIndex
        val newStreak = if (isCorrect) player.streak.toInt() + 1 else 0
        val newBestStreak = maxOf(player.bestStreak.toInt(), newStreak)
        val newCorrectCount = player.correctCount.toInt() + if (isCorrect) 1 else 0
        val totalMs = room.timeLimitSec * 1000L
        val roundPoints = KahootScoring.computeRoundPoints(
            isCorrect = isCorrect,
            remainingMs = _remainingMs.value,
            totalMs = totalMs,
            newStreak = newStreak
        )
        val newScore = player.score.toInt() + roundPoints

        return repository.submitPlayerAnswer(
            roomCode = room.code,
            playerId = playerId,
            roundIndex = roundIndex,
            answerIndex = answerIndex,
            isCorrect = isCorrect,
            roundPoints = roundPoints,
            newScore = newScore,
            newStreak = newStreak,
            newBestStreak = newBestStreak,
            newCorrectCount = newCorrectCount
        )
    }

    private fun persistPersonalMatchHistory(room: RoomDoc, players: List<RoomPlayerDoc>) {
        val sorted = players.sortedByDescending { it.score }
        val myIdx = sorted.indexOfFirst { it.uid == currentUserId }
        if (myIdx < 0) return
        historySaved = true
        val me = sorted[myIdx]
        viewModelScope.launch {
            repository.saveMatchHistory(
                roomCode = room.code,
                rank = myIdx + 1,
                totalPlayers = sorted.size,
                score = me.score.toInt(),
                correctCount = me.correctCount.toInt(),
                totalRounds = room.questionIds.size.coerceAtLeast(1),
                bestStreak = me.bestStreak.toInt(),
                attributeFilter = room.parsedFilter()
            )
        }
    }

    fun replayQuestionVoice() {
        val room = latestRoom
        val roundIdx = room?.currentQuestionIndex?.toInt() ?: -1
        val qId = room?.questionIds?.getOrNull(roundIdx)
        val resolved = if (room != null && qId != null) {
            DotaQuizEngine.resolveQuestion(qId, room.matchSeed, roundIdx)
        } else null

        if (resolved != null) {
            if (voicePlayer.state.value.isMuted) {
                voicePlayer.toggleMute()
            } else {
                voicePlayer.playQuestionVoice(resolved.quoteId, resolved.correctHero.name, resolved.quote)
            }
        } else {
            voicePlayer.replay()
        }
    }

    fun toggleHostVoiceMute() {
        voicePlayer.toggleMute()
    }

    fun leaveOrCloseRoom(onDone: () -> Unit) {
        voicePlayer.stop()
        lanServer.stop()
        _lanServerUrl.value = null
        val room = latestRoom
        viewModelScope.launch {
            if (room != null && room.parsedStatus() == RoomStatus.LOBBY) {
                if (room.hostUid == currentUserId) {
                    repository.deleteRoom(room.code)
                } else {
                    repository.removePlayer(room.code, currentUserId)
                }
            }
            onDone()
        }
    }

    fun clearActionError() {
        _actionError.value = null
    }

    override fun onCleared() {
        super.onCleared()
        tickerJob?.cancel()
        voicePlayer.release()
        lanServer.stop()
    }

    companion object {
        private const val TAG = "LiveRoomVM"
    }
}
