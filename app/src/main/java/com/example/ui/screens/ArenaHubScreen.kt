package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.local.DiscoveredLanRoom
import com.example.data.local.RoomProbeInfo
import com.example.data.local.RoomSessionConfig
import com.example.ui.components.SectionPill
import com.example.ui.components.attributeColor
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisGoldBright
import com.example.ui.theme.AttrUniversal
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
import com.example.ui.theme.TileSapphire
import com.example.viewmodel.ArenaHubViewModel
import com.example.web.LanClientError
import com.example.web.LanClientException
import com.example.web.LanProtocolValidator
import com.example.web.LocalLanClient
import kotlinx.coroutines.delay

private sealed class JoinProbeUiState {
    data object Idle : JoinProbeUiState()
    data object Checking : JoinProbeUiState()
    data class Open(val info: RoomProbeInfo) : JoinProbeUiState()
    data class Full(val info: RoomProbeInfo) : JoinProbeUiState()
    data class InProgress(val info: RoomProbeInfo, val canRejoin: Boolean) : JoinProbeUiState()
    data class WrongRoom(val message: String) : JoinProbeUiState()
    data object LegacyHost : JoinProbeUiState()
    data class Unreachable(val message: String) : JoinProbeUiState()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArenaHubScreen(
    viewModel: ArenaHubViewModel,
    defaultNickname: String,
    defaultCrest: HeroAttribute,
    onStartSession: (RoomSessionConfig) -> Unit,
    contentPadding: PaddingValues
) {
    val discoveredRooms by viewModel.discoveredRooms.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()

    var showHostSheet by remember { mutableStateOf(false) }
    var showSoloSheet by remember { mutableStateOf(false) }
    var joinTarget by remember { mutableStateOf<DiscoveredLanRoom?>(null) }
    var showJoinSheet by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                ArenaHeroHeader()
            }

            // Primary Action Cards: Host Local Room, Join on Wi-Fi, Solo Practice
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrimaryActionCard(
                        title = stringResource(R.string.hub_host_title),
                        subtitle = stringResource(R.string.hub_host_subtitle),
                        badge = "HOST + OFFLINE HERO VOICES",
                        accent = AegisGold,
                        icon = Icons.Filled.AddCircle,
                        testTag = "host_room_button",
                        onClick = { showHostSheet = true }
                    )
                    PrimaryActionCard(
                        title = stringResource(R.string.hub_join_title),
                        subtitle = stringResource(R.string.hub_join_subtitle),
                        badge = "LOCAL WI-FI",
                        accent = RadiantTeal,
                        icon = Icons.Filled.Wifi,
                        testTag = "join_room_button",
                        onClick = {
                            joinTarget = null
                            showJoinSheet = true
                        }
                    )
                    PrimaryActionCard(
                        title = stringResource(R.string.hub_solo_title),
                        subtitle = stringResource(R.string.hub_solo_subtitle),
                        badge = stringResource(R.string.hub_solo_badge),
                        accent = AttrUniversal,
                        icon = Icons.Filled.Headphones,
                        testTag = "solo_practice_button",
                        onClick = { showSoloSheet = true }
                    )
                }
            }

            // Nearby Wi-Fi Rooms Header
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.hub_nearby_rooms),
                            style = MaterialTheme.typography.titleMedium,
                            color = IvoryPrimary
                        )
                        Text(
                            text = stringResource(R.string.hub_catalog_counts, DotaQuizEngine.allHeroes.size, DotaQuizEngine.allQuotes.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MistSecondary
                        )
                    }
                    TextButton(
                        onClick = { viewModel.refreshNearbyRooms() },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("refresh_rooms_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.hub_refresh_rooms),
                            tint = AegisGold,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.hub_refresh_rooms),
                            color = AegisGold,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            if (discoveredRooms.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = ForgedSlate,
                        border = BorderStroke(1.dp, SteelOutline.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Wifi,
                                contentDescription = null,
                                tint = if (isScanning) RadiantTeal else MistSecondary.copy(alpha = 0.6f),
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.hub_no_nearby_rooms),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MistSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                items(discoveredRooms, key = { it.baseUrl }) { room ->
                    DiscoveredRoomCard(
                        room = room,
                        onClick = {
                            joinTarget = room
                            showJoinSheet = true
                        }
                    )
                }
            }
        }
    }

    if (showHostSheet) {
        HostRoomModalSheet(
            defaultName = defaultNickname.ifBlank { "Arena Host" },
            defaultCrest = defaultCrest,
            onDismiss = { showHostSheet = false },
            onConfirm = { name, avatar, rounds, timer, filter, hostPlays, soundOn ->
                showHostSheet = false
                onStartSession(
                    RoomSessionConfig.HostSession(
                        hostName = name,
                        hostAvatar = avatar,
                        roundCount = rounds,
                        timeLimitSec = timer,
                        attributeFilter = filter,
                        hostParticipating = hostPlays,
                        soundEnabled = soundOn
                    )
                )
            }
        )
    }

    if (showSoloSheet) {
        SoloPracticeModalSheet(
            defaultName = defaultNickname.ifBlank { "You" },
            defaultCrest = defaultCrest,
            onDismiss = { showSoloSheet = false },
            onConfirm = { name, avatar, rounds, timer, filter, soundOn ->
                showSoloSheet = false
                onStartSession(
                    RoomSessionConfig.SoloSession(
                        playerName = name,
                        playerAvatar = avatar,
                        roundCount = rounds,
                        timeLimitSec = timer,
                        attributeFilter = filter,
                        soundEnabled = soundOn
                    )
                )
            }
        )
    }

    if (showJoinSheet) {
        JoinRoomModalSheet(
            defaultName = defaultNickname.ifBlank { "Dota Hero" },
            defaultCrest = defaultCrest,
            prefilledRoom = joinTarget,
            hasResumeToken = { url, code -> viewModel.hasResumeToken(url, code) },
            onDismiss = { showJoinSheet = false },
            onConfirm = { rawAddress, extractedCode, name, avatar ->
                showJoinSheet = false
                onStartSession(
                    RoomSessionConfig.JoinSession(
                        serverBaseUrl = rawAddress,
                        // Resolved by the sheet for the exact address being joined; never a stale pick.
                        roomCode = extractedCode,
                        playerName = name,
                        playerAvatar = avatar
                    )
                )
            }
        )
    }
}

