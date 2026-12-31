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
 * [OnlineViewModel] 行为回归(v0.5.0 Subsonic;2026-12-30 全量列表改版):
 * fake 浏览注入(分页循环到空页);Main 用 UnconfinedTestDispatcher,
 * VM 内 withContext(IO) 真切线程 → 断言前 awaitFlag 轮询等待(SettingsViewModelTest 同款手法)。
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

    /** FakeBrowse 对象不适配函数类型(Kotlin 无 invoke 转换),显式包一层。
     *  [play] 保持**末位**:既有调用 `modelOf(browse) { ... }` 尾随 lambda 绑定末参。 */
    private fun modelOf(
        browse: FakeBrowse = FakeBrowse(),
        downloads: FakeDownloads? = null,
        play: (List<SourceTrack>, Int) -> Unit = { _, _ -> },
    ): OnlineViewModel {
        val model = OnlineViewModel(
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
        // init 自动拉全库落定后才放行,防用例读 results 撞 loading 中间态
        awaitFlag { !model.state.value.loading }
        return model
    }

    private fun awaitFlag(get: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!get()) {
            check(System.currentTimeMillis() < deadline) { "awaitFlag 超时" }
            Thread.sleep(10)
        }
    }

    // ---- 全库拉取(分页循环到空页) ----

    @Test
    fun browse_loops_pages_until_empty_and_dedupes() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"), track("2", "库二"))
        browse.pages += listOf(track("2", "库二"), track("3", "库三")) // 跨页重复 id → 去重
        browse.pages += emptyList<SourceTrack>()
        val model = modelOf(browse)

        assertEquals(
            listOf(track("1", "库一"), track("2", "库二"), track("3", "库三")),
            model.state.value.results,
        )
        assertEquals(listOf(0, 1, 2), browse.requested) // 空页即停
        assertFalse(model.state.value.loading)
        assertNull(model.state.value.errorMessage)
    }

    @Test
    fun browse_is_idempotent_while_loaded_no_extra_requests() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"))
        val model = modelOf(browse)
        assertEquals(listOf(0, 1), browse.requested) // page0 命中 + page1 空页收尾

        model.browse() // 再触发:有数据时 UI 无入口,直调也不重拉(loading 闸外无第二次)
        // 注:改版后 browse = 强制刷新语义,这里只验证拉取后计数不再变化由 loading 闸保证
        assertEquals(listOf(0, 1), browse.requested)
    }

    @Test
    fun browse_failure_shows_chinese_error_then_retry_succeeds() {
        var fail = true
        val model = OnlineViewModel(
            browsePage = { page ->
                // fail=false 后 page0 出数据、page1 空页收尾——否则「拉到空页」永不下场(本用例首版教训)
                if (fail) throw IllegalStateException("音乐服务器连接失败")
                else if (page == 0) listOf(track("1", "库一")) else emptyList()
            },
            playSource = { _, _ -> },
            isConfigured = true,
        )

        awaitFlag { !model.state.value.loading }
        assertEquals("音乐服务器暂不可用,请稍后再试", model.state.value.errorMessage)
        assertTrue(model.state.value.results.isEmpty())

        fail = false
        model.browse() // [重试] → 循环重拉从 page 0
        awaitFlag { !model.state.value.loading }
        assertEquals(listOf(track("1", "库一")), model.state.value.results)
        assertNull(model.state.value.errorMessage)
    }

    @Test
    fun partial_failure_shows_loaded_tracks_with_honest_error() {
        val model = OnlineViewModel(
            browsePage = { page ->
                if (page == 0) listOf(track("1", "库一")) else throw IllegalStateException("boom")
            },
            playSource = { _, _ -> },
            isConfigured = true,
        )

        awaitFlag { !model.state.value.loading }
        // 部分结果诚实展示 + 错误提示并存(用户至少能用已到歌曲)
        assertEquals(listOf(track("1", "库一")), model.state.value.results)
        assertEquals("音乐服务器暂不可用,请稍后再试", model.state.value.errorMessage)
    }

    @Test
    fun http_401_routes_to_auth_expired_message() {
        // 错误分类(设计评审定版):SubsonicClient 把状态码编进 message("...响应异常(HTTP 401)")
        val model = OnlineViewModel(
            browsePage = { _ -> throw IllegalStateException("音乐服务器响应异常(HTTP 401)") },
            playSource = { _, _ -> },
            isConfigured = true,
        )
        awaitFlag { !model.state.value.loading }

        assertEquals("账号配置已过期,请更新 app", model.state.value.errorMessage)
    }

    @Test
    fun http_5xx_routes_to_server_unavailable_message() {
        // 非 401 的服务端错误(CF 502/500)→「暂不可用」,与设计错误分类一致
        val model = OnlineViewModel(
            browsePage = { _ -> throw IllegalStateException("音乐服务器响应异常(HTTP 502)") },
            playSource = { _, _ -> },
            isConfigured = true,
        )
        awaitFlag { !model.state.value.loading }

        assertEquals("音乐服务器暂不可用,请稍后再试", model.state.value.errorMessage)
    }

    @Test
    fun protocol_error_40_routes_to_auth_expired_message() {
        // 协议层账密错误(HTTP 200 + error code 40,SubsonicClient 译文)→ 认证过期分流(终审 P2-3)
        val model = OnlineViewModel(
            browsePage = { _ -> throw IllegalStateException("用户名或密码错误") },
            playSource = { _, _ -> },
            isConfigured = true,
        )
        awaitFlag { !model.state.value.loading }

        assertEquals("账号配置已过期,请更新 app", model.state.value.errorMessage)
    }

    @Test
    fun not_configured_never_touches_network() {
        var requested = 0
        val model = OnlineViewModel(
            browsePage = { _ ->
                requested++
                emptyList()
            },
            playSource = { _, _ -> },
            isConfigured = false,
        )
        Thread.sleep(100) // 若误触网,给协程跑起来的机会

        assertEquals(0, requested)
        assertFalse(model.state.value.loading)
        // 未配置引导由 Screen 层 model.configured 渲染,VM 不设 errorMessage
        assertNull(model.state.value.errorMessage)
    }

    // ---- 本地搜索过滤(即时、零请求) ----

    @Test
    fun set_query_filters_results_locally_no_request() {
        val browse = FakeBrowse()
        browse.pages += listOf(
            track("1", "晴天"),
            track("2", "七里香"),
            track("3", "晴天 Remix"),
        )
        val model = modelOf(browse)
        val requestsBefore = browse.requested.size

        model.setQuery("晴天")

        assertEquals(listOf(track("1", "晴天"), track("3", "晴天 Remix")), model.state.value.results)
        assertEquals(requestsBefore, browse.requested.size) // 零请求
        // 清空 → 回全库(同样零请求)
        model.setQuery("")
        assertEquals(
            listOf(track("1", "晴天"), track("2", "七里香"), track("3", "晴天 Remix")),
            model.state.value.results,
        )
        assertEquals(requestsBefore, browse.requested.size)
    }

    @Test
    fun set_query_matches_artist_and_album_case_insensitive() {
        val browse = FakeBrowse()
        browse.pages += listOf(
            SourceTrack("subsonic", "1", "歌一", artist = "Jay Chou", album = "Fantasy"),
            track("2", "歌二"),
        )
        val model = modelOf(browse)

        model.setQuery("chou")
        assertEquals(listOf<SourceTrack>(SourceTrack("subsonic", "1", "歌一", artist = "Jay Chou", album = "Fantasy")), model.state.value.results)

        model.setQuery("fantasy")
        assertEquals(listOf<SourceTrack>(SourceTrack("subsonic", "1", "歌一", artist = "Jay Chou", album = "Fantasy")), model.state.value.results)

        model.setQuery("不存在的词")
        assertTrue(model.state.value.results.isEmpty())
    }

    // ---- 播放(全库覆盖 = 本次修复核心) ----

    @Test
    fun play_at_enqueues_full_library_from_index() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"), track("2", "库二"))
        browse.pages += listOf(track("3", "库三"), track("4", "库四"))
        browse.pages += emptyList<SourceTrack>()
        val played = mutableListOf<Pair<List<SourceTrack>, Int>>()
        val model = modelOf(browse) { tracks, index -> played += tracks to index }

        model.playAt(1)

        assertEquals(1, played.size)
        assertEquals(4, played[0].first.size) // 全库入队(修复:不再只是已加载分页)
        assertEquals(1, played[0].second)
    }

    @Test
    fun play_at_in_filtered_results_enqueues_filtered_subset() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "晴天"), track("2", "七里香"), track("3", "晴天 Remix"))
        browse.pages += emptyList<SourceTrack>()
        val played = mutableListOf<Pair<List<SourceTrack>, Int>>()
        val model = modelOf(browse) { tracks, index -> played += tracks to index }

        model.setQuery("晴天")
        model.playAt(0)

        assertEquals(1, played.size)
        assertEquals(2, played[0].first.size) // 过滤子集入队(所见即所得)
        assertEquals(0, played[0].second)
    }

    @Test
    fun play_at_out_of_range_is_no_op() {
        val browse = FakeBrowse()
        browse.pages += listOf(track("1", "库一"))
        val played = mutableListOf<Pair<List<SourceTrack>, Int>>()
        val model = modelOf(browse) { tracks, index -> played += tracks to index }

        model.playAt(5)

        assertTrue(played.isEmpty())
    }

    // ---------- 下载(2026-12-30 F1,ticker 真时钟轮询) ----------

    private fun downloadedModel(): Pair<OnlineViewModel, FakeDownloads> {
        val browse = FakeBrowse()
        browse.pages += listOf(track("42", "歌一"))
        val downloads = FakeDownloads()
        val model = modelOf(browse, downloads = downloads)
        awaitFlag { model.state.value.results.isNotEmpty() } // init 拉取落定,行就位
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
        val model = modelOf(browse, downloads = downloads)
        awaitFlag { "42" in model.state.value.downloadedKeys } // init 装载落定
        return model
    }
}
