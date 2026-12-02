package com.example.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.dota.KahootScoring
import com.example.data.local.DisplayQuestion
import com.example.data.local.LocalPlayer
import com.example.data.local.PlayerRanking
import com.example.ui.components.AttributeCrestBadge
import com.example.ui.components.HeroMinimapIcon
import com.example.ui.components.HostAutoAdvanceButton
import com.example.ui.components.KillstreakPill
import com.example.ui.components.PlayerAutoAdvanceTrack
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
import java.util.Locale

private val HOTKEYS = listOf("Q", "W", "E", "R")

@Composable
internal fun RevealPhaseView(
    data: LiveRoomUiData,
    onHostNext: () -> Unit,
    onReplayVoice: () -> Unit,
    onToggleVoiceMute: () -> Unit
) {
    val question = data.currentQuestion ?: return
    val correctHero = question.correctHero ?: return
    val correctIndex = question.correctIndex ?: return
    // Host-ranked order and pre-round ranks, so every client shows the same standings.
    val sorted = remember(data.players) { PlayerRanking.standings(data.players) }
    val moves = remember(data.players) { PlayerRanking.moves(data.players) }

    val roundIdx = data.room.currentQuestionIndex
    val me = data.myPlayer
    val answeredThisRound = me != null && me.lastRoundIndex == roundIdx && me.lastAnswerIndex in 0..3
    val myCorrect = answeredThisRound && me.lastAnswerCorrect
    val myRank = if (me != null) sorted.indexOfFirst { it.uid == me.uid } + 1 else 0
    val myMove = if (me != null && myRank > 0) moves[me.uid] ?: 0 else 0
    val isLastRound = roundIdx + 1 >= data.room.questionIds.size

    val voteCounts = if (data.room.voteCounts.sum() > 0) {
        data.room.voteCounts
    } else {
        IntArray(4).also { counts ->
            data.players.forEach { p ->
                if (p.lastRoundIndex == roundIdx && p.lastAnswerIndex in 0..3) {
                    counts[p.lastAnswerIndex]++
                }
            }
        }.toList()
    }
    val totalVotes = voteCounts.sum()
    val voteDenom = totalVotes.coerceAtLeast(1)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 680.dp && !data.isSolo
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        modifier = Modifier.weight(1.1f),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        RevealVerdictCard(
                            me = me,
                            isSolo = data.isSolo,
                            myRank = myRank,
                            myMove = myMove,
                            answeredThisRound = answeredThisRound,
                            myCorrect = myCorrect,
                            question = question
                        )
                        CorrectHeroRevealCard(
                            question = question,
                            correctHero = correctHero,
                            gotItCount = voteCounts.getOrElse(correctIndex) { 0 },
                            totalPlayers = data.room.activeCount.takeIf { it > 0 } ?: data.players.size,
                            isSolo = data.isSolo
                        )
                    }
                    Column(
                        modifier = Modifier.weight(0.9f),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        RoomPicksCard(
                            question = question,
                            correctIndex = correctIndex,
                            voteCounts = voteCounts,
                            totalVotes = totalVotes,
                            voteDenom = voteDenom
                        )
                        if (data.isHost && !data.hostVoiceState.soundOff) {
                            HostVoiceControlBar(
                                voiceState = data.hostVoiceState,
                                onReplay = onReplayVoice,
                                onToggleMute = onToggleVoiceMute
                            )
                        }
                        RevealAdvanceControl(
                            data = data,
                            isLastRound = isLastRound,
                            onHostNext = onHostNext
                        )
                    }
                }
            } else {
                RevealVerdictCard(
                    me = me,
                    isSolo = data.isSolo,
                    myRank = myRank,
                    myMove = myMove,
                    answeredThisRound = answeredThisRound,
                    myCorrect = myCorrect,
                    question = question
                )
                CorrectHeroRevealCard(
                    question = question,
                    correctHero = correctHero,
                    gotItCount = voteCounts.getOrElse(correctIndex) { 0 },
                    totalPlayers = data.room.activeCount.takeIf { it > 0 } ?: data.players.size,
                    isSolo = data.isSolo
                )
                if (!data.isSolo) {
                    RoomPicksCard(
                        question = question,
                        correctIndex = correctIndex,
                        voteCounts = voteCounts,
                        totalVotes = totalVotes,
                        voteDenom = voteDenom
                    )
                }
                if (data.isHost && !data.hostVoiceState.soundOff) {
                    HostVoiceControlBar(
                        voiceState = data.hostVoiceState,
                        onReplay = onReplayVoice,
                        onToggleMute = onToggleVoiceMute
                    )
                }
                RevealAdvanceControl(
                    data = data,
                    isLastRound = isLastRound,
                    onHostNext = onHostNext
                )
            }
        }
    }
}

