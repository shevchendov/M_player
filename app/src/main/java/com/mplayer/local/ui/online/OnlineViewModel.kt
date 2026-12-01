package com.mplayer.local.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.download.TrackDownloader
import com.mplayer.local.data.source.BrowsableSource
import com.mplayer.local.data.source.SearchableSource
import com.mplayer.local.data.source.SourceEntry
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.data.source.webdav.WebDavSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 双击确认武装目标(取消/删除共用):行尾第一次点击只「武装」不执行,
 * 3 秒内(VM 构造参数可注入)第二击同目标才真正执行;超时自动解除武装。
 * 两动作互斥由行状态天然保证(一行要么在下载中要么已下载),单一武装字段即可。
 */
data class ArmedConfirm(
    val action: Action,
    val key: String,
)

/** 双击确认的动作类型:取消在途下载 / 删除已下载文件。 */
enum class Action { CANCEL, DELETE }

/**
 * 在线 Tab UI 状态(M3 Task 8):
 * - [browsePath] 非空 = WebDAV 浏览模式当前路径("" = 根目录),null = 搜索模式;
 * - [toast] 单次提示(下载结果等),UI 展示后经 [OnlineViewModel.consumeToast] 置空;
 * - [errorMessage] 中文错误(搜索/浏览失败),UI 一行文本展示;
 * - [downloadProgress] 在途下载进度表:key = 进度键(搜索模式 `sourceId:trackId`,
 *   浏览模式 entry.path),值 0..100 = 展示百分比,-1 = 一次性失败信号
 *   (由 [OnlineViewModel.refreshProgress] 消费:移除键 + toast,从不入库展示);
 * - [downloadedKeys] 已下载登记键集(持久登记表,init 装载 + 100 合并同步):
 *   行尾三态「✓ 已下载」与防重复下载守卫用;
 * - [armedConfirm] 双击确认武装目标(取消/删除,3 秒超时自动解除):
 *   行尾第一次点击只武装并提示「再点一次」,第二击才真正执行,防误触。
 */
data class OnlineUiState(
    val sourceIds: List<String> = emptyList(),
    val sourceNames: List<String> = emptyList(),
    val selectedSourceId: String = "",
    val query: String = "",
    val searching: Boolean = false,
    val results: List<SourceTrack> = emptyList(),
    val canLoadMore: Boolean = false,
    val browsePath: String? = null,
    val entries: List<SourceEntry> = emptyList(),
    val errorMessage: String? = null,
    val toast: String? = null,
    val downloadProgress: Map<String, Int> = emptyMap(),
    val downloadedKeys: Set<String> = emptySet(),
    val armedConfirm: ArmedConfirm? = null,
)

/**
 * 在线 Tab VM(M3 Task 8):
 * - 三源选择:仅浏览源(WebDAV)→ 浏览模式(browsePath="" 根目录,自动 browse);
 *   可搜索源(Jamendo/自定义)→ 搜索模式(清结果);
 * - 搜索 page 0 起步,[loadMore] page+1 **追加**;失败 errorMessage 中文
 *   (SourceException.message 透传 / 兜底「搜索失败,请检查网络」),未配置源不触网;
 * - 浏览:[openEntry] 目录下钻 / 文件播放;[browseUp] 栈回退,根再退回浏览初始态;
 * - 播放:[playAt] 整页结果入队从 index 起播;浏览文件**只播点击的那一个**
 *   (单曲入队替换:M3 v1 简化,不做整目录批量入队 —— YAGNI,需要时再扩展);
 * - 下载:[downloadAt] 经 Dispatchers.IO 调注入的 download(TrackDownloader 为阻塞 IO),
 *   结果以 [OnlineUiState.toast] 单次提示;STARTED 时以进度键登记 [OnlineUiState.downloadProgress] → 0,
 *   [refreshProgress] 每秒轮询系统下载器刷新百分比,终态消费为「下载完成/下载失败」toast;
 *   行尾三态(⬇ 未下载 → 百分比 下载中 → ✓ 已下载),已下载键经 [downloadAt] 守卫防重复下载;
 * - 取消/删除(双击确认):[cancelTap]/[downloadedTap] 第一击武装 [ArmedConfirm] 并提示,
 *   第二击经 IO 执行注入的 cancelDownload/deleteDownloaded,3 秒不点自动解除([confirmTimeoutMs] 可注入)。
 *
 * 依赖全部以 lambda/对象注入:UI 线程只读写状态,网络在 IO 协程。
 */
