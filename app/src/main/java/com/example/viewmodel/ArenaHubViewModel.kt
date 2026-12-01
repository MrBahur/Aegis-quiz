package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.dota.AttributeFilter
import com.example.data.dota.HeroAttribute
import com.example.data.firestore.AegisRepository
import com.example.data.firestore.MatchHistoryDoc
import com.example.data.firestore.RoomDoc
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

data class HubActionState(
    val busy: Boolean = false,
    val errorMessage: String? = null
)

class ArenaHubViewModel(
    private val repository: AegisRepository,
    private val currentUserId: String
) : ViewModel() {

    val activeRooms: StateFlow<UiState<List<RoomDoc>>> = repository.observeMyRooms(currentUserId)
        .map<List<RoomDoc>, UiState<List<RoomDoc>>> { rooms ->
            UiState.Success(rooms)
        }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing active rooms", rootError)
            emit(UiState.Error(rootError.localizedMessage ?: "Failed to load active rooms."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = UiState.Loading
        )

    val matchHistory: StateFlow<UiState<List<MatchHistoryDoc>>> =
        repository.observeMatchHistory(currentUserId)
            .map<List<MatchHistoryDoc>, UiState<List<MatchHistoryDoc>>> { list ->
                UiState.Success(list)
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing match history", rootError)
                emit(UiState.Error(rootError.localizedMessage ?: "Failed to load match history."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Loading
            )

    private val _actionState = MutableStateFlow(HubActionState())
    val actionState: StateFlow<HubActionState> = _actionState.asStateFlow()

    fun clearError() {
        _actionState.value = _actionState.value.copy(errorMessage = null)
    }

    fun hostRoom(
        hostDisplayName: String,
        hostAvatar: HeroAttribute,
        roundCount: Int,
        timeLimitSec: Int,
        attributeFilter: AttributeFilter,
        hostParticipating: Boolean,
        onRoomReady: (String) -> Unit
    ) {
        viewModelScope.launch {
            _actionState.value = HubActionState(busy = true, errorMessage = null)
            val result = repository.createRoom(
                hostDisplayName = hostDisplayName,
                hostAvatar = hostAvatar,
                roundCount = roundCount,
                timeLimitSec = timeLimitSec,
                attributeFilter = attributeFilter,
                hostParticipating = hostParticipating
            )
            result.fold(
                onSuccess = { code ->
                    _actionState.value = HubActionState(busy = false)
                    onRoomReady(code)
                },
                onFailure = { err ->
                    _actionState.value = HubActionState(
                        busy = false,
                        errorMessage = err.localizedMessage ?: "Failed to create room."
                    )
                }
            )
        }
    }

    fun joinRoom(
        roomCode: String,
        displayName: String,
        avatar: HeroAttribute,
        onRoomJoined: (String) -> Unit
    ) {
        viewModelScope.launch {
            _actionState.value = HubActionState(busy = true, errorMessage = null)
            val result = repository.joinRoomAsAndroidPlayer(
                rawRoomCode = roomCode,
                displayName = displayName,
                avatar = avatar
            )
            result.fold(
                onSuccess = { code ->
                    _actionState.value = HubActionState(busy = false)
                    onRoomJoined(code)
                },
                onFailure = { err ->
                    _actionState.value = HubActionState(
                        busy = false,
                        errorMessage = err.localizedMessage ?: "Failed to join room."
                    )
                }
            )
        }
    }

    companion object {
        private const val TAG = "ArenaHubVM"
    }
}
