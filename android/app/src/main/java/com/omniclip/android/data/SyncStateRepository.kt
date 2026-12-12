package com.omniclip.android.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class SyncState(
    val isServiceRunning: Boolean = false,
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val statusMessage: String = "Stopped",
    val lastSyncedText: String? = null,
    val lastSyncedSender: String? = null,
    val lastSyncedTimestamp: Long? = null,
    val lastError: String? = null
)

object SyncStateRepository {
    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    fun setServiceRunning(running: Boolean, message: String? = null) {
        _state.update { current ->
            current.copy(
                isServiceRunning = running,
                connectionStatus = if (running) current.connectionStatus else ConnectionStatus.DISCONNECTED,
                statusMessage = message ?: if (running) current.statusMessage else "Stopped",
                lastError = if (running) current.lastError else null
            )
        }
    }

    fun setConnectionStatus(status: ConnectionStatus, message: String, error: String? = null) {
        _state.update { current ->
            current.copy(
                connectionStatus = status,
                statusMessage = message,
                lastError = error
            )
        }
    }

    fun recordSyncedClip(text: String, sender: String, timestamp: Long) {
        _state.update { current ->
            current.copy(
                lastSyncedText = text,
                lastSyncedSender = sender,
                lastSyncedTimestamp = timestamp,
                lastError = null
            )
        }
    }
}
