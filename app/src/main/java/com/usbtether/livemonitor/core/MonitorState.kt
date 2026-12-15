package com.usbtether.livemonitor.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Servis → UI canlı durum köprüsü (aynı süreç içinde). */
object MonitorState {

    data class Session(
        val isTest: Boolean,
        val startMs: Long,
        val usedBytes: Long?, // null → henüz ölçülemedi
        val quotaBytes: Long,
        val approximate: Boolean,
        val transport: UpstreamTransport = UpstreamTransport.MOBILE,
        val source: UsageSource? = null,
    )

    private val _state = MutableStateFlow<Session?>(null)
    val state: StateFlow<Session?> = _state.asStateFlow()

    val isLiveSession: Boolean get() = _state.value?.isTest == false

    fun publish(session: Session?) {
        _state.value = session
    }
}
