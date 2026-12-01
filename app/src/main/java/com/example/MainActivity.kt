package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.authStateFlow
import com.example.auth.signOutUser
import com.example.data.firestore.AegisRepository
import com.example.ui.components.ArenaBackdrop
import com.example.ui.screens.ArenaHubScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.LiveRoomScreen
import com.example.ui.screens.MatchHistoryScreen
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisGoldContainer
import com.example.ui.theme.AegisQuizTheme
import com.example.ui.theme.ForgedSlate
import com.example.ui.theme.MistSecondary
import com.example.viewmodel.ArenaHubViewModel
import com.example.viewmodel.LiveRoomViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            AegisQuizTheme {
                AegisRootNavigation()
            }
        }
    }
}

private enum class HubTab {
    ARENA,
    HISTORY
}

@Composable
private fun AegisRootNavigation(auth: FirebaseAuth = Firebase.auth) {
    val currentUser by auth.authStateFlow()
        .collectAsStateWithLifecycle(initialValue = auth.currentUser)

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = { /* Reactive authStateFlow transitions automatically */ })
    } else {
        val uid = user.uid
        val displayName = user.displayName?.takeIf { it.isNotBlank() }
            ?: user.email?.substringBefore("@")
            ?: "Dota Hero"
        key(uid) {
            AegisAuthenticatedShell(
                currentUserId = uid,
                userDisplayName = displayName
            )
        }
    }
}

@Composable
private fun AegisAuthenticatedShell(
    currentUserId: String,
    userDisplayName: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    var activeRoomCode by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTab by rememberSaveable { mutableStateOf(HubTab.ARENA) }

    val hubViewModel: ArenaHubViewModel = viewModel(
        key = "hub_$currentUserId",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val db = FirebaseFirestore.getInstance(app.getString(R.string.firestore_database_id))
                ArenaHubViewModel(
                    repository = AegisRepository(db),
                    currentUserId = currentUserId
                )
            }
        }
    )

    val roomCode = activeRoomCode
    if (roomCode != null) {
        key(roomCode) {
            val roomViewModel: LiveRoomViewModel = viewModel(
                key = "room_${currentUserId}_$roomCode",
                factory = viewModelFactory {
                    initializer {
                        val app = checkNotNull(this[APPLICATION_KEY])
                        val db = FirebaseFirestore.getInstance(app.getString(R.string.firestore_database_id))
                        LiveRoomViewModel(
                            repository = AegisRepository(db),
                            roomCode = roomCode,
                            currentUserId = currentUserId,
                            appContext = app.applicationContext
                        )
                    }
                }
            )
            LiveRoomScreen(
                viewModel = roomViewModel,
                onExitRoom = { activeRoomCode = null }
            )
        }
    } else {
        ArenaBackdrop(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = Color.Transparent,
                bottomBar = {
                    NavigationBar(
                        containerColor = ForgedSlate,
                        contentColor = AegisGold
                    ) {
                        NavigationBarItem(
                            selected = selectedTab == HubTab.ARENA,
                            onClick = { selectedTab = HubTab.ARENA },
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.SportsEsports,
                                    contentDescription = stringResource(R.string.nav_arena)
                                )
                            },
                            label = { Text(stringResource(R.string.nav_arena)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AegisGold,
                                selectedTextColor = AegisGold,
                                indicatorColor = AegisGoldContainer,
                                unselectedIconColor = MistSecondary,
                                unselectedTextColor = MistSecondary
                            ),
                            modifier = Modifier.testTag("nav_arena_tab")
                        )
                        NavigationBarItem(
                            selected = selectedTab == HubTab.HISTORY,
                            onClick = { selectedTab = HubTab.HISTORY },
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.EmojiEvents,
                                    contentDescription = stringResource(R.string.nav_history)
                                )
                            },
                            label = { Text(stringResource(R.string.nav_history)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AegisGold,
                                selectedTextColor = AegisGold,
                                indicatorColor = AegisGoldContainer,
                                unselectedIconColor = MistSecondary,
                                unselectedTextColor = MistSecondary
                            ),
                            modifier = Modifier.testTag("nav_history_tab")
                        )
                    }
                }
            ) { innerPadding ->
                when (selectedTab) {
                    HubTab.ARENA -> ArenaHubScreen(
                        viewModel = hubViewModel,
                        userDisplayName = userDisplayName,
                        currentUserId = currentUserId,
                        onEnterRoom = { code -> activeRoomCode = code },
                        onSignOutClick = {
                            signOutUser(
                                credentialManager = credentialManager,
                                scope = scope
                            )
                        },
                        contentPadding = innerPadding
                    )

                    HubTab.HISTORY -> MatchHistoryScreen(
                        viewModel = hubViewModel,
                        contentPadding = innerPadding
                    )
                }
            }
        }
    }
}
