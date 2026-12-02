package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.example.R
import com.example.audio.HostVoiceUiState
import com.example.audio.VoicePlaybackStatus
import com.example.data.local.ClientType
import com.example.data.local.LocalPlayer
import com.example.data.local.MAX_ROOM_PLAYERS
import com.example.ui.components.ArenaCountdownBar
import com.example.ui.components.AttributeCrestBadge
import com.example.ui.components.JoinQrCodeDialog
import com.example.ui.components.JoinQrCodeTile
import com.example.ui.components.KahootAnswerTile
import com.example.ui.components.SectionPill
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
import com.example.viewmodel.LiveRoomUiData
import kotlin.math.ceil

@Composable
internal fun LobbyPhaseView(
    data: LiveRoomUiData,
    onStartMatch: () -> Unit,
    onKickPlayer: (String) -> Unit,
    onNotify: (String) -> Unit
) {
    val context = LocalContext.current
    val joinUrl = data.lanJoinUrl ?: data.lanServerUrl
    var showQrDialog by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        val isWide = maxWidth >= 600.dp

        Column(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                item {
                    if (isWide && data.isHost && !joinUrl.isNullOrBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            LobbyCodeCard(
                                data = data,
                                joinUrl = joinUrl,
                                showInlineQrButton = false,
                                onShowQr = { showQrDialog = true },
                                onNotify = onNotify,
                                modifier = Modifier.weight(1.35f)
                            )
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = ForgedSlate,
                                border = BorderStroke(1.5.dp, RadiantTeal.copy(alpha = 0.55f)),
                                modifier = Modifier.weight(0.95f)
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.lobby_qr_scan_title).uppercase(),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = RadiantTeal
                                    )
                                    JoinQrCodeTile(
                                        url = joinUrl,
                                        roomCode = data.room.code,
                                        modifier = Modifier
                                            .fillMaxWidth(0.82f)
                                            .sizeIn(maxWidth = 210.dp, maxHeight = 210.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        LobbyCodeCard(
                            data = data,
                            joinUrl = joinUrl,
                            showInlineQrButton = data.isHost && !joinUrl.isNullOrBlank(),
                            onShowQr = { showQrDialog = true },
                            onNotify = onNotify,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Host Local Wi-Fi Access Card
                if (data.isHost) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = IronCharcoal,
                            border = BorderStroke(
                                1.dp,
                                if (joinUrl != null) RadiantTeal.copy(alpha = 0.65f) else SteelOutline
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Language,
                                        contentDescription = "Local Wi-Fi join link",
                                        tint = RadiantTeal
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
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

                                if (joinUrl != null) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = ObsidianBg,
                                        border = BorderStroke(1.dp, RadiantTeal.copy(alpha = 0.4f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = joinUrl,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = RadiantTeal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(
                                                onClick = {
                                                    copyToClipboard(context, context.getString(R.string.lobby_clip_label_link), joinUrl)
                                                    onNotify(context.getString(R.string.lobby_link_copied))
                                                },
                                                modifier = Modifier.testTag("copy_wifi_link_button")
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
                                        color = DireEmber
                                    )
                                }
                            }
                        }
                    }
                }

                // Players Roster Heading
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.lobby_players_heading),
                            style = MaterialTheme.typography.titleMedium,
                            color = IvoryPrimary
                        )
                        SectionPill(
                            text = "${data.players.size} / $MAX_ROOM_PLAYERS",
                            color = RadiantTeal
                        )
                    }
                }

                if (data.players.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = ForgedSlate,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.lobby_host_screen_only),
                                style = MaterialTheme.typography.bodySmall,
                                color = MistSecondary,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                } else {
                    itemsIndexed(data.players, key = { _, p -> p.uid }) { _, player ->
                        val isHostPlayer = player.uid == data.room.hostUid
                        LobbyPlayerRow(
                            player = player,
                            isHostPlayer = isHostPlayer,
                            canKick = data.isHost && !data.isSolo && !isHostPlayer,
                            onKick = { onKickPlayer(player.uid) }
                        )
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

    if (showQrDialog && !joinUrl.isNullOrBlank()) {
        JoinQrCodeDialog(
            url = joinUrl,
            roomCode = data.room.code,
            onDismiss = { showQrDialog = false }
        )
    }
}

@Composable
private fun LobbyCodeCard(
    data: LiveRoomUiData,
    joinUrl: String?,
    showInlineQrButton: Boolean,
    onShowQr: () -> Unit,
    onNotify: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = ForgedSlate,
        border = BorderStroke(1.5.dp, AegisGold.copy(alpha = 0.55f)),
        modifier = modifier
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
                text = stringResource(R.string.lobby_match_summary, data.room.roundCount, data.room.timeLimitSec, data.room.attributeFilter.label),
                style = MaterialTheme.typography.bodySmall,
                color = MistSecondary
            )
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = {
                        copyToClipboard(context, context.getString(R.string.lobby_clip_label_code), data.room.code)
                        onNotify(context.getString(R.string.lobby_code_copied, data.room.code))
                    },
                    border = BorderStroke(1.dp, AegisGold.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("copy_room_code_button")
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = AegisGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.lobby_copy_code), color = AegisGold, maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        val shareText = buildString {
                            append(context.getString(R.string.lobby_share_text, data.room.code))
                            if (!joinUrl.isNullOrBlank()) {
                                append("\n")
                                append(context.getString(R.string.lobby_share_link_line, joinUrl))
                            }
                        }
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        context.startActivity(Intent.createChooser(intent, context.getString(R.string.lobby_share_chooser)))
                    },
                    border = BorderStroke(1.dp, RadiantTeal.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("share_room_button")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, tint = RadiantTeal, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.lobby_share_invite), color = RadiantTeal, maxLines = 1)
                }
            }
            if (showInlineQrButton) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onShowQr,
                    border = BorderStroke(1.dp, AegisGoldBright.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("show_qr_button")
                ) {
                    Icon(Icons.Filled.QrCode2, contentDescription = null, tint = AegisGoldBright, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.lobby_show_qr), color = AegisGoldBright)
                }
            }
        }
    }
}

