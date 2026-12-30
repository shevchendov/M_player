package com.mplayer.local.ui.online

import com.mplayer.local.data.download.DownloadState
import com.mplayer.local.data.download.Phase
import com.mplayer.local.data.download.TrackDownloader
import com.mplayer.local.data.source.SourceTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [OnlineViewModel] 行为回归(v0.5.0 Subsonic):fake 搜索/浏览注入;
 * Main 用 UnconfinedTestDispatcher,VM 内 withContext(IO) 真切线程 →
 * 断言前 awaitFlag 轮询等待(SettingsViewModelTest 同款手法)。
 * 浏览模式(内容先行)用例随 2026-12-30 三轮评审补。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnlineViewModelTest {

    private val main = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** 可编程 fake:按页给结果;请求留痕。 */
    private class FakeSearch {
        val pages = mutableListOf<List<SourceTrack>>()
        val requested = mutableListOf<Pair<String, Int>>()

        suspend operator fun invoke(query: String, page: Int): List<SourceTrack> {
            requested += query to page
            return pages.getOrNull(page) ?: emptyList()
        }
    }

    /** 全库浏览 fake:按页给结果;请求留痕。 */
    private class FakeBrowse {
        val pages = mutableListOf<List<SourceTrack>>()
        val requested = mutableListOf<Int>()

        suspend operator fun invoke(page: Int): List<SourceTrack> {
            requested += page
            return pages.getOrNull(page) ?: emptyList()
        }
    }

    /**
     * 下载引擎 fake:下载/取消/删除留痕,快照与已下载键由用例编程(线程安全容器:
     * VM 侧协程与测试线程真实并发,ticker 注入 Default 真时钟)。
     */
    private class FakeDownloads {
        val started = java.util.concurrent.CopyOnWriteArrayList<SourceTrack>()
        val cancelled = java.util.concurrent.CopyOnWriteArrayList<String>()
        val deleted = java.util.concurrent.CopyOnWriteArrayList<String>()
        val snapshotNow = java.util.concurrent.ConcurrentHashMap<String, DownloadState>()
        val downloadedKeysNow: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        @Volatile var downloadResult: TrackDownloader.Result = TrackDownloader.Result.STARTED
        @Volatile var deleteResult = true

        suspend fun download(track: SourceTrack): TrackDownloader.Result {
            started += track
            return downloadResult
        }

        fun snapshot(): Map<String, DownloadState> = snapshotNow.toMap()

        fun keys(): Set<String> = downloadedKeysNow.toSet()

        fun cancel(key: String) {
            cancelled += key
        }

        fun delete(key: String): Boolean {
            deleted += key
            return deleteResult
        }
    }

    private fun track(id: String, title: String) = SourceTrack("subsonic", id, title)

    /** FakeSearch/FakeBrowse 对象不适配函数类型(Kotlin 无 invoke 转换),显式包一层。
     *  [play] 保持**末位**:既有调用 `modelOf(search, browse) { ... }` 尾随 lambda 绑定末参。 */
    private fun modelOf(
        search: FakeSearch,
        browse: FakeBrowse = FakeBrowse(),
        downloads: FakeDownloads? = null,
        play: (List<SourceTrack>, Int) -> Unit = { _, _ -> },
    ): OnlineViewModel {
        val model = OnlineViewModel(
            searchPage = { q, p -> search(q, p) },
            browsePage = { p -> browse(p) },
            playSource = play,
            isConfigured = true, // 显式注入:不依赖构建期真值(CI 无 local.properties 也走同一路径)
            downloadFn = { track -> downloads?.download(track) ?: TrackDownloader.Result.FAILED },
            snapshotFn = { downloads?.snapshot() ?: emptyMap() },
            downloadedKeysFn = { downloads?.keys() ?: emptySet() },
            cancelDownloadFn = { key -> downloads?.cancel(key) },
            deleteDownloadedFn = { key -> downloads?.delete(key) ?: false },
            // 真时钟轮询:测试调度器的 delay 是虚拟时间永不自走,Default 真线程配 awaitFlag
            tickerContext = Dispatchers.Default,
        )
        // init 自动浏览(内容先行)落定后才放行,防后续 search() 撞 searching 守卫
        awaitFlag { !model.state.value.searching }
        return model
    }

    private fun awaitFlag(get: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!get()) {
            check(System.currentTimeMillis() < deadline) { "awaitFlag 超时" }
            Thread.sleep(10)
        }
    }

    @Test
    fun search_first_page_replaces_results_and_sets_canLoadMore() {
        val search = FakeSearch()
        search.pages += listOf(track("1", "歌一"))
        val played = mutableListOf<Pair<List<SourceTrack>, Int>>()
        val model = modelOf(search) { tracks, index -> played += tracks to index }

        model.setQuery("周杰伦")
        model.search()
        awaitFlag { !model.state.value.searching }

        assertEquals(listOf(track("1", "歌一")), model.state.value.results)
        assertTrue(model.state.value.canLoadMore)
        assertNull(model.state.value.errorMessage)
        assertEquals(listOf("周杰伦" to 0), search.requested)
    }

    @Test
    fun load_more_appends_and_advances_page() {
        val search = FakeSearch()
        search.pages += listOf(track("1", "歌一"))
        search.pages += listOf(track("2", "歌二"))
        val model = modelOf(search)

        model.setQuery("周杰伦")
        model.search()
        awaitFlag { !model.state.value.searching }
        model.loadMore()
        awaitFlag { !model.state.value.searching }

        assertEquals(
            listOf(track("1", "歌一"), track("2", "歌二")),
            model.state.value.results,
        )
        assertEquals(listOf("周杰伦" to 0, "周杰伦" to 1), search.requested)
    }

    @Test
    fun empty_page_marks_end_no_more_load() {
        val search = FakeSearch()
        search.pages += listOf(track("1", "歌一"))
        search.pages += emptyList<SourceTrack>()
        val model = modelOf(search)

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }
        model.loadMore()
        awaitFlag { !model.state.value.searching }

        assertFalse(model.state.value.canLoadMore)
        // 尽头后再 loadMore:no-op,不发请求
        model.loadMore()
        assertEquals(2, search.requested.size)
    }

    @Test
    fun search_failure_sets_chinese_error_and_keeps_retry_same_page() {
        val model = OnlineViewModel(
            searchPage = { _, _ -> throw IllegalStateException("boom") },
            browsePage = { _ -> emptyList() },
            playSource = { _, _ -> },
            isConfigured = true,
        )
        awaitFlag { !model.state.value.searching } // init 自动浏览落定

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }

        assertEquals("音乐服务器暂不可用,请稍后再试", model.state.value.errorMessage)
        // 重试同页:page 仍从 0 起(失败不动 nextSearchPage)
        val search = FakeSearch()
        search.pages += listOf(track("1", "歌一"))
        val retry = modelOf(search)
        retry.setQuery("q")
        retry.search()
        awaitFlag { !retry.state.value.searching }
        assertEquals(listOf("q" to 0), search.requested)
    }

    @Test
    fun http_401_routes_to_auth_expired_message() {
        // 错误分类(设计评审定版):SubsonicClient 把状态码编进 message("...响应异常(HTTP 401)")
        val model = OnlineViewModel(
            searchPage = { _, _ -> throw IllegalStateException("音乐服务器响应异常(HTTP 401)") },
            browsePage = { _ -> emptyList() },
            playSource = { _, _ -> },
            isConfigured = true,
        )
        awaitFlag { !model.state.value.searching } // init 自动浏览落定

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }

        assertEquals("账号配置已过期,请更新 app", model.state.value.errorMessage)
    }

    @Test
    fun http_5xx_routes_to_server_unavailable_message() {
        // 非 401 的服务端错误(CF 502/500)→「暂不可用」,与设计错误分类一致
        val model = OnlineViewModel(
            searchPage = { _, _ -> throw IllegalStateException("音乐服务器响应异常(HTTP 502)") },
            browsePage = { _ -> emptyList() },
            playSource = { _, _ -> },
            isConfigured = true,
        )
        awaitFlag { !model.state.value.searching } // init 自动浏览落定

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }

        assertEquals("音乐服务器暂不可用,请稍后再试", model.state.value.errorMessage)
    }

    @Test
    fun protocol_error_40_routes_to_auth_expired_message() {
        // 协议层账密错误(HTTP 200 + error code 40,SubsonicClient 译文)→ 认证过期分流(终审 P2-3)
        val model = OnlineViewModel(
            searchPage = { _, _ -> throw IllegalStateException("用户名或密码错误") },
            browsePage = { _ -> emptyList() },
            playSource = { _, _ -> },
            isConfigured = true,
        )
        awaitFlag { !model.state.value.searching } // init 自动浏览落定

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }

        assertEquals("账号配置已过期,请更新 app", model.state.value.errorMessage)
    }

    @Test
    fun empty_query_search_is_no_op() {
        val search = FakeSearch()
        val model = modelOf(search)

        model.search()

        assertTrue(search.requested.isEmpty())
        assertFalse(model.state.value.searching)
    }

    @Test
    fun blank_query_search_is_no_op() {
        val search = FakeSearch()
        val model = modelOf(search)

        model.setQuery("   ")
        model.search()

        assertTrue(search.requested.isEmpty())
    }

    @Test
    fun play_at_enqueues_full_page_from_index() {
        val search = FakeSearch()
        search.pages += listOf(track("1", "歌一"), track("2", "歌二"), track("3", "歌三"))
        val played = mutableListOf<Pair<List<SourceTrack>, Int>>()
        val model = modelOf(search) { tracks, index -> played += tracks to index }

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }
        model.playAt(1)

        assertEquals(1, played.size)
        assertEquals(3, played[0].first.size) // 整页入队
        assertEquals(1, played[0].second) // 从点击行起播
    }

    @Test
    fun play_at_out_of_range_is_no_op() {
        val search = FakeSearch()
        search.pages += listOf(track("1", "歌一"))
        val played = mutableListOf<Pair<List<SourceTrack>, Int>>()
        val model = modelOf(search) { tracks, index -> played += tracks to index }

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }
        model.playAt(5)

        assertTrue(played.isEmpty())
    }

    // ---- 浏览模式(内容先行,2026-12-30 三轮评审) ----

    @Test
    fun init_auto_browses_library_first_page() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"), track("2", "库二"))
        val model = modelOf(FakeSearch(), browse)

        awaitFlag { !model.state.value.searching }

        assertTrue(model.state.value.browsing)
        assertEquals(listOf(track("1", "库一"), track("2", "库二")), model.state.value.results)
        assertTrue(model.state.value.canLoadMore)
        assertEquals(listOf(0), browse.requested)
        assertNull(model.state.value.errorMessage)
    }

    @Test
    fun browse_load_more_appends_and_advances_page() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"))
        browse.pages += listOf(track("2", "库二"))
        val model = modelOf(FakeSearch(), browse)

        awaitFlag { !model.state.value.searching } // init page 0
        model.loadMore()
        awaitFlag { !model.state.value.searching } // page 1

        assertEquals(
            listOf(track("1", "库一"), track("2", "库二")),
            model.state.value.results,
        )
        assertEquals(listOf(0, 1), browse.requested)
    }

    @Test
    fun clearing_query_returns_to_browse_list() {
        val search = FakeSearch()
        search.pages += listOf(track("1", "搜一"))
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"))
        val model = modelOf(search, browse)

        model.setQuery("q")
        model.search()
        awaitFlag { !model.state.value.searching }
        assertFalse(model.state.value.browsing)
        assertEquals(listOf(track("1", "搜一")), model.state.value.results)

        model.setQuery("") // 清空 → 自动回全库
        awaitFlag { !model.state.value.searching }
        assertTrue(model.state.value.browsing)
        assertEquals(listOf(track("1", "库一")), model.state.value.results)
        // init 浏览 page 0 + 清空回浏览重拉 page 0
        assertEquals(listOf(0, 0), browse.requested)
    }

    @Test
    fun browse_failure_keeps_browsing_mode_then_retry_succeeds() {
        var fail = true
        val model = OnlineViewModel(
            searchPage = { _, _ -> emptyList() },
            browsePage = { _ ->
                if (fail) throw IllegalStateException("音乐服务器连接失败") else listOf(track("1", "库一"))
            },
            playSource = { _, _ -> },
            isConfigured = true,
        )

        awaitFlag { !model.state.value.searching }
        // 失败态:browsing 保持 true(UI 据此显示 [重试]);游标未推进
        assertTrue(model.state.value.browsing)
        assertEquals("音乐服务器暂不可用,请稍后再试", model.state.value.errorMessage)

        fail = false
        model.browse() // [重试] → 重拉 page 0
        awaitFlag { !model.state.value.searching }
        assertEquals(listOf(track("1", "库一")), model.state.value.results)
        assertNull(model.state.value.errorMessage)
    }

    @Test
    fun play_at_enqueues_current_browse_list() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"), track("2", "库二"), track("3", "库三"))
        val played = mutableListOf<Pair<List<SourceTrack>, Int>>()
        val model = modelOf(FakeSearch(), browse) { tracks, index -> played += tracks to index }

        awaitFlag { !model.state.value.searching }
        model.playAt(1)

        assertEquals(1, played.size)
        assertEquals(3, played[0].first.size) // 整页(浏览列表)入队
        assertEquals(1, played[0].second)
    }

    // ---------- 下载(2026-12-30 F1,ticker 真时钟轮询) ----------

    private fun downloadedModel(): Pair<OnlineViewModel, FakeDownloads> {
        val browse = FakeBrowse()
        browse.pages += listOf(track("42", "歌一"))
        val downloads = FakeDownloads()
        val model = modelOf(FakeSearch(), browse, downloads = downloads)
        awaitFlag { model.state.value.results.isNotEmpty() } // init 浏览落定,行就位
        return model to downloads
    }

    @Test
    fun download_at_runs_lifecycle_to_downloaded_with_single_toast() {
        val (model, downloads) = downloadedModel()

        model.downloadAt(0)
        awaitFlag { "42" in model.state.value.downloadItems.keys } // 行尾亮百分比
        assertEquals(listOf("42"), downloads.started.map { it.trackId })

        // 进度合流:引擎快照 50% → state 50%
        downloads.snapshotNow["42"] = DownloadState(Phase.DOWNLOADING, 512, 1024)
        awaitFlag { model.state.value.downloadItems["42"]?.percent == 50 }

        // 完成:出「✓ 已下载」+ toast,行尾退出百分比态;引擎侧同步除名(恰报一次)
        downloads.snapshotNow["42"] = DownloadState(Phase.COMPLETED, 1024, 1024)
        awaitFlag { "42" in model.state.value.downloadedKeys && model.state.value.toast == "下载完成:歌一" }
        downloads.snapshotNow.remove("42")
        awaitFlag { model.state.value.downloadItems.isEmpty() }

        // 防重复:已下载行再点下载 → 引擎不再被调
        model.downloadAt(0)
        Thread.sleep(100)
        assertEquals(1, downloads.started.size)
    }

    @Test
    fun download_at_unknown_total_shows_indeterminate_percent() {
        val (model, downloads) = downloadedModel()

        model.downloadAt(0)
        awaitFlag { "42" in model.state.value.downloadItems.keys }
        downloads.snapshotNow["42"] = DownloadState(Phase.DOWNLOADING, 100, 0) // 总量未知(分块响应)

        awaitFlag { model.state.value.downloadItems["42"]?.percent == -1 }
        downloads.snapshotNow.remove("42")
    }

    @Test
    fun download_at_failure_shows_toast_and_recedes() {
        val (model, downloads) = downloadedModel()
        downloads.downloadResult = TrackDownloader.Result.FAILED

        model.downloadAt(0)

        awaitFlag { model.state.value.toast == "下载失败:歌一" }
        assertTrue("42" !in model.state.value.downloadItems.keys) // 不亮百分比,ticker 不启
    }

    @Test
    fun cancel_download_at_invokes_engine_and_silently_recedes() {
        val (model, downloads) = downloadedModel()

        model.downloadAt(0)
        awaitFlag { "42" in model.state.value.downloadItems.keys }
        downloads.snapshotNow["42"] = DownloadState(Phase.DOWNLOADING, 0, 1024)
        model.cancelDownloadAt(0)

        awaitFlag { "42" in downloads.cancelled } // 引擎意图标志已置
        downloads.snapshotNow.remove("42") // 引擎收敛:取消 = 状态除名(静默)
        awaitFlag { model.state.value.downloadItems.isEmpty() }
        assertNull(model.state.value.toast) // 取消无 toast(用户主动操作,非失败)
    }

    @Test
    fun delete_downloaded_row_success_removes_key_with_toast() {
        // 登记键在建 VM 前播种:init 装载(读 keys())必见,免装载/播种竞态
        val model = seededDownloadedModel()

        model.deleteDownloadedRow(0)

        awaitFlag { "42" !in model.state.value.downloadedKeys }
        assertEquals("已删除下载文件", model.state.value.toast)
    }

    @Test
    fun delete_downloaded_row_failure_keeps_key_with_honest_toast() {
        val downloads = FakeDownloads().apply { deleteResult = false }
        val model = seededDownloadedModel(downloads)

        model.deleteDownloadedRow(0)

        awaitFlag { model.state.value.toast == "删除失败,请到系统文件管理器处理" }
        assertTrue("42" in model.state.value.downloadedKeys) // 登记保留:诚实失败优于静默丢状态
    }

    /** 已下载播种版 VM:键在构造前入 fake,init 装载确定读到。 */
    private fun seededDownloadedModel(downloads: FakeDownloads = FakeDownloads()): OnlineViewModel {
        downloads.downloadedKeysNow.add("42")
        val browse = FakeBrowse()
        browse.pages += listOf(track("42", "歌一"))
        val model = modelOf(FakeSearch(), browse, downloads = downloads)
        awaitFlag { "42" in model.state.value.downloadedKeys } // init 装载落定
        return model
    }
}
