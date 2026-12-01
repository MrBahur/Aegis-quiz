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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.example.data.local.RoomSessionConfig
import com.example.ui.components.SectionPill
import com.example.ui.components.attributeColor
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisGoldBright
import com.example.ui.theme.ForgedSlate
import com.example.ui.theme.IronCharcoal
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.MistSecondary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianOnGold
import com.example.ui.theme.RadiantTeal
import com.example.ui.theme.SteelOutline
import com.example.ui.theme.TileSapphire
import com.example.viewmodel.ArenaHubViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArenaHubScreen(
    viewModel: ArenaHubViewModel,
    defaultNickname: String,
    onStartSession: (RoomSessionConfig) -> Unit,
    contentPadding: PaddingValues
) {
    val discoveredRooms by viewModel.discoveredRooms.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()

    var showHostSheet by remember { mutableStateOf(false) }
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
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                ArenaHeroHeader()
            }

            // Primary Action Cards: Host Local Room & Join on Wi-Fi
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrimaryActionCard(
                        title = stringResource(R.string.hub_host_title),
                        subtitle = stringResource(R.string.hub_host_subtitle),
                        badge = "HOST + HERO VOICES",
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
                            text = "${DotaQuizEngine.allHeroes.size} Heroes • ${DotaQuizEngine.allQuotes.size} Authentic Lines",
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
                                text = if (isScanning) {
                                    stringResource(R.string.hub_no_nearby_rooms)
                                } else {
                                    stringResource(R.string.hub_no_nearby_rooms)
                                },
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
            onDismiss = { showHostSheet = false },
            onConfirm = { name, avatar, rounds, timer, filter, hostPlays ->
                showHostSheet = false
                onStartSession(
                    RoomSessionConfig.HostSession(
                        hostName = name,
                        hostAvatar = avatar,
                        roundCount = rounds,
                        timeLimitSec = timer,
                        attributeFilter = filter,
                        hostParticipating = hostPlays
                    )
                )
            }
        )
    }

    if (showJoinSheet) {
        JoinRoomModalSheet(
            defaultName = defaultNickname.ifBlank { "Dota Hero" },
            prefilledRoom = joinTarget,
            onDismiss = { showJoinSheet = false },
            onConfirm = { address, name, avatar ->
                showJoinSheet = false
                onStartSession(
                    RoomSessionConfig.JoinSession(
                        serverBaseUrl = address,
                        roomCode = joinTarget?.roomCode,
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
                contentDescription = "Aegis Arena banner",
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
                        contentDescription = "Aegis Quiz emblem",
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
                        text = "Guess the Hero. Rule the Arena.",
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
    onDismiss: () -> Unit,
    onConfirm: (String, HeroAttribute, Int, Int, AttributeFilter, Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var nickname by remember { mutableStateOf(defaultName.take(24)) }
    var selectedAvatar by remember { mutableStateOf(HeroAttribute.STRENGTH) }
    var roundCount by remember { mutableIntStateOf(10) }
    var timeLimitSec by remember { mutableIntStateOf(15) }
    var attributeFilter by remember { mutableStateOf(AttributeFilter.ALL) }
    var hostPlays by remember { mutableStateOf(true) }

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
                onValueChange = { if (it.length <= 28) nickname = it },
                label = { Text(stringResource(R.string.join_nickname_label)) },
                singleLine = true,
                colors = arenaTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("host_nickname_input")
            )

            Text(stringResource(R.string.host_rounds_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(5, 10, 15, 20).forEach { count ->
                    FilterChip(
                        selected = roundCount == count,
                        onClick = { roundCount = count },
                        label = { Text("$count") },
                        colors = arenaChipColors()
                    )
                }
            }

            Text(stringResource(R.string.host_timer_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10 to "10s Blitz", 15 to "15s Classic", 20 to "20s Relaxed").forEach { (sec, label) ->
                    FilterChip(
                        selected = timeLimitSec == sec,
                        onClick = { timeLimitSec = sec },
                        label = { Text(label) },
                        colors = arenaChipColors()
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
                        onClick = { attributeFilter = filter },
                        label = { Text(filter.label) },
                        colors = arenaChipColors()
                    )
                }
            }

            Text(stringResource(R.string.join_crest_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HeroAttribute.entries.forEach { attr ->
                    val selected = selectedAvatar == attr
                    val col = attributeColor(attr)
                    FilterChip(
                        selected = selected,
                        onClick = { selectedAvatar = attr },
                        label = { Text(attr.shortLabel) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = col.copy(alpha = 0.24f),
                            selectedLabelColor = col
                        )
                    )
                }
            }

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
                            text = stringResource(R.string.host_plays_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = IvoryPrimary
                        )
                        Text(
                            text = stringResource(R.string.host_plays_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MistSecondary
                        )
                    }
                    Switch(
                        checked = hostPlays,
                        onCheckedChange = { hostPlays = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = ObsidianOnGold,
                            checkedTrackColor = AegisGold
                        ),
                        modifier = Modifier.testTag("host_plays_switch")
                    )
                }
            }

            Button(
                onClick = {
                    onConfirm(nickname, selectedAvatar, roundCount, timeLimitSec, attributeFilter, hostPlays)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JoinRoomModalSheet(
    defaultName: String,
    prefilledRoom: DiscoveredLanRoom?,
    onDismiss: () -> Unit,
    onConfirm: (String, String, HeroAttribute) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hostAddress by remember(prefilledRoom) {
        mutableStateOf(
            if (prefilledRoom != null) "${prefilledRoom.hostAddress}:${prefilledRoom.port}" else ""
        )
    }
    var nickname by remember { mutableStateOf(defaultName.take(24)) }
    var selectedAvatar by remember { mutableStateOf(HeroAttribute.AGILITY) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ForgedSlate,
        contentColor = IvoryPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                onValueChange = { if (it.length <= 80) hostAddress = it },
                label = { Text(stringResource(R.string.join_address_label)) },
                placeholder = { Text(stringResource(R.string.join_address_hint)) },
                singleLine = true,
                colors = arenaTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("join_host_address_input")
            )

            OutlinedTextField(
                value = nickname,
                onValueChange = { if (it.length <= 28) nickname = it },
                label = { Text(stringResource(R.string.join_nickname_label)) },
                singleLine = true,
                colors = arenaTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("join_nickname_input")
            )

            Text(stringResource(R.string.join_crest_label), style = MaterialTheme.typography.labelLarge, color = MistSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HeroAttribute.entries.forEach { attr ->
                    val selected = selectedAvatar == attr
                    val col = attributeColor(attr)
                    FilterChip(
                        selected = selected,
                        onClick = { selectedAvatar = attr },
                        label = { Text(attr.shortLabel) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = col.copy(alpha = 0.24f),
                            selectedLabelColor = col
                        )
                    )
                }
            }

            Button(
                onClick = { onConfirm(hostAddress, nickname, selectedAvatar) },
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