@Composable
private fun RevealVerdictCard(
    me: LocalPlayer?,
    isSolo: Boolean,
    myRank: Int,
    myMove: Int,
    answeredThisRound: Boolean,
    myCorrect: Boolean,
    question: DisplayQuestion
) {
    if (me == null) return
    val streakLabel = if (myCorrect) KahootScoring.killstreakLabel(me.streak) else null
    val borderColor = if (myCorrect) TileEmerald else DireEmber.copy(alpha = 0.7f)

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = ForgedSlate,
        border = BorderStroke(1.5.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("reveal_verdict_card")
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionPill(
                    text = when {
                        myCorrect -> stringResource(R.string.phase_verdict_correct)
                        answeredThisRound -> stringResource(R.string.phase_verdict_wrong)
                        else -> stringResource(R.string.phase_verdict_too_slow)
                    },
                    color = if (myCorrect) TileEmerald else DireEmber
                )
                if (!isSolo && myRank > 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.phase_rank_label, myRank),
                            style = MaterialTheme.typography.labelLarge,
                            color = IvoryPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        RankMovementText(move = myMove)
                    }
                }
            }

            Text(
                text = if (myCorrect) "+${me.lastRoundPoints}" else "+0",
                style = MaterialTheme.typography.displayMedium,
                color = if (myCorrect) Color(0xFF6EE7B7) else MistSecondary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("reveal_round_points")
            )

            if (myCorrect) {
                val basePts = if (me.lastBasePoints > 0) me.lastBasePoints else KahootScoring.BASE_POINTS
                val streakPts = if (me.lastStreakPoints > 0) me.lastStreakPoints
                else if (me.streak >= 2) ((me.streak - 1) * 100).coerceAtMost(500) else 0
                val speedPts = if (me.lastSpeedPoints > 0) me.lastSpeedPoints
                else (me.lastRoundPoints - basePts - streakPts).coerceAtLeast(0)

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = IronCharcoal,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BreakdownRow(
                            label = stringResource(R.string.phase_points_base),
                            value = "+$basePts"
                        )
                        BreakdownRow(
                            label = if (me.lastAnswerMs >= 0L) {
                                stringResource(
                                    R.string.phase_points_speed,
                                    String.format(Locale.US, "%.1f", me.lastAnswerMs / 1000.0)
                                )
                            } else {
                                stringResource(R.string.phase_points_speed_plain)
                            },
                            value = "+$speedPts"
                        )
                        if (streakPts > 0) {
                            BreakdownRow(
                                label = stringResource(R.string.phase_points_streak, me.streak),
                                value = "+$streakPts",
                                highlight = true
                            )
                        }
                    }
                }
                if (streakLabel != null) {
                    KillstreakPill(label = streakLabel, streak = me.streak)
                }
            } else {
                val pickedName = if (answeredThisRound) question.choices.getOrNull(me.lastAnswerIndex)?.name else null
                Text(
                    text = if (pickedName != null) {
                        stringResource(R.string.phase_you_picked, pickedName)
                    } else {
                        stringResource(R.string.phase_no_answer)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MistSecondary,
                    textAlign = TextAlign.Center
                )
                if (me.lastStreakBroken) {
                    SectionPill(
                        text = stringResource(R.string.phase_streak_broken),
                        color = DireEmber
                    )
                }
            }
        }
    }
}

@Composable
private fun BreakdownRow(
    label: String,
    value: String,
    highlight: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (highlight) AegisGoldBright else MistSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = if (highlight) AegisGoldBright else IvoryPrimary,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun CorrectHeroRevealCard(
    question: DisplayQuestion,
    correctHero: com.example.data.dota.DotaHero,
    gotItCount: Int,
    totalPlayers: Int,
    isSolo: Boolean
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = IronCharcoal,
        border = BorderStroke(1.dp, AegisGold.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HeroMinimapIcon(
                    heroId = correctHero.id,
                    heroName = correctHero.name,
                    badgeSize = 46.dp,
                    iconSize = 38.dp,
                    background = ObsidianBg
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.phase_correct_hero),
                        style = MaterialTheme.typography.labelSmall,
                        color = MistSecondary
                    )
                    Text(
                        text = correctHero.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = AegisGoldBright,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (correctHero.title.isNotBlank()) {
                            Text(
                                text = correctHero.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MistSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                        AttributeCrestBadge(attribute = correctHero.attribute, compact = true)
                    }
                }
                if (!isSolo) {
                    SectionPill(text = "$gotItCount/$totalPlayers", color = RadiantTeal)
                }
            }
            HorizontalDivider(color = SteelOutline.copy(alpha = 0.4f))
            Text(
                text = "“${question.quote}”",
                style = MaterialTheme.typography.bodyMedium,
                color = IvoryPrimary
            )
        }
    }
}