@Composable
private fun ArenaHeroHeader() {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = ForgedSlate,
        border = BorderStroke(1.dp, AegisGold.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(modifier = Modifier.height(168.dp)) {
            Image(
                painter = painterResource(id = R.drawable.img_arena_hero_banner_1796137479953),
                contentDescription = stringResource(R.string.hub_banner_cd),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                ObsidianBg.copy(alpha = 0.35f),
                                ObsidianBg.copy(alpha = 0.88f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_aegis_icon_1796137478561),
                        contentDescription = stringResource(R.string.hub_emblem_cd),
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.app_name).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                            color = AegisGoldBright,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.hub_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = RadiantTeal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Column {
                    SectionPill(text = stringResource(R.string.hub_catalog_badge))
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.hub_tagline),
                        style = MaterialTheme.typography.headlineSmall,
                        color = IvoryPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun PrimaryActionCard(
    title: String,
    subtitle: String,
    badge: String,
    accent: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = ForgedSlate,
        border = BorderStroke(1.5.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .background(
                    Brush.horizontalGradient(
                        listOf(accent.copy(alpha = 0.14f), Color.Transparent)
                    )
                )
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = accent.copy(alpha = 0.2f),
                modifier = Modifier.size(52.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = accent,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = IvoryPrimary
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MistSecondary
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = accent
            )
        }
    }
}

@Composable
private fun DiscoveredRoomCard(
    room: DiscoveredLanRoom,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = IronCharcoal,
        border = BorderStroke(1.dp, RadiantTeal.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("nearby_room_${room.roomCode}")
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = room.hostName,
                        style = MaterialTheme.typography.titleMedium,
                        color = IvoryPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    SectionPill(text = room.roomCode, color = RadiantTeal)
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${room.hostAddress}:${room.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MistSecondary
                )
            }
            Surface(
                shape = CircleShape,
                color = RadiantTeal.copy(alpha = 0.2f),
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Join ${room.hostName}",
                        tint = RadiantTeal
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HostRoomModalSheet(
    defaultName: String,
    defaultCrest: HeroAttribute,
    onDismiss: () -> Unit,
    onConfirm: (String, HeroAttribute, Int, Int, AttributeFilter, Boolean, Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var nickname by remember { mutableStateOf(defaultName.take(24)) }
    var selectedAvatar by remember { mutableStateOf(defaultCrest) }
    var roundCount by remember { mutableIntStateOf(10) }
    var timeLimitSec by remember { mutableIntStateOf(15) }
    var attributeFilter by remember { mutableStateOf(AttributeFilter.ALL) }
    var hostPlays by remember { mutableStateOf(true) }
    var soundOn by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ForgedSlate,
        contentColor = IvoryPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.host_sheet_title),
                style = MaterialTheme.typography.headlineMedium,
                color = AegisGold
            )

            OutlinedTextField(
                value = nickname,
                onValueChange = { if (it.length <= 24) nickname = it },
                label = { Text(stringResource(R.string.join_nickname_label)) },
                singleLine = true,
                colors = arenaTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("host_nickname_input")
            )

            MatchRuleSelectors(
                roundCount = roundCount,
                onRoundChange = { roundCount = it },
                timeLimitSec = timeLimitSec,
                onTimeChange = { timeLimitSec = it },
                attributeFilter = attributeFilter,
                onFilterChange = { attributeFilter = it }
            )

            CrestSelector(selected = selectedAvatar, onSelect = { selectedAvatar = it })

            SettingSwitchRow(
                label = stringResource(R.string.host_plays_label),
                description = stringResource(R.string.host_plays_desc),
                checked = hostPlays,
                onCheckedChange = { hostPlays = it },
                testTag = "host_plays_switch"
            )

            SettingSwitchRow(
                label = stringResource(R.string.sound_enabled_label),
                description = stringResource(R.string.sound_enabled_desc),
                checked = soundOn,
                onCheckedChange = { soundOn = it },
                testTag = "host_sound_switch"
            )

            Button(
                onClick = {
                    onConfirm(nickname, selectedAvatar, roundCount, timeLimitSec, attributeFilter, hostPlays, soundOn)
                },
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AegisGold,
                    contentColor = ObsidianOnGold
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("confirm_host_room_button")
            ) {
                Text(stringResource(R.string.host_open_lobby), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = IronCharcoal,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    color = IvoryPrimary
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MistSecondary
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ObsidianOnGold,
                    checkedTrackColor = AegisGold
                ),
                modifier = Modifier.testTag(testTag)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoloPracticeModalSheet(
    defaultName: String,
    defaultCrest: HeroAttribute,
    onDismiss: () -> Unit,
    onConfirm: (String, HeroAttribute, Int, Int, AttributeFilter, Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var roundCount by remember { mutableIntStateOf(10) }
    var timeLimitSec by remember { mutableIntStateOf(15) }
    var attributeFilter by remember { mutableStateOf(AttributeFilter.ALL) }
    var soundOn by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ForgedSlate,
        contentColor = IvoryPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.solo_sheet_title),
                style = MaterialTheme.typography.headlineMedium,
                color = AttrUniversal
            )
            Text(
                text = stringResource(R.string.solo_sheet_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MistSecondary
            )

            MatchRuleSelectors(
                roundCount = roundCount,
                onRoundChange = { roundCount = it },
                timeLimitSec = timeLimitSec,
                onTimeChange = { timeLimitSec = it },
                attributeFilter = attributeFilter,
                onFilterChange = { attributeFilter = it }
            )

            SettingSwitchRow(
                label = stringResource(R.string.sound_enabled_label),
                description = stringResource(R.string.sound_enabled_desc),
                checked = soundOn,
                onCheckedChange = { soundOn = it },
                testTag = "solo_sound_switch"
            )

            Button(
                onClick = { onConfirm(defaultName, defaultCrest, roundCount, timeLimitSec, attributeFilter, soundOn) },
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AegisGold,
                    contentColor = ObsidianOnGold
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("confirm_solo_practice_button")
            ) {
                Text(stringResource(R.string.solo_start_button), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JoinRoomModalSheet(
    defaultName: String,
    defaultCrest: HeroAttribute,
    prefilledRoom: DiscoveredLanRoom?,
    hasResumeToken: (String, String?) -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, String?, String, HeroAttribute) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hostAddress by remember(prefilledRoom) {
        mutableStateOf(
            if (prefilledRoom != null) prefilledRoom.joinUrl else ""
        )
    }
    var nickname by remember { mutableStateOf(defaultName.take(24)) }
    var selectedAvatar by remember { mutableStateOf(defaultCrest) }
    var probeState by remember { mutableStateOf<JoinProbeUiState>(JoinProbeUiState.Idle) }
    // The target the current probeState belongs to; results for any other target are ignored.
    var probedTarget by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var probeTrigger by remember { mutableIntStateOf(0) }

    val parsedTarget = remember(hostAddress) { LanProtocolValidator.parseLanAddress(hostAddress) }
    // A code in the pasted link wins. A discovered room's code only applies while the address still
    // points at that same host.
    val prefilledCodeForTarget = prefilledRoom?.roomCode?.takeIf {
        parsedTarget != null &&
            LanProtocolValidator.parseLanAddress(prefilledRoom.baseUrl)?.baseUrl == parsedTarget.baseUrl
    }
    val expectedCode = parsedTarget?.roomCode ?: prefilledCodeForTarget
    val currentTarget = parsedTarget?.let { it.baseUrl to expectedCode }
    val probeForCurrent = probeState.takeIf { probedTarget == currentTarget } ?: JoinProbeUiState.Idle
    val resolvedCode = expectedCode ?: when (probeForCurrent) {
        is JoinProbeUiState.Open -> probeForCurrent.info.code
        is JoinProbeUiState.Full -> probeForCurrent.info.code
        is JoinProbeUiState.InProgress -> probeForCurrent.info.code
        else -> null
    }

    // Debounced live room probe; cancels automatically when input changes or sheet dismisses
    LaunchedEffect(currentTarget, probeTrigger) {
        val target = currentTarget
        if (target == null) {
            probeState = JoinProbeUiState.Idle
            probedTarget = null
            return@LaunchedEffect
        }
        delay(350L)
        probeState = JoinProbeUiState.Checking
        probedTarget = target
        val (baseUrl, code) = target
        val result = LocalLanClient.probeRoom(baseUrl, code)
        probeState = result.fold(
            onSuccess = { info ->
                when {
                    !info.isLobby -> JoinProbeUiState.InProgress(
                        info = info,
                        canRejoin = hasResumeToken(baseUrl, info.code)
                    )
                    info.isFull -> JoinProbeUiState.Full(info)
                    else -> JoinProbeUiState.Open(info)
                }
            },
            onFailure = { err ->
                val clientErr = (err as? LanClientException)?.error
                when (clientErr) {
                    is LanClientError.WrongRoom -> JoinProbeUiState.WrongRoom(clientErr.userMessage)
                    is LanClientError.RoomClosed -> JoinProbeUiState.WrongRoom(clientErr.userMessage)
                    is LanClientError.ProbeUnsupported -> JoinProbeUiState.LegacyHost
                    else -> JoinProbeUiState.Unreachable(clientErr?.userMessage.orEmpty())
                }
            }
        )
        probedTarget = target
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ForgedSlate,
        contentColor = IvoryPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.join_sheet_title),
                style = MaterialTheme.typography.headlineMedium,
                color = RadiantTeal
            )

            OutlinedTextField(
                value = hostAddress,
                onValueChange = { if (it.length <= 160) hostAddress = it },
                label = { Text(stringResource(R.string.join_address_label)) },
                placeholder = { Text(stringResource(R.string.join_address_hint)) },
                singleLine = true,
                colors = arenaTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("join_host_address_input")
            )

            JoinProbeBanner(
                state = probeForCurrent,
                onRetry = { probeTrigger++ }
            )

            OutlinedTextField(
                value = nickname,
                onValueChange = { if (it.length <= 24) nickname = it },
                label = { Text(stringResource(R.string.join_nickname_label)) },
                singleLine = true,
                colors = arenaTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("join_nickname_input")
            )

            CrestSelector(selected = selectedAvatar, onSelect = { selectedAvatar = it })

            Button(
                onClick = { onConfirm(hostAddress, resolvedCode, nickname, selectedAvatar) },
                enabled = hostAddress.trim().isNotEmpty(),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TileSapphire,
                    contentColor = IvoryPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("confirm_join_room_button")
            ) {
                Text(stringResource(R.string.join_enter_arena), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun JoinProbeBanner(
    state: JoinProbeUiState,
    onRetry: () -> Unit
) {
    if (state is JoinProbeUiState.Idle) return

    val (text, toneColor, showRetry) = when (state) {
        is JoinProbeUiState.Checking -> Triple(stringResource(R.string.join_probe_checking), RadiantTeal, false)
        is JoinProbeUiState.Open -> Triple(
            if (state.info.playerCount == 0) {
                stringResource(R.string.join_probe_open_empty, state.info.code, state.info.maxPlayers)
            } else {
                stringResource(
                    R.string.join_probe_open_count,
                    state.info.code,
                    state.info.playerCount,
                    state.info.maxPlayers
                )
            },
            TileEmerald,
            false
        )
        is JoinProbeUiState.Full -> Triple(
            stringResource(R.string.join_probe_full, state.info.code, state.info.playerCount, state.info.maxPlayers),
            DireEmber,
            false
        )
        is JoinProbeUiState.InProgress -> Triple(
            if (state.canRejoin) {
                stringResource(R.string.join_probe_can_rejoin, state.info.code)
            } else {
                stringResource(R.string.join_probe_in_progress, state.info.code)
            },
            if (state.canRejoin) TileEmerald else DireEmber,
            false
        )
        is JoinProbeUiState.WrongRoom -> Triple(state.message, DireEmber, true)
        is JoinProbeUiState.Unreachable -> Triple(stringResource(R.string.join_probe_unreachable), MistSecondary, true)
        JoinProbeUiState.LegacyHost -> Triple(stringResource(R.string.join_probe_legacy_host), MistSecondary, false)
        JoinProbeUiState.Idle -> return
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = IronCharcoal,
        border = BorderStroke(1.dp, toneColor.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("join_probe_status")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state is JoinProbeUiState.Checking) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = RadiantTeal, strokeWidth = 2.dp)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = toneColor,
                modifier = Modifier.weight(1f)
            )
            if (showRetry) {
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("join_probe_retry_button")
                ) {
                    Text(stringResource(R.string.join_probe_retry), color = AegisGold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MatchRuleSelectors(
    roundCount: Int,
    onRoundChange: (Int) -> Unit,
    timeLimitSec: Int,
    onTimeChange: (Int) -> Unit,
    attributeFilter: AttributeFilter,
    onFilterChange: (AttributeFilter) -> Unit
) {
    Text(stringResource(R.string.host_rounds_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(5, 10, 15, 20).forEach { count ->
            FilterChip(
                selected = roundCount == count,
                onClick = { onRoundChange(count) },
                label = { Text("$count") },
                colors = arenaChipColors(),
                modifier = Modifier.testTag("rounds_chip_$count")
            )
        }
    }

    Text(stringResource(R.string.host_timer_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(10 to "10s Blitz", 15 to "15s Classic", 20 to "20s Relaxed").forEach { (sec, label) ->
            FilterChip(
                selected = timeLimitSec == sec,
                onClick = { onTimeChange(sec) },
                label = { Text(label) },
                colors = arenaChipColors(),
                modifier = Modifier.testTag("timer_chip_$sec")
            )
        }
    }

    Text(stringResource(R.string.host_attribute_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AttributeFilter.entries.forEach { filter ->
            FilterChip(
                selected = attributeFilter == filter,
                onClick = { onFilterChange(filter) },
                label = { Text(filter.label) },
                colors = arenaChipColors(),
                modifier = Modifier.testTag("pool_chip_${filter.name.lowercase()}")
            )
        }
    }
}

@Composable
private fun CrestSelector(
    selected: HeroAttribute,
    onSelect: (HeroAttribute) -> Unit
) {
    Text(stringResource(R.string.join_crest_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HeroAttribute.entries.forEach { attr ->
            val isSelected = selected == attr
            val col = attributeColor(attr)
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(attr) },
                label = { Text(attr.shortLabel) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = col.copy(alpha = 0.24f),
                    selectedLabelColor = col
                ),
                modifier = Modifier.testTag("crest_chip_${attr.name.lowercase()}")
            )
        }
    }
}

@Composable
private fun arenaTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AegisGold,
    unfocusedBorderColor = SteelOutline,
    focusedLabelColor = AegisGold,
    unfocusedLabelColor = MistSecondary,
    cursorColor = AegisGold,
    focusedTextColor = IvoryPrimary,
    unfocusedTextColor = IvoryPrimary
)

@Composable
private fun arenaChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = AegisGold.copy(alpha = 0.22f),
    selectedLabelColor = AegisGoldBright,
    containerColor = IronCharcoal,
    labelColor = MistSecondary
)
