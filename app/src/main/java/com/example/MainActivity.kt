package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.local.RoomSessionConfig
import com.example.ui.components.ArenaBackdrop
import com.example.ui.screens.ArenaHubScreen
import com.example.ui.screens.LiveRoomScreen
import com.example.ui.theme.AegisQuizTheme
import com.example.viewmodel.ArenaHubViewModel
import com.example.viewmodel.LiveRoomViewModel
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            AegisQuizTheme {
                AegisLocalShell()
            }
        }
    }
}

@Composable
private fun AegisLocalShell() {
    var activeSession by remember { mutableStateOf<Pair<String, RoomSessionConfig>?>(null) }

    val hubViewModel: ArenaHubViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                ArenaHubViewModel(appContext = app.applicationContext)
            }
        }
    )
    val savedNickname by hubViewModel.savedNickname.collectAsStateWithLifecycle()
    val savedCrest by hubViewModel.savedCrest.collectAsStateWithLifecycle()

    val currentSession = activeSession
    if (currentSession != null) {
        val (sessionId, sessionConfig) = currentSession
        key(sessionId) {
            val roomViewModel: LiveRoomViewModel = viewModel(
                key = "room_$sessionId",
                factory = viewModelFactory {
                    initializer {
                        val app = checkNotNull(this[APPLICATION_KEY])
                        LiveRoomViewModel(
                            sessionConfig = sessionConfig,
                            appContext = app.applicationContext
                        )
                    }
                }
            )
            LiveRoomScreen(
                viewModel = roomViewModel,
                onExitRoom = {
                    activeSession = null
                    hubViewModel.refreshNearbyRooms()
                }
            )
        }
    } else {
        ArenaBackdrop(modifier = Modifier.fillMaxSize()) {
            Scaffold(containerColor = Color.Transparent) { innerPadding ->
                ArenaHubScreen(
                    viewModel = hubViewModel,
                    defaultNickname = savedNickname,
                    defaultCrest = savedCrest,
                    onStartSession = { config ->
                        when (config) {
                            is RoomSessionConfig.HostSession -> hubViewModel.saveProfile(config.hostName, config.hostAvatar)
                            is RoomSessionConfig.JoinSession -> hubViewModel.saveProfile(config.playerName, config.playerAvatar)
                            is RoomSessionConfig.SoloSession -> hubViewModel.saveProfile(config.playerName, config.playerAvatar)
                        }
                        activeSession = UUID.randomUUID().toString() to config
                    },
                    contentPadding = innerPadding
                )
            }
        }
    }
}
