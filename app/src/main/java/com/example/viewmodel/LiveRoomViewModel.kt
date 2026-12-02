package com.example.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.HostVoicePlayer
import com.example.audio.HostVoiceUiState
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.dota.KahootScoring
import com.example.data.dota.ResolvedQuestion
import com.example.data.local.ClientType
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.RoomSessionConfig
import com.example.data.local.RoomStatus
import com.example.web.LanBridgeDelegate
import com.example.web.LanRoomDiscovery
import com.example.web.LocalLanClient
import com.example.web.LocalLanWebServer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class LiveRoomUiData(
    val room: LocalRoomState,
    val players: List<LocalPlayer>,
    val currentQuestion: ResolvedQuestion?,
    val isHost: Boolean,
    val myPlayer: LocalPlayer?,
    val remainingMs: Long,
    val lanServerUrl: String?,
    val lanServerError: String?,
    val actionBusy: Boolean,
    val actionError: String?,
    val hostVoiceState: HostVoiceUiState = HostVoiceUiState()
)

class LiveRoomViewModel(
    private val sessionConfig: RoomSessionConfig,
    appContext: Context
) : ViewModel() {

    private val isHostMode = sessionConfig is RoomSessionConfig.HostSession
    private val hostUid = "host_${UUID.randomUUID().toString().replace("-", "").take(10)}"
    private var myPlayerId: String = hostUid
    private var remoteBaseUrl: String? = null
    private var remoteRoomCode: String? = null

    private val stateMutex = Mutex()
    private val _room = MutableStateFlow<LocalRoomState?>(null)
    private val _players = MutableStateFlow<List<LocalPlayer>>(emptyList())
    private val _remoteQuestion = MutableStateFlow<ResolvedQuestion?>(null)
    private val _remainingMs = MutableStateFlow(0L)
    private val _lanServerUrl = MutableStateFlow<String?>(null)
    private val _lanServerError = MutableStateFlow<String?>(null)
    private val _actionBusy = MutableStateFlow(false)
    private val _actionError = MutableStateFlow<String?>(null)
    private val _fatalError = MutableStateFlow<String?>(null)

    private var tickerJob: Job? = null
    private var fastRevealJob: Job? = null
    private var clientPollJob: Job? = null
    private var lastPrefetchedAudioKey: String? = null
    private var lastPlayedAudioKey: String? = null

    private val voicePlayer = HostVoicePlayer(
        appContext = appContext.applicationContext,
        scope = viewModelScope
    )
    private val lanDiscovery = LanRoomDiscovery(appContext.applicationContext)

    private val lanServer = LocalLanWebServer(
        context = appContext.applicationContext,
        scope = viewModelScope,
        delegate = object : LanBridgeDelegate {
            override fun currentRoom(): LocalRoomState? = _room.value
            override fun currentPlayers(): List<LocalPlayer> = _players.value
            override fun currentRemainingMs(): Long = _remainingMs.value

            override suspend fun onRemotePlayerJoin(
                roomCode: String,
                playerId: String,
                displayName: String,
                avatar: HeroAttribute,
                clientType: ClientType
            ): Result<Unit> = stateMutex.withLock {
                val room = _room.value
                    ?: return Result.failure(IllegalStateException("Room is no longer active."))
                if (!room.code.equals(roomCode, ignoreCase = true)) {
                    return Result.failure(IllegalStateException("Room $roomCode not found on this Host."))
                }
                if (room.status != RoomStatus.LOBBY) {
                    return Result.failure(IllegalStateException("Match has already started."))
                }
                val joined = LocalPlayer(
                    uid = playerId,
                    displayName = displayName.trim().ifBlank { "Arena Hero" }.take(28),
                    avatar = avatar,
                    clientType = clientType
                )
                _players.value = _players.value.filterNot { it.uid == playerId } + joined
                Result.success(Unit)
            }

            override suspend fun onRemotePlayerAnswer(
                roomCode: String,
                playerId: String,
                roundIndex: Int,
                answerIndex: Int
            ): Result<Unit> = submitHostSideAnswer(playerId, roundIndex, answerIndex)

            override suspend fun onRemotePlayerLeave(roomCode: String, playerId: String) {
                stateMutex.withLock {
                    val room = _room.value ?: return
                    if (room.status == RoomStatus.LOBBY) {
                        _players.value = _players.value.filterNot { it.uid == playerId }
                    }
                }
            }
        }
    )

    private val coreFlow = combine(
        _room,
        _players,
        _remoteQuestion,
        _remainingMs,
        _fatalError
    ) { room, players, remoteQ, remaining, fatal ->
        CoreSnapshot(room, players, remoteQ, remaining, fatal)
    }

    private val auxFlow = combine(
        _lanServerUrl,
        _lanServerError,
        _actionBusy,
        _actionError,
        voicePlayer.state
    ) { lanUrl, lanErr, busy, err, voice ->
        AuxSnapshot(lanUrl, lanErr, busy, err, voice)
    }

    val uiState: StateFlow<UiState<LiveRoomUiData>> = combine(coreFlow, auxFlow) { core, aux ->
        when {
            core.fatalError != null -> UiState.Error(core.fatalError)
            core.room == null -> UiState.Loading
            else -> {
                val room = core.room
                val resolvedQuestion = if (isHostMode) {
                    val qId = room.questionIds.getOrNull(room.currentQuestionIndex)
                    qId?.let { DotaQuizEngine.resolveQuestion(it, room.matchSeed, room.currentQuestionIndex) }
                } else {
                    core.remoteQuestion
                }
                val myPlayer = core.players.firstOrNull { it.uid == myPlayerId }
                UiState.Success(
                    LiveRoomUiData(
                        room = room,
                        players = core.players,
                        currentQuestion = resolvedQuestion,
                        isHost = isHostMode,
                        myPlayer = myPlayer,
                        remainingMs = core.remainingMs,
                        lanServerUrl = aux.lanServerUrl,
                        lanServerError = aux.lanServerError,
                        actionBusy = aux.actionBusy,
                        actionError = aux.actionError,
                        hostVoiceState = aux.voiceState
                    )
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = UiState.Loading
    )

    init {
        when (sessionConfig) {
            is RoomSessionConfig.HostSession -> initHostSession(sessionConfig)
            is RoomSessionConfig.JoinSession -> initJoinSession(sessionConfig)
        }
    }

    private fun initHostSession(config: RoomSessionConfig.HostSession) {
        val seed = System.currentTimeMillis()
        val code = DotaQuizEngine.generateRoomCode()
        val questions = DotaQuizEngine.sampleQuestionIds(
            roundCount = config.roundCount,
            filter = config.attributeFilter,
            random = kotlin.random.Random(seed)
        )
        val cleanHostName = config.hostName.trim().ifBlank { "Host" }.take(28)

        val initialRoom = LocalRoomState(
            code = code,
            hostUid = hostUid,
            hostName = cleanHostName,
            status = RoomStatus.LOBBY,
            roundCount = questions.size,
            timeLimitSec = config.timeLimitSec.coerceIn(10, 30),
            attributeFilter = config.attributeFilter,
            hostParticipating = config.hostParticipating,
            matchSeed = seed,
            questionIds = questions,
            currentQuestionIndex = 0,
            phaseStartedAtMs = System.currentTimeMillis()
        )
        _room.value = initialRoom
        if (config.hostParticipating) {
            _players.value = listOf(
                LocalPlayer(
                    uid = hostUid,
                    displayName = cleanHostName,
                    avatar = config.hostAvatar,
                    clientType = ClientType.ANDROID
                )
            )
        }

        // Start local Wi-Fi server and advertise via mDNS automatically
        val startResult = lanServer.start()
        startResult.fold(
            onSuccess = { url ->
                _lanServerUrl.value = "$url/?code=$code"
                lanServer.activePort?.let { port ->
                    lanDiscovery.registerHostRoom(code, cleanHostName, port)
                }
            },
            onFailure = { err ->
                _lanServerError.value = err.localizedMessage ?: "Failed to start local Wi-Fi server."
            }
        )
    }

    private fun initJoinSession(config: RoomSessionConfig.JoinSession) {
        val baseUrl = LocalLanClient.normalizeBaseUrl(config.serverBaseUrl)
        remoteBaseUrl = baseUrl
        if (baseUrl.isBlank()) {
            _fatalError.value = "Please enter a valid Host Wi-Fi address."
            return
        }

        viewModelScope.launch {
            val joinRes = LocalLanClient.joinRoom(
                baseUrl = baseUrl,
                roomCode = config.roomCode,
                displayName = config.playerName,
                avatar = config.playerAvatar
            )
            joinRes.fold(
                onSuccess = { joined ->
                    myPlayerId = joined.playerId
                    remoteRoomCode = joined.roomCode
                    startClientPolling(baseUrl, joined.roomCode, joined.playerId)
                },
                onFailure = { err ->
                    _fatalError.value = err.localizedMessage ?: "Could not connect to Host on Wi-Fi."
                }
            )
        }
    }

    private fun startClientPolling(baseUrl: String, roomCode: String, playerId: String) {
        clientPollJob?.cancel()
        clientPollJob = viewModelScope.launch {
            var consecutiveErrors = 0
            while (isActive) {
                val res = LocalLanClient.fetchState(baseUrl, roomCode, playerId)
                res.fold(
                    onSuccess = { snap ->
                        consecutiveErrors = 0
                        _room.value = snap.room
                        _players.value = snap.players
                        _remoteQuestion.value = snap.question
                        _remainingMs.value = snap.remainingMs
                    },
                    onFailure = { err ->
                        consecutiveErrors++
                        val msg = err.localizedMessage.orEmpty()
                        if (msg.contains("no longer active", ignoreCase = true) || consecutiveErrors >= 10) {
                            _fatalError.value = if (msg.contains("no longer active", ignoreCase = true)) {
                                "This room has been closed by the Host."
                            } else {
                                "Lost connection to the Host phone on Wi-Fi."
                            }
                            return@launch
                        }
                    }
                )
                delay(450L)
            }
        }
    }

    fun startMatch() {
        if (!isHostMode) return
        viewModelScope.launch {
            transitionHostPhase(RoomStatus.GET_READY, questionIndex = 0)
        }
    }

    fun revealAnswer() {
        if (!isHostMode) return
        viewModelScope.launch {
            transitionHostPhase(RoomStatus.REVEAL)
        }
    }

    fun showStandings() {
        if (!isHostMode) return
        viewModelScope.launch {
            val room = _room.value ?: return@launch
            val isLastRound = room.currentQuestionIndex + 1 >= room.questionIds.size
            transitionHostPhase(if (isLastRound) RoomStatus.FINISHED else RoomStatus.LEADERBOARD)
        }
    }

    fun nextRound() {
        if (!isHostMode) return
        viewModelScope.launch {
            val room = _room.value ?: return@launch
            val nextIdx = room.currentQuestionIndex + 1
            if (nextIdx >= room.questionIds.size) {
                transitionHostPhase(RoomStatus.FINISHED)
            } else {
                transitionHostPhase(RoomStatus.GET_READY, questionIndex = nextIdx)
            }
        }
    }

    private suspend fun transitionHostPhase(
        newStatus: RoomStatus,
        questionIndex: Int? = null
    ): Unit = stateMutex.withLock {
        val current = _room.value ?: return
        val nextIndex = questionIndex ?: current.currentQuestionIndex
        val updated = current.copy(
            status = newStatus,
            currentQuestionIndex = nextIndex,
            phaseStartedAtMs = System.currentTimeMillis()
        )
        _room.value = updated
        tickerJob?.cancel()
        fastRevealJob?.cancel()

        when (newStatus) {
            RoomStatus.GET_READY -> {
                val audioKey = "${updated.matchSeed}_$nextIndex"
                if (lastPrefetchedAudioKey != audioKey) {
                    lastPrefetchedAudioKey = audioKey
                    voicePlayer.prefetch()
                }
                startHostTimer(durationMs = 3_000L) {
                    viewModelScope.launch {
                        transitionHostPhase(RoomStatus.QUESTION, questionIndex = nextIndex)
                    }
                }
            }

            RoomStatus.QUESTION -> {
                val audioKey = "${updated.matchSeed}_$nextIndex"
                if (lastPlayedAudioKey != audioKey) {
                    lastPlayedAudioKey = audioKey
                    val qId = updated.questionIds.getOrNull(nextIndex)
                    val resolved = qId?.let { DotaQuizEngine.resolveQuestion(it, updated.matchSeed, nextIndex) }
                    if (resolved != null) {
                        voicePlayer.playQuestionVoice(resolved.quoteId, resolved.quote)
                    }
                }
                val totalMs = updated.timeLimitSec.coerceIn(10, 30) * 1000L
                startHostTimer(durationMs = totalMs) {
                    viewModelScope.launch {
                        transitionHostPhase(RoomStatus.REVEAL)
                    }
                }
            }

            RoomStatus.REVEAL -> {
                _remainingMs.value = 0L
                if (current.status == RoomStatus.QUESTION) {
                    val highestMilestone = _players.value.asSequence()
                        .filter { it.lastRoundIndex == nextIndex && it.lastAnswerCorrect && it.streak in 2..10 }
                        .maxOfOrNull { it.streak }
                    highestMilestone?.let(voicePlayer::playKillstreak)
                }
            }

            else -> {
                _remainingMs.value = 0L
                voicePlayer.stop()
            }
        }
    }

    private fun startHostTimer(durationMs: Long, onExpired: () -> Unit) {
        tickerJob?.cancel()
        val endMs = System.currentTimeMillis() + durationMs
        _remainingMs.value = durationMs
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

    fun submitMyAnswer(answerIndex: Int) {
        val room = _room.value ?: return
        val roundIdx = room.currentQuestionIndex
        viewModelScope.launch {
            _actionBusy.value = true
            _actionError.value = null
            val res = if (isHostMode) {
                submitHostSideAnswer(myPlayerId, roundIdx, answerIndex)
            } else {
                val baseUrl = remoteBaseUrl
                val code = remoteRoomCode
                if (baseUrl != null && code != null) {
                    LocalLanClient.submitAnswer(baseUrl, code, myPlayerId, roundIdx, answerIndex)
                } else {
                    Result.failure(IllegalStateException("Not connected to Host."))
                }
            }
            _actionBusy.value = false
            res.onFailure { _actionError.value = it.localizedMessage ?: "Could not lock in answer." }
        }
    }

    private suspend fun submitHostSideAnswer(
        playerId: String,
        roundIndex: Int,
        answerIndex: Int
    ): Result<Unit> = stateMutex.withLock {
        val room = _room.value ?: return Result.failure(IllegalStateException("Room not active."))
        if (room.status != RoomStatus.QUESTION) {
            return Result.failure(IllegalStateException("Question phase is already closed."))
        }
        if (room.currentQuestionIndex != roundIndex) {
            return Result.failure(IllegalStateException("Round already advanced."))
        }
        val players = _players.value
        val idx = players.indexOfFirst { it.uid == playerId }
        if (idx < 0) return Result.failure(IllegalStateException("Player is not in this room."))
        val player = players[idx]
        if (player.lastRoundIndex >= roundIndex) {
            return Result.success(Unit)
        }
        val qId = room.questionIds.getOrNull(roundIndex)
            ?: return Result.failure(IllegalStateException("Question missing."))
        val resolved = DotaQuizEngine.resolveQuestion(qId, room.matchSeed, roundIndex)
            ?: return Result.failure(IllegalStateException("Question could not be resolved."))

        val isCorrect = answerIndex == resolved.correctIndex
        val newStreak = if (isCorrect) player.streak + 1 else 0
        val newBestStreak = maxOf(player.bestStreak, newStreak)
        val newCorrectCount = player.correctCount + if (isCorrect) 1 else 0
        val totalMs = room.timeLimitSec * 1000L
        val roundPoints = KahootScoring.computeRoundPoints(
            isCorrect = isCorrect,
            remainingMs = _remainingMs.value,
            totalMs = totalMs,
            newStreak = newStreak
        )
        val updatedPlayer = player.copy(
            score = player.score + roundPoints,
            streak = newStreak,
            bestStreak = newBestStreak,
            correctCount = newCorrectCount,
            lastRoundIndex = roundIndex,
            lastAnswerIndex = answerIndex,
            lastAnswerCorrect = isCorrect,
            lastRoundPoints = roundPoints
        )
        val newPlayers = players.toMutableList().apply { this[idx] = updatedPlayer }
        _players.value = newPlayers

        // Fast auto-reveal if every participating player has locked in
        if (newPlayers.isNotEmpty() && newPlayers.all { it.lastRoundIndex >= roundIndex }) {
            tickerJob?.cancel()
            fastRevealJob?.cancel()
            fastRevealJob = viewModelScope.launch {
                delay(650L)
                if (_room.value?.status == RoomStatus.QUESTION &&
                    _room.value?.currentQuestionIndex == roundIndex
                ) {
                    transitionHostPhase(RoomStatus.REVEAL)
                }
            }
        }

        Result.success(Unit)
    }

    fun replayQuestionVoice() {
        if (!isHostMode) return
        val room = _room.value
        val roundIdx = room?.currentQuestionIndex ?: -1
        val qId = room?.questionIds?.getOrNull(roundIdx)
        val resolved = if (room != null && qId != null) {
            DotaQuizEngine.resolveQuestion(qId, room.matchSeed, roundIdx)
        } else null

        if (resolved != null) {
            if (voicePlayer.state.value.isMuted) {
                voicePlayer.toggleMute()
            } else {
                voicePlayer.playQuestionVoice(resolved.quoteId, resolved.quote)
            }
        } else {
            voicePlayer.replay()
        }
    }

    fun toggleHostVoiceMute() {
        if (!isHostMode) return
        voicePlayer.toggleMute()
    }

    fun leaveOrCloseRoom(onDone: () -> Unit) {
        tickerJob?.cancel()
        fastRevealJob?.cancel()
        clientPollJob?.cancel()
        voicePlayer.stop()
        lanDiscovery.unregisterHostRoom()
        lanServer.stop()
        _lanServerUrl.value = null

        val baseUrl = remoteBaseUrl
        val code = remoteRoomCode
        if (!isHostMode && baseUrl != null && code != null) {
            viewModelScope.launch {
                LocalLanClient.leaveRoom(baseUrl, code, myPlayerId)
                onDone()
            }
        } else {
            onDone()
        }
    }

    fun clearActionError() {
        _actionError.value = null
    }

    override fun onCleared() {
        super.onCleared()
        tickerJob?.cancel()
        fastRevealJob?.cancel()
        clientPollJob?.cancel()
        voicePlayer.release()
        lanDiscovery.unregisterHostRoom()
        lanServer.stop()
    }

    private data class CoreSnapshot(
        val room: LocalRoomState?,
        val players: List<LocalPlayer>,
        val remoteQuestion: ResolvedQuestion?,
        val remainingMs: Long,
        val fatalError: String?
    )

    private data class AuxSnapshot(
        val lanServerUrl: String?,
        val lanServerError: String?,
        val actionBusy: Boolean,
        val actionError: String?,
        val voiceState: HostVoiceUiState
    )
}
