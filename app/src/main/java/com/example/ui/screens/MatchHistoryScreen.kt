package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.firestore.MatchHistoryDoc
import com.example.ui.components.SectionPill
import com.example.ui.theme.AegisGold
import com.example.ui.theme.DireEmber
import com.example.ui.theme.ForgedSlate
import com.example.ui.theme.IronCharcoal
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.MistSecondary
import com.example.ui.theme.PodiumBronze
import com.example.ui.theme.PodiumGold
import com.example.ui.theme.PodiumSilver
import com.example.ui.theme.RadiantTeal
import com.example.ui.theme.SteelOutline
import com.example.viewmodel.ArenaHubViewModel
import com.example.viewmodel.UiState
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
fun MatchHistoryScreen(
    viewModel: ArenaHubViewModel,
    contentPadding: PaddingValues
) {
    val historyState by viewModel.matchHistory.collectAsStateWithLifecycle()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.history_title).uppercase(),
                    style = MaterialTheme.typography.headlineLarge,
                    color = AegisGold
                )
            }

            when (val state = historyState) {
                is UiState.Loading -> {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = AegisGold)
                        }
                    }
                }

                is UiState.Error -> {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = DireEmber.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, DireEmber.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = state.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFFFCA5A5),
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }

                is UiState.Success -> {
                    val entries = state.data
                    if (entries.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = ForgedSlate,
                                border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(28.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.EmojiEvents,
                                        contentDescription = null,
                                        tint = AegisGold.copy(alpha = 0.7f),
                                        modifier = Modifier.size(48.dp)
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = stringResource(R.string.history_empty_title),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = IvoryPrimary,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.history_empty_desc),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MistSecondary,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    } else {
                        item {
                            CareerStatsSummary(entries = entries)
                        }
                        items(entries, key = { it.id.ifBlank { it.roomCode } }) { entry ->
                            MatchHistoryCard(entry = entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CareerStatsSummary(entries: List<MatchHistoryDoc>) {
    val matches = entries.size
    val wins = entries.count { it.rank == 1L }
    val totalCorrect = entries.sumOf { it.correctCount }
    val totalRounds = entries.sumOf { it.totalRounds }.coerceAtLeast(1L)
    val accuracyPct = ((totalCorrect * 100L) / totalRounds).toInt()
    val bestStreak = entries.maxOfOrNull { it.bestStreak } ?: 0L

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StatTile(
            label = stringResource(R.string.history_stat_matches),
            value = "$matches",
            accent = IvoryPrimary,
            modifier = Modifier.weight(1f)
        )
        StatTile(
            label = stringResource(R.string.history_stat_wins),
            value = "$wins",
            accent = AegisGold,
            modifier = Modifier.weight(1f)
        )
        StatTile(
            label = stringResource(R.string.history_stat_accuracy),
            value = "$accuracyPct%",
            accent = RadiantTeal,
            modifier = Modifier.weight(1f)
        )
        StatTile(
            label = stringResource(R.string.history_stat_streak),
            value = "${bestStreak}x",
            accent = DireEmber,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ForgedSlate,
        border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.6f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(vertical = 14.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                color = accent,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MistSecondary
            )
        }
    }
}

@Composable
private fun MatchHistoryCard(entry: MatchHistoryDoc) {
    val rankColor = when (entry.rank) {
        1L -> PodiumGold
        2L -> PodiumSilver
        3L -> PodiumBronze
        else -> MistSecondary
    }
    val dateLabel = entry.playedAt?.toDate()?.let { date ->
        SimpleDateFormat("MMM d • HH:mm", Locale.getDefault()).format(date)
    } ?: "Recent"

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = IronCharcoal,
        border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = rankColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, rankColor.copy(alpha = 0.6f)),
                    modifier = Modifier.size(50.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "#${entry.rank}",
                            style = MaterialTheme.typography.titleMedium,
                            color = rankColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "ROOM ${entry.roomCode}",
                            style = MaterialTheme.typography.titleSmall,
                            color = IvoryPrimary
                        )
                        SectionPill(text = entry.parsedFilter().label)
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${entry.correctCount}/${entry.totalRounds} correct • ${entry.totalPlayers} players • $dateLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistSecondary
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${entry.score}",
                    style = MaterialTheme.typography.titleLarge,
                    color = AegisGold,
                    fontWeight = FontWeight.Bold
                )
                if (entry.bestStreak >= 2L) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.LocalFireDepartment,
                            contentDescription = "Best streak",
                            tint = DireEmber,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "${entry.bestStreak}x",
                            style = MaterialTheme.typography.labelSmall,
                            color = MistSecondary
                        )
                    }
                }
            }
        }
    }
}
