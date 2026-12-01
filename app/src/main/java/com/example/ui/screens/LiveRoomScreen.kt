package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.HostVoiceUiState
import com.example.audio.VoicePlaybackStatus
import com.example.data.dota.KahootScoring
import com.example.data.dota.ResolvedQuestion
import com.example.data.firestore.ClientType
import com.example.data.firestore.RoomPlayerDoc
import com.example.data.firestore.RoomStatus
import com.example.ui.components.ArenaBackdrop
import com.example.ui.components.ArenaCountdownBar
import com.example.ui.components.AttributeCrestBadge
import com.example.ui.components.KahootAnswerTile
import com.example.ui.components.KillstreakPill
import com.example.ui.components.PodiumBarColumn
import com.example.ui.components.SectionPill
import com.example.ui.components.kahootTileStyle
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisGoldBright
import com.example.ui.theme.DireEmber
import com.example.ui.theme.ForgedSlate
import com.example.ui.theme.IronCharcoal
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.MistSecondary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianOnGold
import com.example.ui.theme.RadiantTeal
import com.example.ui.theme.SteelOutline
import com.example.ui.theme.TileEmerald
import com.example.viewmodel.LiveRoomUiData
import com.example.viewmodel.LiveRoomViewModel
import com.example.viewmodel.UiState
import kotlinx.coroutines.launch
import kotlin.math.ceil

@Composable
fun LiveRoomScreen(
    viewModel: LiveRoomViewModel,
    onExitRoom: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showLeaveDialog by remember { mutableStateOf(false) }

    val roomStatus = (state as? UiState.Success)?.data?.room?.parsedStatus()

    BackHandler {
        if (roomStatus == RoomStatus.FINISHED) {
            viewModel.leaveOrCloseRoom(onExitRoom)
        } else {
            showLeaveDialog = true
        }
    }

    val actionError = (state as? UiState.Success)?.data?.actionError
    LaunchedEffect(actionError) {
        if (!actionError.isNullOrBlank()) {
            snackbarHostState.showSnackbar(actionError)
            viewModel.clearActionError()
        }
    }

    ArenaBackdrop {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                contentAlignment = Alignment.TopCenter
            ) {
                when (val s = state) {
                    is UiState.Loading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = AegisGold)
                        }
                    }

                    is UiState.Error -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = s.message,
                                style = MaterialTheme.typography.titleMedium,
                                color = IvoryPrimary,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            Button(
                                onClick = { viewModel.leaveOrCloseRoom(onExitRoom) },
                                colors = ButtonDefaults.buttonColors(containerColor = AegisGold, contentColor = ObsidianOnGold)
                            ) {
                                Text(stringResource(R.string.phase_return_hub))
                            }
                        }
                    }

                    is UiState.Success -> {
                        val data = s.data
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = 680.dp)
                        ) {
                            LiveRoomTopBar(
                                roomCode = data.room.code,
                                status = data.room.parsedStatus(),
                                roundText = if (data.room.parsedStatus() == RoomStatus.LOBBY || data.room.parsedStatus() == RoomStatus.FINISHED) {
                                    "${data.players.size} Heroes"
                                } else {
                                    "Round ${data.room.currentQuestionIndex + 1}/${data.room.questionIds.size}"
                                },
                                onBackClick = {
                                    if (data.room.parsedStatus() == RoomStatus.FINISHED) {
                                        viewModel.leaveOrCloseRoom(onExitRoom)
                                    } else {
                                        showLeaveDialog = true
                                    }
                                }
                            )

                            when (data.room.parsedStatus()) {
                                RoomStatus.LOBBY -> LobbyPhaseView(
                                    data = data,
                                    onToggleLanServer = viewModel::toggleLanWebServer,
                                    onStartMatch = viewModel::startMatch,
                                    onNotify = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                                )

                                RoomStatus.GET_READY -> GetReadyPhaseView(data = data)

                                RoomStatus.QUESTION -> QuestionPhaseView(
                                    data = data,
                                    onSelectAnswer = viewModel::submitMyAnswer,
                                    onHostRevealNow = viewModel::revealAnswer,
                                    onReplayVoice = viewModel::replayQuestionVoice,
                                    onToggleVoiceMute = viewModel::toggleHostVoiceMute
                                )

                                RoomStatus.REVEAL -> RevealPhaseView(
                                    data = data,
                                    onHostNext = viewModel::showStandings,
                                    onReplayVoice = viewModel::replayQuestionVoice,
                                    onToggleVoiceMute = viewModel::toggleHostVoiceMute
                                )

                                RoomStatus.LEADERBOARD -> LeaderboardPhaseView(
                                    data = data,
                                    onHostNextRound = viewModel::nextRound
                                )

                                RoomStatus.FINISHED -> PodiumPhaseView(
                                    data = data,
                                    onReturnHub = { viewModel.leaveOrCloseRoom(onExitRoom) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLeaveDialog) {
        AlertDialog(
            onDismissRequest = { showLeaveDialog = false },
            containerColor = ForgedSlate,
            title = { Text(stringResource(R.string.leave_dialog_title), color = IvoryPrimary) },
            text = { Text(stringResource(R.string.leave_dialog_body), color = MistSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLeaveDialog = false
                        viewModel.leaveOrCloseRoom(onExitRoom)
                    }
                ) {
                    Text(stringResource(R.string.leave_dialog_confirm), color = DireEmber)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveDialog = false }) {
                    Text(stringResource(R.string.leave_dialog_cancel), color = AegisGold)
                }
            }
        )
    }
}

