package com.example.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.example.data.dota.HeroAttribute
import com.example.data.local.RoomSessionConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** The room the Activity is showing, or null for the hub. */
data class ActiveRoomRoute(
    val id: String,
    val config: RoomSessionConfig
)

/**
 * Activity-scoped owner of the active room route and of the room's own [ViewModelStore].
 *
 * - Configuration changes: this ViewModel and the room store survive, so host, Solo and guest
 *   screens keep the same [LiveRoomViewModel] (server, timers and voice player included).
 * - Process death: only a guest route is restored (from [SavedStateHandle]); the guest then
 *   rejoins with the private token in `PlayerPrefsStore`. A host or Solo room cannot outlive its
 *   process, so those routes return to the hub.
 * - Deliberate exit: [endSession] clears the room store, which runs `LiveRoomViewModel.onCleared()`
 *   and releases the LAN server port, mDNS registration and audio.
 */
class RoomShellViewModel(private val savedState: SavedStateHandle) : ViewModel() {
    private var roomStore = ViewModelStore()

    /** Owner to scope the room's ViewModel to; its store is replaced on every new session. */
    val roomStoreOwner: ViewModelStoreOwner = object : ViewModelStoreOwner {
        override val viewModelStore: ViewModelStore get() = roomStore
    }

    private val _route = MutableStateFlow(restoreGuestRoute())
    val route: StateFlow<ActiveRoomRoute?> = _route.asStateFlow()

    fun startSession(config: RoomSessionConfig): ActiveRoomRoute {
        endSession()
        val route = ActiveRoomRoute(UUID.randomUUID().toString(), config)
        persist(route)
        _route.value = route
        return route
    }

    fun endSession() {
        roomStore.clear()
        roomStore = ViewModelStore()
        persist(null)
        _route.value = null
    }

    override fun onCleared() {
        super.onCleared()
        roomStore.clear()
    }

    private fun persist(route: ActiveRoomRoute?) {
        val join = route?.config as? RoomSessionConfig.JoinSession
        if (route == null || join == null) {
            KEYS.forEach { savedState.remove<Any>(it) }
            return
        }
        savedState[KEY_ID] = route.id
        savedState[KEY_URL] = join.serverBaseUrl
        savedState[KEY_CODE] = join.roomCode
        savedState[KEY_NAME] = join.playerName
        savedState[KEY_AVATAR] = join.playerAvatar.name
    }

    private fun restoreGuestRoute(): ActiveRoomRoute? {
        val id = savedState.get<String>(KEY_ID) ?: return null
        val url = savedState.get<String>(KEY_URL)?.takeIf { it.isNotBlank() } ?: return null
        return ActiveRoomRoute(
            id = id,
            config = RoomSessionConfig.JoinSession(
                serverBaseUrl = url,
                roomCode = savedState.get<String>(KEY_CODE),
                playerName = savedState.get<String>(KEY_NAME).orEmpty(),
                playerAvatar = HeroAttribute.fromKey(savedState.get<String>(KEY_AVATAR))
            )
        )
    }

    companion object {
        private const val KEY_ID = "guest_route_id"
        private const val KEY_URL = "guest_route_url"
        private const val KEY_CODE = "guest_route_code"
        private const val KEY_NAME = "guest_route_name"
        private const val KEY_AVATAR = "guest_route_avatar"
        private val KEYS = listOf(KEY_ID, KEY_URL, KEY_CODE, KEY_NAME, KEY_AVATAR)
    }
}
