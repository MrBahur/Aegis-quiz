package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.ui.res.stringResource
import com.example.R
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.dota.HeroAttribute
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisGoldBright
import com.example.ui.theme.AttrAgility
import com.example.ui.theme.AttrIntelligence
import com.example.ui.theme.AttrStrength
import com.example.ui.theme.AttrUniversal
import com.example.ui.theme.DireEmber
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PodiumBronze
import com.example.ui.theme.PodiumGold
import com.example.ui.theme.PodiumSilver
import com.example.ui.theme.SteelOutline
import com.example.ui.theme.TileAmber
import com.example.ui.theme.TileAmberDark
import com.example.ui.theme.TileCrimson
import com.example.ui.theme.TileCrimsonDark
import com.example.ui.theme.TileEmerald
import com.example.ui.theme.TileEmeraldDark
import com.example.ui.theme.TileSapphire
import com.example.ui.theme.TileSapphireDark

@Composable
fun ArenaBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(AegisGold.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.12f),
                    radius = size.width * 0.85f
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(DireEmber.copy(alpha = 0.10f), Color.Transparent),
                    center = Offset(size.width * 0.1f, size.height * 0.78f),
                    radius = size.width * 0.65f
                )
            )
        }
        content()
    }
}

fun attributeColor(attribute: HeroAttribute): Color = when (attribute) {
    HeroAttribute.STRENGTH -> AttrStrength
    HeroAttribute.AGILITY -> AttrAgility
    HeroAttribute.INTELLIGENCE -> AttrIntelligence
    HeroAttribute.UNIVERSAL -> AttrUniversal
}

fun attributeIcon(attribute: HeroAttribute): ImageVector = when (attribute) {
    HeroAttribute.STRENGTH -> Icons.Filled.Shield
    HeroAttribute.AGILITY -> Icons.Filled.Bolt
    HeroAttribute.INTELLIGENCE -> Icons.Filled.Star
    HeroAttribute.UNIVERSAL -> Icons.Filled.Diamond
}

@Composable
fun AttributeCrestBadge(
    attribute: HeroAttribute,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val color = attributeColor(attribute)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 8.dp else 10.dp,
                vertical = if (compact) 4.dp else 5.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = attributeIcon(attribute),
                contentDescription = attribute.label,
                tint = color,
                modifier = Modifier.size(if (compact) 13.dp else 15.dp)
            )
            Text(
                text = if (compact) attribute.shortLabel else attribute.label.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

data class KahootTileStyle(
    val start: Color,
    val end: Color
)

fun kahootTileStyle(index: Int): KahootTileStyle = when (index % 4) {
    0 -> KahootTileStyle(TileCrimson, TileCrimsonDark)
    1 -> KahootTileStyle(TileSapphire, TileSapphireDark)
    2 -> KahootTileStyle(TileAmber, TileAmberDark)
    else -> KahootTileStyle(TileEmerald, TileEmeraldDark)
}

private val ANSWER_HOTKEYS = listOf("Q", "W", "E", "R")

@Composable
fun KahootAnswerTile(
    index: Int,
    heroId: String?,
    heroName: String,
    selected: Boolean,
    dimmed: Boolean,
    isCorrectHighlight: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val style = kahootTileStyle(index)
    val hotkey = ANSWER_HOTKEYS.getOrElse(index) { "" }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tileScale"
    )
    val tileAlpha by animateFloatAsState(
        targetValue = if (dimmed && !isCorrectHighlight) 0.36f else 1f,
        label = "tileAlpha"
    )

    val borderStroke = when {
        isCorrectHighlight -> BorderStroke(3.dp, Color(0xFF6EE7B7))
        selected -> BorderStroke(3.dp, AegisGoldBright)
        else -> BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
    }

    Box(
        modifier = modifier
            .scale(scale)
            .alpha(tileAlpha)
            .heightIn(min = 108.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(style.start, style.end)))
            .border(borderStroke, RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(color = Color.White),
                enabled = enabled,
                onClick = onClick
            )
            .testTag("answer_tile_$index")
            .padding(14.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = ObsidianBg.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f))
                    ) {
                        Text(
                            text = hotkey,
                            style = MaterialTheme.typography.labelSmall,
                            color = IvoryPrimary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                    HeroMinimapIcon(
                        heroId = heroId,
                        heroName = heroName,
                        modifier = Modifier.testTag("answer_tile_icon_$index")
                    )
                }
                when {
                    isCorrectHighlight -> Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.tile_correct_cd),
                        tint = Color(0xFF6EE7B7),
                        modifier = Modifier.size(22.dp)
                    )
                    selected -> Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = ObsidianBg.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, AegisGoldBright)
                    ) {
                        Text(
                            text = stringResource(R.string.tile_locked),
                            style = MaterialTheme.typography.labelSmall,
                            color = AegisGoldBright,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = heroName,
                style = MaterialTheme.typography.titleMedium,
                color = IvoryPrimary,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ArenaCountdownBar(
    remainingMs: Long,
    totalMs: Long,
    modifier: Modifier = Modifier
) {
    val rawProgress = if (totalMs > 0L) {
        (remainingMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "timerBar"
    )
    val urgent = remainingMs in 1L..4000L

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xFF1F2937))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(animatedProgress)
                .height(10.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(
                    Brush.horizontalGradient(
                        if (urgent) listOf(DireEmber, Color(0xFFB91C1C))
                        else listOf(AegisGoldBright, AegisGold)
                    )
                )
        )
    }
}

@Composable
fun KillstreakPill(
    label: String,
    streak: Int,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = DireEmber.copy(alpha = 0.2f),
        border = BorderStroke(1.dp, DireEmber.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.LocalFireDepartment,
                contentDescription = stringResource(R.string.killstreak_cd),
                tint = AegisGoldBright,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = stringResource(R.string.killstreak_label, label, streak),
                style = MaterialTheme.typography.labelMedium,
                color = AegisGoldBright,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun PodiumBarColumn(
    rank: Int,
    displayName: String,
    score: Long,
    height: Dp,
    modifier: Modifier = Modifier
) {
    val accent = when (rank) {
        1 -> PodiumGold
        2 -> PodiumSilver
        else -> PodiumBronze
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom
    ) {
        Text(
            text = displayName,
            style = MaterialTheme.typography.titleSmall,
            color = IvoryPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.phase_points_value, score),
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 6.dp, bottomEnd = 6.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(accent.copy(alpha = 0.32f), accent.copy(alpha = 0.08f))
                    )
                )
                .border(
                    width = 1.5.dp,
                    color = accent.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.25f))
                    .border(1.dp, accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "#$rank",
                    style = MaterialTheme.typography.labelLarge,
                    color = accent,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun SectionPill(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = AegisGold
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.42f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun SubtleDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(SteelOutline.copy(alpha = 0.45f))
    )
}