@Composable
private fun LiveRoomTopBar(
    roomCode: String,
    status: RoomStatus,
    roundText: String,
    onBackClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        IconButton(
            onClick = onBackClick,
            modifier = Modifier
                .size(48.dp)
                .testTag("room_back_button")
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Leave room",
                tint = IvoryPrimary
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionPill(text = "ROOM $roomCode", color = AegisGold)
            SectionPill(
                text = roundText,
                color = if (status == RoomStatus.QUESTION) DireEmber else RadiantTeal
            )
        }
        Spacer(modifier = Modifier.width(48.dp))
    }
}

@Composable
private fun LobbyPhaseView(
    data: LiveRoomUiData,
    onToggleLanServer: (Boolean) -> Unit,
    onStartMatch: () -> Unit,
    onNotify: (String) -> Unit
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            // Room Code Banner Card
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = ForgedSlate,
                    border = BorderStroke(1.5.dp, AegisGold.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = stringResource(R.string.lobby_room_code),
                            style = MaterialTheme.typography.labelMedium,
                            color = MistSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = data.room.code,
                            style = MaterialTheme.typography.displayLarge.copy(letterSpacing = 8.sp),
                            color = AegisGoldBright,
                            modifier = Modifier.testTag("lobby_room_code_text")
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${data.room.roundCount} Rounds • ${data.room.timeLimitSec}s • ${data.room.parsedFilter().label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MistSecondary
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = {
                                    copyToClipboard(context, "Room Code", data.room.code)
                                    onNotify("Room code ${data.room.code} copied")
                                },
                                border = BorderStroke(1.dp, AegisGold.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("copy_room_code_button")
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = AegisGold, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.lobby_copy_code), color = AegisGold)
                            }
                            OutlinedButton(
                                onClick = {
                                    val shareText = buildString {
                                        append("Join my Aegis Quiz Dota 2 Hero Lines room! Code: ${data.room.code}")
                                        if (!data.lanServerUrl.isNullOrBlank()) {
                                            append("\nOr open in your browser on the same Wi-Fi: ${data.lanServerUrl}")
                                        }
                                    }
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, shareText)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Invite to Aegis Quiz"))
                                },
                                border = BorderStroke(1.dp, RadiantTeal.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("share_room_button")
                            ) {
                                Icon(Icons.Filled.Share, contentDescription = null, tint = RadiantTeal, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.lobby_share_invite), color = RadiantTeal)
                            }
                        }
                    }
                }
            }

            // Host Local Wi-Fi Web Browser Bridge Card
            if (data.isHost) {
                item {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = IronCharcoal,
                        border = BorderStroke(
                            1.dp,
                            if (data.lanServerUrl != null) RadiantTeal.copy(alpha = 0.65f) else SteelOutline
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Language,
                                        contentDescription = "Web browser access",
                                        tint = RadiantTeal
                                    )
                                    Column {
                                        Text(
                                            text = stringResource(R.string.lobby_browser_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = IvoryPrimary
                                        )
                                        Text(
                                            text = stringResource(R.string.lobby_browser_desc),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MistSecondary
                                        )
                                    }
                                }
                                Switch(
                                    checked = data.lanServerUrl != null,
                                    onCheckedChange = onToggleLanServer,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = ObsidianBg,
                                        checkedTrackColor = RadiantTeal
                                    ),
                                    modifier = Modifier.testTag("lan_browser_switch")
                                )
                            }

                            if (data.lanServerUrl != null) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = ObsidianBg,
                                    border = BorderStroke(1.dp, RadiantTeal.copy(alpha = 0.4f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = data.lanServerUrl,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = RadiantTeal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = {
                                                copyToClipboard(context, "Browser Link", data.lanServerUrl)
                                                onNotify("Browser link copied")
                                            }
                                        ) {
                                            Text(stringResource(R.string.lobby_browser_copy_url), color = AegisGold)
                                        }
                                    }
                                }
                            }
                            if (data.lanServerError != null) {
                                Text(
                                    text = data.lanServerError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFFCA5A5)
                                )
                            }
                        }
                    }
                }
            }

            // Players Roster Heading
            item {
                Text(
                    text = "${stringResource(R.string.lobby_players_heading)} (${data.players.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = IvoryPrimary
                )
            }

            if (data.players.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = ForgedSlate,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Host Screen Only mode active — share the room code or browser link so players can join!",
                            style = MaterialTheme.typography.bodySmall,
                            color = MistSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                itemsIndexed(data.players, key = { _, p -> p.uid }) { _, player ->
                    LobbyPlayerRow(player = player, isHostPlayer = player.uid == data.room.hostUid)
                }
            }
        }

        // Bottom CTA
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        ) {
            if (data.isHost) {
                Button(
                    onClick = onStartMatch,
                    enabled = !data.actionBusy && data.players.isNotEmpty(),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AegisGold,
                        contentColor = ObsidianOnGold
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .testTag("start_match_button")
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.lobby_start_match),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ForgedSlate,
                    border = BorderStroke(1.dp, SteelOutline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = AegisGold, strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.lobby_waiting_host),
                            style = MaterialTheme.typography.titleSmall,
                            color = MistSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LobbyPlayerRow(
    player: RoomPlayerDoc,
    isHostPlayer: Boolean
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ForgedSlate,
        border = BorderStroke(1.dp, if (isHostPlayer) AegisGold.copy(alpha = 0.5f) else SteelOutline.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                AttributeCrestBadge(attribute = player.parsedAvatar(), compact = true)
                Text(
                    text = player.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = IvoryPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isHostPlayer) {
                    SectionPill(text = "HOST", color = AegisGold)
                }
            }
            SectionPill(
                text = if (player.parsedClientType() == ClientType.WEB) "WEB" else "APP",
                color = if (player.parsedClientType() == ClientType.WEB) RadiantTeal else MistSecondary
            )
        }
    }
}

