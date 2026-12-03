package com.example.viewmodel

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.audio.HostVoicePlayer
import com.example.audio.HostVoiceUiState
import com.example.audio.KillstreakAnnouncer
import com.example.data.dota.AttributeFilter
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
import com.example.data.local.NO_VOTES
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
import com.example.web.LanJoinResponse
import com.example.web.LanProtocolValidator
import com.example.web.LanRoomDiscovery
import com.example.web.LanStateOutcome
import com.example.web.LanStateSnapshot
import com.example.web.LocalLanClient
import com.example.web.LocalLanWebServer
import com.example.web.ValidatedLanSnapshot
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
 * 2) Local Wi-Fi Guest (validated snapshots, private resume token, bounded reconnect/rejoin, rematch lock reset)
 * 3) Solo Practice (100% local, zero networking, starts directly at GET_READY, plays voices on-device)
 *
 * All host timing (scoring, phase deadlines, presence) uses [clockMs], a monotonic clock.
 */
class LiveRoomViewModel(
    private val sessionConfig: RoomSessionConfig,
    appContext: Context,
    private val timingConfig: PhaseTimingConfig = PhaseTimingConfig(),
    private val enableLanServer: Boolean = true,
    private val enableAudio: Boolean = true,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val enableDiscovery: Boolean = true,
    private val lanPortRange: IntRange? = null,
    private val lanAddressProvider: () -> String? = LocalLanWebServer::detectLocalLanIp,
    private val clientPollIntervalMs: Long = CLIENT_POLL_MS,
    /** Told each streak (2..10) this device announces, even with [enableAudio] off. For tests. */
    private val streakCueObserver: (streak: Int) -> Unit = {}
) : ViewModel() {

    private val app = appContext.applicationContext
    private val prefsStore = PlayerPrefsStore(app)
    private val stateMutex = Mutex()
    private val secureRandom = SecureRandom()

    private val _uiState = MutableStateFlow<UiState<LiveRoomUiData>>(UiState.Loading)
    val uiState: StateFlow<UiState<LiveRoomUiData>> = _uiState.asStateFlow()

    private val voicePlayer: HostVoicePlayer? = when {
        !enableAudio -> null
        sessionConfig is RoomSessionConfig.HostSession ->
            HostVoicePlayer(app, viewModelScope, soundOff = !sessionConfig.soundEnabled)
        sessionConfig is RoomSessionConfig.SoloSession ->
            HostVoicePlayer(app, viewModelScope, soundOff = !sessionConfig.soundEnabled)
        else -> null
    }

    /** A joined phone's own streak cue at the reveal. Hero voices stay on the Host. */
    private val clientAnnouncer: KillstreakAnnouncer? =
        if (enableAudio && sessionConfig is RoomSessionConfig.JoinSession) KillstreakAnnouncer(app) else null

    // ---- Authoritative Host / Solo state (mutated only under stateMutex) ----
    private var hostRoom: LocalRoomState? = null
    private var hostPlayers: List<LocalPlayer> = emptyList()
    private var hostRemainingMs: Long = 0L
    private var hostPhaseMs: Long = 0L
    private var hostPhaseEndsAtMs: Long = 0L
    private var hostQuestionStartedAtMs: Long = 0L
    private var hostAppliedRoundIndex: Int = -1
    private var hostPhaseSeq: Long = 0L
    private var hostVoteCounts: List<Int> = NO_VOTES
    private val pendingAnswers = mutableMapOf<String, PendingAnswer>()
    private val tokenToUid = mutableMapOf<String, String>()
    private val uidToToken = mutableMapOf<String, String>()
    private val kickedTokens = mutableSetOf<String>()
    private val lastSeenByUid = mutableMapOf<String, Long>()

    /** Guests who left mid-match on purpose. Only an authenticated rejoin could bring them back. */
    private val departedUids = mutableSetOf<String>()
    private var lastAnnouncedVoiceRound: Int = -1
    private var lastAnnouncedVoiceGeneration: Int = -1

    private var lanServer: LocalLanWebServer? = null
    private var lanDiscovery: LanRoomDiscovery? = null
    private var lanBaseUrl: String? = null
    private var lanJoinUrl: String? = null
    private var lanServerError: String? = null

    private var phaseTimerJob: Job? = null
    private var fastRevealJob: Job? = null
    private var presenceJob: Job? = null

    // ---- Guest Client state (main thread only) ----
    private var clientPollJob: Job? = null
    private var clientEpoch: Int = 0
    private var clientBaseUrl: String = ""
    private var clientRoomCode: String = ""
    private var clientExplicitCode: String? = null
    private var clientUid: String = ""
    private var clientToken: String = ""
    private var clientDisplayName: String = ""
    private var clientAvatar: HeroAttribute = HeroAttribute.STRENGTH
    private var clientLocalPickRound: Int = -1
    private var clientLocalPickGen: Int = -1
    private var clientLocalPickIndex: Int? = null

    @Volatile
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
            if (token.isNotEmpty() && (requesterUid == null || hostPlayers.none { it.uid == requesterUid })) {
                // Unknown token, or a lobby guest whose slot was freed: never fall back to an anonymous view.
                return@withLock LanStateOutcome.SessionExpired()
            }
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
            LanStateOutcome.Snapshot(
                LanStateSnapshot(
                    room = room,
                    players = hostPlayers,
                    question = currentQ,
                    remainingMs = liveRem,
                    phaseMs = hostPhaseMs,
                    voteCounts = if (room.status == RoomStatus.REVEAL) hostVoteCounts else NO_VOTES,
                    answeredCount = answeredCountLocked(room),
                    activeCount = activeCountLocked(room),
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
            if (room.isSolo) return@withLock LanJoinOutcome.Rejected(LobbyRoster.ERROR_CLOSED, "closed")
            if (!resumeToken.isNullOrBlank() && resumeToken in kickedTokens) {
                return@withLock LanJoinOutcome.Removed()
            }
            val existingUid = resumeToken?.let { tokenToUid[it] }
            val uid = existingUid ?: generateGuestUid(clientType)
            val token = if (existingUid != null) resumeToken else generateSessionToken()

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
                    LobbyRoster.ERROR_STARTED -> if (!resumeToken.isNullOrBlank()) "session_expired" else "started"
                    else -> "rejected"
                }
                return@withLock LanJoinOutcome.Rejected(msg, reason)
            }
            hostPlayers = admitted.getOrThrow()
            departedUids.remove(uid)
            tokenToUid[token] = uid
            uidToToken[uid] = token
            lastSeenByUid[uid] = clockMs()
            publishHostUiLocked()
            maybeScheduleFastRevealLocked()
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
            if (hostPlayers.none { it.uid == uid }) {
                return@withLock LanAnswerOutcome.Rejected("Your session in this room has expired.", "session_expired", 401)
            }
            touchGuestLocked(uid)
            val err = recordPendingAnswerLocked(
                uid = uid,
                roundIndex = roundIndex,
                answerIndex = answerIndex,
                matchGeneration = matchGeneration
            )
            if (err != null) {
                LanAnswerOutcome.Rejected(err.message, err.reason, 409)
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
                // An explicit leave revokes the session either way; only standings survive mid-match.
                tokenToUid.remove(token)
                uidToToken.remove(uid)
                lastSeenByUid.remove(uid)
                if (room.status == RoomStatus.LOBBY) {
                    hostPlayers = hostPlayers.filterNot { it.uid == uid }
                } else {
                    departedUids.add(uid)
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

    private fun str(@StringRes id: Int, vararg args: Any): String = app.getString(id, *args)

    // =========================================================================
    // Host & Solo Initialization
    // =========================================================================

    private fun initializeHostSession(config: RoomSessionConfig.HostSession) {
        viewModelScope.launch {
            stateMutex.withLock {
                if (isClosed) return@withLock
                val hostUid = "host_${UUID.randomUUID().toString().take(8)}"
                val code = DotaQuizEngine.generateRoomCode()
                val cleanHostName = LanProtocolValidator.peerText(config.hostName, "Arena Host", maxLen = 24)
                hostRoom = newMatchRoom(
                    code = code,
                    hostUid = hostUid,
                    hostName = cleanHostName,
                    hostParticipating = config.hostParticipating,
                    soundOn = config.soundEnabled,
                    isSolo = false,
                    roundCount = config.roundCount,
                    timeLimitSec = config.timeLimitSec,
                    attributeFilter = config.attributeFilter
                )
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
                resetRoundStateLocked()

                if (enableLanServer) {
                    val server = LocalLanWebServer(
                        app,
                        viewModelScope,
                        lanDelegate,
                        portRange = lanPortRange ?: LocalLanWebServer.DEFAULT_PORTS,
                        addressProvider = lanAddressProvider
                    )
                    server.start().onSuccess { address ->
                        lanServer = server
                        applyInviteAddressLocked(address.inviteBaseUrl, code)
                        if (enableDiscovery) {
                            lanDiscovery = runCatching {
                                LanRoomDiscovery(app).also { it.registerHostRoom(code, cleanHostName, address.port) }
                            }.getOrNull()
                        }
                    }.onFailure { err ->
                        lanBaseUrl = null
                        lanJoinUrl = null
                        lanServerError = err.message ?: str(R.string.lan_error_server_failed)
                    }
                }
                startPresenceMonitorLocked()
                publishHostUiLocked()
            }
            voicePlayer?.prefetch()
        }
    }

    /** Only a reachable LAN address becomes a shareable link/QR; otherwise the lobby says why. */
    private fun applyInviteAddressLocked(inviteBaseUrl: String?, code: String) {
        lanBaseUrl = inviteBaseUrl
        lanJoinUrl = inviteBaseUrl?.let { "$it/?code=$code" }
        lanServerError = if (inviteBaseUrl == null) str(R.string.lan_invite_unavailable) else null
    }

    private fun initializeSoloSession(config: RoomSessionConfig.SoloSession) {
        viewModelScope.launch {
            stateMutex.withLock {
                if (isClosed) return@withLock
                val soloUid = "solo_${UUID.randomUUID().toString().take(8)}"
                val cleanName = LanProtocolValidator.peerText(config.playerName, "You", maxLen = 24)
                hostRoom = newMatchRoom(
                    code = "SOLO00",
                    hostUid = soloUid,
                    hostName = cleanName,
                    hostParticipating = true,
                    soundOn = config.soundEnabled,
                    isSolo = true,
                    roundCount = config.roundCount,
                    timeLimitSec = config.timeLimitSec,
                    attributeFilter = config.attributeFilter
                )
                hostPlayers = listOf(
                    LocalPlayer(
                        uid = soloUid,
                        displayName = cleanName,
                        avatar = config.playerAvatar,
                        clientType = ClientType.HOST,
                        connected = true
                    )
                )
                resetRoundStateLocked()
                transitionHostPhaseLocked(RoomStatus.GET_READY, 0)
            }
        }
    }

    /** A fresh lobby with its own seed and sampled rounds. */
    private fun newMatchRoom(
        code: String,
        hostUid: String,
        hostName: String,
        hostParticipating: Boolean,
        soundOn: Boolean,
        isSolo: Boolean,
        roundCount: Int,
        timeLimitSec: Int,
        attributeFilter: AttributeFilter
    ): LocalRoomState {
        val seed = System.nanoTime() xor System.currentTimeMillis()
        val sampled = DotaQuizEngine.sampleQuestionIds(
            roundCount = roundCount,
            filter = attributeFilter,
            random = kotlin.random.Random(seed)
        )
        return LocalRoomState(
            code = code,
            hostUid = hostUid,
            hostName = hostName,
            hostParticipating = hostParticipating,
            soundOn = soundOn,
            isSolo = isSolo,
            status = RoomStatus.LOBBY,
            roundCount = sampled.size,
            timeLimitSec = timeLimitSec.coerceIn(10, 20),
            attributeFilter = attributeFilter,
            currentQuestionIndex = 0,
            matchSeed = seed,
            matchGeneration = 1,
            questionIds = sampled
        )
    }

    // =========================================================================
    // Guest Client Initialization, Polling & Reconnect
    // =========================================================================

    private fun initializeJoinSession(config: RoomSessionConfig.JoinSession) {
        val parsed = LanProtocolValidator.parseLanAddress(config.serverBaseUrl)
        clientBaseUrl = parsed?.baseUrl ?: LocalLanClient.normalizeBaseUrl(config.serverBaseUrl)
        // A code inside a pasted link wins over anything the hub resolved for a different target.
        clientExplicitCode = parsed?.roomCode
            ?: config.roomCode?.trim()?.uppercase()?.takeIf { ROOM_CODE.matches(it) }
        clientRoomCode = clientExplicitCode.orEmpty()
        clientDisplayName = LanProtocolValidator.peerText(config.playerName, "Dota Hero", maxLen = 24)
        clientAvatar = config.playerAvatar
        connectClient(isRetry = false)
    }

    fun retryConnection() {
        if (sessionConfig !is RoomSessionConfig.JoinSession || isClosed) return
        connectClient(isRetry = true)
    }

    private fun connectClient(isRetry: Boolean) {
        clientPollJob?.cancel()
        val epoch = ++clientEpoch
        if (!isRetry) {
            _uiState.value = UiState.Loading
        }
        clientPollJob = viewModelScope.launch {
            if (clientRoomCode.isBlank()) {
                // A bare address: resolve the room code first so a saved session for it can be found.
                // Older hosts have no /api/probe; they still accept a code-less join.
                LocalLanClient.probeRoom(clientBaseUrl, null).onSuccess { info ->
                    if (epoch == clientEpoch) clientRoomCode = info.code
                }
                if (epoch != clientEpoch) return@launch
            }
            val expectedCode = clientRoomCode.ifBlank { null }
            val savedToken = expectedCode?.let { prefsStore.getResumeToken(clientBaseUrl, it) }
                ?: clientToken.ifBlank { null }
            val joinResult = LocalLanClient.joinRoom(
                baseUrl = clientBaseUrl,
                roomCode = expectedCode,
                displayName = clientDisplayName,
                avatar = clientAvatar,
                resumeToken = savedToken
            )
            if (epoch != clientEpoch || isClosed) return@launch
            val joined = joinResult.getOrElse { err ->
                handleClientJoinError(err, hadToken = savedToken != null)
                return@launch
            }
            adoptJoin(joined)
            runClientPollingLoop(epoch)
        }
    }

    private fun adoptJoin(joined: LanJoinResponse) {
        clientUid = joined.playerId
        clientToken = joined.token
        clientRoomCode = joined.roomCode
        prefsStore.saveResumeToken(clientBaseUrl, clientRoomCode, clientToken)
    }

    private fun clearClientCredentials() {
        prefsStore.clearResumeToken(clientBaseUrl, clientRoomCode)
        clientToken = ""
    }

    private fun showClientTerminal(@StringRes title: Int, message: String, canRetry: Boolean, clearCredentials: Boolean) {
        if (clearCredentials) clearClientCredentials()
        _uiState.value = UiState.Error(title = str(title), message = message, canRetry = canRetry)
    }

    private fun showSessionExpired() {
        showClientTerminal(R.string.room_error_expired_title, str(R.string.room_error_expired_message), canRetry = true, clearCredentials = true)
    }

    /**
     * Shows the terminal screen for errors that end the session wherever they arrive (removed,
     * closed, wrong room). Returns false for any other error.
     */
    private fun showSessionEndedIfTerminal(clientErr: LanClientError?): Boolean {
        if (clientErr == null) return false
        val title = when (clientErr) {
            is LanClientError.RemovedByHost -> R.string.room_error_removed_title
            is LanClientError.RoomClosed -> R.string.room_error_closed_title
            is LanClientError.WrongRoom -> R.string.room_error_wrong_room_title
            else -> return false
        }
        showClientTerminal(title, clientErr.userMessage, canRetry = false, clearCredentials = true)
        return true
    }

    private fun handleClientJoinError(err: Throwable, hadToken: Boolean) {
        val clientErr = (err as? LanClientException)?.error
        if (showSessionEndedIfTerminal(clientErr)) return
        when (clientErr) {
            is LanClientError.SessionExpired -> showSessionExpired()
            is LanClientError.IncompatibleProtocol ->
                showClientTerminal(R.string.room_error_incompatible_title, clientErr.userMessage, canRetry = false, clearCredentials = false)
            is LanClientError.Rejected -> {
                if (hadToken && clientErr.reason == "started") {
                    showSessionExpired()
                } else {
                    showClientTerminal(R.string.room_error_join_failed_title, clientErr.userMessage, canRetry = clientErr.reason == "full" || clientErr.reason == "busy", clearCredentials = false)
                }
            }
            else -> showClientTerminal(
                R.string.room_error_connect_title,
                str(R.string.room_error_connect_message, clientBaseUrl),
                canRetry = true,
                clearCredentials = false
            )
        }
    }

    /**
     * Rejoins with the saved token after the host said the session is unknown or the player vanished
     * from the roster. Bounded by [MAX_REJOIN_ATTEMPTS]; returns false once a terminal screen is shown.
     */
    private suspend fun tryTokenRejoin(epoch: Int, attempt: Int): Boolean {
        if (attempt > MAX_REJOIN_ATTEMPTS || clientToken.isBlank()) {
            showSessionExpired()
            return false
        }
        val res = LocalLanClient.joinRoom(
            baseUrl = clientBaseUrl,
            roomCode = clientRoomCode.ifBlank { null },
            displayName = clientDisplayName,
            avatar = clientAvatar,
            resumeToken = clientToken
        )
        if (epoch != clientEpoch || isClosed) return false
        val joined = res.getOrElse { err ->
            val clientErr = (err as? LanClientException)?.error
            if (clientErr is LanClientError.Unreachable) return true // transient: the poll loop retries
            handleClientJoinError(err, hadToken = true)
            return false
        }
        // Same uid when the host still knew the token; a fresh lobby seat otherwise.
        adoptJoin(joined)
        return true
    }

    private suspend fun runClientPollingLoop(epoch: Int) {
        var consecutiveErrors = 0
        var invalidSnapshots = 0
        var missingSelf = 0
        var rejoinAttempts = 0
        while (viewModelScope.isActive && !isClosed && epoch == clientEpoch) {
            val res = LocalLanClient.fetchState(
                baseUrl = clientBaseUrl,
                roomCode = clientRoomCode,
                token = clientToken,
                expectedUid = clientUid
            )
            if (epoch != clientEpoch || isClosed) return
            val snap = res.getOrNull()
            if (snap != null) {
                consecutiveErrors = 0
                invalidSnapshots = 0
                val me = snap.players.firstOrNull { it.uid == clientUid }
                if (me == null) {
                    // A valid snapshot without us: the host dropped our seat (an older host, or a
                    // freed lobby slot). Recover with the token instead of showing a ghost session.
                    missingSelf++
                    if (missingSelf >= MAX_MISSING_SELF) {
                        missingSelf = 0
                        rejoinAttempts++
                        if (!tryTokenRejoin(epoch, rejoinAttempts)) return
                    }
                    delay(clientPollIntervalMs)
                    continue
                }
                missingSelf = 0
                rejoinAttempts = 0
                applyClientSnapshot(snap, me)
                delay(clientPollIntervalMs)
                continue
            }

            val clientErr = (res.exceptionOrNull() as? LanClientException)?.error
            if (showSessionEndedIfTerminal(clientErr)) return
            when (clientErr) {
                is LanClientError.SessionExpired -> {
                    rejoinAttempts++
                    if (!tryTokenRejoin(epoch, rejoinAttempts)) return
                    delay(RECONNECT_BACKOFF_MS / 3)
                }
                is LanClientError.IncompatibleProtocol -> {
                    // Keep the last valid snapshot on screen until the threshold.
                    invalidSnapshots++
                    if (invalidSnapshots >= MAX_INVALID_SNAPSHOTS) {
                        showClientTerminal(R.string.room_error_incompatible_title, clientErr.userMessage, canRetry = false, clearCredentials = false)
                        return
                    }
                    delay(600L)
                }
                else -> {
                    consecutiveErrors++
                    val existing = (_uiState.value as? UiState.Success)?.data
                    if (existing != null && consecutiveErrors <= MAX_RECONNECT_ATTEMPTS) {
                        _uiState.value = UiState.Success(
                            existing.copy(
                                connectionState = ClientConnectionState.Reconnecting(
                                    attempt = consecutiveErrors,
                                    maxAttempts = MAX_RECONNECT_ATTEMPTS
                                )
                            )
                        )
                        delay(RECONNECT_BACKOFF_MS)
                    } else {
                        showClientTerminal(
                            R.string.room_error_lost_title,
                            str(R.string.room_error_lost_message),
                            canRetry = true,
                            clearCredentials = false
                        )
                        return
                    }
                }
            }
        }
    }

    private fun clearClientLocalPick() {
        clientLocalPickRound = -1
        clientLocalPickGen = -1
        clientLocalPickIndex = null
    }

    private fun applyClientSnapshot(snap: ValidatedLanSnapshot, me: LocalPlayer) {
        val room = snap.room
        // Clear the local lock-in when the round changes, a rematch happens, or the phase moves on.
        if (room.status != RoomStatus.QUESTION ||
            room.currentQuestionIndex != clientLocalPickRound ||
            room.matchGeneration != clientLocalPickGen
        ) {
            clearClientLocalPick()
        }
        val confirmedPick = if (room.status == RoomStatus.QUESTION && me.answered && me.lastAnswerIndex in 0..3) {
            me.lastAnswerIndex
        } else {
            clientLocalPickIndex
        }
        val prev = (_uiState.value as? UiState.Success)?.data
        announceClientStreak(prev?.room, room, me)
        _uiState.value = UiState.Success(
            LiveRoomUiData(
                room = room,
                players = snap.players,
                currentUid = clientUid,
                isHost = false,
                isSolo = false,
                currentQuestion = snap.question,
                remainingMs = snap.remainingMs,
                phaseMs = room.phaseMs,
                connectionState = ClientConnectionState.Connected,
                localPickedIndex = confirmedPick,
                actionBusy = prev?.actionBusy == true && clientLocalPickIndex != null,
                actionError = prev?.actionError
            )
        )
    }

    /**
     * On entering a round's reveal, plays this player's own new streak milestone (2..10) on this phone.
     * A player who joins or reconnects during the reveal hears nothing for that round, and a silent
     * match plays nothing.
     */
    private fun announceClientStreak(prev: LocalRoomState?, room: LocalRoomState, me: LocalPlayer) {
        if (room.status != RoomStatus.REVEAL || !room.soundOn || prev == null) return
        if (prev.status == RoomStatus.REVEAL ||
            prev.currentQuestionIndex != room.currentQuestionIndex ||
            prev.matchGeneration != room.matchGeneration
        ) {
            return
        }
        if (me.lastAnswerCorrect && me.streak in 2..10) {
            streakCueObserver(me.streak)
            clientAnnouncer?.play(me.streak)
        }
    }

    // =========================================================================
    // Public Actions (Host, Solo, Guest)
    // =========================================================================

    /** The phase a tap was made in. Delayed host actions must still match it when they run. */
    private data class PhaseRef(val generation: Int, val round: Int, val status: RoomStatus)

    private fun visiblePhase(): PhaseRef? = (_uiState.value as? UiState.Success)?.data?.room?.let {
        PhaseRef(it.matchGeneration, it.currentQuestionIndex, it.status)
    }

    private fun LocalRoomState.matches(ref: PhaseRef): Boolean =
        matchGeneration == ref.generation && currentQuestionIndex == ref.round && status == ref.status

    fun startMatch() {
        val ref = visiblePhase() ?: return
        if (ref.status != RoomStatus.LOBBY) return
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (!room.matches(ref)) return@withLock
                if (hostPlayers.isEmpty()) {
                    setActionErrorLocked(str(R.string.action_error_need_player))
                    return@withLock
                }
                resetRoundStateLocked()
                transitionHostPhaseLocked(RoomStatus.GET_READY, 0)
            }
        }
    }

    fun submitMyAnswer(answerIndex: Int) {
        if (answerIndex !in 0..3) return
        val current = (_uiState.value as? UiState.Success)?.data ?: return
        if (current.room.status != RoomStatus.QUESTION) return
        if (current.myPlayer == null) return
        val roundIdx = current.room.currentQuestionIndex
        val generation = current.room.matchGeneration

        if (current.isHost) {
            viewModelScope.launch {
                stateMutex.withLock {
                    val room = hostRoom ?: return@withLock
                    val err = recordPendingAnswerLocked(
                        uid = room.hostUid,
                        roundIndex = roundIdx,
                        answerIndex = answerIndex,
                        matchGeneration = generation
                    )
                    if (err != null && room.matchGeneration == generation && room.currentQuestionIndex == roundIdx) {
                        setActionErrorLocked(err.message)
                    }
                }
            }
            return
        }

        if (clientLocalPickRound == roundIdx && clientLocalPickGen == generation && clientLocalPickIndex != null) return
        clientLocalPickRound = roundIdx
        clientLocalPickGen = generation
        clientLocalPickIndex = answerIndex
        _uiState.value = UiState.Success(current.copy(localPickedIndex = answerIndex, actionBusy = true))

        val epoch = clientEpoch
        viewModelScope.launch {
            val res = LocalLanClient.submitAnswer(
                baseUrl = clientBaseUrl,
                roomCode = clientRoomCode,
                token = clientToken,
                playerId = clientUid,
                roundIndex = roundIdx,
                answerIndex = answerIndex,
                matchGeneration = generation
            )
            // A completion from an earlier session, match or round must not touch the current one.
            if (epoch != clientEpoch || isClosed) return@launch
            val latest = (_uiState.value as? UiState.Success)?.data ?: return@launch
            val sameRound = latest.room.matchGeneration == generation &&
                latest.room.currentQuestionIndex == roundIdx &&
                latest.room.status == RoomStatus.QUESTION
            res.onFailure { err ->
                val clientErr = (err as? LanClientException)?.error
                if (clientErr is LanClientError.RemovedByHost) {
                    showSessionEndedIfTerminal(clientErr)
                    return@launch
                }
                if (sameRound && clientLocalPickRound == roundIdx && clientLocalPickGen == generation) {
                    clearClientLocalPick()
                    _uiState.value = UiState.Success(
                        latest.copy(
                            localPickedIndex = null,
                            actionBusy = false,
                            actionError = clientErr?.userMessage ?: str(R.string.action_error_answer_failed)
                        )
                    )
                } else {
                    _uiState.value = UiState.Success(latest.copy(actionBusy = false))
                }
            }.onSuccess {
                _uiState.value = UiState.Success(latest.copy(actionBusy = false))
            }
        }
    }

    fun revealAnswer() {
        val ref = visiblePhase() ?: return
        if (ref.status != RoomStatus.QUESTION) return
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.matches(ref)) {
                    transitionHostPhaseLocked(RoomStatus.REVEAL, room.currentQuestionIndex)
                }
            }
        }
    }

    fun showStandings() {
        val ref = visiblePhase() ?: return
        if (ref.status != RoomStatus.REVEAL) return
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (!room.matches(ref)) return@withLock
                advanceAfterRevealLocked(room, room.currentQuestionIndex)
            }
        }
    }

    fun nextRound() {
        val ref = visiblePhase() ?: return
        if (ref.status != RoomStatus.LEADERBOARD) return
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (!room.matches(ref)) return@withLock
                advanceAfterLeaderboardLocked(room, room.currentQuestionIndex)
            }
        }
    }

    fun kickPlayer(targetUid: String) {
        val ref = visiblePhase() ?: return
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (room.isSolo || !room.matches(ref)) return@withLock
                val result = LobbyRoster.kick(room, hostPlayers, targetUid)
                if (result.isFailure) {
                    setActionErrorLocked(result.exceptionOrNull()?.message ?: str(R.string.action_error_kick_failed))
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
        val ref = visiblePhase() ?: return
        if (ref.status != RoomStatus.FINISHED) return
        viewModelScope.launch {
            stateMutex.withLock {
                val room = hostRoom ?: return@withLock
                if (!room.matches(ref)) return@withLock
                cancelHostTimersLocked()
                voicePlayer?.stop()
                lastAnnouncedVoiceRound = -1
                resetRoundStateLocked()

                val newSeed = System.nanoTime() xor System.currentTimeMillis() xor (room.matchGeneration.toLong() shl 16)
                val sampled = DotaQuizEngine.sampleQuestionIds(
                    roundCount = room.roundCount,
                    filter = room.attributeFilter,
                    random = kotlin.random.Random(newSeed)
                )
                // Same seats and identities; every score, streak and result back to its default.
                val resetPlayers = hostPlayers
                    .filter { it.uid == room.hostUid || (it.connected && it.uid !in departedUids) }
                    .map { p ->
                        LocalPlayer(
                            uid = p.uid,
                            displayName = p.displayName,
                            avatar = p.avatar,
                            clientType = p.clientType,
                            connected = p.connected
                        )
                    }
                // Drop sessions of guests who are not carried into the rematch.
                val survivingUids = resetPlayers.map { it.uid }.toSet()
                uidToToken.keys.filterNot { it in survivingUids }.forEach { uid ->
                    uidToToken.remove(uid)?.let { tokenToUid.remove(it) }
                    lastSeenByUid.remove(uid)
                }
                departedUids.clear()

                hostPlayers = resetPlayers
                hostRoom = room.copy(
                    status = RoomStatus.LOBBY,
                    currentQuestionIndex = 0,
                    matchSeed = newSeed,
                    matchGeneration = room.matchGeneration + 1,
                    questionIds = sampled,
                    roundCount = sampled.size,
                    phaseMs = 0L,
                    answeredCount = 0,
                    activeCount = 0,
                    voteCounts = NO_VOTES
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
        val status = (_uiState.value as? UiState.Success)?.data?.room?.status
        if (status == RoomStatus.QUESTION || status == RoomStatus.REVEAL) {
            voicePlayer?.replay()
        }
    }

    fun toggleHostVoiceMute() {
        voicePlayer?.toggleMute()
    }

    fun clearActionError() {
        val current = _uiState.value as? UiState.Success ?: return
        _uiState.value = UiState.Success(current.data.copy(actionError = null))
    }

    /** Deliberate exit: tells the host (guest), clears credentials, and tears the room down. */
    fun leaveOrCloseRoom(onDone: () -> Unit) {
        if (isClosed) {
            onDone()
            return
        }
        isClosed = true
        clientEpoch++
        clientPollJob?.cancel()
        viewModelScope.launch {
            if (sessionConfig is RoomSessionConfig.JoinSession && clientBaseUrl.isNotBlank() && clientToken.isNotBlank()) {
                val token = clientToken
                clearClientCredentials()
                LocalLanClient.leaveRoom(clientBaseUrl, clientRoomCode, token, clientUid)
            }
            stateMutex.withLock { cleanupAll() }
            onDone()
        }
    }

    override fun onCleared() {
        super.onCleared()
        isClosed = true
        clientEpoch++
        cleanupAll()
    }

    private fun cleanupAll() {
        phaseTimerJob?.cancel()
        fastRevealJob?.cancel()
        presenceJob?.cancel()
        clientPollJob?.cancel()
        hostRoom = null
        lanDiscovery?.let { runCatching { it.unregisterHostRoom() } }
        lanDiscovery = null
        lanServer?.stop()
        lanServer = null
        voicePlayer?.release()
        clientAnnouncer?.release()
    }

    /** Port the host is listening on, for tests. */
    internal val activeLanPort: Int? get() = lanServer?.activePort

    // =========================================================================
    // Authoritative Host State Machine (All callers MUST hold stateMutex)
    // =========================================================================

    private data class AnswerError(val message: String, val reason: String)

    private fun recordPendingAnswerLocked(
        uid: String,
        roundIndex: Int,
        answerIndex: Int,
        matchGeneration: Int?
    ): AnswerError? {
        val room = hostRoom ?: return AnswerError(LobbyRoster.ERROR_CLOSED, "closed")
        if (matchGeneration != null && matchGeneration != room.matchGeneration) {
            return AnswerError("That round belonged to the previous match.", "stale_match")
        }
        if (room.status != RoomStatus.QUESTION) return AnswerError("Voting is closed for this round.", "closed_round")
        if (roundIndex != room.currentQuestionIndex) return AnswerError("That round is no longer active.", "stale_round")
        if (answerIndex !in 0..3) return AnswerError("Invalid hero choice.", "invalid")
        val player = hostPlayers.firstOrNull { it.uid == uid } ?: return AnswerError("You are not in this room.", "session_expired")

        // Idempotent repeat submission: ignore quietly without mutating or leaking.
        val existing = pendingAnswers[uid]
        if (existing != null && existing.roundIndex == roundIndex) {
            return null
        }

        // The authoritative deadline: a pick at or after zero remaining is too late, even if the
        // phase timer has not fired yet.
        val now = clockMs()
        val totalMs = room.timeLimitSec * 1000L
        if (now >= hostPhaseEndsAtMs) return AnswerError("Time is up for this round.", "time_up")
        val elapsedMs = now - hostQuestionStartedAtMs
        if (elapsedMs !in 0 until totalMs) return AnswerError("Time is up for this round.", "time_up")
        val remaining = totalMs - elapsedMs

        val question = currentHostQuestionLocked(room) ?: return AnswerError("Question unavailable.", "invalid")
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

        // Publish ONLY the lock-in flag; score, streak, correctness and pick stay private until REVEAL.
        hostPlayers = hostPlayers.map { p ->
            if (p.uid == uid) p.copy(answered = true) else p
        }
        publishHostUiLocked()
        maybeScheduleFastRevealLocked()
        return null
    }

    /** Uids that count as present this round: the participating host plus connected, non-departed guests. */
    private fun activeUidsLocked(room: LocalRoomState): Set<String> =
        hostPlayers.filter { p ->
            if (p.uid == room.hostUid) true else p.connected && p.uid !in departedUids
        }.map { it.uid }.toSet()

    private fun allActiveAnsweredLocked(room: LocalRoomState): Boolean {
        val active = activeUidsLocked(room)
        if (active.isEmpty()) return false
        return active.all { uid -> pendingAnswers[uid]?.roundIndex == room.currentQuestionIndex }
    }

    private fun maybeScheduleFastRevealLocked() {
        val room = hostRoom ?: return
        if (room.status != RoomStatus.QUESTION) return
        if (fastRevealJob?.isActive == true) return
        if (!allActiveAnsweredLocked(room)) return

        val seq = hostPhaseSeq
        val roundIdx = room.currentQuestionIndex
        val generation = room.matchGeneration
        fastRevealJob = viewModelScope.launch {
            if (timingConfig.fastRevealMs > 0L) {
                delay(timingConfig.fastRevealMs)
            }
            stateMutex.withLock {
                val r = hostRoom ?: return@withLock
                if (hostPhaseSeq != seq || r.status != RoomStatus.QUESTION ||
                    r.currentQuestionIndex != roundIdx || r.matchGeneration != generation
                ) {
                    return@withLock
                }
                // Someone may have reconnected without an answer while we waited.
                if (!allActiveAnsweredLocked(r)) return@withLock
                transitionHostPhaseLocked(RoomStatus.REVEAL, roundIdx)
            }
        }
    }

    /** Forgets queued answers, applied results and vote counts before a new match. */
    private fun resetRoundStateLocked() {
        hostAppliedRoundIndex = -1
        pendingAnswers.clear()
        hostVoteCounts = NO_VOTES
    }

    /** Clears this round's answers and lock-in flags before GET_READY or QUESTION. */
    private fun clearRoundAnswersLocked() {
        pendingAnswers.clear()
        hostVoteCounts = NO_VOTES
        hostPlayers = hostPlayers.map { it.copy(answered = false) }
    }

    /**
     * Moves [room] to [status] at [roundIndex] for [durationMs] (0 = no deadline) and returns the
     * new room. Callers publish and schedule the phase timer.
     */
    private fun enterPhaseLocked(
        room: LocalRoomState,
        status: RoomStatus,
        roundIndex: Int,
        durationMs: Long,
        nowMs: Long = clockMs()
    ): LocalRoomState {
        val entered = room.copy(status = status, currentQuestionIndex = roundIndex, phaseMs = durationMs)
        hostRoom = entered
        hostPhaseMs = durationMs
        hostRemainingMs = durationMs
        hostPhaseEndsAtMs = if (durationMs > 0L) nowMs + durationMs else 0L
        return entered
    }

    /** After a reveal: the standings, or the podium after the last round. */
    private fun advanceAfterRevealLocked(room: LocalRoomState, roundIndex: Int) {
        val isLast = roundIndex + 1 >= room.questionIds.size
        transitionHostPhaseLocked(if (isLast) RoomStatus.FINISHED else RoomStatus.LEADERBOARD, roundIndex)
    }

    /** After the standings: the next round, or the podium if none is left. */
    private fun advanceAfterLeaderboardLocked(room: LocalRoomState, roundIndex: Int) {
        val nextIndex = roundIndex + 1
        if (nextIndex >= room.questionIds.size) {
            transitionHostPhaseLocked(RoomStatus.FINISHED, roundIndex)
        } else {
            transitionHostPhaseLocked(RoomStatus.GET_READY, nextIndex)
        }
    }

    private fun transitionHostPhaseLocked(newStatus: RoomStatus, roundIndex: Int) {
        val room = hostRoom ?: return
        cancelHostTimersLocked()
        hostPhaseSeq++
        val seq = hostPhaseSeq

        when (newStatus) {
            RoomStatus.GET_READY -> {
                clearRoundAnswersLocked()
                val dur = timingConfig.getReadyMs
                val entered = enterPhaseLocked(room, RoomStatus.GET_READY, roundIndex, dur)
                // Silence the previous round and resolve this round's clip while players get ready.
                voicePlayer?.stop()
                currentHostQuestionLocked(entered)?.let { q -> voicePlayer?.prefetch(q.quoteId, q.quote) }
                publishHostUiLocked()
                if (dur > 0L) {
                    schedulePhaseTimerLocked(seq, dur) {
                        transitionHostPhaseLocked(RoomStatus.QUESTION, roundIndex)
                    }
                } else {
                    transitionHostPhaseLocked(RoomStatus.QUESTION, roundIndex)
                }
            }

            RoomStatus.QUESTION -> {
                clearRoundAnswersLocked()
                val dur = room.timeLimitSec * 1000L
                val now = clockMs()
                hostQuestionStartedAtMs = now
                val entered = enterPhaseLocked(room, RoomStatus.QUESTION, roundIndex, dur, nowMs = now)
                publishHostUiLocked()

                val q = currentHostQuestionLocked(entered)
                if (q != null && (lastAnnouncedVoiceRound != roundIndex || lastAnnouncedVoiceGeneration != entered.matchGeneration)) {
                    lastAnnouncedVoiceRound = roundIndex
                    lastAnnouncedVoiceGeneration = entered.matchGeneration
                    voicePlayer?.playQuestionVoice(q.quoteId, q.quote)
                }
                schedulePhaseTimerLocked(seq, dur) {
                    transitionHostPhaseLocked(RoomStatus.REVEAL, roundIndex)
                }
            }

            RoomStatus.REVEAL -> {
                applyRoundResultsOnceLocked(roundIndex)
                val dur = timingConfig.revealDuration(room.isSolo)
                enterPhaseLocked(room, RoomStatus.REVEAL, roundIndex, dur)
                publishHostUiLocked()
                schedulePhaseTimerLocked(seq, dur) { advanceAfterRevealLocked(room, roundIndex) }
            }

            RoomStatus.LEADERBOARD -> {
                // A clip replayed late in REVEAL must not run over the standings.
                voicePlayer?.stop()
                val dur = timingConfig.leaderboardDuration(room.isSolo)
                enterPhaseLocked(room, RoomStatus.LEADERBOARD, roundIndex, dur)
                publishHostUiLocked()
                schedulePhaseTimerLocked(seq, dur) { advanceAfterLeaderboardLocked(room, roundIndex) }
            }

            RoomStatus.FINISHED, RoomStatus.LOBBY -> {
                voicePlayer?.stop()
                // The lobby keeps its round index; a finished match stays on its last round.
                val index = if (newStatus == RoomStatus.LOBBY) room.currentQuestionIndex else roundIndex
                enterPhaseLocked(room, newStatus, index, durationMs = 0L)
                publishHostUiLocked()
            }
        }
    }

    /**
     * Applies queued answers for [roundIndex] exactly once, breaking streaks on wrong or missed answers,
     * computing vote counts, ranking with the shared tie policy (capturing pre-round ranks first), and
     * playing the host's own newly reached killstreak milestone (2..10) on this device. Joined players
     * hear their own streak on their own device, and a spectating host hears none.
     */
    private fun applyRoundResultsOnceLocked(roundIndex: Int) {
        if (hostAppliedRoundIndex == roundIndex) return
        hostAppliedRoundIndex = roundIndex

        // Standings before this round, with the same tie policy the clients display.
        val previousRanks = PlayerRanking.ranksOf(hostPlayers)
        val counts = IntArray(4)
        val hostUid = hostRoom?.takeIf { it.hostParticipating }?.hostUid
        var hostMilestone = 0

        val updated = hostPlayers.map { player ->
            val pending = pendingAnswers[player.uid]?.takeIf { it.roundIndex == roundIndex }
            if (pending != null) {
                if (pending.answerIndex in 0..3) counts[pending.answerIndex]++
                if (pending.isCorrect) {
                    if (player.uid == hostUid && pending.newStreak in 2..10) {
                        hostMilestone = pending.newStreak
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

        hostPlayers = PlayerRanking.rankPlayers(updated, previousRanks)
        hostVoteCounts = counts.toList()
        pendingAnswers.clear()

        if (hostMilestone >= 2 && hostRoom?.soundOn == true) {
            streakCueObserver(hostMilestone)
            voicePlayer?.playKillstreak(hostMilestone)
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
                delay(100L.coerceAtMost(rem.coerceAtLeast(1L)))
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
            var tick = 0
            while (isActive && !isClosed) {
                delay(PRESENCE_TICK_MS)
                tick++
                stateMutex.withLock {
                    val room = hostRoom ?: return@withLock
                    if (room.isSolo) return@withLock
                    var changed = refreshPresenceLocked(room)
                    if (tick % INVITE_REFRESH_TICKS == 0 && lanServer != null) {
                        changed = refreshInviteAddressLocked(room) || changed
                    }
                    if (changed) {
                        publishHostUiLocked()
                        maybeScheduleFastRevealLocked()
                    }
                }
            }
        }
    }

    /**
     * Presence only ever comes from authenticated traffic (lastSeen). Explicit leavers stay
     * disconnected; stale lobby guests give up their seat (their token can rejoin while there is room);
     * stale in-match guests keep their standing but stop counting as active.
     */
    private fun refreshPresenceLocked(room: LocalRoomState): Boolean {
        val now = clockMs()
        var changed = false
        val kept = mutableListOf<LocalPlayer>()
        for (p in hostPlayers) {
            if (p.uid == room.hostUid) {
                kept += p
                continue
            }
            val seen = lastSeenByUid[p.uid]
            val fresh = seen != null && now - seen <= STALE_PLAYER_MS && p.uid !in departedUids
            if (room.status == RoomStatus.LOBBY && !fresh) {
                changed = true
                continue
            }
            if (p.connected != fresh) {
                changed = true
                kept += p.copy(connected = fresh)
            } else {
                kept += p
            }
        }
        if (changed) hostPlayers = kept
        return changed
    }

    private fun refreshInviteAddressLocked(room: LocalRoomState): Boolean {
        val port = lanServer?.activePort ?: return false
        val ip = runCatching { lanAddressProvider() }.getOrNull()
        val newBase = ip?.let { "http://$it:$port" }
        if (newBase == lanBaseUrl) return false
        applyInviteAddressLocked(newBase, room.code)
        return true
    }

    /** Authenticated traffic from [uid]: refresh presence. Never revives an explicit leaver. */
    private fun touchGuestLocked(uid: String) {
        if (uid in departedUids) return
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

    /**
     * Denominator for "x / y locked in". During QUESTION it is the active roster; afterwards it also
     * includes anyone whose vote was recorded, so a player who answered and then dropped still counts.
     */
    private fun activeCountLocked(room: LocalRoomState): Int {
        val active = activeUidsLocked(room)
        return if (room.status == RoomStatus.QUESTION) {
            active.size
        } else {
            (active + answeredUidsAfterRevealLocked(room)).size
        }
    }

    private fun answeredUidsAfterRevealLocked(room: LocalRoomState): Set<String> =
        hostPlayers.filter { it.lastRoundIndex == room.currentQuestionIndex && it.lastAnswerIndex in 0..3 }
            .map { it.uid }.toSet()

    /** Numerator for "x / y locked in", always drawn from the same roster as [activeCountLocked]. */
    private fun answeredCountLocked(room: LocalRoomState): Int = when {
        room.status == RoomStatus.QUESTION -> {
            val active = activeUidsLocked(room)
            pendingAnswers.count { (uid, answer) -> uid in active && answer.roundIndex == room.currentQuestionIndex }
        }
        room.status.showsResults -> answeredUidsAfterRevealLocked(room).size
        else -> 0
    }

    private fun setActionErrorLocked(message: String) {
        val current = _uiState.value as? UiState.Success ?: return
        _uiState.value = UiState.Success(current.data.copy(actionError = message))
    }

    private fun publishHostUiLocked() {
        val room = hostRoom ?: return
        if (isClosed) return
        val displayQ = if (room.status.showsQuestion) {
            currentHostQuestionLocked(room)?.toDisplayQuestion(revealAnswer = room.status == RoomStatus.REVEAL)
        } else {
            null
        }
        val hostPick = if (room.status == RoomStatus.QUESTION) {
            pendingAnswers[room.hostUid]?.takeIf { it.roundIndex == room.currentQuestionIndex }?.answerIndex
        } else {
            null
        }
        val updatedRoom = room.copy(
            phaseMs = hostPhaseMs,
            activeCount = activeCountLocked(room),
            answeredCount = answeredCountLocked(room),
            voteCounts = if (room.status == RoomStatus.REVEAL) hostVoteCounts else NO_VOTES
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
        const val MAX_REJOIN_ATTEMPTS = 2
        const val MAX_MISSING_SELF = 3
        const val CLIENT_POLL_MS = 450L
        private const val PRESENCE_TICK_MS = 1_000L
        private const val INVITE_REFRESH_TICKS = 5
        private val ROOM_CODE = Regex("^[A-Z0-9]{6}$")
    }
}
