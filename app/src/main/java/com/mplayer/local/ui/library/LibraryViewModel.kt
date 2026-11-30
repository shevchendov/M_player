package com.mplayer.local.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.db.TrackEntity
import kotlinx.coroutines.Job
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
    data object Error : LibraryUiState
}

/**
 * 曲库状态机(设计 F1):
 * PermissionDenied → 授权 → Loading → Ready(空库即 Ready(empty),UI 显示 NO TRACKS)。
 * Activity 重建(VM 存活)时重复授权回调不重扫;DB Flow 失败进 Error 而非伪装空库。
 */
class LibraryViewModel(
    private val tracksFlow: Flow<List<TrackEntity>>,
    private val refresh: suspend () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private var started = false
    private var collectJob: Job? = null

    fun onPermissionResult(granted: Boolean) {
        if (!granted) {
            _state.value = LibraryUiState.PermissionDenied
            return
        }
        // 已启动过收集:直接返回,避免 Activity 重建触发重复全量扫描与协程累积
        if (started) return
        started = true
        viewModelScope.launch {
            _state.value = LibraryUiState.Loading
            val scanOk = runCatching { refresh() }.isSuccess
            if (!scanOk) {
                _state.value = LibraryUiState.Error
                return@launch
            }
            collectJob?.cancel()
            collectJob = launch {
                tracksFlow
                    .map { LibraryUiState.Ready(it) as LibraryUiState }
                    .catch { emit(LibraryUiState.Error) }
                    .collect { _state.value = it }
            }
        }
    }

    /** 手动重扫入口(设计 F7)。 */
    fun requestScan() {
        viewModelScope.launch { runCatching { refresh() } }
    }
}
