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
import com.example.data.local.DisplayQuestion
import com.example.data.local.LobbyRoster
import com.example.data.local.LocalPlayer
import com.example.data.local.LocalRoomState
import com.example.data.local.MAX_ROOM_PLAYERS
import com.example.data.local.PendingAnswer
import com.example.data.local.PhaseTimingConfig
import com.example.data.local.PlayerPrefsStore
import com.example.data.local.PlayerRanking
import com.example.data.local.RoomProbeInfo
import com.example.data.local.RoomSessionConfig
import com.example.data.local.RoomStatus
import com.example.data.local.STALE_PLAYER_MS
import com.example.data.local.toDisplayQuestion
import com.example.web.LanAnswerOutcome
import com.example.web.LanBridgeDelegate
import com.example.web.LanClientError
import com.example.web.LanClientException
import com.example.web.LanJoinOutcome
import com.example.web.LanProtocolValidator
import com.example.web.LanRoomDiscovery
import com.example.web.LanStateOutcome
import com.example.web.LanStateSnapshot
import com.example.web.LocalLanClient
import com.example.web.LocalLanWebServer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom
import java.util.UUID

sealed class ClientConnectionState {
    data object Connected : ClientConnectionState()
    data class Reconnecting(val attempt: Int, val maxAttempts: Int) : ClientConnectionState()
}

data class LiveRoomUiData(
    val room: LocalRoomState,
    val players: List<LocalPlayer>,
    val currentUid: String,
    val isHost: Boolean,
    val isSolo: Boolean = false,
    val currentQuestion: DisplayQuestion?,
    val remainingMs: Long,
    val phaseMs: Long = 0L,
    val lanServerUrl: String? = null,
    val lanJoinUrl: String? = null,
    val lanServerError: String? = null,
    val hostVoiceState: HostVoiceUiState = HostVoiceUiState(),
    val connectionState: ClientConnectionState = ClientConnectionState.Connected,
    val localPickedIndex: Int? = null,
    val actionBusy: Boolean = false,
    val actionError: String? = null
) {
    val myPlayer: LocalPlayer? get() = players.firstOrNull { it.uid == currentUid }
}

/**
 * Unified room engine supporting:
 * 1) Local Wi-Fi Host (authoritative room state, embedded HTTP server, mDNS, offline hero voices, kick, rematch)
 * 2) Local Wi-Fi Guest (validated snapshots, private resume token, bounded reconnect/retry, rematch lock reset)
 * 3) Solo Practice (100% local, zero networking, starts directly at GET_READY, plays voices on-device)
 */
