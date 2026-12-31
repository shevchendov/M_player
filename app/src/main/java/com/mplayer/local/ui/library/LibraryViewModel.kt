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

/** 库内子级导航状态(终审 I3:随 VM 存活,旋转/进出播放页不丢)。 */
data class LibraryUiNav(
    // 默认落「每日推荐」Tab(2026-12-31 v0.8.0,TAB_DAILY=0):每天打开第一眼 = 今天的新歌
    // (三轮评审定稿;v0.7.0 的「默认落乐库」由此演进)。
    val selectedTab: Int = 0,
    val showSearch: Boolean = false,
    val selectedGroup: String? = null,
    val filterPlaylistId: Long? = null, // 乐库歌单筛选(2026-12-07,R3:浏览态随 VM 存活,与选区相反)
) {
    val subLevelActive: Boolean get() = showSearch || selectedGroup != null
}

/**
 * 曲库状态机:
 * PermissionDenied → 授权 → Loading → Ready(空库即 Ready(empty),UI 显示 暂无曲目);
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

    private val _nav = MutableStateFlow(LibraryUiNav())
    val nav: StateFlow<LibraryUiNav> = _nav.asStateFlow()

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

    /**
     * 长按删除完成回调(Round B;文件已由 UI 侧 [SongDeleter] 流程删除):这里收尾 ——
     * ① 删 DB 行:LOCAL 行重扫对账也会清,但 **DOWNLOADED 行对账器永不碰**(设计 §5),
     *   必须直删防幽灵行,故统一先删行再重扫;
     * ② 重扫对账:MediaStore 已无该文件,顺带清其他脏行(既有刷新机制);
     * ③ 重进收集([collectCurrent]):Flat/Grouped 是 Room flow,DB 失效自动重发;
     *   **Search 是一次性 flow**(emit 后即完成),Room 失效通知不会重跑查询 —— 不重进
     *   则搜索结果停留陈旧行(F1 回归缺陷:播放命中缺文件、再删报「删除失败」)。
     *   对 Room flow 模式重进亦幂等(取消旧收集重挂同 flow,无状态残留)。
     *   全程 runCatching:DB 异常绝不崩 UI(最坏情形 = 幽灵行残留到下次重扫,与既有
     *   行为一致)。
     */
    fun onSongFileDeleted(trackId: Long) {
        viewModelScope.launch {
            runCatching { queries.deleteById(trackId) }
            runCatching { refresh() }
            collectCurrent()
        }
    }

    // ---- 库内子级导航(终审 I3) ----

    fun setTab(index: Int) {
        _nav.value = _nav.value.copy(selectedTab = index, selectedGroup = null)
    }

    fun openSearch() {
        _nav.value = _nav.value.copy(showSearch = true, selectedGroup = null)
    }

    fun closeSearch() {
        _nav.value = _nav.value.copy(showSearch = false, selectedGroup = null)
    }

    fun openGroup(name: String) {
        _nav.value = _nav.value.copy(selectedGroup = name)
    }

    fun closeGroup() {
        _nav.value = _nav.value.copy(selectedGroup = null)
    }

    // ---- 乐库歌单筛选(2026-12-07) ----
    // copy() 天然保留 filterPlaylistId → R3:切 Tab/进出搜索/旋转筛选不丢(浏览态)

    fun filterByPlaylist(id: Long) {
        _nav.value = _nav.value.copy(filterPlaylistId = id)
    }

    fun clearPlaylistFilter() {
        _nav.value = _nav.value.copy(filterPlaylistId = null)
    }

    /** 系统返回键:子级页先退回上级(不退出应用)。 */
    fun clearSubLevel() {
        _nav.value = _nav.value.copy(showSearch = false, selectedGroup = null)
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

    /** LIKE 通配符转义(终审 M4:用户输入 % / _ 按字面匹配)。 */
    private fun escapeLike(q: String): String =
        q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun flowFor(mode: Mode): Flow<List<TrackEntity>> = when (mode) {
        Mode.Flat -> queries.all()
        is Mode.Grouped -> when (mode.groupBy) {
            GroupBy.ARTIST -> queries.byArtist()
            GroupBy.ALBUM -> queries.byAlbum()
            GroupBy.FOLDER -> queries.byFolder()
        }
        is Mode.Search -> flow { emit(queries.search(escapeLike(mode.q))) }
    }
}
