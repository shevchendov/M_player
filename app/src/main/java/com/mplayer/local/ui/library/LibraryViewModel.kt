package com.mplayer.local.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.db.TrackEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

sealed interface LibraryUiState {
    data object PermissionDenied : LibraryUiState
    data object Loading : LibraryUiState
    data class Ready(val tracks: List<TrackEntity>) : LibraryUiState
}

/**
 * 曲库状态机(设计 F1):
 * PermissionDenied → 授权 → Loading → Ready(空库即 Ready(empty),UI 显示 NO TRACKS)。
 */
class LibraryViewModel(
    private val tracksFlow: Flow<List<TrackEntity>>,
    private val refresh: suspend () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    fun onPermissionResult(granted: Boolean) {
        if (!granted) {
            _state.value = LibraryUiState.PermissionDenied
            return
        }
        viewModelScope.launch {
            _state.value = LibraryUiState.Loading
            runCatching { refresh() }
            tracksFlow
                .map { LibraryUiState.Ready(it) as LibraryUiState }
                .catch { emit(LibraryUiState.Ready(emptyList())) }
                .collect { _state.value = it }
        }
    }

    /** 手动重扫入口(设计 F7)。 */
    fun requestScan() {
        viewModelScope.launch { runCatching { refresh() } }
    }
}
