package com.pixverse.remover.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Trang thai dung chung giua UI va foreground service. */
object Repo {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> get() = _state

    @Synchronized
    fun update(f: (UiState) -> UiState) { _state.value = f(_state.value) }

    @Synchronized
    fun updateItem(id: Int, f: (VideoItem) -> VideoItem) {
        _state.value = _state.value.copy(items = _state.value.items.map { if (it.id == id) f(it) else it })
    }
}