class LiveRoomViewModel(
    private val sessionConfig: RoomSessionConfig,
    appContext: Context,
    private val timingConfig: PhaseTimingConfig = PhaseTimingConfig(),
    private val enableLanServer: Boolean = true,
    private val enableAudio: Boolean = true,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : ViewModel() {

    private val app = appContext.applicationContext
    private val prefsStore = PlayerPrefsStore(app)
    private val stateMutex = Mutex()
    private val secureRandom = SecureRandom()

    private val _uiState = MutableStateFlow<UiState<LiveRoomUiData>>(UiState.Loading)
    val uiState: StateFlow<UiState<LiveRoomUiData>> = _uiState.asStateFlow()

    private val voicePlayer: HostVoicePlayer? =
        if (enableAudio && (sessionConfig is RoomSessionConfig.HostSession || sessionConfig is RoomSessionConfig.SoloSession)) {
            HostVoicePlayer(app, viewModelScope)
        } else {
            null
        }

    // ---- Authoritative Host / Solo state (mutated only under stateMutex) ----
    private var hostRoom: LocalRoomState? = null
    private var hostPlayers: List<LocalPlayer> = emptyList()
    private var hostRemainingMs: Long = 0L
    private var hostPhaseMs: Long = 0L
    private var hostPhaseEndsAtMs: Long = 0L
    private var hostQuestionStartedAtMs: Long = 0L
    private var hostAppliedRoundIndex: Int = -1
    private var hostPhaseSeq: Long = 0L
    private var hostVoteCounts: List<Int> = listOf(0, 0, 0, 0)
    private val pendingAnswers = mutableMapOf<String, PendingAnswer>()
    private val tokenToUid = mutableMapOf<String, String>()
    private val uidToToken = mutableMapOf<String, String>()
    private val kickedTokens = mutableSetOf<String>()
    private val lastSeenByUid = mutableMapOf<String, Long>()
    private var lastAnnouncedVoiceRound: Int = -1

    private var lanServer: LocalLanWebServer? = null
    private var lanDiscovery: LanRoomDiscovery? = null
    private var lanBaseUrl: String? = null
    private var lanJoinUrl: String? = null
    private var lanServerError: String? = null

    private var phaseTimerJob: Job? = null
    private var fastRevealJob: Job? = null
    private var presenceJob: Job? = null

    // ---- Guest Client state ----
    private var clientPollJob: Job? = null
    private var clientBaseUrl: String = ""
    private var clientRoomCode: String = ""
    private var clientUid: String = ""
    private var clientToken: String = ""
    private var clientDisplayName: String = ""
    private var clientAvatar: HeroAttribute = HeroAttribute.STRENGTH
    private var clientLastMatchGen: Int = 1
    private var clientLocalPickRound: Int = -1
    private var clientLocalPickIndex: Int? = null
    private var clientInvalidSnapshots: Int = 0
    private var clientConsecutiveErrors: Int = 0
    private var isClosed: Boolean = false

    internal val lanDelegate: LanBridgeDelegate = object : LanBridgeDelegate {
        override suspend fun buildStateSnapshot(
            requestedCode: String?,
            requesterToken: String?
        ): LanStateOutcome = stateMutex.withLock {
            val room = hostRoom ?: return@withLock LanStateOutcome.Closed()
            if (!requestedCode.isNullOrBlank() && !room.code.equals(requestedCode.trim(), ignoreCase = true)) {
                return@withLock LanStateOutcome.WrongRoom()
            }
            val token = requesterToken?.trim().orEmpty()
            if (token.isNotEmpty() && token in kickedTokens) {
                return@withLock LanStateOutcome.Removed()
            }
            val requesterUid = if (token.isNotEmpty()) tokenToUid[token] else null
            if (requesterUid != null) {
                touchGuestLocked(requesterUid)
            }
            val now = clockMs()
            val liveRem = if (hostPhaseEndsAtMs > 0L) (hostPhaseEndsAtMs - now).coerceAtLeast(0L) else hostRemainingMs
            val currentQ = currentHostQuestionLocked(room)
            val requesterPick = if (requesterUid != null && room.status == RoomStatus.QUESTION) {
                pendingAnswers[requesterUid]?.takeIf { it.roundIndex == room.currentQuestionIndex }?.answerIndex
            } else {
                null
            }
            val active = activePlayerCountLocked(room)
            val answered = answeredCountLocked(room)
            LanStateOutcome.Snapshot(
                LanStateSnapshot(
                    room = room,
                    players = hostPlayers,
                    question = currentQ,
                    remainingMs = liveRem,
                    phaseMs = hostPhaseMs,
                    voteCounts = if (room.status == RoomStatus.REVEAL) hostVoteCounts else listOf(0, 0, 0, 0),
                    answeredCount = answered,
                    activeCount = active,
                    requesterUid = requesterUid,
                    requesterPickedIndex = requesterPick
                )
            )
        }

        override suspend fun probeRoom(): RoomProbeInfo? = stateMutex.withLock {
            val room = hostRoom ?: return@withLock null
            RoomProbeInfo(
                code = room.code,
                status = if (room.status == RoomStatus.LOBBY) "LOBBY" else "IN_PROGRESS",
                playerCount = hostPlayers.size,
                maxPlayers = MAX_ROOM_PLAYERS,
                hostName = room.hostName
            )
        }

        override suspend fun onRemotePlayerJoin(
            roomCode: String,
            displayName: String,
            avatar: HeroAttribute,
            clientType: ClientType,
            resumeToken: String?
        ): LanJoinOutcome = stateMutex.withLock {
            val room = hostRoom ?: return@withLock LanJoinOutcome.Rejected(LobbyRoster.ERROR_CLOSED, "closed")
            if (!resumeToken.isNullOrBlank() && resumeToken in kickedTokens) {
                return@withLock LanJoinOutcome.Removed()
            }
            val existingUid = resumeToken?.let { tokenToUid[it] }
            val uid = existingUid ?: generateGuestUid(clientType)
            val token = if (existingUid != null && !resumeToken.isNullOrBlank()) {
                resumeToken
            } else {
                generateSessionToken()
            }

            val joining = LocalPlayer(
                uid = uid,
                displayName = displayName,
                avatar = avatar,
                clientType = clientType,
                connected = true
            )
            val admitted = LobbyRoster.admit(room, roomCode, hostPlayers, joining)
            if (admitted.isFailure) {
                val msg = admitted.exceptionOrNull()?.message ?: "Unable to join room."
                val reason = when (msg) {
                    LobbyRoster.ERROR_CLOSED -> "closed"
                    LobbyRoster.ERROR_WRONG_ROOM -> "wrong_room"
                    LobbyRoster.ERROR_FULL -> "full"
                    LobbyRoster.ERROR_STARTED -> "started"
                    else -> "rejected"
                }
                return@withLock LanJoinOutcome.Rejected(msg, reason)
            }
            hostPlayers = admitted.getOrThrow()
            tokenToUid[token] = uid
            uidToToken[uid] = token
            lastSeenByUid[uid] = clockMs()
            publishHostUiLocked()
            LanJoinOutcome.Joined(
                playerId = uid,
                token = token,
                roomCode = room.code,
                matchGeneration = room.matchGeneration
            )
        }

        override suspend fun onRemotePlayerAnswer(
            roomCode: String,
            token: String,
            roundIndex: Int,
            answerIndex: Int,
            matchGeneration: Int?
        ): LanAnswerOutcome = stateMutex.withLock {
            val room = hostRoom ?: return@withLock LanAnswerOutcome.Rejected(LobbyRoster.ERROR_CLOSED, "closed", 404)
            if (token in kickedTokens) {
                return@withLock LanAnswerOutcome.Removed()
            }
            val uid = tokenToUid[token]
                ?: return@withLock LanAnswerOutcome.Rejected("Invalid session token.", "unauthorized", 401)
            if (roomCode.isNotBlank() && !room.code.equals(roomCode.trim(), ignoreCase = true)) {
                return@withLock LanAnswerOutcome.Rejected(LobbyRoster.ERROR_WRONG_ROOM, "wrong_room", 404)
            }
            touchGuestLocked(uid)
            val err = recordPendingAnswerLocked(
                uid = uid,
                roundIndex = roundIndex,
                answerIndex = answerIndex,
                matchGeneration = matchGeneration
            )
            if (err != null) {
                LanAnswerOutcome.Rejected(err, "rejected", 400)
            } else {
                LanAnswerOutcome.Accepted
            }
        }

        override suspend fun onRemotePlayerLeave(roomCode: String, token: String) {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (roomCode.isNotBlank() && !room.code.equals(roomCode.trim(), ignoreCase = true)) return@withLock
                val uid = tokenToUid[token] ?: return@withLock
                if (uid == room.hostUid) return@withLock
                if (room.status == RoomStatus.LOBBY) {
                    hostPlayers = hostPlayers.filterNot { it.uid == uid }
                    tokenToUid.remove(token)
                    uidToToken.remove(uid)
                    lastSeenByUid.remove(uid)
                } else {
                    hostPlayers = hostPlayers.map { if (it.uid == uid) it.copy(connected = false) else it }
                    maybeScheduleFastRevealLocked()
                }
                publishHostUiLocked()
            }
        }
    }

    init {
        voicePlayer?.let { vp ->
            viewModelScope.launch {
                vp.state.collect { voiceState ->
                    val current = _uiState.value as? UiState.Success ?: return@collect
                    _uiState.value = UiState.Success(current.data.copy(hostVoiceState = voiceState))
                }
            }
        }

        when (sessionConfig) {
            is RoomSessionConfig.HostSession -> initializeHostSession(sessionConfig)
            is RoomSessionConfig.SoloSession -> initializeSoloSession(sessionConfig)
            is RoomSessionConfig.JoinSession -> initializeJoinSession(sessionConfig)
        }
    }

    // =========================================================================
    // Host & Solo Initialization
    // =========================================================================

    private fun initializeHostSession(config: RoomSessionConfig.HostSession) {
        viewModelScope.launch {
            stateMutex.withLock {
                val hostUid = "host_${UUID.randomUUID().toString().take(8)}"
                val code = DotaQuizEngine.generateRoomCode()
                val seed = System.nanoTime() xor clockMs()
                val sampled = DotaQuizEngine.sampleQuestionIds(
                    roundCount = config.roundCount,
                    filter = config.attributeFilter,
                    random = kotlin.random.Random(seed)
                )
                val cleanHostName = LanProtocolValidator.peerText(config.hostName, "Arena Host", maxLen = 24)
                val room = LocalRoomState(
                    code = code,
                    hostUid = hostUid,
                    hostName = cleanHostName,
                    hostParticipating = config.hostParticipating,
                    isSolo = false,
                    status = RoomStatus.LOBBY,
                    roundCount = sampled.size,
                    timeLimitSec = config.timeLimitSec.coerceIn(10, 20),
                    attributeFilter = config.attributeFilter,
                    currentQuestionIndex = 0,
                    matchSeed = seed,
                    matchGeneration = 1,
                    questionIds = sampled
                )
                hostRoom = room
                hostPlayers = if (config.hostParticipating) {
                    listOf(
                        LocalPlayer(
                            uid = hostUid,
                            displayName = cleanHostName,
                            avatar = config.hostAvatar,
                            clientType = ClientType.HOST,
                            connected = true
                        )
                    )
                } else {
                    emptyList()
                }
                hostRemainingMs = 0L
                hostPhaseMs = 0L
                hostPhaseEndsAtMs = 0L
                hostAppliedRoundIndex = -1
                pendingAnswers.clear()
                hostVoteCounts = listOf(0, 0, 0, 0)

                if (enableLanServer) {
                    val server = LocalLanWebServer(app, viewModelScope, lanDelegate)
                    val started = server.start()
                    started.onSuccess { baseUrl ->
                        lanServer = server
                        lanBaseUrl = baseUrl
                        lanJoinUrl = "$baseUrl/?code=$code"
                        lanServerError = null
                        val port = server.activePort
                        if (port != null) {
                            lanDiscovery = LanRoomDiscovery(app).also {
                                it.registerHostRoom(code, cleanHostName, port)
                            }
                        }
                    }.onFailure { err ->
                        lanBaseUrl = null
                        lanJoinUrl = null
                        lanServerError = err.message ?: "Could not start local Wi-Fi server."
                    }
                }
                startPresenceMonitorLocked()
                publishHostUiLocked()
            }
            voicePlayer?.prefetch()
        }
    }

    private fun initializeSoloSession(config: RoomSessionConfig.SoloSession) {
        viewModelScope.launch {
            stateMutex.withLock {
                val soloUid = "solo_${UUID.randomUUID().toString().take(8)}"
                val seed = System.nanoTime() xor clockMs()
                val sampled = DotaQuizEngine.sampleQuestionIds(
                    roundCount = config.roundCount,
                    filter = config.attributeFilter,
                    random = kotlin.random.Random(seed)
                )
                val cleanName = LanProtocolValidator.peerText(config.playerName, "You", maxLen = 24)
                val room = LocalRoomState(
                    code = "SOLO00",
                    hostUid = soloUid,
                    hostName = cleanName,
                    hostParticipating = true,
                    isSolo = true,
                    status = RoomStatus.LOBBY,
                    roundCount = sampled.size,
                    timeLimitSec = config.timeLimitSec.coerceIn(10, 20),
                    attributeFilter = config.attributeFilter,
                    currentQuestionIndex = 0,
                    matchSeed = seed,
                    matchGeneration = 1,
                    questionIds = sampled
                )
                hostRoom = room
                hostPlayers = listOf(
                    LocalPlayer(
                        uid = soloUid,
                        displayName = cleanName,
                        avatar = config.playerAvatar,
                        clientType = ClientType.HOST,
                        connected = true
                    )
                )
                hostAppliedRoundIndex = -1
                pendingAnswers.clear()
                hostVoteCounts = listOf(0, 0, 0, 0)
                transitionHostPhaseLocked(RoomStatus.GET_READY, 0)
            }
            voicePlayer?.prefetch()
        }
    }

    // =========================================================================
    // Guest Client Initialization, Polling & Reconnect
    // =========================================================================

    private fun initializeJoinSession(config: RoomSessionConfig.JoinSession) {
        val parsed = LanProtocolValidator.parseLanAddress(config.serverBaseUrl)
        clientBaseUrl = parsed?.baseUrl ?: LocalLanClient.normalizeBaseUrl(config.serverBaseUrl)
        clientRoomCode = config.roomCode?.trim()?.uppercase()?.takeIf { it.length == 6 }
            ?: parsed?.roomCode.orEmpty()
        clientDisplayName = LanProtocolValidator.peerText(config.playerName, "Dota Hero", maxLen = 24)
        clientAvatar = config.playerAvatar
        connectClient(isRetry = false)
    }

    fun retryConnection() {
        if (sessionConfig !is RoomSessionConfig.JoinSession) return
        connectClient(isRetry = true)
    }

    private fun connectClient(isRetry: Boolean) {
        clientPollJob?.cancel()
        clientInvalidSnapshots = 0
        clientConsecutiveErrors = 0
        if (!isRetry) {
            _uiState.value = UiState.Loading
        }
        clientPollJob = viewModelScope.launch {
            val savedToken = prefsStore.getResumeToken(clientBaseUrl, clientRoomCode.ifBlank { null })
                ?: clientToken.ifBlank { null }
            val joinResult = LocalLanClient.joinRoom(
                baseUrl = clientBaseUrl,
                roomCode = clientRoomCode.ifBlank { null },
                displayName = clientDisplayName,
                avatar = clientAvatar,
                resumeToken = savedToken
            )
            joinResult.onFailure { err ->
                handleClientTerminalOrRetryableJoinError(err)
                return@launch
            }
            val joined = joinResult.getOrThrow()
            clientUid = joined.playerId
            clientToken = joined.token
            clientRoomCode = joined.roomCode
            clientLastMatchGen = joined.matchGeneration
            prefsStore.saveResumeToken(clientBaseUrl, clientRoomCode, clientToken)
            startClientPollingLoop()
        }
    }

    private fun handleClientTerminalOrRetryableJoinError(err: Throwable) {
        val clientErr = (err as? LanClientException)?.error
        when (clientErr) {
            is LanClientError.RemovedByHost -> {
                prefsStore.clearResumeToken(clientBaseUrl, clientRoomCode)
                _uiState.value = UiState.Error(
                    title = "Removed from room",
                    message = clientErr.userMessage,
                    canRetry = false
                )
            }
            is LanClientError.RoomClosed -> {
                prefsStore.clearResumeToken(clientBaseUrl, clientRoomCode)
                _uiState.value = UiState.Error(
                    title = "Room closed",
                    message = clientErr.userMessage,
                    canRetry = false
                )
            }
            is LanClientError.IncompatibleProtocol -> {
                _uiState.value = UiState.Error(
                    title = "Incompatible host",
                    message = clientErr.userMessage,
                    canRetry = false
                )
            }
            is LanClientError.WrongRoom -> {
                _uiState.value = UiState.Error(
                    title = "Wrong room",
                    message = clientErr.userMessage,
                    canRetry = false
                )
            }
            is LanClientError.Rejected -> {
                _uiState.value = UiState.Error(
                    title = "Couldn't join room",
                    message = clientErr.userMessage,
                    canRetry = false
                )
            }
            else -> {
                _uiState.value = UiState.Error(
                    title = "Couldn't connect",
                    message = clientErr?.userMessage
                        ?: "Could not reach Host at $clientBaseUrl. Make sure both phones are on the same Wi-Fi.",
                    canRetry = true
                )
            }
        }
    }

    private suspend fun startClientPollingLoop() {
        while (viewModelScope.isActive && !isClosed) {
            val res = LocalLanClient.fetchState(
                baseUrl = clientBaseUrl,
                roomCode = clientRoomCode,
                token = clientToken,
                expectedUid = clientUid
            )
            res.onSuccess { snap ->
                clientConsecutiveErrors = 0
                clientInvalidSnapshots = 0
                // Clear local lock-in when round changes, rematch happens, or returning to LOBBY
                if (snap.room.matchGeneration != clientLastMatchGen ||
                    snap.room.status == RoomStatus.LOBBY ||
                    snap.room.status != RoomStatus.QUESTION ||
                    snap.room.currentQuestionIndex != clientLocalPickRound
                ) {
                    clientLastMatchGen = snap.room.matchGeneration
                    if (snap.room.status != RoomStatus.QUESTION || snap.room.currentQuestionIndex != clientLocalPickRound) {
                        clientLocalPickRound = -1
                        clientLocalPickIndex = null
                    }
                }
                val me = snap.players.firstOrNull { it.uid == clientUid }
                val confirmedPick = if (snap.room.status == RoomStatus.QUESTION && me != null && me.answered && me.lastAnswerIndex in 0..3) {
                    me.lastAnswerIndex
                } else {
                    clientLocalPickIndex
                }
                val prevError = (_uiState.value as? UiState.Success)?.data?.actionError
                _uiState.value = UiState.Success(
                    LiveRoomUiData(
                        room = snap.room,
                        players = snap.players,
                        currentUid = clientUid,
                        isHost = false,
                        isSolo = false,
                        currentQuestion = snap.question,
                        remainingMs = snap.remainingMs,
                        phaseMs = snap.room.phaseMs,
                        connectionState = ClientConnectionState.Connected,
                        localPickedIndex = confirmedPick,
                        actionBusy = false,
                        actionError = prevError
                    )
                )
                delay(450L)
            }.onFailure { err ->
                val clientErr = (err as? LanClientException)?.error
                when (clientErr) {
                    is LanClientError.RemovedByHost -> {
                        prefsStore.clearResumeToken(clientBaseUrl, clientRoomCode)
                        _uiState.value = UiState.Error(
                            title = "Removed from room",
                            message = clientErr.userMessage,
                            canRetry = false
                        )
                        return
                    }
                    is LanClientError.RoomClosed -> {
                        prefsStore.clearResumeToken(clientBaseUrl, clientRoomCode)
                        _uiState.value = UiState.Error(
                            title = "Room closed",
                            message = clientErr.userMessage,
                            canRetry = false
                        )
                        return
                    }
                    is LanClientError.WrongRoom -> {
                        prefsStore.clearResumeToken(clientBaseUrl, clientRoomCode)
                        _uiState.value = UiState.Error(
                            title = "Wrong room",
                            message = clientErr.userMessage,
                            canRetry = false
                        )
                        return
                    }
                    is LanClientError.IncompatibleProtocol -> {
                        clientInvalidSnapshots++
                        if (clientInvalidSnapshots >= MAX_INVALID_SNAPSHOTS) {
                            _uiState.value = UiState.Error(
                                title = "Incompatible host",
                                message = clientErr.userMessage,
                                canRetry = false
                            )
                            return
                        }
                        delay(600L)
                    }
                    else -> {
                        clientConsecutiveErrors++
                        val existing = (_uiState.value as? UiState.Success)?.data
                        if (existing != null && clientConsecutiveErrors <= MAX_RECONNECT_ATTEMPTS) {
                            _uiState.value = UiState.Success(
                                existing.copy(
                                    connectionState = ClientConnectionState.Reconnecting(
                                        attempt = clientConsecutiveErrors,
                                        maxAttempts = MAX_RECONNECT_ATTEMPTS
                                    )
                                )
                            )
                            delay(RECONNECT_BACKOFF_MS)
                        } else {
                            _uiState.value = UiState.Error(
                                title = "Connection lost",
                                message = "Lost connection to the Host on local Wi-Fi. Tap Retry to rejoin with your score intact.",
                                canRetry = true
                            )
                            return
                        }
                    }
                }
            }
        }
    }

    // =========================================================================
    // Public Actions (Host, Solo, Guest)
    // =========================================================================

    fun startMatch() {
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.status != RoomStatus.LOBBY) return@withLock
                if (hostPlayers.isEmpty()) {
                    setActionErrorLocked("Wait for at least one player to join before starting.")
                    return@withLock
                }
                hostAppliedRoundIndex = -1
                pendingAnswers.clear()
                hostVoteCounts = listOf(0, 0, 0, 0)
                transitionHostPhaseLocked(RoomStatus.GET_READY, 0)
            }
        }
    }

    fun submitMyAnswer(answerIndex: Int) {
        if (answerIndex !in 0..3) return
        val current = (_uiState.value as? UiState.Success)?.data ?: return
        if (current.room.status != RoomStatus.QUESTION) return
        if (current.myPlayer == null) return

        if (current.isHost) {
            viewModelScope.launch {
                stateMutex.withLock {
                    val room = hostRoom ?: return@withLock
                    val err = recordPendingAnswerLocked(
                        uid = room.hostUid,
                        roundIndex = room.currentQuestionIndex,
                        answerIndex = answerIndex,
                        matchGeneration = room.matchGeneration
                    )
                    if (err != null) setActionErrorLocked(err)
                }
            }
        } else {
            val roundIdx = current.room.currentQuestionIndex
            if (clientLocalPickRound == roundIdx && clientLocalPickIndex != null) return
            clientLocalPickRound = roundIdx
            clientLocalPickIndex = answerIndex
            _uiState.value = UiState.Success(current.copy(localPickedIndex = answerIndex, actionBusy = true))

            viewModelScope.launch {
                val res = LocalLanClient.submitAnswer(
                    baseUrl = clientBaseUrl,
                    roomCode = clientRoomCode,
                    token = clientToken,
                    playerId = clientUid,
                    roundIndex = roundIdx,
                    answerIndex = answerIndex,
                    matchGeneration = current.room.matchGeneration
                )
                res.onFailure { err ->
                    clientLocalPickRound = -1
                    clientLocalPickIndex = null
                    val latest = (_uiState.value as? UiState.Success)?.data
                    if (latest != null) {
                        _uiState.value = UiState.Success(
                            latest.copy(
                                localPickedIndex = null,
                                actionBusy = false,
                                actionError = err.message ?: "Could not lock in answer."
                            )
                        )
                    }
                }.onSuccess {
                    val latest = (_uiState.value as? UiState.Success)?.data
                    if (latest != null) {
                        _uiState.value = UiState.Success(latest.copy(actionBusy = false))
                    }
                }
            }
        }
    }

    fun revealAnswer() {
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.status == RoomStatus.QUESTION) {
                    transitionHostPhaseLocked(RoomStatus.REVEAL, room.currentQuestionIndex)
                }
            }
        }
    }

    fun showStandings() {
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.status != RoomStatus.REVEAL) return@withLock
                val isLast = room.currentQuestionIndex + 1 >= room.questionIds.size
                transitionHostPhaseLocked(
                    if (isLast) RoomStatus.FINISHED else RoomStatus.LEADERBOARD,
                    room.currentQuestionIndex
                )
            }
        }
    }

    fun nextRound() {
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.status != RoomStatus.LEADERBOARD) return@withLock
                val nextIndex = room.currentQuestionIndex + 1
                if (nextIndex >= room.questionIds.size) {
                    transitionHostPhaseLocked(RoomStatus.FINISHED, room.currentQuestionIndex)
                } else {
                    transitionHostPhaseLocked(RoomStatus.GET_READY, nextIndex)
                }
            }
        }
    }

    fun kickPlayer(targetUid: String) {
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.isSolo) return@withLock
                val result = LobbyRoster.kick(room, hostPlayers, targetUid)
                if (result.isFailure) {
                    setActionErrorLocked(result.exceptionOrNull()?.message ?: "Unable to remove player.")
                    return@withLock
                }
                hostPlayers = result.getOrThrow()
                val revokedToken = uidToToken.remove(targetUid)
                if (revokedToken != null) {
                    tokenToUid.remove(revokedToken)
                    kickedTokens.add(revokedToken)
                }
                lastSeenByUid.remove(targetUid)
                publishHostUiLocked()
            }
        }
    }

    fun rematch() {
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.status != RoomStatus.FINISHED) return@withLock
                cancelHostTimersLocked()
                voicePlayer?.stop()
                lastAnnouncedVoiceRound = -1
                hostAppliedRoundIndex = -1
                pendingAnswers.clear()
                hostVoteCounts = listOf(0, 0, 0, 0)

                val newSeed = System.nanoTime() xor clockMs() xor (room.matchGeneration.toLong() shl 16)
                val sampled = DotaQuizEngine.sampleQuestionIds(
                    roundCount = room.roundCount,
                    filter = room.attributeFilter,
                    random = kotlin.random.Random(newSeed)
                )
                val resetPlayers = hostPlayers
                    .filter { it.uid == room.hostUid || it.connected }
                    .map { p ->
                        p.copy(
                            score = 0,
                            streak = 0,
                            bestStreak = 0,
                            correctCount = 0,
                            answered = false,
                            lastRoundIndex = -1,
                            lastAnswerIndex = -1,
                            lastAnswerCorrect = false,
                            lastRoundPoints = 0,
                            lastAnswerMs = -1L,
                            lastStreakBroken = false,
                            lastBasePoints = 0,
                            lastSpeedPoints = 0,
                            lastStreakPoints = 0
                        )
                    }
                // Drop stale tokens for disconnected guests removed on rematch
                val survivingUids = resetPlayers.map { it.uid }.toSet()
                val droppedUids = uidToToken.keys.filterNot { it in survivingUids }
                droppedUids.forEach { uid ->
                    uidToToken.remove(uid)?.let { tokenToUid.remove(it) }
                    lastSeenByUid.remove(uid)
                }

                hostPlayers = resetPlayers
                hostRoom = room.copy(
                    status = RoomStatus.LOBBY,
                    currentQuestionIndex = 0,
                    matchSeed = newSeed,
                    matchGeneration = room.matchGeneration + 1,
                    questionIds = sampled,
                    phaseMs = 0L,
                    answeredCount = 0,
                    activeCount = activePlayerCountLocked(room),
                    voteCounts = listOf(0, 0, 0, 0)
                )
                hostRemainingMs = 0L
                hostPhaseMs = 0L
                hostPhaseEndsAtMs = 0L

                if (room.isSolo) {
                    transitionHostPhaseLocked(RoomStatus.GET_READY, 0)
                } else {
                    hostPhaseSeq++
                    publishHostUiLocked()
                }
            }
        }
    }

    fun replayQuestionVoice() {
        voicePlayer?.replay()
    }

    fun toggleHostVoiceMute() {
        voicePlayer?.toggleMute()
    }

    fun clearActionError() {
        val current = _uiState.value as? UiState.Success ?: return
        _uiState.value = UiState.Success(current.data.copy(actionError = null))
    }

    fun leaveOrCloseRoom(onDone: () -> Unit) {
        viewModelScope.launch {
            isClosed = true
            if (sessionConfig is RoomSessionConfig.JoinSession && clientBaseUrl.isNotBlank() && clientToken.isNotBlank()) {
                prefsStore.clearResumeToken(clientBaseUrl, clientRoomCode)
                LocalLanClient.leaveRoom(clientBaseUrl, clientRoomCode, clientToken, clientUid)
            }
            cleanupAll()
            onDone()
        }
    }

    override fun onCleared() {
        super.onCleared()
        isClosed = true
        cleanupAll()
    }

    private fun cleanupAll() {
        phaseTimerJob?.cancel()
        fastRevealJob?.cancel()
        presenceJob?.cancel()
        clientPollJob?.cancel()
        hostRoom = null
        lanDiscovery?.unregisterHostRoom()
        lanDiscovery = null
        lanServer?.stop()
        lanServer = null
        voicePlayer?.release()
    }

    // =========================================================================
    // Authoritative Host State Machine (All callers MUST hold stateMutex)
    // =========================================================================

    private fun recordPendingAnswerLocked(
        uid: String,
        roundIndex: Int,
        answerIndex: Int,
        matchGeneration: Int?
    ): String? {
        val room = hostRoom ?: return LobbyRoster.ERROR_CLOSED
        if (matchGeneration != null && matchGeneration != room.matchGeneration) {
            return "That round belonged to the previous match."
        }
        if (room.status != RoomStatus.QUESTION) return "Voting is closed for this round."
        if (roundIndex != room.currentQuestionIndex) return "That round is no longer active."
        if (answerIndex !in 0..3) return "Invalid hero choice."
        val player = hostPlayers.firstOrNull { it.uid == uid } ?: return "You are not in this room."

        // Idempotent repeat submission: ignore quietly without mutating or leaking
        val existing = pendingAnswers[uid]
        if (existing != null && existing.roundIndex == roundIndex) {
            return null
        }

        val question = currentHostQuestionLocked(room) ?: return "Question unavailable."
        val totalMs = room.timeLimitSec * 1000L
        val elapsedMs = (clockMs() - hostQuestionStartedAtMs).coerceIn(0L, totalMs)
        val remaining = (totalMs - elapsedMs).coerceAtLeast(0L)
        val isCorrect = answerIndex == question.correctIndex
        val newStreak = if (isCorrect) player.streak + 1 else 0
        val breakdown = KahootScoring.computeRoundBreakdown(
            isCorrect = isCorrect,
            remainingMs = remaining,
            totalMs = totalMs,
            newStreak = newStreak
        )

        pendingAnswers[uid] = PendingAnswer(
            roundIndex = roundIndex,
            answerIndex = answerIndex,
            answerMs = elapsedMs,
            isCorrect = isCorrect,
            newStreak = newStreak,
            basePoints = breakdown.base,
            speedPoints = breakdown.speed,
            streakPoints = breakdown.streak,
            totalPoints = breakdown.total
        )

        // Publish ONLY lock-in flag (answered=true); keep score, streak, correctness, pick private until REVEAL!
        hostPlayers = hostPlayers.map { p ->
            if (p.uid == uid) p.copy(answered = true) else p
        }
        publishHostUiLocked()
        maybeScheduleFastRevealLocked()
        return null
    }

    private fun maybeScheduleFastRevealLocked() {
        val room = hostRoom ?: return
        if (room.status != RoomStatus.QUESTION) return
        if (fastRevealJob?.isActive == true) return

        val activePlayers = hostPlayers.filter { it.uid == room.hostUid || it.connected }
        if (activePlayers.isEmpty()) return
        val allAnswered = activePlayers.all { p ->
            pendingAnswers[p.uid]?.roundIndex == room.currentQuestionIndex
        }
        if (!allAnswered) return

        val seq = hostPhaseSeq
        val roundIdx = room.currentQuestionIndex
        fastRevealJob = viewModelScope.launch {
            if (timingConfig.fastRevealMs > 0L) {
                delay(timingConfig.fastRevealMs)
            }
            stateMutex.withLock {
                val r = hostRoom ?: return@withLock
                if (hostPhaseSeq == seq && r.status == RoomStatus.QUESTION && r.currentQuestionIndex == roundIdx) {
                    transitionHostPhaseLocked(RoomStatus.REVEAL, roundIdx)
                }
            }
        }
    }

    private fun transitionHostPhaseLocked(newStatus: RoomStatus, roundIndex: Int) {
        val room = hostRoom ?: return
        cancelHostTimersLocked()
        hostPhaseSeq++
        val seq = hostPhaseSeq

        when (newStatus) {
            RoomStatus.GET_READY -> {
                pendingAnswers.clear()
                hostVoteCounts = listOf(0, 0, 0, 0)
                hostPlayers = hostPlayers.map { it.copy(answered = false) }
                val dur = timingConfig.getReadyMs
                hostRoom = room.copy(
                    status = RoomStatus.GET_READY,
                    currentQuestionIndex = roundIndex,
                    phaseMs = dur,
                    answeredCount = 0,
                    activeCount = activePlayerCountLocked(room),
                    voteCounts = listOf(0, 0, 0, 0)
                )
                hostPhaseMs = dur
                hostRemainingMs = dur
                hostPhaseEndsAtMs = if (dur > 0L) clockMs() + dur else 0L
                voicePlayer?.stop()
                publishHostUiLocked()
                schedulePhaseTimerLocked(seq, dur) {
                    transitionHostPhaseLocked(RoomStatus.QUESTION, roundIndex)
                }
            }

            RoomStatus.QUESTION -> {
                pendingAnswers.clear()
                hostVoteCounts = listOf(0, 0, 0, 0)
                hostPlayers = hostPlayers.map { it.copy(answered = false) }
                val dur = room.timeLimitSec * 1000L
                val now = clockMs()
                hostQuestionStartedAtMs = now
                hostRoom = room.copy(
                    status = RoomStatus.QUESTION,
                    currentQuestionIndex = roundIndex,
                    phaseMs = dur,
                    answeredCount = 0,
                    activeCount = activePlayerCountLocked(room),
                    voteCounts = listOf(0, 0, 0, 0)
                )
                hostPhaseMs = dur
                hostRemainingMs = dur
                hostPhaseEndsAtMs = now + dur
                publishHostUiLocked()

                val q = currentHostQuestionLocked(hostRoom!!)
                if (q != null && lastAnnouncedVoiceRound != roundIndex) {
                    lastAnnouncedVoiceRound = roundIndex
                    voicePlayer?.playQuestionVoice(q.quoteId, q.quote)
                }
                schedulePhaseTimerLocked(seq, dur) {
                    transitionHostPhaseLocked(RoomStatus.REVEAL, roundIndex)
                }
            }

            RoomStatus.REVEAL -> {
                applyRoundResultsOnceLocked(roundIndex)
                val dur = timingConfig.revealDuration(room.isSolo)
                val isLast = roundIndex + 1 >= room.questionIds.size
                hostRoom = room.copy(
                    status = RoomStatus.REVEAL,
                    currentQuestionIndex = roundIndex,
                    phaseMs = dur,
                    answeredCount = answeredCountLocked(room),
                    activeCount = activePlayerCountLocked(room),
                    voteCounts = hostVoteCounts
                )
                hostPhaseMs = dur
                hostRemainingMs = dur
                hostPhaseEndsAtMs = if (dur > 0L) clockMs() + dur else 0L
                publishHostUiLocked()
                schedulePhaseTimerLocked(seq, dur) {
                    transitionHostPhaseLocked(
                        if (isLast) RoomStatus.FINISHED else RoomStatus.LEADERBOARD,
                        roundIndex
                    )
                }
            }

            RoomStatus.LEADERBOARD -> {
                val dur = timingConfig.leaderboardDuration(room.isSolo)
                hostRoom = room.copy(
                    status = RoomStatus.LEADERBOARD,
                    currentQuestionIndex = roundIndex,
                    phaseMs = dur,
                    voteCounts = hostVoteCounts
                )
                hostPhaseMs = dur
                hostRemainingMs = dur
                hostPhaseEndsAtMs = if (dur > 0L) clockMs() + dur else 0L
                publishHostUiLocked()
                schedulePhaseTimerLocked(seq, dur) {
                    val nextIdx = roundIndex + 1
                    if (nextIdx >= room.questionIds.size) {
                        transitionHostPhaseLocked(RoomStatus.FINISHED, roundIndex)
                    } else {
                        transitionHostPhaseLocked(RoomStatus.GET_READY, nextIdx)
                    }
                }
            }

            RoomStatus.FINISHED -> {
                voicePlayer?.stop()
                hostPlayers = PlayerRanking.sortPlayers(hostPlayers)
                hostRoom = room.copy(
                    status = RoomStatus.FINISHED,
                    currentQuestionIndex = roundIndex,
                    phaseMs = 0L,
                    voteCounts = hostVoteCounts
                )
                hostPhaseMs = 0L
                hostRemainingMs = 0L
                hostPhaseEndsAtMs = 0L
                publishHostUiLocked()
            }

            RoomStatus.LOBBY -> {
                hostRoom = room.copy(status = RoomStatus.LOBBY, phaseMs = 0L)
                hostPhaseMs = 0L
                hostRemainingMs = 0L
                hostPhaseEndsAtMs = 0L
                publishHostUiLocked()
            }
        }
    }

    /**
     * Applies queued answers for [roundIndex] exactly once, breaking streaks on wrong or missed answers,
     * computing vote counts, sorting with consistent tie order, and triggering the highest newly reached
     * killstreak announcer milestone (2..10).
     */
    private fun applyRoundResultsOnceLocked(roundIndex: Int) {
        if (hostAppliedRoundIndex == roundIndex) return
        hostAppliedRoundIndex = roundIndex

        val counts = IntArray(4)
        var highestMilestone = 0

        val updated = hostPlayers.map { player ->
            val pending = pendingAnswers[player.uid]?.takeIf { it.roundIndex == roundIndex }
            if (pending != null) {
                if (pending.answerIndex in 0..3) counts[pending.answerIndex]++
                if (pending.isCorrect) {
                    if (pending.newStreak in 2..10 && pending.newStreak > highestMilestone) {
                        highestMilestone = pending.newStreak
                    }
                    player.copy(
                        score = player.score + pending.totalPoints,
                        streak = pending.newStreak,
                        bestStreak = maxOf(player.bestStreak, pending.newStreak),
                        correctCount = player.correctCount + 1,
                        answered = true,
                        lastRoundIndex = roundIndex,
                        lastAnswerIndex = pending.answerIndex,
                        lastAnswerCorrect = true,
                        lastRoundPoints = pending.totalPoints,
                        lastAnswerMs = pending.answerMs,
                        lastStreakBroken = false,
                        lastBasePoints = pending.basePoints,
                        lastSpeedPoints = pending.speedPoints,
                        lastStreakPoints = pending.streakPoints
                    )
                } else {
                    player.copy(
                        streak = 0,
                        answered = true,
                        lastRoundIndex = roundIndex,
                        lastAnswerIndex = pending.answerIndex,
                        lastAnswerCorrect = false,
                        lastRoundPoints = 0,
                        lastAnswerMs = pending.answerMs,
                        lastStreakBroken = player.streak >= 2,
                        lastBasePoints = 0,
                        lastSpeedPoints = 0,
                        lastStreakPoints = 0
                    )
                }
            } else {
                // Missed / timed out: breaks active streak
                player.copy(
                    streak = 0,
                    answered = false,
                    lastRoundIndex = -1,
                    lastAnswerIndex = -1,
                    lastAnswerCorrect = false,
                    lastRoundPoints = 0,
                    lastAnswerMs = -1L,
                    lastStreakBroken = player.streak >= 2,
                    lastBasePoints = 0,
                    lastSpeedPoints = 0,
                    lastStreakPoints = 0
                )
            }
        }

        hostPlayers = PlayerRanking.sortPlayers(updated)
        hostVoteCounts = counts.toList()
        pendingAnswers.clear()

        if (highestMilestone >= 2) {
            voicePlayer?.playKillstreak(highestMilestone)
        }
    }

    private fun schedulePhaseTimerLocked(
        seq: Long,
        durationMs: Long,
        onExpireLocked: () -> Unit
    ) {
        if (durationMs <= 0L) return
        phaseTimerJob = viewModelScope.launch {
            while (isActive && !isClosed) {
                val rem = (hostPhaseEndsAtMs - clockMs()).coerceAtLeast(0L)
                stateMutex.withLock {
                    if (hostPhaseSeq != seq) return@launch
                    hostRemainingMs = rem
                    publishHostUiLocked()
                    if (rem <= 0L) {
                        onExpireLocked()
                        return@launch
                    }
                }
                delay(100L)
            }
        }
    }

    private fun cancelHostTimersLocked() {
        phaseTimerJob?.cancel()
        phaseTimerJob = null
        fastRevealJob?.cancel()
        fastRevealJob = null
    }

    private fun startPresenceMonitorLocked() {
        presenceJob?.cancel()
        presenceJob = viewModelScope.launch {
            while (isActive && !isClosed) {
                delay(1_000L)
                stateMutex.withLock {
                    val room = hostRoom ?: return@withLock
                    if (room.isSolo) return@withLock
                    val now = clockMs()
                    var changed = false
                    hostPlayers = hostPlayers.map { p ->
                        if (p.uid == room.hostUid) {
                            p
                        } else {
                            val seen = lastSeenByUid[p.uid] ?: now
                            val shouldBeConnected = (now - seen) <= STALE_PLAYER_MS
                            if (p.connected != shouldBeConnected) {
                                changed = true
                                p.copy(connected = shouldBeConnected)
                            } else {
                                p
                            }
                        }
                    }
                    if (changed) {
                        publishHostUiLocked()
                        maybeScheduleFastRevealLocked()
                    }
                }
            }
        }
    }

    private fun touchGuestLocked(uid: String) {
        lastSeenByUid[uid] = clockMs()
        if (hostPlayers.any { it.uid == uid && !it.connected }) {
            hostPlayers = hostPlayers.map { if (it.uid == uid) it.copy(connected = true) else it }
            publishHostUiLocked()
        }
    }

    private fun currentHostQuestionLocked(room: LocalRoomState): ResolvedQuestion? {
        val quoteId = room.questionIds.getOrNull(room.currentQuestionIndex) ?: return null
        return DotaQuizEngine.resolveQuestion(
            questionId = quoteId,
            matchSeed = room.matchSeed,
            roundIndex = room.currentQuestionIndex
        )
    }

    private fun activePlayerCountLocked(room: LocalRoomState): Int =
        hostPlayers.count { it.uid == room.hostUid || it.connected }

    private fun answeredCountLocked(room: LocalRoomState): Int =
        if (room.status == RoomStatus.QUESTION) {
            pendingAnswers.values.count { it.roundIndex == room.currentQuestionIndex }
        } else {
            hostPlayers.count { it.lastRoundIndex == room.currentQuestionIndex && it.lastAnswerIndex in 0..3 }
        }

    private fun setActionErrorLocked(message: String) {
        val current = _uiState.value as? UiState.Success ?: return
        _uiState.value = UiState.Success(current.data.copy(actionError = message))
    }

    private fun publishHostUiLocked() {
        val room = hostRoom ?: return
        val resolvedQ = currentHostQuestionLocked(room)
        val revealAnswer = room.status == RoomStatus.REVEAL
        val displayQ = if (room.status == RoomStatus.QUESTION || room.status == RoomStatus.REVEAL) {
            resolvedQ?.toDisplayQuestion(revealAnswer = revealAnswer)
        } else {
            null
        }
        val active = activePlayerCountLocked(room)
        val answered = answeredCountLocked(room)
        val hostPick = if (room.status == RoomStatus.QUESTION) {
            pendingAnswers[room.hostUid]?.takeIf { it.roundIndex == room.currentQuestionIndex }?.answerIndex
        } else {
            null
        }
        val updatedRoom = room.copy(
            phaseMs = hostPhaseMs,
            activeCount = active,
            answeredCount = answered,
            voteCounts = if (room.status == RoomStatus.REVEAL) hostVoteCounts else listOf(0, 0, 0, 0)
        )
        hostRoom = updatedRoom
        val prevError = (_uiState.value as? UiState.Success)?.data?.actionError
        _uiState.value = UiState.Success(
            LiveRoomUiData(
                room = updatedRoom,
                players = hostPlayers,
                currentUid = room.hostUid,
                isHost = true,
                isSolo = room.isSolo,
                currentQuestion = displayQ,
                remainingMs = hostRemainingMs,
                phaseMs = hostPhaseMs,
                lanServerUrl = lanBaseUrl,
                lanJoinUrl = lanJoinUrl,
                lanServerError = lanServerError,
                hostVoiceState = voicePlayer?.state?.value ?: HostVoiceUiState(),
                connectionState = ClientConnectionState.Connected,
                localPickedIndex = hostPick,
                actionBusy = false,
                actionError = prevError
            )
        )
    }

    private fun generateGuestUid(clientType: ClientType): String {
        val prefix = if (clientType == ClientType.WEB) "web_" else "app_"
        return prefix + UUID.randomUUID().toString().replace("-", "").take(10)
    }

    private fun generateSessionToken(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_RECONNECT_ATTEMPTS = 5
        const val RECONNECT_BACKOFF_MS = 1_500L
        const val MAX_INVALID_SNAPSHOTS = 3
    }
}
