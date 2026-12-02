package com.example.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import com.example.data.dota.HeroAttribute
import com.example.data.local.DiscoveredLanRoom
import com.example.data.local.PlayerPrefsStore
import com.example.web.LanRoomDiscovery
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(
        val message: String,
        val title: String = "Connection lost",
        val canRetry: Boolean = false
    ) : UiState<Nothing>
}

class ArenaHubViewModel(appContext: Context) : ViewModel() {
    private val app = appContext.applicationContext
    private val discovery = LanRoomDiscovery(app)
    private val prefsStore = PlayerPrefsStore(app)

    val discoveredRooms: StateFlow<List<DiscoveredLanRoom>> = discovery.discoveredRooms
    val isScanning: StateFlow<Boolean> = discovery.isScanning

    private val _savedNickname = MutableStateFlow(prefsStore.getLastNickname())
    val savedNickname: StateFlow<String> = _savedNickname.asStateFlow()

    private val _savedCrest = MutableStateFlow(prefsStore.getLastCrest())
    val savedCrest: StateFlow<HeroAttribute> = _savedCrest.asStateFlow()

    init {
        discovery.startDiscovery()
    }

    fun saveProfile(nickname: String, crest: HeroAttribute) {
        prefsStore.saveProfile(nickname, crest)
        val trimmed = nickname.trim().take(24)
        if (trimmed.isNotEmpty()) _savedNickname.value = trimmed
        _savedCrest.value = crest
    }

    fun hasResumeToken(baseUrl: String, roomCode: String?): Boolean =
        prefsStore.getResumeToken(baseUrl, roomCode) != null

    fun refreshNearbyRooms() {
        discovery.startDiscovery()
    }

    override fun onCleared() {
        super.onCleared()
        discovery.stopDiscovery()
    }
}