@Composable
private fun GetReadyPhaseView(data: LiveRoomUiData) {
    val secLeft = ceil(data.remainingMs / 1000.0).toInt().coerceIn(1, 3)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SectionPill(
            text = stringResource(
                R.string.phase_round_of,
                data.room.currentQuestionIndex.toInt() + 1,
                data.room.questionIds.size
            )
        )
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = stringResource(R.string.phase_get_ready),
            style = MaterialTheme.typography.displayMedium,
            color = AegisGold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = ForgedSlate,
            border = BorderStroke(2.dp, AegisGold),
            modifier = Modifier.size(110.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "$secLeft",
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 48.sp),
                    color = IvoryPrimary
                )
            }
        }
    }
}

@Composable
private fun QuestionPhaseView(
    data: LiveRoomUiData,
    onSelectAnswer: (Int) -> Unit,
    onHostRevealNow: () -> Unit,
    onReplayVoice: () -> Unit,
    onToggleVoiceMute: () -> Unit
) {
    val question: ResolvedQuestion = data.currentQuestion ?: return
    val roundIdx = data.room.currentQuestionIndex.toInt()
    val me = data.myPlayer
    val lockedIn = me != null && me.lastRoundIndex.toInt() == roundIdx
    val answeredCount = data.players.count { it.lastRoundIndex.toInt() == roundIdx }
    val secondsLeft = ceil(data.remainingMs / 1000.0).toInt().coerceAtLeast(0)
    val totalMs = data.room.timeLimitSec * 1000L

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Dramatic Dota Quote Stage
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.Transparent,
            border = BorderStroke(1.5.dp, AegisGold.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .background(
                        Brush.verticalGradient(listOf(IronCharcoal, ForgedSlate))
                    )
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.FormatQuote,
                        contentDescription = null,
                        tint = AegisGold,
                        modifier = Modifier.size(28.dp)
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (secondsLeft <= 4) DireEmber.copy(alpha = 0.25f) else AegisGold.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "${secondsLeft}s",
                            style = MaterialTheme.typography.titleLarge,
                            color = if (secondsLeft <= 4) DireEmber else AegisGoldBright,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "“${question.quote}”",
                    style = MaterialTheme.typography.headlineSmall.copy(lineHeight = 30.sp),
                    color = IvoryPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("question_quote_text")
                )
                Spacer(modifier = Modifier.height(18.dp))
                ArenaCountdownBar(remainingMs = data.remainingMs, totalMs = totalMs)
            }
        }

        if (data.isHost) {
            HostVoiceControlBar(
                voiceState = data.hostVoiceState,
                onReplay = onReplayVoice,
                onToggleMute = onToggleVoiceMute
            )
        }

        // 2x2 Bold Kahoot Answer Grid
        val canTap = me != null && !lockedIn && data.remainingMs > 0L && !data.actionBusy
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                question.choices.take(2).forEachIndexed { idx, hero ->
                    KahootAnswerTile(
                        index = idx,
                        heroName = hero.name,
                        selected = lockedIn && me.lastAnswerIndex.toInt() == idx,
                        dimmed = lockedIn && me.lastAnswerIndex.toInt() != idx,
                        isCorrectHighlight = false,
                        enabled = canTap,
                        onClick = { onSelectAnswer(idx) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                question.choices.drop(2).take(2).forEachIndexed { offset, hero ->
                    val idx = offset + 2
                    KahootAnswerTile(
                        index = idx,
                        heroName = hero.name,
                        selected = lockedIn && me.lastAnswerIndex.toInt() == idx,
                        dimmed = lockedIn && me.lastAnswerIndex.toInt() != idx,
                        isCorrectHighlight = false,
                        enabled = canTap,
                        onClick = { onSelectAnswer(idx) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Live Lock-In Status & Host Controls
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = ForgedSlate,
            border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = when {
                        me == null -> stringResource(R.string.phase_host_spectating)
                        lockedIn -> stringResource(R.string.phase_locked_in)
                        else -> "Tap the Dota 2 hero who speaks this line!"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (lockedIn) RadiantTeal else IvoryPrimary,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "$answeredCount / ${data.players.size} heroes locked in",
                    style = MaterialTheme.typography.bodySmall,
                    color = MistSecondary
                )
            }
        }

        if (data.isHost) {
            OutlinedButton(
                onClick = onHostRevealNow,
                enabled = !data.actionBusy,
                border = BorderStroke(1.dp, AegisGold.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("reveal_answer_button")
            ) {
                Icon(Icons.Filled.Visibility, contentDescription = null, tint = AegisGold)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.phase_reveal_now), color = AegisGold)
            }
        }
    }
}

@Composable
private fun RevealPhaseView(
    data: LiveRoomUiData,
    onHostNext: () -> Unit,
    onReplayVoice: () -> Unit,
    onToggleVoiceMute: () -> Unit
) {
    val question = data.currentQuestion ?: return
    val roundIdx = data.room.currentQuestionIndex.toInt()
    val me = data.myPlayer
    val answeredThisRound = me != null && me.lastRoundIndex.toInt() == roundIdx
    val myCorrect = answeredThisRound && me.lastAnswerCorrect
    val streakLabel = if (myCorrect) KahootScoring.killstreakLabel(me.streak.toInt()) else null

    val voteCounts = IntArray(4)
    data.players.forEach { p ->
        if (p.lastRoundIndex.toInt() == roundIdx) {
            val pick = p.lastAnswerIndex.toInt()
            if (pick in 0..3) voteCounts[pick]++
        }
    }
    val maxVotes = voteCounts.maxOrNull()?.coerceAtLeast(1) ?: 1
    val isLastRound = roundIdx + 1 >= data.room.questionIds.size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = ForgedSlate,
            border = BorderStroke(1.5.dp, if (myCorrect) TileEmerald else AegisGold.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.phase_correct_hero),
                    style = MaterialTheme.typography.labelMedium,
                    color = MistSecondary
                )
                Text(
                    text = question.correctHero.name,
                    style = MaterialTheme.typography.displayMedium,
                    color = AegisGoldBright,
                    textAlign = TextAlign.Center
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = question.correctHero.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MistSecondary
                    )
                    AttributeCrestBadge(attribute = question.correctHero.attribute, compact = true)
                }

                if (me != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (myCorrect) "+${me.lastRoundPoints} PTS" else "Denied! +0 PTS",
                        style = MaterialTheme.typography.headlineMedium,
                        color = if (myCorrect) TileEmerald else Color(0xFFFCA5A5),
                        fontWeight = FontWeight.Bold
                    )
                    if (streakLabel != null) {
                        KillstreakPill(label = streakLabel, streak = me.streak.toInt())
                    }
                }
            }
        }

        if (data.isHost) {
            HostVoiceControlBar(
                voiceState = data.hostVoiceState,
                onReplay = onReplayVoice,
                onToggleMute = onToggleVoiceMute
            )
        }

        // Room Answer Distribution
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = IronCharcoal,
            border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Room Picks",
                    style = MaterialTheme.typography.titleMedium,
                    color = IvoryPrimary
                )
                question.choices.forEachIndexed { idx, hero ->
                    val count = voteCounts[idx]
                    val fraction = (count.toFloat() / maxVotes.toFloat()).coerceIn(0f, 1f)
                    val style = kahootTileStyle(idx)
                    val isRight = idx == question.correctIndex
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${style.shapeSymbol}  ${hero.name}" + if (isRight) "  ✓" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isRight) Color(0xFF6EE7B7) else IvoryPrimary,
                                fontWeight = if (isRight) FontWeight.Bold else FontWeight.Normal
                            )
                            Text(
                                text = "$count",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isRight) Color(0xFF6EE7B7) else MistSecondary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(ObsidianBg)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fraction.coerceAtLeast(if (count > 0) 0.08f else 0f))
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (isRight) style.start else style.start.copy(alpha = 0.45f))
                            )
                        }
                    }
                }
            }
        }

        if (data.isHost) {
            Button(
                onClick = onHostNext,
                enabled = !data.actionBusy,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AegisGold,
                    contentColor = ObsidianOnGold
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("show_standings_button")
            ) {
                Text(
                    text = if (isLastRound) stringResource(R.string.phase_show_podium) else stringResource(R.string.phase_show_standings),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            Text(
                text = "Waiting for Host to continue…",
                style = MaterialTheme.typography.bodyMedium,
                color = MistSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LeaderboardPhaseView(
    data: LiveRoomUiData,
    onHostNextRound: () -> Unit
) {
    val sorted = data.players.sortedByDescending { it.score }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Text(
            text = stringResource(R.string.phase_standings_title).uppercase(),
            style = MaterialTheme.typography.headlineLarge,
            color = AegisGold,
            modifier = Modifier.padding(vertical = 8.dp)
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            itemsIndexed(sorted, key = { _, p -> p.uid }) { idx, player ->
                val isMe = player.uid == data.myPlayer?.uid
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isMe) AegisGold.copy(alpha = 0.14f) else ForgedSlate,
                    border = BorderStroke(1.dp, if (isMe) AegisGold else SteelOutline.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "#${idx + 1}",
                                style = MaterialTheme.typography.titleLarge,
                                color = if (idx == 0) AegisGold else MistSecondary
                            )
                            Column {
                                Text(
                                    text = player.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = IvoryPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (player.streak >= 2L) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.LocalFireDepartment,
                                            contentDescription = "Streak",
                                            tint = DireEmber,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "${player.streak}x streak",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AegisGoldBright
                                        )
                                    }
                                }
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "${player.score} pts",
                                style = MaterialTheme.typography.titleMedium,
                                color = AegisGoldBright,
                                fontWeight = FontWeight.Bold
                            )
                            if (player.lastRoundPoints > 0L) {
                                Text(
                                    text = "+${player.lastRoundPoints}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TileEmerald
                                )
                            }
                        }
                    }
                }
            }
        }

        if (data.isHost) {
            Button(
                onClick = onHostNextRound,
                enabled = !data.actionBusy,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AegisGold,
                    contentColor = ObsidianOnGold
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp)
                    .height(54.dp)
                    .testTag("next_round_button")
            ) {
                Icon(Icons.Filled.SkipNext, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.phase_next_round), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun PodiumPhaseView(
    data: LiveRoomUiData,
    onReturnHub: () -> Unit
) {
    val sorted = data.players.sortedByDescending { it.score }
    val first = sorted.getOrNull(0)
    val second = sorted.getOrNull(1)
    val third = sorted.getOrNull(2)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Filled.EmojiEvents,
                        contentDescription = "Aegis trophy",
                        tint = AegisGold,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.phase_podium_title).uppercase(),
                        style = MaterialTheme.typography.displayMedium,
                        color = AegisGoldBright,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        if (second != null) {
                            PodiumBarColumn(
                                rank = 2,
                                displayName = second.displayName,
                                score = second.score,
                                height = 115.dp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (first != null) {
                            PodiumBarColumn(
                                rank = 1,
                                displayName = first.displayName,
                                score = first.score,
                                height = 152.dp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (third != null) {
                            PodiumBarColumn(
                                rank = 3,
                                displayName = third.displayName,
                                score = third.score,
                                height = 90.dp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            itemsIndexed(sorted, key = { _, p -> p.uid }) { idx, player ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = ForgedSlate,
                    border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "#${idx + 1}",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (idx == 0) AegisGold else MistSecondary
                            )
                            Column {
                                Text(player.displayName, style = MaterialTheme.typography.titleSmall, color = IvoryPrimary)
                                Text(
                                    text = "${player.correctCount}/${data.room.questionIds.size} correct • Best streak ${player.bestStreak}x",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MistSecondary
                                )
                            }
                        }
                        Text(
                            text = "${player.score} pts",
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisGoldBright,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Button(
            onClick = onReturnHub,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = AegisGold,
                contentColor = ObsidianOnGold
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .height(54.dp)
                .testTag("return_hub_button")
        ) {
            Text(stringResource(R.string.phase_return_hub), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun HostVoiceControlBar(
    voiceState: HostVoiceUiState,
    onReplay: () -> Unit,
    onToggleMute: () -> Unit
) {
    val accentColor = when (voiceState.status) {
        VoicePlaybackStatus.PLAYING_HERO_VOICE -> AegisGold
        VoicePlaybackStatus.PLAYING_SPOKEN_FALLBACK -> RadiantTeal
        VoicePlaybackStatus.LOADING -> AegisGold.copy(alpha = 0.7f)
        VoicePlaybackStatus.MUTED -> DireEmber.copy(alpha = 0.7f)
        else -> SteelOutline
    }

    val statusText = when (voiceState.status) {
        VoicePlaybackStatus.LOADING -> stringResource(R.string.voice_loading)
        VoicePlaybackStatus.PLAYING_HERO_VOICE -> stringResource(R.string.voice_playing)
        VoicePlaybackStatus.PLAYING_SPOKEN_FALLBACK -> stringResource(R.string.voice_playing_fallback)
        VoicePlaybackStatus.MUTED -> stringResource(R.string.voice_muted)
        VoicePlaybackStatus.READY, VoicePlaybackStatus.IDLE -> stringResource(R.string.voice_ready)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = IronCharcoal,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("host_voice_control_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier.size(28.dp),
                contentAlignment = Alignment.Center
            ) {
                when (voiceState.status) {
                    VoicePlaybackStatus.LOADING -> CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = AegisGold,
                        strokeWidth = 2.dp
                    )
                    VoicePlaybackStatus.MUTED -> Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                        contentDescription = null,
                        tint = DireEmber,
                        modifier = Modifier.size(22.dp)
                    )
                    else -> Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = if (voiceState.status == VoicePlaybackStatus.PLAYING_SPOKEN_FALLBACK) RadiantTeal else AegisGold,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.titleSmall,
                    color = IvoryPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val source = voiceState.sourceLabel
                if (!source.isNullOrBlank() && !voiceState.isMuted) {
                    Text(
                        text = source,
                        style = MaterialTheme.typography.labelSmall,
                        color = MistSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            OutlinedButton(
                onClick = onReplay,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, AegisGold.copy(alpha = 0.6f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("replay_voice_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Replay,
                    contentDescription = null,
                    tint = AegisGold,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.voice_replay),
                    color = AegisGold,
                    style = MaterialTheme.typography.labelLarge
                )
            }

            IconButton(
                onClick = onToggleMute,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("mute_voice_button")
            ) {
                Icon(
                    imageVector = if (voiceState.isMuted) {
                        Icons.AutoMirrored.Filled.VolumeOff
                    } else {
                        Icons.AutoMirrored.Filled.VolumeUp
                    },
                    contentDescription = if (voiceState.isMuted) {
                        stringResource(R.string.voice_unmute_cd)
                    } else {
                        stringResource(R.string.voice_mute_cd)
                    },
                    tint = if (voiceState.isMuted) DireEmber else IvoryPrimary
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}
