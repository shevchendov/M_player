package com.mplayer.local.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.download.DownloadState
import com.mplayer.local.data.download.Phase
import com.mplayer.local.data.download.TrackDownloader
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.data.subsonic.DailyFeed
import com.mplayer.local.data.subsonic.SubsonicDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

/** 每日推荐 Tab UI 状态(2026-12-31 设计定稿):单请求拉「每日推荐」歌单,无搜索无分页。 */
data class DailyUiState(
    val loading: Boolean = false,
    val tracks: List<SourceTrack> = emptyList(),
    /** 歌单最后修改时间(ISO 日期部分);null = 服务器无「每日推荐」歌单。 */
    val changedIso: String? = null,
    val errorMessage: String? = null,
    val downloadItems: Map<String, DownloadUi> = emptyMap(),
    val downloadedKeys: Set<String> = emptySet(),
    val toast: String? = null,
)

/**
 * 每日推荐 VM(app 哑终端,复审定稿):
 * - 数据 = 服务端歌单「每日推荐」(笔记本流水线每日覆盖写);app 按名拉,零推荐逻辑;
 * - 找不到歌单/空歌单 = 空表(「今日还没生成」空态,不报错——凌晨窗口诚实降级);
 * - 播放:[playAt] 列表整表入队(队列 = 当天推荐 30 首);下载/删除通道与在线 Tab 同款
 *   (TrackDownloader 串行引擎注入,原音质直链);
 * - 错误语义与 OnlineViewModel 一致(401=账号过期,其余=服务器暂不可用,[重试] 自救)。
 */
