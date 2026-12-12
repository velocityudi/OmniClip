package com.omniclip.android.cast

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class CastStatus {
    IDLE,
    WAITING_FOR_MAC,
    CONNECTING,
    LIVE,
    ERROR
}

data class CastState(
    val isCasting: Boolean = false,
    val status: CastStatus = CastStatus.IDLE,
    val statusMessage: String = "Cast idle",
    val lastError: String? = null
)

object CastStateRepository {
    private val _state = MutableStateFlow(CastState())
    val state: StateFlow<CastState> = _state.asStateFlow()

    fun update(
        isCasting: Boolean = _state.value.isCasting,
        status: CastStatus,
        message: String,
        error: String? = null
    ) {
        _state.update {
            it.copy(
                isCasting = isCasting,
                status = status,
                statusMessage = message,
                lastError = error
            )
        }
    }
}
