package com.example.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import com.example.data.local.DiscoveredLanRoom
import com.example.web.LanRoomDiscovery
import kotlinx.coroutines.flow.StateFlow

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

class ArenaHubViewModel(appContext: Context) : ViewModel() {
    private val discovery = LanRoomDiscovery(appContext.applicationContext)

    val discoveredRooms: StateFlow<List<DiscoveredLanRoom>> = discovery.discoveredRooms
    val isScanning: StateFlow<Boolean> = discovery.isScanning

    init {
        discovery.startDiscovery()
    }

    fun refreshNearbyRooms() {
        discovery.startDiscovery()
    }

    override fun onCleared() {
        super.onCleared()
        discovery.stopDiscovery()
    }
}
