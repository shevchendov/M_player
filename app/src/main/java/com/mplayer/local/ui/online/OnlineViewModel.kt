package com.mplayer.local.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.download.DownloadState
import com.mplayer.local.data.download.Phase
import com.mplayer.local.data.download.TrackDownloader
import com.mplayer.local.data.source.SourceTrack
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

/**
 * 在线行尾下载条目(S1 简化):[DownloadUi.percent] 0-99(bytesTotal 未知守卫 0);
 * 100% 不经此表达 — 完成即出 [OnlineUiState.downloadedKeys] 的「✓ 已下载」态。
 */
data class DownloadUi(val percent: Int)

/**
 * 在线 Tab UI 状态(2026-12-30 全量列表改版):
 * - [query] 搜索框文本;[results] 显示列表(query 空 = 全库快照,非空 = 内存过滤子集);
 * - [loading] 全库拉取中(分页循环到空页;单请求语义上仍是循环分页,失败可部分展示);
 * - [errorMessage] 中文错误(加载失败/未配置),UI 一行文本展示 + [重试];
 * - [downloadItems] 在途下载条目(key = songId → 百分比,行尾多态按钮);
 * - [downloadedKeys] 已下载登记键(行尾「✓」+防重复守卫);
 * - [toast] 单次提示(下载完成/失败/删除结果),UI 消费后 [OnlineViewModel.consumeToast] 清空。
 */
data class OnlineUiState(
    val query: String = "",
    val loading: Boolean = false,
    val results: List<SourceTrack> = emptyList(),
    val errorMessage: String? = null,
    val downloadItems: Map<String, DownloadUi> = emptyMap(),
    val downloadedKeys: Set<String> = emptySet(),
    val toast: String? = null,
)

/**
 * 在线 Tab VM(v0.5.0 Subsonic,零设置 §八;2026-12-30 全量列表改版):
 * - 唯一音源 = 构建期内置 Subsonic 服务器(账密不进 UI,无源选择/无配置页);
 * - **全量列表**:configured 时 init 拉全库(分页循环到空页,注入契约不变),
 *   所见即全库 —— 播放队列 = 显示列表 = 全库,随机/顺序模式天然覆盖全部曲目
 *   (修复分页时代「播放模式只覆盖已加载前 20 首」的缺陷);
 * - **搜索本地化**:setQuery 同步过滤 [allTracks](title/artist/album 忽略大小写),
 *   零请求即时响应;清空即回全库;过滤态点播 = 过滤子集入队(所见即所得);
 * - 播放:[playAt] 显示列表整表入队从 index 起播(onPlaySource 通道);
 * - 下载:[downloadAt] 发起原音质下载(引擎串行队列),进度 ticker 每 500ms
 *   从引擎快照合流;下载中点按钮 = 取消(S1);已下载行长按删除;
 * - 依赖全部以 lambda 注入:UI 线程只读写状态,网络在 IO 协程(transport 阻塞 I/O)。
 */