@Composable
private fun RoomPicksCard(
    question: DisplayQuestion,
    correctIndex: Int,
    voteCounts: List<Int>,
    totalVotes: Int,
    voteDenom: Int
) {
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.phase_room_picks),
                    style = MaterialTheme.typography.titleMedium,
                    color = IvoryPrimary
                )
                Text(
                    text = "$totalVotes",
                    style = MaterialTheme.typography.labelLarge,
                    color = MistSecondary
                )
            }
            question.choices.forEachIndexed { idx, hero ->
                val count = voteCounts.getOrElse(idx) { 0 }
                // Scaled by total votes (matching web edition roomPicks)
                val fraction = (count.toFloat() / voteDenom.toFloat()).coerceIn(0f, 1f)
                val style = kahootTileStyle(idx)
                val isRight = idx == correctIndex
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = HOTKEYS.getOrElse(idx) { "" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MistSecondary,
                                fontWeight = FontWeight.Bold
                            )
                            HeroMinimapIcon(
                                heroId = hero.id,
                                heroName = hero.name,
                                badgeSize = 26.dp,
                                iconSize = 22.dp,
                                background = ObsidianBg
                            )
                            Text(
                                text = hero.name + if (isRight) "  ✓" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isRight) Color(0xFF6EE7B7) else IvoryPrimary,
                                fontWeight = if (isRight) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
                                .fillMaxWidth(if (count > 0) fraction.coerceAtLeast(0.05f) else 0f)
                                .height(10.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (isRight) TileEmerald else style.start.copy(alpha = 0.55f))
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RevealAdvanceControl(
    data: LiveRoomUiData,
    isLastRound: Boolean,
    onHostNext: () -> Unit
) {
    val label = if (isLastRound) {
        stringResource(R.string.phase_show_podium)
    } else {
        stringResource(R.string.phase_show_standings)
    }
    if (data.isHost) {
        HostAutoAdvanceButton(
            label = label,
            remainingMs = data.remainingMs,
            phaseMs = data.phaseMs,
            enabled = !data.actionBusy,
            testTag = "show_standings_button",
            onClick = onHostNext
        )
    } else {
        PlayerAutoAdvanceTrack(
            nextLabel = label,
            remainingMs = data.remainingMs,
            phaseMs = data.phaseMs
        )
    }
}

@Composable
internal fun LeaderboardPhaseView(
    data: LiveRoomUiData,
    onHostNextRound: () -> Unit
) {
    val sorted = remember(data.players) { PlayerRanking.standings(data.players) }
    val moves = remember(data.players) { PlayerRanking.moves(data.players) }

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
                val rank = idx + 1
                val move = moves[player.uid] ?: 0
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
                                text = "#$rank",
                                style = MaterialTheme.typography.titleLarge,
                                color = if (idx == 0) AegisGold else MistSecondary
                            )
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = player.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (player.connected) IvoryPrimary else MistSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    RankMovementText(move = move)
                                    if (!player.connected) {
                                        SectionPill(text = stringResource(R.string.phase_offline_tag), color = DireEmber)
                                    }
                                }
                                if (player.streak >= 2) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.LocalFireDepartment,
                                            contentDescription = stringResource(R.string.phase_streak_cd),
                                            tint = DireEmber,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.phase_streak_count, player.streak),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AegisGoldBright
                                        )
                                    }
                                }
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = stringResource(R.string.phase_points_value, player.score),
                                style = MaterialTheme.typography.titleMedium,
                                color = AegisGoldBright,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (player.lastRoundPoints > 0) "+${player.lastRoundPoints}" else "+0",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (player.lastRoundPoints > 0) Color(0xFF6EE7B7) else MistSecondary
                            )
                        }
                    }
                }
            }
        }

        Box(modifier = Modifier.padding(vertical = 12.dp)) {
            if (data.isHost) {
                HostAutoAdvanceButton(
                    label = stringResource(R.string.phase_next_round),
                    remainingMs = data.remainingMs,
                    phaseMs = data.phaseMs,
                    enabled = !data.actionBusy,
                    testTag = "next_round_button",
                    onClick = onHostNextRound
                )
            } else {
                PlayerAutoAdvanceTrack(
                    nextLabel = stringResource(R.string.phase_next_round),
                    remainingMs = data.remainingMs,
                    phaseMs = data.phaseMs
                )
            }
        }
    }
}

