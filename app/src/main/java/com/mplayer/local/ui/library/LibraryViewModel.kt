package com.mplayer.local.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.db.DaoQueries
import com.mplayer.local.data.db.GroupBy
import com.mplayer.local.data.db.TrackEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

sealed interface LibraryUiState {
    data object PermissionDenied : LibraryUiState
    data object Loading : LibraryUiState
    data class Ready(val tracks: List<TrackEntity>) : LibraryUiState
    data object Error : LibraryUiState
}

/** 曲库视图模式(M2 三视图 + 搜索,spec F1)。 */
sealed interface Mode {
    data object Flat : Mode
    data class Grouped(val groupBy: GroupBy) : Mode
    data class Search(val q: String) : Mode
}

/**
 * 曲库状态机:
 * PermissionDenied → 授权 → Loading → Ready(空库即 Ready(empty),UI 显示 NO TRACKS);
 * Mode 切换换上游 flow;Activity 重建(VM 存活)不重复扫描;DB 故障进 Error。
 */
class LibraryViewModel(
    private val queries: DaoQueries,
    private val refresh: suspend () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private val _mode = MutableStateFlow<Mode>(Mode.Flat)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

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
            collectCurrent()
        }
    }

    fun setMode(mode: Mode) {
        _mode.value = mode
        if (started) collectCurrent()
    }

    /** 全局搜索(spec F1);空串回到平铺视图。 */
    fun search(q: String) {
        if (q.isBlank()) {
            setMode(Mode.Flat)
        } else {
            setMode(Mode.Search(q.trim()))
        }
    }

    /** 手动重扫入口(设计 F7)。 */
    fun requestScan() {
        viewModelScope.launch { runCatching { refresh() } }
    }

    private fun collectCurrent() {
        collectJob?.cancel()
        collectJob = viewModelScope.launch {
            flowFor(_mode.value)
                .map { LibraryUiState.Ready(it) as LibraryUiState }
                .catch { emit(LibraryUiState.Error) }
                .collect { _state.value = it }
        }
    }

    private fun flowFor(mode: Mode): Flow<List<TrackEntity>> = when (mode) {
        Mode.Flat -> queries.all()
        is Mode.Grouped -> when (mode.groupBy) {
            GroupBy.ARTIST -> queries.byArtist()
            GroupBy.ALBUM -> queries.byAlbum()
            GroupBy.FOLDER -> queries.byFolder()
        }
        is Mode.Search -> flow { emit(queries.search(mode.q)) }
    }
}