class OnlineViewModel(
    /** 全库浏览注入点(批从 0 起,单批 BROWSE_PAGE_SIZE=500;生产 = SubsonicRepository.browseAllSongs)。 */
    private val browsePage: suspend (page: Int) -> List<SourceTrack>,
    private val playSource: (List<SourceTrack>, Int) -> Unit,
    /** 配置态注入(测试决定论:单测显式传,不依赖构建期真值);生产默认读生成常量。 */
    private val isConfigured: Boolean = SubsonicDefaults.isConfigured,
    /** 下载发起注入点(IO 调用);生产 = ServiceLocator.trackDownloader.download。 */
    private val downloadFn: suspend (SourceTrack) -> TrackDownloader.Result = { TrackDownloader.Result.FAILED },
    /** 引擎快照拉取(纯内存);生产 = trackDownloader.snapshot。 */
    private val snapshotFn: () -> Map<String, DownloadState> = { emptyMap() },
    /** 已下载键装载(登记表 IO 读取,init 一次);生产 = trackDownloader.downloadedKeys。 */
    private val downloadedKeysFn: () -> Set<String> = { emptySet() },
    /** 取消在途下载;生产 = trackDownloader.cancel。 */
    private val cancelDownloadFn: (String) -> Unit = {},
    /** 删除已下载(IO);生产 = trackDownloader.deleteDownloaded。 */
    private val deleteDownloadedFn: (String) -> Boolean = { false },
    /**
     * 进度 ticker 运行线程(生产 = Main.immediate,与 downloadAt 同线程零并发);
     * 单测注入 Dispatchers.Default 真时钟 —— 测试调度器的 delay 是虚拟时间永不自走,
     * 真线程轮询配 awaitFlag 轮询断言,范式与既有 IO 侧用例一致。
     */
    private val tickerContext: CoroutineContext = Dispatchers.Main.immediate,
) : ViewModel() {

    private val _state = MutableStateFlow(OnlineUiState())
    val state: StateFlow<OnlineUiState> = _state.asStateFlow()

    /** 服务器是否已内置配置(未配置 = 空态引导,不触网)。 */
    val configured: Boolean
        get() = isConfigured

    /** 全库快照(内存):loadAll 定稿;setQuery 只读过滤。列表整体替换,volatile 引用即一致。 */
    @Volatile
    private var allTracks: List<SourceTrack> = emptyList()

    /** 防并发重拉标志(loadAll 重入闸;UI 线程与重试入口两侧触发)。 */
    @Volatile
    private var loadingNow = false

    /** 全库完整装载标志:true 后 browse() no-op(无重拉入口);部分失败置 false 保 [重试] 可用。 */
    @Volatile
    private var loaded = false

    init {
        // 内容先行:进 Tab 即见全库(Tab 切换不重建 VM,列表驻留内存零重拉)
        if (configured) loadAll()
        // 已下载登记装载(登记表为 JSON 文件读,IO;失败 fail-soft = 空集可重下)
        viewModelScope.launch {
            val keys = withContext(Dispatchers.IO) { downloadedKeysFn() }
            _state.update { it.copy(downloadedKeys = keys) }
        }
    }

    fun setQuery(q: String) {
        _state.update { it.copy(query = q, results = filterAll(q)) }
    }

    /** 拉全库(浏览/重试入口):拉取中或已完整装载 no-op;部分失败后 [重试] 可重拉。 */
    fun browse() {
        if (loadingNow || loaded) return
        if (!configured) {
            _state.update { it.copy(errorMessage = MSG_NOT_CONFIGURED) }
            return
        }
        loadAll()
    }

    private fun loadAll() {
        loadingNow = true
        _state.update { it.copy(loading = true, errorMessage = null) }
        viewModelScope.launch {
            val acc = mutableListOf<SourceTrack>()
            var page = 0
            while (true) {
                val tracks = try {
                    // transport 为阻塞 I/O(HttpURLConnection),必须切 IO,避免主线程网络异常
                    withContext(Dispatchers.IO) { browsePage(page) }
                } catch (e: CancellationException) {
                    loadingNow = false
                    throw e
                } catch (e: Exception) {
                    // 错误分类(沿用原评审定版):HTTP 401 与协议错误码 40 = 账号配置过期;
                    // 其余(DNS/超时/CF 502/解析异常)= 服务器暂不可用。部分已拉结果诚实展示。
                    loadingNow = false
                    loaded = false // 部分失败非完整装载:保 [重试] 可用
                    val msg = if (e.message?.let { it.contains("HTTP 401") || it.contains("用户名或密码错误") } == true) {
                        MSG_AUTH_EXPIRED
                    } else {
                        MSG_SERVER_UNAVAILABLE
                    }
                    val partial = acc.toList()
                    if (partial.isNotEmpty()) allTracks = partial.distinctBy { it.trackId }
                    _state.update {
                        it.copy(
                            loading = false,
                            errorMessage = msg,
                            results = filterFrom(partial, it.query),
                        )
                    }
                    return@launch
                }
                if (tracks.isEmpty()) break
                acc += tracks
                page++
            }
            allTracks = acc.distinctBy { it.trackId }
            loadingNow = false
            loaded = true
            _state.update { it.copy(loading = false, errorMessage = null, results = filterAll(it.query)) }
        }
    }

    /** 过滤(全库快照版):query 空 = 全库;非空 = title/artist/album 忽略大小写包含。 */
    private fun filterAll(query: String): List<SourceTrack> = filterFrom(allTracks, query)

    private fun filterFrom(source: List<SourceTrack>, rawQuery: String): List<SourceTrack> {
        val q = rawQuery.trim()
        if (q.isEmpty()) return source
        return source.filter { t ->
            t.title.contains(q, ignoreCase = true) ||
                t.artist?.contains(q, ignoreCase = true) == true ||
                t.album?.contains(q, ignoreCase = true) == true
        }
    }

    /** 播放显示列表第 index 项:整表入队(浏览态 = 全库)从 index 起播(越界 no-op)。 */
    fun playAt(index: Int) {
        val results = _state.value.results
        if (index !in results.indices) return
        playSource(results, index)
    }

    // ---------- 下载(2026-12-30,参考旧版 + S1 简化) ----------

    /** 在途下载曲目(键 = songId;CHM:ticker 注入线程与 UI 线程两侧访问,生产同线程无争用)。 */
    private val inflightTracks = ConcurrentHashMap<String, SourceTrack>()

    /** ticker 存活标志与退出闸:**只在 [tickerLock] 内读写**(消 launch/exit 竞态窗口)。 */
    private var tickerRunning = false

    private val tickerLock = Any()

    /**
     * 发起下载第 index 项(S2 原音质):守卫三级(未配置/已下载/在途)后交引擎串行队列;
     * STARTED → 行尾进入百分比态,ticker 每 500ms 合流引擎快照。失败 toast 单次提示。
     */
    fun downloadAt(index: Int) {
        val track = _state.value.results.getOrNull(index) ?: return
        if (!configured) {
            _state.update { it.copy(errorMessage = MSG_NOT_CONFIGURED) }
            return
        }
        val key = track.trackId
        if (key in _state.value.downloadedKeys || key in _state.value.downloadItems) return
        viewModelScope.launch {
            val result = try {
                // 引擎 download 是阻塞 HTTP 前置(URL 解析/连接),必须切 IO
                withContext(Dispatchers.IO) { downloadFn(track) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(toast = "下载失败:${track.title}") }
                return@launch
            }
            when (result) {
                TrackDownloader.Result.STARTED -> {
                    // 锁内先登记曲目再亮条目:state 是 merge 的遍历源(volatile 写),
                    // 保证 merge 看到 key 时 inflightTracks 必已就位(JMM happens-before)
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

    /** 取消在途下载(S1:下载中点按钮 = 取消):置引擎意图标志,收敛由 ticker 静默移除。 */
    fun cancelDownloadAt(index: Int) {
        val track = _state.value.results.getOrNull(index) ?: return
        if (track.trackId in _state.value.downloadItems) cancelDownloadFn(track.trackId)
    }

    /** 删除已下载文件(长按已下载行滑出「删除」):成功行尾回 ⬇,失败诚实提示不静默。 */
    fun deleteDownloadedRow(index: Int) {
        val track = _state.value.results.getOrNull(index) ?: return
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

    /** UI 消费 toast 后清空(单次提示契约,同 P 系列范式)。 */
    fun consumeToast() {
        _state.update { it.copy(toast = null) }
    }

    /**
     * 进度 ticker:有在途下载才转;列表清空自停,零常驻轮询开销。
     * 退出闸加锁:downloadAt「锁内加条目 → ensureTicker」与 ticker「锁内判空退位」
     * 互斥 —— 要么 ticker 仍在跑(下一轮必见新条目),要么已退位(ensureTicker 拉起新的),
     * 不存在「看到存活却已过判空点」的孤儿条目窗口。
     */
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

    /**
     * 快照合流(引擎快照恰好回报终态一次):COMPLETED → 出「✓ 已下载」+ toast;
     * FAILED → 回退 ⬇ + toast;键消失 = 已取消 → 静默移除;其余按字节进度刷新百分比。
     * 遍历源 = downloadItems(state 原子读):downloadAt 先登记曲目后亮条目,
     * merge 看到新键时快照与曲目必已就位,无「陈旧读误删新条目」竞态。
     */
    private fun mergeDownloadSnapshot() {
        val st = _state.value
        if (st.downloadItems.isEmpty()) return
        val snap = snapshotFn()
        val finishedSuccess = mutableListOf<Pair<String, SourceTrack>>()
        val finishedFailed = mutableListOf<Pair<String, SourceTrack>>()
        val cancelledKeys = mutableListOf<String>()
        val items = LinkedHashMap<String, DownloadUi>()
        for (key in st.downloadItems.keys) {
            val track = inflightTracks[key] ?: continue // 理论不可达(入列先于条目);防御跳过
            when (val ds = snap[key]) {
                null -> cancelledKeys += key
                else ->
                    // 引擎在 snapshot() 内对终态条目除名:本次看到即为唯一一次,此后不再出现
                    when (ds.phase) {
                        Phase.COMPLETED -> finishedSuccess += key to track
                        Phase.FAILED -> finishedFailed += key to track
                        else -> items[key] = DownloadUi(percent = percentOf(ds))
                    }
            }
        }
        // 无终态且进度逐键未变(含停滞下载)→ 不动 state,免每 500ms 触发重组
        val unchanged = items.size == st.downloadItems.size &&
            items.all { (k, v) -> st.downloadItems[k] == v }
        if (finishedSuccess.isEmpty() && finishedFailed.isEmpty() && cancelledKeys.isEmpty() && unchanged) {
            return
        }
        _state.update { current ->
            // 键合并写法:本次处理键(items,新鲜百分比/已收敛)覆盖;merge 读态之后
            // downloadAt 新加的键(不在 processedKeys)原样保留,防陈旧读丢新条目
            val processedKeys = st.downloadItems.keys
            current.copy(
                downloadItems = buildMap {
                    for ((k, v) in current.downloadItems) if (k !in processedKeys) put(k, v)
                    putAll(items)
                },
                downloadedKeys = if (finishedSuccess.isEmpty()) current.downloadedKeys else current.downloadedKeys + finishedSuccess.map { it.first },
                toast = when {
                    finishedSuccess.isNotEmpty() -> "下载完成:${finishedSuccess.last().second.title}"
                    finishedFailed.isNotEmpty() -> "下载失败:${finishedFailed.last().second.title}"
                    else -> current.toast
                },
            )
        }
        finishedSuccess.forEach { (key, _) -> inflightTracks.remove(key) }
        finishedFailed.forEach { (key, _) -> inflightTracks.remove(key) }
        cancelledKeys.forEach { inflightTracks.remove(it) }
    }

    /** 百分比换算:总量未知(<=0)→ -1(UI 显示占位符,除零不可能);有总量 → 0-99 封顶。 */
    private fun percentOf(ds: DownloadState): Int =
        if (ds.bytesTotal <= 0) -1 else ((ds.bytesSoFar * 100) / ds.bytesTotal).toInt().coerceIn(0, 99)

    private companion object {
        const val MSG_NOT_CONFIGURED = "服务器未配置,请联系库主"
        const val MSG_SERVER_UNAVAILABLE = "音乐服务器暂不可用,请稍后再试"
        const val MSG_AUTH_EXPIRED = "账号配置已过期,请更新 app"

        /** 进度轮询周期:500ms 与人眼感知对齐,流量可忽略(引擎快照为纯内存读)。 */
        const val DOWNLOAD_TICK_MS = 500L
    }
}