@Composable
private fun RankMovementText(move: Int) {
    when {
        move > 0 -> Text(
            text = "▲$move",
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF6EE7B7),
            fontWeight = FontWeight.Bold
        )
        move < 0 -> Text(
            text = "▼${-move}",
            style = MaterialTheme.typography.labelSmall,
            color = DireEmber,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
internal fun PodiumPhaseView(
    data: LiveRoomUiData,
    onRematch: () -> Unit,
    onReturnHub: () -> Unit
) {
    val sorted = remember(data.players) { PlayerRanking.standings(data.players) }
    val me = data.myPlayer

    if (data.isSolo) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(12.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SectionPill(text = stringResource(R.string.phase_solo_complete).uppercase(), color = AegisGold)
                Spacer(modifier = Modifier.height(16.dp))
                Icon(
                    imageVector = Icons.Filled.EmojiEvents,
                    contentDescription = stringResource(R.string.phase_trophy_cd),
                    tint = AegisGold,
                    modifier = Modifier.size(56.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.phase_solo_score, me?.correctCount ?: 0, data.room.questionIds.size),
                    style = MaterialTheme.typography.displayLarge,
                    color = AegisGoldBright,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("solo_final_score")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = buildString {
                        append("${me?.score ?: 0} pts")
                        if ((me?.bestStreak ?: 0) >= 2) append("  •  Best streak ×${me?.bestStreak}")
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MistSecondary
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
            ) {
                OutlinedButton(
                    onClick = onReturnHub,
                    border = BorderStroke(1.dp, SteelOutline),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .testTag("return_hub_button")
                ) {
                    Text(stringResource(R.string.phase_return_hub), color = IvoryPrimary)
                }
                Button(
                    onClick = onRematch,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AegisGold,
                        contentColor = ObsidianOnGold
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .testTag("play_again_button")
                ) {
                    Text(stringResource(R.string.phase_play_again), fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }

    var showFullBoard by remember { mutableStateOf(false) }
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
                        contentDescription = stringResource(R.string.phase_trophy_cd),
                        tint = AegisGold,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = first?.displayName ?: stringResource(R.string.phase_podium_title),
                        style = MaterialTheme.typography.displayMedium,
                        color = AegisGoldBright,
                        textAlign = TextAlign.Center
                    )
                    if (first != null) {
                        Text(
                            text = stringResource(R.string.phase_podium_winner_line, first.score, first.correctCount, data.room.questionIds.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MistSecondary
                        )
                    }
                    if (!showFullBoard) {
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
                                    score = second.score.toLong(),
                                    height = 115.dp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (first != null) {
                                PodiumBarColumn(
                                    rank = 1,
                                    displayName = first.displayName,
                                    score = first.score.toLong(),
                                    height = 152.dp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (third != null) {
                                PodiumBarColumn(
                                    rank = 3,
                                    displayName = third.displayName,
                                    score = third.score.toLong(),
                                    height = 90.dp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            if (showFullBoard || sorted.size <= 3) {
                itemsIndexed(sorted, key = { _, p -> p.uid }) { idx, player ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (player.uid == data.myPlayer?.uid) AegisGold.copy(alpha = 0.14f) else ForgedSlate,
                        border = BorderStroke(1.dp, if (idx == 0) AegisGold.copy(alpha = 0.6f) else SteelOutline.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "#${idx + 1}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (idx == 0) AegisGold else MistSecondary
                                )
                                Column {
                                    Text(player.displayName, style = MaterialTheme.typography.titleSmall, color = IvoryPrimary)
                                    Text(
                                        text = stringResource(R.string.phase_board_player_line, player.correctCount, data.room.questionIds.size, player.bestStreak),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MistSecondary
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.phase_points_value, player.score),
                                style = MaterialTheme.typography.titleMedium,
                                color = AegisGoldBright,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(vertical = 12.dp)
        ) {
            if (sorted.size > 3) {
                OutlinedButton(
                    onClick = { showFullBoard = !showFullBoard },
                    border = BorderStroke(1.dp, RadiantTeal.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("toggle_full_board_button")
                ) {
                    Text(
                        text = if (showFullBoard) {
                            stringResource(R.string.phase_show_podium_view)
                        } else {
                            stringResource(R.string.phase_full_board)
                        },
                        color = RadiantTeal
                    )
                }
            }

            if (data.isHost) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onReturnHub,
                        border = BorderStroke(1.dp, SteelOutline),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .testTag("return_hub_button")
                    ) {
                        Text(stringResource(R.string.phase_return_hub), color = IvoryPrimary)
                    }
                    Button(
                        onClick = onRematch,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AegisGold,
                            contentColor = ObsidianOnGold
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .testTag("rematch_button")
                    ) {
                        Text(stringResource(R.string.phase_rematch), fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.phase_rematch_waiting),
                    style = MaterialTheme.typography.bodySmall,
                    color = MistSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = onReturnHub,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AegisGold,
                        contentColor = ObsidianOnGold
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("return_hub_button")
                ) {
                    Text(stringResource(R.string.phase_return_hub), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}