@Composable
private fun LobbyPlayerRow(
    player: LocalPlayer,
    isHostPlayer: Boolean,
    canKick: Boolean,
    onKick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ForgedSlate,
        border = BorderStroke(1.dp, if (isHostPlayer) AegisGold.copy(alpha = 0.5f) else SteelOutline.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = if (canKick) 6.dp else 14.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                AttributeCrestBadge(attribute = player.avatar, compact = true)
                Text(
                    text = player.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (player.connected) IvoryPrimary else MistSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isHostPlayer) {
                    SectionPill(text = stringResource(R.string.lobby_host_tag), color = AegisGold)
                }
                if (!player.connected) {
                    SectionPill(text = stringResource(R.string.phase_offline_tag), color = DireEmber)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SectionPill(
                    text = if (player.clientType == ClientType.WEB) "WEB" else "APP",
                    color = if (player.clientType == ClientType.WEB) RadiantTeal else MistSecondary
                )
                if (canKick) {
                    IconButton(
                        onClick = onKick,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("kick_player_${player.uid}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.lobby_kick_player_cd, player.displayName),
                            tint = DireEmber
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun GetReadyPhaseView(data: LiveRoomUiData) {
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
                data.room.currentQuestionIndex + 1,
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
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = stringResource(R.string.phase_get_ready_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MistSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun QuestionPhaseView(
    data: LiveRoomUiData,
    onSelectAnswer: (Int) -> Unit,
    onHostRevealNow: () -> Unit,
    onReplayVoice: () -> Unit,
    onToggleVoiceMute: () -> Unit
) {
    val question = data.currentQuestion ?: return
    val me = data.myPlayer
    val pickedIndex = data.localPickedIndex ?: me?.takeIf { it.answered && it.lastAnswerIndex in 0..3 }?.lastAnswerIndex
    val lockedIn = me != null && (pickedIndex != null || me.answered)
    val answeredCount = data.room.answeredCount
    val activeCount = data.room.activeCount.coerceAtLeast(data.players.size.coerceAtMost(1))
    val secondsLeft = ceil(data.remainingMs / 1000.0).toInt().coerceAtLeast(0)
    val totalMs = data.room.timeLimitSec * 1000L

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Player Battle HUD strip
        if (me != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (me.streak >= 2) {
                    SectionPill(text = stringResource(R.string.phase_streak_pill, me.streak), color = AegisGoldBright)
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }
                Text(
                    text = stringResource(R.string.phase_points_value, me.score),
                    style = MaterialTheme.typography.titleMedium,
                    color = AegisGoldBright,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Dramatic Dota Quote Stage
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.Transparent,
            border = BorderStroke(1.5.dp, AegisGold.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .background(Brush.verticalGradient(listOf(IronCharcoal, ForgedSlate)))
                    .padding(20.dp),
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
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "“${question.quote}”",
                    style = MaterialTheme.typography.headlineSmall.copy(lineHeight = 30.sp),
                    color = IvoryPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("question_quote_text")
                )
                Spacer(modifier = Modifier.height(16.dp))
                ArenaCountdownBar(remainingMs = data.remainingMs, totalMs = totalMs)
            }
        }

        if (data.isHost && !data.hostVoiceState.soundOff) {
            HostVoiceControlBar(
                voiceState = data.hostVoiceState,
                onReplay = onReplayVoice,
                onToggleMute = onToggleVoiceMute
            )
        }

        // 2x2 Bold Answer Grid
        val canTap = me != null && !lockedIn && data.remainingMs > 0L && !data.actionBusy
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                question.choices.take(2).forEachIndexed { idx, hero ->
                    KahootAnswerTile(
                        index = idx,
                        heroId = hero.id,
                        heroName = hero.name,
                        selected = lockedIn && pickedIndex == idx,
                        dimmed = lockedIn && pickedIndex != idx,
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
                        heroId = hero.id,
                        heroName = hero.name,
                        selected = lockedIn && pickedIndex == idx,
                        dimmed = lockedIn && pickedIndex != idx,
                        isCorrectHighlight = false,
                        enabled = canTap,
                        onClick = { onSelectAnswer(idx) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Live Lock-In Status
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = ForgedSlate,
            border = BorderStroke(1.dp, if (lockedIn) RadiantTeal.copy(alpha = 0.6f) else SteelOutline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = when {
                        me == null -> stringResource(R.string.phase_host_spectating)
                        lockedIn -> stringResource(R.string.phase_locked_in)
                        else -> stringResource(R.string.phase_tap_hero)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (lockedIn) RadiantTeal else IvoryPrimary,
                    textAlign = TextAlign.Center
                )
                if (!data.isSolo) {
                    Text(
                        text = stringResource(R.string.phase_locked_in_count, answeredCount, activeCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MistSecondary
                    )
                }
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
internal fun HostVoiceControlBar(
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
