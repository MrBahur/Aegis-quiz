package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.RoomStatus
import com.example.ui.components.ArenaBackdrop
import com.example.ui.components.SectionPill
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AttrUniversal
import com.example.ui.theme.DireEmber
import com.example.ui.theme.ForgedSlate
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.MistSecondary
import com.example.ui.theme.ObsidianOnGold
import com.example.ui.theme.RadiantTeal
import com.example.ui.theme.SteelOutline
import com.example.viewmodel.ClientConnectionState
import com.example.viewmodel.LiveRoomViewModel
import com.example.viewmodel.UiState
import kotlinx.coroutines.launch

@Composable
fun LiveRoomScreen(
    viewModel: LiveRoomViewModel,
    onExitRoom: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showLeaveDialog by remember { mutableStateOf(false) }
    val keyFocusRequester = remember { FocusRequester() }

    val successData = (state as? UiState.Success)?.data
    val roomStatus = successData?.room?.status
    val isHost = successData?.isHost == true
    val isSolo = successData?.isSolo == true

    BackHandler {
        if (roomStatus == RoomStatus.FINISHED || state is UiState.Error) {
            viewModel.leaveOrCloseRoom(onExitRoom)
        } else {
            showLeaveDialog = true
        }
    }

    LaunchedEffect(roomStatus) {
        if (roomStatus == RoomStatus.QUESTION) {
            runCatching { keyFocusRequester.requestFocus() }
        }
    }

    val actionError = successData?.actionError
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
                    .navigationBarsPadding()
                    .focusRequester(keyFocusRequester)
                    .focusable()
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown ||
                            event.isCtrlPressed || event.isMetaPressed || event.isAltPressed
                        ) {
                            return@onPreviewKeyEvent false
                        }
                        val data = (state as? UiState.Success)?.data ?: return@onPreviewKeyEvent false
                        val canAnswer = data.room.status == RoomStatus.QUESTION &&
                            data.myPlayer != null &&
                            data.localPickedIndex == null &&
                            !data.myPlayer!!.answered &&
                            data.remainingMs > 0L &&
                            !data.actionBusy
                        if (!canAnswer) return@onPreviewKeyEvent false
                        val idx = when (event.key) {
                            Key.Q -> 0
                            Key.W -> 1
                            Key.E -> 2
                            Key.R -> 3
                            else -> -1
                        }
                        if (idx >= 0) {
                            viewModel.submitMyAnswer(idx)
                            true
                        } else {
                            false
                        }
                    },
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
                                .widthIn(max = 520.dp)
                                .padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = s.title,
                                style = MaterialTheme.typography.headlineMedium,
                                color = DireEmber,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = s.message,
                                style = MaterialTheme.typography.bodyLarge,
                                color = IvoryPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("room_error_message")
                            )
                            Spacer(modifier = Modifier.height(22.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedButton(
                                    onClick = { viewModel.leaveOrCloseRoom(onExitRoom) },
                                    border = BorderStroke(1.dp, SteelOutline),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(50.dp)
                                        .testTag("error_return_hub_button")
                                ) {
                                    Text(stringResource(R.string.phase_return_hub), color = IvoryPrimary)
                                }
                                if (s.canRetry) {
                                    Button(
                                        onClick = viewModel::retryConnection,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = AegisGold,
                                            contentColor = ObsidianOnGold
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(50.dp)
                                            .testTag("retry_connection_button")
                                    ) {
                                        Text(
                                            stringResource(R.string.phase_retry_connection),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is UiState.Success -> {
                        val data = s.data
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = 980.dp)
                        ) {
                            LiveRoomTopBar(
                                roomCode = data.room.code,
                                isSolo = data.isSolo,
                                status = data.room.status,
                                roundText = if (data.room.status == RoomStatus.LOBBY || data.room.status == RoomStatus.FINISHED) {
                                    if (data.isSolo) {
                                        stringResource(R.string.room_pill_rounds, data.room.roundCount)
                                    } else {
                                        stringResource(R.string.room_pill_heroes, data.players.size)
                                    }
                                } else {
                                    stringResource(R.string.room_pill_round, data.room.currentQuestionIndex + 1, data.room.questionIds.size)
                                },
                                onBackClick = {
                                    if (data.room.status == RoomStatus.FINISHED) {
                                        viewModel.leaveOrCloseRoom(onExitRoom)
                                    } else {
                                        showLeaveDialog = true
                                    }
                                }
                            )

                            val conn = data.connectionState
                            if (conn is ClientConnectionState.Reconnecting) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = DireEmber.copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, DireEmber.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 4.dp)
                                        .testTag("reconnecting_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            color = AegisGold,
                                            strokeWidth = 2.dp
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.phase_reconnecting,
                                                conn.attempt,
                                                conn.maxAttempts
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = IvoryPrimary
                                        )
                                    }
                                }
                            }

                            when (data.room.status) {
                                RoomStatus.LOBBY -> LobbyPhaseView(
                                    data = data,
                                    onStartMatch = viewModel::startMatch,
                                    onKickPlayer = viewModel::kickPlayer,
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
                                    onRematch = viewModel::rematch,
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
            text = {
                Text(
                    text = if (isHost && !isSolo) {
                        stringResource(R.string.leave_dialog_host_body)
                    } else {
                        stringResource(R.string.leave_dialog_body)
                    },
                    color = MistSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLeaveDialog = false
                        viewModel.leaveOrCloseRoom(onExitRoom)
                    },
                    modifier = Modifier.testTag("confirm_leave_room_button")
                ) {
                    Text(
                        text = if (isHost && !isSolo) {
                            stringResource(R.string.leave_dialog_close_room)
                        } else {
                            stringResource(R.string.leave_dialog_confirm)
                        },
                        color = DireEmber
                    )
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
    isSolo: Boolean,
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
                contentDescription = stringResource(R.string.room_leave_cd),
                tint = IvoryPrimary
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionPill(
                text = if (isSolo) stringResource(R.string.room_pill_solo) else stringResource(R.string.room_pill_code, roomCode),
                color = if (isSolo) AttrUniversal else AegisGold
            )
            SectionPill(
                text = roundText,
                color = if (status == RoomStatus.QUESTION) DireEmber else RadiantTeal
            )
        }
        Spacer(modifier = Modifier.width(48.dp))
    }
}

internal fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}