class DailyViewModel(
    /** 拉每日推荐(单请求);生产 = SubsonicRepository.dailyRecommend()。 */
    private val fetchDaily: suspend () -> DailyFeed,
    private val playSource: (List<SourceTrack>, Int) -> Unit,
    private val isConfigured: Boolean = SubsonicDefaults.isConfigured,
    private val downloadFn: suspend (SourceTrack) -> TrackDownloader.Result = { TrackDownloader.Result.FAILED },
    private val snapshotFn: () -> Map<String, DownloadState> = { emptyMap() },
    private val downloadedKeysFn: () -> Set<String> = { emptySet() },
    private val cancelDownloadFn: (String) -> Unit = {},
    private val deleteDownloadedFn: (String) -> Boolean = { false },
    private val tickerContext: CoroutineContext = Dispatchers.Main.immediate,
) : ViewModel() {

    private val _state = MutableStateFlow(DailyUiState())
    val state: StateFlow<DailyUiState> = _state.asStateFlow()

    val configured: Boolean
        get() = isConfigured

    /** 防并发重拉标志。 */
    @Volatile
    private var loadingNow = false

    init {
        if (configured) refresh()
        viewModelScope.launch {
            val keys = withContext(Dispatchers.IO) { downloadedKeysFn() }
            _state.update { it.copy(downloadedKeys = keys) }
        }
    }

    /** 拉每日推荐(进 Tab 自动 + 失败 [重试] 入口;重入闸防抖)。 */
    fun refresh() {
        if (loadingNow) return
        if (!configured) {
            _state.update { it.copy(errorMessage = MSG_NOT_CONFIGURED) }
            return
        }
        loadingNow = true
        _state.update { it.copy(loading = true, errorMessage = null) }
        viewModelScope.launch {
            val feed = try {
                withContext(Dispatchers.IO) { fetchDaily() }
            } catch (e: CancellationException) {
                loadingNow = false
                throw e
            } catch (e: Exception) {
                loadingNow = false
                val msg = if (e.message?.let { it.contains("HTTP 401") || it.contains("用户名或密码错误") } == true) {
                    MSG_AUTH_EXPIRED
                } else {
                    MSG_SERVER_UNAVAILABLE
                }
                _state.update { it.copy(loading = false, errorMessage = msg) }
                return@launch
            }
            loadingNow = false
            _state.update {
                it.copy(
                    loading = false,
                    errorMessage = null,
                    tracks = feed.tracks.distinctBy { t -> t.trackId },
                    changedIso = feed.changedIso,
                )
            }
        }
    }

    /** 播放第 index 项:当天推荐整表入队从 index 起播(越界 no-op)。 */
    fun playAt(index: Int) {
        val tracks = _state.value.tracks
        if (index !in tracks.indices) return
        playSource(tracks, index)
    }

    // ---------- 下载(与 OnlineViewModel 同款范式:串行引擎 + 500ms ticker 合流) ----------

    private val inflightTracks = ConcurrentHashMap<String, SourceTrack>()

    private var tickerRunning = false

    private val tickerLock = Any()

    fun downloadAt(index: Int) {
        val track = _state.value.tracks.getOrNull(index) ?: return
        if (!configured) {
            _state.update { it.copy(errorMessage = MSG_NOT_CONFIGURED) }
            return
        }
        val key = track.trackId
        if (key in _state.value.downloadedKeys || key in _state.value.downloadItems) return
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { downloadFn(track) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(toast = "下载失败:${track.title}") }
                return@launch
            }
            when (result) {
                TrackDownloader.Result.STARTED -> {
                    synchronized(tickerLock) {
                        inflightTracks[key] = track
                        _state.update { it.copy(downloadItems = it.downloadItems + (key to DownloadUi(percent = 0))) }
                    }
                    ensureTicker()
                }
                TrackDownloader.Result.FAILED ->
                    _state.update { it.copy(toast = "下载失败:${track.title}") }
            }
        }
    }

    fun cancelDownloadAt(index: Int) {
        val track = _state.value.tracks.getOrNull(index) ?: return
        if (track.trackId in _state.value.downloadItems) cancelDownloadFn(track.trackId)
    }

    fun deleteDownloadedRow(index: Int) {
        val track = _state.value.tracks.getOrNull(index) ?: return
        val key = track.trackId
        if (key !in _state.value.downloadedKeys) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { deleteDownloadedFn(key) }
            _state.update {
                it.copy(
                    downloadedKeys = if (ok) it.downloadedKeys - key else it.downloadedKeys,
                    toast = if (ok) "已删除下载文件" else "删除失败,请到系统文件管理器处理",
                )
            }
        }
    }

    fun consumeToast() {
        _state.update { it.copy(toast = null) }
    }

    /** 进度 ticker:锁退出闸 + 终态一次性合流(与 OnlineViewModel 同构,防陈旧读丢新条目)。 */
    private fun ensureTicker() {
        synchronized(tickerLock) {
            if (tickerRunning) return
            tickerRunning = true
        }
        viewModelScope.launch(tickerContext) {
            while (true) {
                delay(DOWNLOAD_TICK_MS)
                mergeDownloadSnapshot()
                var exit = false
                synchronized(tickerLock) {
                    if (_state.value.downloadItems.isEmpty() && tickerRunning) {
                        tickerRunning = false
                        exit = true
                    }
                }
                if (exit) break
            }
        }
    }

    private fun mergeDownloadSnapshot() {
        val st = _state.value
        if (st.downloadItems.isEmpty()) return
        val snap = snapshotFn()
        val finishedSuccess = mutableListOf<String>()
        val finishedFailed = mutableListOf<String>()
        val cancelledKeys = mutableListOf<String>()
        val items = LinkedHashMap<String, DownloadUi>()
        for (key in st.downloadItems.keys) {
            if (inflightTracks[key] == null) continue // 理论不可达(入列先于条目);防御跳过
            when (val ds = snap[key]) {
                null -> cancelledKeys += key
                else -> when (ds.phase) {
                    Phase.COMPLETED -> finishedSuccess += key
                    Phase.FAILED -> finishedFailed += key
                    else -> items[key] = DownloadUi(percent = percentOf(ds))
                }
            }
        }
        val unchanged = items.size == st.downloadItems.size &&
            items.all { (k, v) -> st.downloadItems[k] == v }
        if (finishedSuccess.isEmpty() && finishedFailed.isEmpty() && cancelledKeys.isEmpty() && unchanged) {
            return
        }
        _state.update { current ->
            val processedKeys = st.downloadItems.keys
            current.copy(
                downloadItems = buildMap {
                    for ((k, v) in current.downloadItems) if (k !in processedKeys) put(k, v)
                    putAll(items)
                },
                downloadedKeys = if (finishedSuccess.isEmpty()) current.downloadedKeys else current.downloadedKeys + finishedSuccess,
                toast = when {
                    finishedSuccess.isNotEmpty() -> "下载完成"
                    finishedFailed.isNotEmpty() -> "下载失败"
                    else -> current.toast
                },
            )
        }
        inflightTracks.keys.removeAll { it in finishedSuccess || it in finishedFailed || it in cancelledKeys }
    }

    private fun percentOf(ds: DownloadState): Int =
        if (ds.bytesTotal <= 0) -1 else ((ds.bytesSoFar * 100) / ds.bytesTotal).toInt().coerceIn(0, 99)

    private companion object {
        const val MSG_NOT_CONFIGURED = "服务器未配置,请联系库主"
        const val MSG_SERVER_UNAVAILABLE = "音乐服务器暂不可用,请稍后再试"
        const val MSG_AUTH_EXPIRED = "账号配置已过期,请更新 app"

        /** 进度轮询周期:500ms(与 OnlineViewModel 对齐)。 */
        const val DOWNLOAD_TICK_MS = 500L
    }
}
