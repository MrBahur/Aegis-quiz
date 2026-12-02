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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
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
import com.example.viewmodel.RoomShellViewModel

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
    // Route and room store live in an Activity-scoped ViewModel so rotation keeps the active room,
    // and a guest route is restored from SavedStateHandle after process death.
    val shellViewModel: RoomShellViewModel = viewModel(
        factory = viewModelFactory {
            initializer { RoomShellViewModel(createSavedStateHandle()) }
        }
    )
    val activeRoute by shellViewModel.route.collectAsStateWithLifecycle()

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
    val appContext = LocalContext.current.applicationContext

    val route = activeRoute
    if (route != null) {
        key(route.id) {
            val roomViewModel: LiveRoomViewModel = viewModel(
                viewModelStoreOwner = shellViewModel.roomStoreOwner,
                key = "room_${route.id}",
                factory = viewModelFactory {
                    initializer {
                        LiveRoomViewModel(
                            sessionConfig = route.config,
                            appContext = appContext
                        )
                    }
                }
            )
            LiveRoomScreen(
                viewModel = roomViewModel,
                onExitRoom = {
                    // Clears the room store: onCleared() stops the server and releases audio.
                    shellViewModel.endSession()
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
                        shellViewModel.startSession(config)
                    },
                    contentPadding = innerPadding
                )
            }
        }
    }
}