class OnlineViewModel(
    private val manager: SourceManager,
    private val playSource: (List<SourceTrack>, Int) -> Unit,
    private val download: suspend (SourceTrack, String?) -> TrackDownloader.Result,
    /** 进度快照注入点:默认空表(历史调用方/测试零接入时零开销)。 */
    private val progress: () -> Map<String, Int> = { emptyMap() },
    /** 已下载登记键注入点:默认空集(零接入时行尾恒 ⬇)。 */
    private val downloadedKeys: () -> Set<String> = { emptySet() },
    /** 对账补录注入点(进程死亡期完成的下载):默认空操作。 */
    private val reconcileDownloads: suspend () -> Unit = {},
    /** 取消在途下载注入点(按进度键,阻塞 IO,调用方已切 IO):默认空操作。 */
    private val cancelDownload: (String) -> Unit = {},
    /** 删除已下载注入点(按进度键,返回是否成功):默认恒失败(✓ 保留)。 */
    private val deleteDownloaded: (String) -> Boolean = { false },
    /** 双击确认武装有效期(单测注入):超时自动解除武装。 */
    private val confirmTimeoutMs: Long = CONFIRM_TIMEOUT_MS,
) : ViewModel() {

    private val _state = MutableStateFlow(initialState(manager))
    val state: StateFlow<OnlineUiState> = _state.asStateFlow()

    /** 下一个要取的搜索页码(成功后 = 当前页 + 1;失败不变,重试同页)。 */
    private var nextSearchPage = 0

    /** 浏览栈:openEntry 下钻前压入当前路径,browseUp 弹出。 */
    private val browseStack = ArrayDeque<String>()

    private var fetchJob: Job? = null
    private var browseJob: Job? = null

    init {
        // 已下载登记装载:先对账补录(进程死亡期间完成的下载按标题尽力匹配),再读登记表;
        // 登记表是纯增强 —— 任何异常静默吞掉,行尾退回「未下载」态,绝不影响在线页可用性
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    reconcileDownloads()
                    val keys = downloadedKeys()
                    _state.update { it.copy(downloadedKeys = keys) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 静默:登记读不到就不显示 ✓,功能(下载/播放)不受影响
            }
        }
    }

    /** 选中源是否允许下载(UI ⬇ 显隐用;状态类字段保持精简,派生值走只读属性)。 */
    val selectedCanDownload: Boolean
        get() = manager.byId(_state.value.selectedSourceId)?.canDownload ?: false

    /**
     * 选中源是否已配置(空态「未配置音源 [去设置]」用;与 [selectedCanDownload] 同款派生只读属性)。
     * 实时求值:设置页 [保存] 后返回在线 Tab,无需重选源即为最新值。
     * 重组正确性:该面板在进入 Tab 时必然重组,且 selectedSourceId 在 state 内
     * (切源写 state → 触发重组 → getter 重算),读取时机与展示一致,无陈旧快照。
     */
    val configured: Boolean
        get() = manager.byId(_state.value.selectedSourceId)?.isConfigured ?: false

    // ---------- 源选择 ----------

    /**
     * 切换音源并按源形态定模式:仅浏览源 → 浏览模式(根目录,自动 browse,未配置不触网);
     * 可搜索源 → 搜索模式(清结果)。重复点击当前源 = 重置该源模式(等效刷新)。
     */
    fun selectSource(id: String) {
        val source = manager.byId(id) ?: return
        // 模式切换状态清干净:在途请求取消,结果/条目/错误/翻页一律重置
        fetchJob?.cancel()
        browseJob?.cancel()
        browseStack.clear()
        nextSearchPage = 0
        _state.value = _state.value.copy(
            selectedSourceId = id,
            searching = false,
            results = emptyList(),
            canLoadMore = false,
            entries = emptyList(),
            errorMessage = null,
        )
        when {
            source is BrowsableSource && source !is SearchableSource -> {
                _state.value = _state.value.copy(browsePath = "")
                if (source.isConfigured) browse("")
            }

            else -> _state.value = _state.value.copy(browsePath = null) // 搜索模式(清结果)
        }
    }

    // ---------- 搜索 ----------

    fun setQuery(q: String) {
        _state.value = _state.value.copy(query = q)
    }

    /** 发起搜索(page 0):浏览模式/搜索中/空关键词 no-op;未配置源给中文提示不触网。 */
    fun search() {
        val s = _state.value
        if (s.searching || s.browsePath != null) return
        val source = manager.byId(s.selectedSourceId) as? SearchableSource ?: return
        if (!source.isConfigured) {
            _state.value = s.copy(errorMessage = MSG_NOT_CONFIGURED)
            return
        }
        val query = s.query.trim()
        if (query.isEmpty()) return
        _state.value = s.copy(
            searching = true,
            errorMessage = null,
            results = emptyList(),
            canLoadMore = false,
        )
        fetchPage(query, page = 0, append = false)
    }

    /** 加载下一页并**追加**到结果尾部;无可加载页/搜索中/浏览模式 no-op。 */
    fun loadMore() {
        val s = _state.value
        if (s.searching || !s.canLoadMore || s.browsePath != null) return
        val query = s.query.trim()
        if (query.isEmpty()) return
        _state.value = s.copy(searching = true, errorMessage = null)
        fetchPage(query, page = nextSearchPage, append = true)
    }

    private fun fetchPage(query: String, page: Int, append: Boolean) {
        val source = manager.byId(_state.value.selectedSourceId) as? SearchableSource
        if (source == null) {
            _state.value = _state.value.copy(searching = false)
            return
        }
        fetchJob = viewModelScope.launch {
            val tracks = try {
                // transport 为阻塞 I/O(HttpURLConnection),必须切 IO,避免主线程网络异常
                withContext(Dispatchers.IO) { source.search(query, page) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                _state.value = _state.value.copy(
                    searching = false,
                    errorMessage = e.message ?: MSG_SEARCH_FAILED,
                )
                return@launch
            } catch (e: Exception) {
                _state.value = _state.value.copy(searching = false, errorMessage = MSG_SEARCH_FAILED)
                return@launch
            }
            nextSearchPage = page + 1
            _state.value = _state.value.copy(
                searching = false,
                errorMessage = null,
                results = if (append) _state.value.results + tracks else tracks,
                canLoadMore = tracks.isNotEmpty(),
            )
        }
    }

    // ---------- 播放 / 下载 ----------

    /** 播放搜索结果第 index 项:整页结果入队,从 index 起播(越界 no-op)。 */
    fun playAt(index: Int) {
        val results = _state.value.results
        if (index !in results.indices) return
        playSource(results, index)
    }

    /**
     * 下载第 index 项:搜索模式取 results;浏览模式取该文件条目(WebDAV buildFileUrl 直链)。
     * 在 Dispatchers.IO 执行(下载器 resolve 为阻塞 IO),结果以单次 toast 提示。
     *
     * 进度键:搜索模式 = [downloadKeyOf](sourceId:trackId);浏览模式 = entry.path ——
     * 浏览模式仅 WebDAV,同一源内 path 唯一对应一个文件,直接作键即可对账与去重。
     * 守卫:键已下载(✓)或在途(百分比在表)→ no-op,不重复入队浪费空间(✓ 本就不可点,双保险)。
     */
    fun downloadAt(index: Int) {
        val s = _state.value
        val entry = s.entries.getOrNull(index)
        val track = when {
            s.browsePath != null -> entryToTrack(entry) ?: return

            else -> s.results.getOrNull(index)
        } ?: return
        val key = if (s.browsePath != null) entry?.path ?: return else downloadKeyOf(track)
        if (key in s.downloadedKeys || s.downloadProgress.containsKey(key)) return
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                download(track, key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 下载器已收敛异常,这里兜底意外抛出,UI 永远拿到一行 toast
                TrackDownloader.Result.FAILED
            }
            // 原子合并(进度合并不用 .value 读改写,防与轮询合并并发丢更新):
            // STARTED 登记 key → 0;NOT_ALLOWED/FAILED 不登记(无进度条目,仅 toast)
            _state.update { st ->
                st.copy(
                    toast = when (result) {
                        TrackDownloader.Result.STARTED -> TOAST_STARTED
                        TrackDownloader.Result.NOT_ALLOWED -> TOAST_NOT_ALLOWED
                        TrackDownloader.Result.FAILED -> TOAST_FAILED
                    },
                    downloadProgress = if (result == TrackDownloader.Result.STARTED) {
                        st.downloadProgress + (key to 0)
                    } else {
                        st.downloadProgress
                    },
                )
            }
        }
    }

    /**
     * 行尾「百分比(下载中)」点击 —— 取消下载,双击确认:
     * - 守卫:键不在 [OnlineUiState.downloadProgress] = 行不在下载中 → no-op;
     * - 第一击:武装 [ArmedConfirm]`(CANCEL, key)` + toast「再点一次取消下载」,
     *   [confirmTimeoutMs] 内不点自动解除(比对后清除,期间已换目标/已执行则不动);
     * - 第二击:立即解除武装,IO 执行注入的 cancelDownload 后**无条件**把该键撤出
     *   downloadProgress + toast「已取消下载」—— 取消动作抛异常也照清
     *   (取消必须收敛,陈旧百分比行绝不允许卡死不可取消)。
     */
    fun cancelTap(key: String) {
        if (key !in _state.value.downloadProgress) return // 行不在下载中:no-op
        val armed = ArmedConfirm(Action.CANCEL, key)
        if (_state.value.armedConfirm == armed) {
            _state.update { it.copy(armedConfirm = null) } // 先解除武装,防超时协程误触
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    cancelDownload(key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 吞:取消必须无条件收敛,注入实现抛异常也不能让行尾百分比卡死
                }
                _state.update { st ->
                    st.copy(
                        downloadProgress = st.downloadProgress - key,
                        toast = TOAST_CANCELLED,
                    )
                }
            }
        } else {
            _state.update { it.copy(armedConfirm = armed, toast = TOAST_ARM_CANCEL) }
            armTimeoutTask(armed)
        }
    }

    /**
     * 行尾「✓(已下载)」点击 —— 删除文件,双击确认(语义同 [cancelTap]):
     * - 守卫:键不在 [OnlineUiState.downloadedKeys] = 行未下载 → no-op;
     * - 第一击:武装 (DELETE, key) + toast「再点一次删除文件」+ 超时自动解除;
     * - 第二击:解除武装后 IO 执行注入的 deleteDownloaded —— 成功 → 撤 ✓ + toast「已删除」;
     *   失败/抛异常 → toast「删除失败」且 **✓ 保留**(登记与文件现状一致,可再点重试或
     *   走系统文件管理器);无论成败武装均已解除。
     */
    fun downloadedTap(key: String) {
        if (key !in _state.value.downloadedKeys) return // 行未下载:no-op
        val armed = ArmedConfirm(Action.DELETE, key)
        if (_state.value.armedConfirm == armed) {
            _state.update { it.copy(armedConfirm = null) }
            viewModelScope.launch(Dispatchers.IO) {
                val deleted = try {
                    deleteDownloaded(key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                _state.update { st ->
                    st.copy(
                        downloadedKeys = if (deleted) st.downloadedKeys - key else st.downloadedKeys,
                        toast = if (deleted) TOAST_DELETED else TOAST_DELETE_FAILED,
                    )
                }
            }
        } else {
            _state.update { it.copy(armedConfirm = armed, toast = TOAST_ARM_DELETE) }
            armTimeoutTask(armed)
        }
    }

    /** 武装超时解除:到期**比对后清除** —— 期间用户已点第二击(武装已清)或换了目标则不动。 */
    private fun armTimeoutTask(armed: ArmedConfirm) {
        viewModelScope.launch {
            delay(confirmTimeoutMs)
            _state.update { if (it.armedConfirm == armed) it.copy(armedConfirm = null) else it }
        }
    }

    /**
     * 轮询系统下载器进度并合并进 [OnlineUiState.downloadProgress](在线页 ticker 每秒调用)。
     *
     * 时序契约:UI ticker 顺序 await 本方法(每次完成才发起下一次),不存在重入,
     * 无需重入守卫;**不要从多处调用**本方法。
     *
     * 合并规则(-1/100 为一次性信号,消费即移除键,从不入库展示):
     * - 快照值 -1 → 移除键 + toast「下载失败」;100 → 移除键 + toast「下载完成」,
     *   并把该键并入 [OnlineUiState.downloadedKeys](登记表已由下载器在回报 100 前记录);
     * - 其余值(0..99)→ 刷新该键;快照缺失的键(宽限期内系统查询尚不可见)保留现值防闪烁;
     * - 快照与现表全空 → 直接返回,不触发状态写入。
     *
     * 线程:DownloadManager.query 是 binder 调用,查询段固定切 Dispatchers.IO(卡顿/ANR 防御)。
     * 无变化合并无需手写变更检测:StateFlow 对相等的 data class 值自动去重,不触发多余重组。
     */
    suspend fun refreshProgress() {
        val snap = withContext(Dispatchers.IO) { progress() }
        if (snap.isEmpty() && _state.value.downloadProgress.isEmpty()) return
        _state.update { s ->
            var failed = false
            var done = false
            val completed = mutableSetOf<String>() // 本拍走到 100 的键,同步并入已下载登记
            val merged = LinkedHashMap<String, Int>(s.downloadProgress.size)
            for ((key, old) in s.downloadProgress) {
                when (val fresh = snap[key]) {
                    PROGRESS_FAILED -> failed = true // -1:一次性失败信号,移除 + toast

                    PROGRESS_DONE -> {
                        done = true // 100:一次性完成信号,移除 + toast + ✓
                        completed += key
                    }

                    null -> merged[key] = old // 快照缺失:保留现值(宽限期/时序窗口)

                    else -> merged[key] = fresh
                }
            }
            // 同一拍多任务终态:失败优先提示;无终态则保留在展示中的 toast 不打断
            val toast = when {
                failed -> TOAST_FAILED
                done -> TOAST_DONE
                else -> s.toast
            }
            s.copy(
                downloadProgress = merged,
                toast = toast,
                downloadedKeys = s.downloadedKeys + completed,
            )
        }
    }

    /** UI 展示完单次提示后调用,清空 toast(原子 CAS 更新:普通读改写会被 IO 侧 update 并发回滚,丢进度合并)。 */
    fun consumeToast() {
        if (_state.value.toast != null) {
            _state.update { it.copy(toast = null) }
        }
    }

    // ---------- WebDAV 浏览 ----------

    /** 目录下钻:当前路径压栈,path = entry.path,自动 browse;文件 → 单曲播放。 */
    fun openEntry(entry: SourceEntry) {
        val current = _state.value.browsePath ?: return // 搜索模式无浏览语义
        if (entry.isDirectory) {
            browseStack.addLast(current)
            _state.value = _state.value.copy(browsePath = entry.path, errorMessage = null)
            browse(entry.path)
        } else {
            val track = entryToTrack(entry) ?: return
            // 单曲入队替换(M3 v1 简化:列表=[该单曲],从 0 起播;不做整目录批量入队)
            playSource(listOf(track), 0)
        }
    }

    /** 上级:栈回退;根再退回浏览初始态(条目清空不再发请求);搜索模式 no-op。 */
    fun browseUp() {
        if (_state.value.browsePath == null) return
        val parent = browseStack.removeLastOrNull()
        if (parent == null) {
            _state.value = _state.value.copy(entries = emptyList(), errorMessage = null)
            return
        }
        _state.value = _state.value.copy(browsePath = parent, errorMessage = null)
        browse(parent)
    }

    private fun browse(path: String) {
        val source = manager.byId(_state.value.selectedSourceId) as? BrowsableSource ?: return
        browseJob?.cancel()
        browseJob = viewModelScope.launch {
            val entries = try {
                withContext(Dispatchers.IO) { source.browse(path) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                _state.value = _state.value.copy(
                    entries = emptyList(),
                    errorMessage = e.message ?: MSG_BROWSE_FAILED,
                )
                return@launch
            } catch (e: Exception) {
                _state.value = _state.value.copy(entries = emptyList(), errorMessage = MSG_BROWSE_FAILED)
                return@launch
            }
            _state.value = _state.value.copy(entries = entries, errorMessage = null)
        }
    }

    /** 浏览文件条目 → 可播曲目:trackId = buildFileUrl 产物(可 GET 直链,播放/下载共用)。 */
    private fun entryToTrack(entry: SourceEntry?): SourceTrack? {
        if (entry == null || entry.isDirectory) return null
        // 浏览模式仅 WebDAV(浏览源),直链构造为 WebDavSource 专有能力
        val webdav = manager.byId(_state.value.selectedSourceId) as? WebDavSource ?: return null
        return SourceTrack(
            sourceId = webdav.id,
            trackId = webdav.buildFileUrl(entry.path),
            title = entry.name,
        )
    }

    private companion object {
        const val MSG_NOT_CONFIGURED = "未配置音源,请先到设置填写"
        const val MSG_SEARCH_FAILED = "搜索失败,请检查网络"
        const val MSG_BROWSE_FAILED = "连接失败,请检查网络"
        const val TOAST_STARTED = "下载已开始"
        const val TOAST_NOT_ALLOWED = "该曲目不支持下载"
        const val TOAST_FAILED = "下载失败"
        const val TOAST_DONE = "下载完成"
        const val TOAST_ARM_CANCEL = "再点一次取消下载"
        const val TOAST_CANCELLED = "已取消下载"
        const val TOAST_ARM_DELETE = "再点一次删除文件"
        const val TOAST_DELETED = "已删除"
        const val TOAST_DELETE_FAILED = "删除失败"

        /** 双击确认武装有效期:3 秒内第二击生效,超时自动解除。 */
        const val CONFIRM_TIMEOUT_MS = 3_000L

        /** 进度终态信号(与 TrackDownloader.progressSnapshot 的约定一致)。 */
        const val PROGRESS_DONE = 100
        const val PROGRESS_FAILED = -1

        fun initialState(manager: SourceManager): OnlineUiState {
            val sources = manager.all
            val first = sources.firstOrNull()
            return OnlineUiState(
                sourceIds = sources.map { it.id },
                sourceNames = sources.map { it.displayName },
                selectedSourceId = first?.id ?: "",
            )
        }
    }
}

/**
 * 下载进度键:搜索模式曲目 = `sourceId:trackId`(UI 与 [com.mplayer.local.data.download.TrackDownloader]
 * 间的进度对账键与去重键;同一曲目跨页/刷新间稳定)。浏览模式的键不走此规则,直接用 entry.path
 * (见 [OnlineViewModel.downloadAt] 的 KDoc)。
 */
fun downloadKeyOf(track: SourceTrack): String = "${track.sourceId}:${track.trackId}"
