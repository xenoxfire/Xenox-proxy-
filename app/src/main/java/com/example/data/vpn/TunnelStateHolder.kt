package com.example.data.vpn

import com.example.domain.model.TunnelSnapshot
import com.example.domain.model.TunnelStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TunnelStateHolder @Inject constructor() {
    private val _state = MutableStateFlow(TunnelSnapshot())
    val state: StateFlow<TunnelSnapshot> = _state.asStateFlow()

    fun update(transform: (TunnelSnapshot) -> TunnelSnapshot) {
        _state.update(transform)
    }

    fun setDisconnected(error: String? = null, kind: com.example.domain.model.ProxyErrorKind? = null) {
        _state.update {
            it.copy(
                status = if (error != null) TunnelStatus.ERROR else TunnelStatus.DISCONNECTED,
                connectedAtMillis = null,
                errorKind = kind,
                errorMessage = error,
                killSwitchActive = false,
                txBytes = 0L,
                rxBytes = 0L
            )
        }
    }

    fun setErrorKillSwitch(kind: com.example.domain.model.ProxyErrorKind, message: String) {
        _state.update {
            it.copy(
                status = TunnelStatus.ERROR,
                errorKind = kind,
                errorMessage = message,
                killSwitchActive = true
            )
        }
    }
}
