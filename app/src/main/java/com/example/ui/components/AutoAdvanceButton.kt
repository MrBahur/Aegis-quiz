package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisGoldBright
import com.example.ui.theme.ForgedSlate
import com.example.ui.theme.MistSecondary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianOnGold
import com.example.ui.theme.SteelOutline
import kotlin.math.ceil

/**
 * Host CTA button with an integrated filling progress bar during timed auto-advance phases
 * (REVEAL / LEADERBOARD). When [phaseMs] <= 0 (manual mode or older host), renders a plain CTA.
 */
@Composable
fun HostAutoAdvanceButton(
    label: String,
    remainingMs: Long,
    phaseMs: Long,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasAuto = phaseMs > 0L
    val progress = if (hasAuto) {
        (1f - (remainingMs.toFloat() / phaseMs.toFloat())).coerceIn(0f, 1f)
    } else {
        0f
    }
    val secsLeft = if (hasAuto) ceil(remainingMs / 1000.0).toInt().coerceAtLeast(1) else 0

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AegisGold.copy(alpha = if (enabled) 0.24f else 0.12f),
        border = BorderStroke(1.5.dp, if (enabled) AegisGold else SteelOutline),
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(testTag)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (hasAuto) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(AegisGold)
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .background(if (enabled) AegisGold else SteelOutline)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                val textColor = if (!hasAuto || progress >= 0.45f) ObsidianOnGold else AegisGoldBright
                Text(
                    text = if (hasAuto) "$label · ${secsLeft}s" else label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = textColor
                )
            }
        }
    }
}

/**
 * Read-only player countdown bar during timed REVEAL / LEADERBOARD phases.
 * Hidden cleanly when [phaseMs] <= 0 (manual mode or older host).
 */
@Composable
fun PlayerAutoAdvanceTrack(
    nextLabel: String,
    remainingMs: Long,
    phaseMs: Long,
    modifier: Modifier = Modifier
) {
    if (phaseMs <= 0L) {
        Text(
            text = stringResource(R.string.phase_waiting_host),
            style = MaterialTheme.typography.bodyMedium,
            color = MistSecondary,
            textAlign = TextAlign.Center,
            modifier = modifier.fillMaxWidth()
        )
        return
    }
    val progress = (1f - (remainingMs.toFloat() / phaseMs.toFloat())).coerceIn(0f, 1f)
    val secsLeft = ceil(remainingMs / 1000.0).toInt().coerceAtLeast(1)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ForgedSlate,
        border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.6f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("player_auto_advance_track")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.phase_auto_next_in, nextLabel, secsLeft),
                style = MaterialTheme.typography.labelMedium,
                color = MistSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(ObsidianBg)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .background(AegisGold)
                )
            }
        }
    }
}
