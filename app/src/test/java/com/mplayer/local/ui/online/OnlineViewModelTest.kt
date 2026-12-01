package com.mplayer.local.ui.online

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.download.DownloadState
import com.mplayer.local.data.download.Phase
import com.mplayer.local.data.download.TrackDownloader
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SearchableSource
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceEntry
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.data.source.webdav.WebDavSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.time.Duration.Companion.milliseconds
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [OnlineViewModel] 行为测试(Task 8,Round A 引擎重做):fake 可搜索源 + 真 [WebDavSource]
 * (scripted transport)组成 SourceManager;Main 换 UnconfinedTestDispatcher,VM 内
 * withContext(IO) 的阻塞段用轮询等待(SettingsViewModelTest 同款 awaitFlag 手法,零新增依赖)。
 * 下载条目(App 内引擎):假 snapshot 用可变 backing map 回放 [DownloadState],
 * [refreshProgress] 经 runBlocking 直调(内部切真实 IO),百分比/暂停态/终态消费/键格式均有覆盖。
 * 已下载登记(多态行尾):假 downloadedKeys/restore 注入,覆盖 init 装载、完成并入、✓ 守卫。
 * 暂停/续传/删除:假 pause/download/delete 注入 + 超时注入,覆盖守卫/执行/超时解除。
 */
@RunWith(RobolectricTestRunner::class)
class OnlineViewModelTest {

    /** 可搜索假源:按页回放脚本结果;[error] 非空即失败形态,[calls] 记录 (query, page)。 */
    private class FakeSearchableSource(
        override val id: String,
        override val displayName: String,
    ) : SearchableSource {
        override val canDownload = true
        override var isConfigured = true
        val pages = mutableListOf<List<SourceTrack>>()
        var error: Exception? = null
        val calls = mutableListOf<Pair<String, Int>>()

        override suspend fun search(query: String, page: Int): List<SourceTrack> {
            calls += query to page
            error?.let { throw it }
            return pages.getOrNull(page) ?: emptyList()
        }

        override suspend fun resolvePlayUrl(trackId: String): String = "https://play.example/$trackId"

        override suspend fun resolveDownloadUrl(trackId: String): String? = "https://dl.example/$trackId"

        override suspend fun fetchLyrics(trackId: String): String? = null
    }

    /** 记录请求并按「method+URL 精确相等」脚本回放响应的假 transport(WebDavSource 专用)。 */
    private class FakeTransport : HttpTransport {
        val requests = mutableListOf<HttpTransport.Request>()
        private val scripts = mutableMapOf<Pair<String, String>, Pair<Int, String>>()

        fun script(method: String, url: String, code: Int, body: String) {
            scripts[method to url] = code to body
        }

        override fun execute(request: HttpTransport.Request): HttpTransport.Response {
            requests += request
            val (code, body) = scripts[request.method to request.url]
                ?: error("未配置响应脚本:${request.method} ${request.url}")
            return HttpTransport.Response(code = code, body = body.toByteArray(Charsets.UTF_8))
        }
    }

    /** 下载假动作:记录请求曲目与进度键并回放脚本结果(匹配 VM 的 2 参 suspend lambda 形参)。 */
    private class FakeDownload {
        val requested = mutableListOf<SourceTrack>()
        val requestedKeys = mutableListOf<String?>()
        var result: TrackDownloader.Result = TrackDownloader.Result.STARTED

        suspend operator fun invoke(track: SourceTrack, key: String?): TrackDownloader.Result {
            requested += track
            requestedKeys += key
            return result
        }
    }

    private lateinit var jamendo: FakeSearchableSource
    private lateinit var custom: FakeSearchableSource
    private lateinit var webdav: WebDavSource
    private lateinit var transport: FakeTransport
    private lateinit var manager: SourceManager
    private lateinit var fakeDownload: FakeDownload

    /** Main 测试调度器:超时协程走虚拟时间,测试用 [testDispatcher.scheduler] 推进。 */
    private val testDispatcher = UnconfinedTestDispatcher()

    /** 下载器假快照的 backing map:VM 的 snapshot() 每次读取其当前内容拷贝(测试直接改写)。 */
    private val fakeSnapshot = LinkedHashMap<String, DownloadState>()

    /** 已下载登记假数据:VM 的 downloadedKeys() 每次读取其拷贝。 */
    private val fakeDownloadedKeys = mutableSetOf<String>()

    /** 断点恢复注入点被调次数(断言 init 先恢复断点、再读登记表)。 */
    private var restoreCalls = 0

    /** 暂停注入点被调记录(断言守卫:仅下载中行触发,暂停/未知键 no-op)。 */
    private val pauseCalls = mutableListOf<String>()

    /** 删除注入点被调记录。 */
    private val deleteCalls = mutableListOf<String>()

    /** 删除注入点回放结果(默认成功)。 */
    private var deleteResult = true

    /** 播放入口捕获:played = (入队曲目列表, 起播下标)。 */
    private var played: Pair<List<SourceTrack>, Int>? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        // 清空避免测试间串扰
        context.getSharedPreferences("source_config", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        val store = SourceConfigStore(context)
        store.webDavUrl = BASE_URL

        jamendo = FakeSearchableSource("jamendo", "Jamendo")
        custom = FakeSearchableSource("custom", "自定义").apply { isConfigured = false }
        transport = FakeTransport()
        webdav = WebDavSource(store, transport)
        manager = SourceManager(listOf(jamendo, webdav, custom))
        fakeDownload = FakeDownload()
        fakeSnapshot.clear()
        fakeDownloadedKeys.clear()
        restoreCalls = 0
        pauseCalls.clear()
        deleteCalls.clear()
        deleteResult = true
        played = null
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newModel(confirmTimeoutMs: Long = 3_000L): OnlineViewModel = OnlineViewModel(
        manager = manager,
        playSource = { tracks, index -> played = tracks to index },
        download = { track, key -> fakeDownload(track, key) },
        snapshot = { fakeSnapshot.toMap() },
        downloadedKeys = { fakeDownloadedKeys.toSet() },
        restoreInterrupted = { restoreCalls++ },
        pauseDownload = { key -> pauseCalls += key },
        deleteDownloaded = { key ->
            deleteCalls += key
            deleteResult
        },
        confirmTimeoutMs = confirmTimeoutMs,
    )

    /** 轮询等待条件成立(withContext(IO) 为真实线程;超时返回最后一次状态)。 */
    private fun awaitState(
        model: OnlineViewModel,
        predicate: (OnlineUiState) -> Boolean,
    ): OnlineUiState {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            val s = model.state.value
            if (predicate(s)) return s
            Thread.sleep(10)
        }
        return model.state.value
    }

    // ---------- 初始态与源选择 ----------

    @Test
    fun initial_state_selects_first_source_in_search_mode() {
        val model = newModel()

        val s = model.state.value
        assertEquals(listOf("jamendo", "webdav", "custom"), s.sourceIds)
        assertEquals(listOf("Jamendo", "WebDAV", "自定义"), s.sourceNames)
        assertEquals("jamendo", s.selectedSourceId)
        assertTrue(model.configured)
        assertNull(s.browsePath) // 搜索模式
        assertTrue(s.results.isEmpty())
        assertTrue(s.entries.isEmpty())
    }

    @Test
    fun select_unconfigured_source_reports_not_configured() {
        val model = newModel()

        model.selectSource("custom")
        assertFalse(model.configured)

        model.selectSource("jamendo")
        assertTrue(model.configured)
    }

    @Test
    fun configured_is_live_after_settings_save_without_select_source() {
        val model = newModel()
        model.selectSource("custom")
        assertFalse(model.configured)

        // 模拟设置页保存 client_id 后返回在线 Tab:不经 selectSource,configured 应实时生效
        custom.isConfigured = true

        assertTrue(model.configured)
    }

    @Test
    fun select_source_switches_mode_and_clears_state() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        model.setQuery("你好")
        model.search()
        awaitState(model) { it.results.isNotEmpty() }
        assertEquals(1, model.state.value.results.size)

        // 切到另一可搜索源:结果/错误清空,仍在搜索模式(browsePath=null)
        model.selectSource("custom")
        val s = model.state.value
        assertTrue(s.results.isEmpty())
        assertNull(s.browsePath)
        assertNull(s.errorMessage)
        assertFalse(s.searching)

        // 切到浏览源:进入浏览模式,根目录 = ""
        transport.script("PROPFIND", "$BASE_URL/", 207, ROOT_MULTISTATUS)
        model.selectSource("webdav")
        val b = awaitState(model) { it.entries.isNotEmpty() }
        assertEquals("", b.browsePath)
        assertTrue(b.results.isEmpty())
        assertTrue(model.configured)
    }

    // ---------- 搜索 ----------

    @Test
    fun search_success_fills_results_and_enables_load_more() {
        jamendo.pages += listOf(
            SourceTrack("jamendo", "1", "曲一", "歌手一"),
            SourceTrack("jamendo", "2", "曲二", "歌手二"),
        )
        val model = newModel()
        model.setQuery("你好")
        model.search()

        val s = awaitState(model) { it.results.isNotEmpty() }
        assertEquals(listOf("曲一", "曲二"), s.results.map { it.title })
        assertFalse(s.searching)
        assertTrue(s.canLoadMore)
        assertEquals(listOf("你好" to 0), jamendo.calls)
    }

    @Test
    fun search_source_exception_message_passthrough() {
        jamendo.error = SourceException("连接失败(HTTP 500)")
        val model = newModel()
        model.setQuery("x")
        model.search()

        val s = awaitState(model) { it.errorMessage != null }
        assertEquals("连接失败(HTTP 500)", s.errorMessage)
        assertFalse(s.searching)
        assertTrue(s.results.isEmpty())
    }

    @Test
    fun search_unexpected_failure_shows_generic_chinese_error() {
        jamendo.error = java.io.IOException("offline")
        val model = newModel()
        model.setQuery("x")
        model.search()

        val s = awaitState(model) { it.errorMessage != null }
        assertEquals("搜索失败,请检查网络", s.errorMessage)
    }

    @Test
    fun search_unconfigured_source_shows_hint_without_network() {
        val model = newModel()
        model.selectSource("custom")
        model.setQuery("x")
        model.search()

        assertEquals("未配置音源,请先到设置填写", model.state.value.errorMessage)
        assertTrue(custom.calls.isEmpty()) // 全程未触网
    }

    @Test
    fun load_more_appends_next_page_and_stops_when_exhausted() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        jamendo.pages += listOf(SourceTrack("jamendo", "2", "曲二"))
        val model = newModel()
        model.setQuery("x")
        model.search()
        awaitState(model) { it.results.size == 1 }

        // 第 2 页追加
        model.loadMore()
        val s = awaitState(model) { it.results.size == 2 }
        assertEquals(listOf("曲一", "曲二"), s.results.map { it.title })
        assertTrue(s.canLoadMore)
        assertEquals(listOf("x" to 0, "x" to 1), jamendo.calls)

        // 第 3 页为空:不再追加,加载更多熄灭
        model.loadMore()
        val s2 = awaitState(model) { !it.canLoadMore && !it.searching }
        assertEquals(2, s2.results.size)
        assertEquals(listOf("x" to 0, "x" to 1, "x" to 2), jamendo.calls)
    }

    // ---------- 播放 ----------

    @Test
    fun play_at_plays_full_results_from_index() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"), SourceTrack("jamendo", "2", "曲二"))
        val model = newModel()
        model.setQuery("x")
        model.search()
        awaitState(model) { it.results.size == 2 }

        model.playAt(1)

        val (tracks, index) = played!!
        assertEquals(2, tracks.size)
        assertEquals(1, index)
    }

    @Test
    fun play_at_out_of_range_is_noop() {
        val model = newModel()

        model.playAt(0)

        assertNull(played)
    }

    // ---------- WebDAV 浏览 ----------

    @Test
    fun select_webdav_enters_browse_mode_and_lists_root() {
        transport.script("PROPFIND", "$BASE_URL/", 207, ROOT_MULTISTATUS)
        val model = newModel()

        model.selectSource("webdav")

        val s = awaitState(model) { it.entries.isNotEmpty() }
        assertEquals("", s.browsePath) // 根目录
        assertEquals(
            listOf(
                SourceEntry(name = "音乐", isDirectory = true, path = "/音乐/"),
                SourceEntry(name = "晴天.mp3", isDirectory = false, path = "/晴天.mp3"),
            ),
            s.entries,
        )
        assertTrue(model.configured)
    }

    @Test
    fun open_entry_directory_descends_and_browse_up_pops() {
        transport.script("PROPFIND", "$BASE_URL/", 207, ROOT_MULTISTATUS)
        transport.script("PROPFIND", "$BASE_URL/%E9%9F%B3%E4%B9%90/", 207, SUBDIR_MULTISTATUS)
        val model = newModel()
        model.selectSource("webdav")
        awaitState(model) { it.entries.size == 2 }

        // 目录下钻:path = entry.path,自动 browse
        model.openEntry(SourceEntry(name = "音乐", isDirectory = true, path = "/音乐/"))
        val sub = awaitState(model) { it.browsePath == "/音乐/" && it.entries.size == 1 }
        assertEquals(
            SourceEntry(name = "晴天.mp3", isDirectory = false, path = "/音乐/晴天.mp3"),
            sub.entries.single(),
        )

        // 弹栈回根:重新列出根目录
        model.browseUp()
        val root = awaitState(model) { it.browsePath == "" && it.entries.size == 2 }
        assertEquals("", root.browsePath)

        // 根再退:浏览初始态(条目清空,不再发请求)
        val requestsBefore = transport.requests.size
        model.browseUp()
        val s = awaitState(model) { it.entries.isEmpty() }
        assertEquals("", s.browsePath)
        assertEquals(requestsBefore, transport.requests.size)
    }

    @Test
    fun open_entry_file_plays_single_track_with_built_url() {
        transport.script("PROPFIND", "$BASE_URL/", 207, ROOT_MULTISTATUS)
        val model = newModel()
        model.selectSource("webdav")
        awaitState(model) { it.entries.isNotEmpty() }

        // 只播点击的那一个文件(单曲入队替换,M3 v1 简化)
        model.openEntry(SourceEntry(name = "晴天.mp3", isDirectory = false, path = "/晴天.mp3"))

        val (tracks, index) = played!!
        assertEquals(1, tracks.size)
        assertEquals(0, index)
        assertEquals(
            SourceTrack(
                sourceId = "webdav",
                trackId = "$BASE_URL/%E6%99%B4%E5%A4%A9.mp3",
                title = "晴天.mp3",
            ),
            tracks.single(),
        )
    }

    // ---------- 下载 ----------

    @Test
    fun download_at_started_shows_toast_then_consumes() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        fakeDownload.result = TrackDownloader.Result.STARTED
        val model = newModel()
        model.setQuery("x")
        model.search()
        awaitState(model) { it.results.isNotEmpty() }

        model.downloadAt(0)

        val s = awaitState(model) { it.toast != null }
        assertEquals("下载已开始", s.toast)
        assertEquals(listOf(SourceTrack("jamendo", "1", "曲一")), fakeDownload.requested)

        // UI 展示后消费置空
        model.consumeToast()
        assertNull(model.state.value.toast)
    }

    @Test
    fun download_at_not_allowed_and_failed_show_respective_toasts() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        model.setQuery("x")
        model.search()
        awaitState(model) { it.results.isNotEmpty() }

        fakeDownload.result = TrackDownloader.Result.NOT_ALLOWED
        model.downloadAt(0)
        assertEquals("该曲目不支持下载", awaitState(model) { it.toast != null }.toast)

        model.consumeToast()
        fakeDownload.result = TrackDownloader.Result.FAILED
        model.downloadAt(0)
        assertEquals("下载失败", awaitState(model) { it.toast != null }.toast)
    }

    @Test
    fun download_at_browse_file_downloads_built_url() {
        transport.script("PROPFIND", "$BASE_URL/", 207, ROOT_MULTISTATUS)
        val model = newModel()
        model.selectSource("webdav")
        val entries = awaitState(model) { it.entries.isNotEmpty() }.entries
        val fileIndex = entries.indexOfFirst { !it.isDirectory }
        assertTrue(fileIndex >= 0)

        model.downloadAt(fileIndex)

        awaitState(model) { it.toast != null }
        assertEquals(
            listOf("$BASE_URL/%E6%99%B4%E5%A4%A9.mp3"),
            fakeDownload.requested.map { it.trackId },
        )
    }

    // ---------- 下载条目(App 内引擎:百分比 + 暂停态) ----------

    /** 公共前置:搜索结果 1 首 + 发起下载 + 等 STARTED 登记 key → 0%(经真实 IO 协程,轮询等待)。 */
    private fun startDownloadOfFirstResult(model: OnlineViewModel): OnlineUiState {
        model.setQuery("x")
        model.search()
        awaitState(model) { it.results.isNotEmpty() }
        model.downloadAt(0)
        val s = awaitState(model) { it.downloadItems.isNotEmpty() }
        // 模拟 UI 的 2 秒自动消费,清掉 STARTED toast,避免干扰终态信号断言
        model.consumeToast()
        return s
    }

    @Test
    fun download_key_is_source_and_track_id_in_search_mode() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()

        startDownloadOfFirstResult(model)

        // 进度键 = sourceId:trackId(VM 登记的键与传给下载器的一致)
        assertEquals(listOf("jamendo:1"), model.state.value.downloadItems.keys.toList())
        assertEquals(listOf("jamendo:1"), fakeDownload.requestedKeys)
    }

    @Test
    fun download_key_is_entry_path_in_browse_mode() {
        transport.script("PROPFIND", "$BASE_URL/", 207, ROOT_MULTISTATUS)
        val model = newModel()
        model.selectSource("webdav")
        val entries = awaitState(model) { it.entries.isNotEmpty() }.entries
        val fileIndex = entries.indexOfFirst { !it.isDirectory }
        assertTrue(fileIndex >= 0)

        model.downloadAt(fileIndex)
        awaitState(model) { it.downloadItems.isNotEmpty() }

        // 浏览模式键 = entry.path(WebDAV 同源内唯一对应一个文件)
        assertEquals(entries[fileIndex].path, model.state.value.downloadItems.keys.single())
        assertEquals(entries[fileIndex].path, fakeDownload.requestedKeys.single())
    }

    @Test
    fun download_at_with_in_flight_key_does_not_enqueue_again() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)
        assertEquals(1, fakeDownload.requested.size)

        model.downloadAt(0) // 同键在途:去重守卫,no-op 不二次入队

        assertEquals(1, fakeDownload.requested.size)
    }

    @Test
    fun refresh_progress_merges_running_percent_without_toast() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        fakeSnapshot["jamendo:1"] = DownloadState(Phase.DOWNLOADING, 340L, 1_000L)
        runBlocking { model.refreshProgress() }

        assertEquals(DownloadUi(34, paused = false), model.state.value.downloadItems["jamendo:1"])
        assertNull(model.state.value.toast)
    }

    @Test
    fun refresh_progress_unknown_total_reports_zero_percent() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        // 总量未知(bytesTotal <= 0):守卫报 0%,除零不可能发生
        fakeSnapshot["jamendo:1"] = DownloadState(Phase.DOWNLOADING, 100L, 0L)
        runBlocking { model.refreshProgress() }

        assertEquals(DownloadUi(0, paused = false), model.state.value.downloadItems["jamendo:1"])
    }

    @Test
    fun refresh_progress_merges_paused_state_with_frozen_percent() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        fakeSnapshot["jamendo:1"] = DownloadState(Phase.PAUSED, 500L, 1_000L)
        runBlocking { model.refreshProgress() }

        // 暂停态:百分比冻结 + paused = true(行尾 ▶,点按续传)
        assertEquals(DownloadUi(50, paused = true), model.state.value.downloadItems["jamendo:1"])
        assertNull(model.state.value.toast)
    }

    @Test
    fun refresh_progress_completed_consumes_key_toasts_done_and_marks_downloaded() {
        fakeDownloadedKeys += "已有曲"
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        // 装载屏障:等 init 写入完成,防其陈旧 update 覆盖后续合并结果
        awaitState(model) { it.downloadedKeys == setOf("已有曲") }
        startDownloadOfFirstResult(model)

        fakeSnapshot["jamendo:1"] = DownloadState(Phase.COMPLETED, 1_000L, 1_000L)
        runBlocking { model.refreshProgress() }

        // 完成:条目移除(UI 恢复 ⬇/✓)+「下载完成」+ ✓ 并入已下载集合
        // (登记表已由下载器在完成时同步记录)
        assertTrue(model.state.value.downloadItems.isEmpty())
        assertEquals(setOf("已有曲", "jamendo:1"), model.state.value.downloadedKeys)
        assertEquals("下载完成", model.state.value.toast)
    }

    @Test
    fun refresh_progress_failed_consumes_key_and_toasts_failed() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        fakeSnapshot["jamendo:1"] = DownloadState(Phase.FAILED, 100L, 1_000L)
        runBlocking { model.refreshProgress() }

        // 失败:条目移除(UI 恢复 ⬇)+「下载失败」;断点保留 → ⬇ 再点即断点续传(下载器行为)
        assertTrue(model.state.value.downloadItems.isEmpty())
        assertEquals("下载失败", model.state.value.toast)
    }

    @Test
    fun refresh_progress_empty_snapshot_keeps_running_entries() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        // 空快照(时序窗口):保留现值,不误清、不 toast
        runBlocking { model.refreshProgress() }

        assertEquals(DownloadUi(0, paused = false), model.state.value.downloadItems["jamendo:1"])
        assertNull(model.state.value.toast)
    }

    @Test
    fun refresh_progress_seeds_snapshot_only_keys_like_restored_paused_downloads() {
        // 形态 = 进程死亡重启:restoreInterrupted 把中断下载恢复成 PAUSED 进了快照,但
        // downloadItems 只会经 downloadAt/STARTED 或合并增长,从未装下这些键 —— 不播种的话
        // 行尾永远 ⬇,违背「暂停行显示 ▶ + 冻结百分比」的呈现契约(引擎真相无从上 UI)
        fakeSnapshot["restored:1"] = DownloadState(Phase.PAUSED, 250L, 1_000L)
        fakeSnapshot["restored:2"] = DownloadState(Phase.DOWNLOADING, 100L, 1_000L)
        // 终态独有键:一次性消费只对表内条目生效,不播种、不 toast、不并入已下载
        fakeSnapshot["restored:3"] = DownloadState(Phase.FAILED, 0L, 0L)
        val model = newModel()
        awaitState(model) { restoreCalls == 1 } // init 装载屏障:断点恢复已在 IO 跑过

        runBlocking { model.refreshProgress() }

        // 播种:PAUSED → ▶ + 冻结百分比;DOWNLOADING → 未暂停 + 百分比(对齐 downloadAt 的 0% 起步语义)
        assertEquals(DownloadUi(25, paused = true), model.state.value.downloadItems["restored:1"])
        assertEquals(DownloadUi(10, paused = false), model.state.value.downloadItems["restored:2"])
        // 终态独有键:不播种(表里根本没有这个键的条目)
        assertNull(model.state.value.downloadItems["restored:3"])
        assertNull(model.state.value.toast)
        assertTrue(model.state.value.downloadedKeys.isEmpty())
    }

    // ---------- 暂停 / 续传 ----------

    @Test
    fun pause_tap_on_active_download_invokes_pause_once() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        model.pauseTap("jamendo:1")

        // 直按即暂停:只提交意图,行尾翻转由轮询合并完成(VM 不直写状态)
        assertEquals(listOf("jamendo:1"), pauseCalls)
        assertEquals(DownloadUi(0, paused = false), model.state.value.downloadItems["jamendo:1"])

        fakeSnapshot["jamendo:1"] = DownloadState(Phase.PAUSED, 0L, 1_000L)
        runBlocking { model.refreshProgress() }
        assertEquals(DownloadUi(0, paused = true), model.state.value.downloadItems["jamendo:1"])
    }

    @Test
    fun pause_tap_guards_paused_and_unknown_keys() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        model.pauseTap("别的键") // 不在下载条目中 → no-op
        assertTrue(pauseCalls.isEmpty())

        fakeSnapshot["jamendo:1"] = DownloadState(Phase.PAUSED, 0L, 1_000L)
        runBlocking { model.refreshProgress() }
        model.pauseTap("jamendo:1") // 已暂停(行尾是 ▶)→ 暂停语义 no-op
        assertTrue(pauseCalls.isEmpty())
    }

    @Test
    fun resume_tap_on_paused_row_invokes_download_with_same_key() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)
        fakeSnapshot["jamendo:1"] = DownloadState(Phase.PAUSED, 500L, 1_000L)
        runBlocking { model.refreshProgress() }

        model.resumeTap(0) // 曲目解析同 downloadAt:搜索结果第 0 项

        // 断点续传 = 同键再次 download(下载器从断点续传,VM 无需区分);共 2 次请求:初次 + 恢复
        val s = awaitState(model) { it.toast != null }
        assertEquals("下载已开始", s.toast)
        assertEquals(2, fakeDownload.requestedKeys.size)
        assertEquals("jamendo:1", fakeDownload.requestedKeys.last())
    }

    @Test
    fun resume_tap_browse_mode_resolves_entry_and_key() {
        transport.script("PROPFIND", "$BASE_URL/", 207, ROOT_MULTISTATUS)
        val model = newModel()
        model.selectSource("webdav")
        val entries = awaitState(model) { it.entries.isNotEmpty() }.entries
        val fileIndex = entries.indexOfFirst { !it.isDirectory }
        assertTrue(fileIndex >= 0)
        model.downloadAt(fileIndex)
        awaitState(model) { it.downloadItems.isNotEmpty() }
        fakeSnapshot[entries[fileIndex].path] = DownloadState(Phase.PAUSED, 10L, 100L)
        runBlocking { model.refreshProgress() }

        model.resumeTap(fileIndex)

        // 共 2 次请求(初次下载 + 恢复),键一致 = 同键断点续传
        // (直接等第二次请求落地;此前的 STARTED toast 未消费,不能作 await 信号)
        awaitState(model) { fakeDownload.requestedKeys.size == 2 }
        assertEquals(entries[fileIndex].path, fakeDownload.requestedKeys.last())
    }

    @Test
    fun resume_tap_guards_not_paused_rows() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)

        model.resumeTap(0) // 行在下载中(未暂停)→ 守卫 no-op
        assertEquals(1, fakeDownload.requested.size) // 仅初次 downloadAt 那次

        fakeSnapshot.clear() // 快照丢键(时序窗口):行仍在条目表,但快照无暂停态
        fakeSnapshot["jamendo:1"] = DownloadState(Phase.DOWNLOADING, 100L, 1_000L)
        runBlocking { model.refreshProgress() }
        model.resumeTap(0)
        assertEquals(1, fakeDownload.requested.size)
    }

    @Test
    fun resume_tap_not_allowed_and_failed_show_respective_toasts() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model)
        fakeSnapshot["jamendo:1"] = DownloadState(Phase.PAUSED, 500L, 1_000L)
        runBlocking { model.refreshProgress() }

        fakeDownload.result = TrackDownloader.Result.NOT_ALLOWED
        model.resumeTap(0)
        assertEquals("该曲目不支持下载", awaitState(model) { it.toast != null }.toast)

        model.consumeToast()
        fakeDownload.result = TrackDownloader.Result.FAILED
        model.resumeTap(0)
        assertEquals("下载失败", awaitState(model) { it.toast != null }.toast)
    }

    // ---------- 已下载登记(多态行尾 + 防重复下载) ----------

    @Test
    fun init_restores_interrupted_then_loads_downloaded_keys() {
        fakeDownloadedKeys += "已有曲"
        val model = newModel()

        // init 在 IO 先恢复断点、再读登记表(顺序由 init 块保证),经轮询等待装载完成
        val s = awaitState(model) { it.downloadedKeys.isNotEmpty() }

        assertEquals(setOf("已有曲"), s.downloadedKeys)
        assertEquals(1, restoreCalls)
    }

    @Test
    fun downloaded_key_blocks_download_at_entirely() {
        fakeDownloadedKeys += "jamendo:1"
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        awaitState(model) { it.downloadedKeys.isNotEmpty() } // 装载屏障
        model.setQuery("x")
        model.search()
        awaitState(model) { it.results.isNotEmpty() }

        model.downloadAt(0) // ✓ 已下载:守卫直接 no-op(✓ 不可点之外的双保险)

        assertEquals(0, fakeDownload.requested.size)
        assertTrue(model.state.value.downloadItems.isEmpty())
    }

    // ---------- 删除(双击确认,直到后续版本改长按) ----------

    @Test
    fun delete_tap_first_arms_without_invoking_delete() {
        fakeDownloadedKeys += "jamendo:1"
        val model = newModel()
        awaitState(model) { it.downloadedKeys.isNotEmpty() } // 装载屏障

        model.downloadedTap("jamendo:1")

        val s = model.state.value
        assertEquals(ArmedConfirm("jamendo:1"), s.armedConfirm)
        assertEquals("再点一次删除文件", s.toast)
        assertTrue(deleteCalls.isEmpty())
    }

    @Test
    fun delete_tap_second_true_path_removes_checkmark_and_toasts_deleted() {
        fakeDownloadedKeys += "jamendo:1"
        val model = newModel()
        awaitState(model) { it.downloadedKeys.isNotEmpty() } // 装载屏障
        model.downloadedTap("jamendo:1") // 第一击:武装

        model.downloadedTap("jamendo:1") // 第二击:执行

        val s = awaitState(model) { it.toast != null && it.armedConfirm == null }
        assertEquals("已删除", s.toast)
        assertTrue(s.downloadedKeys.isEmpty()) // ✓ 撤下
        assertEquals(listOf("jamendo:1"), deleteCalls)
    }

    @Test
    fun delete_tap_false_path_keeps_checkmark_and_toasts_failed() {
        fakeDownloadedKeys += "jamendo:1"
        deleteResult = false
        val model = newModel()
        awaitState(model) { it.downloadedKeys.isNotEmpty() }
        model.downloadedTap("jamendo:1")

        model.downloadedTap("jamendo:1") // 第二击:删除失败

        // 诚实失败:✓ 保留(登记与文件现状一致)、武装解除、提示可走系统文件管理器
        val s = awaitState(model) { it.toast != null && it.armedConfirm == null }
        assertEquals("删除失败", s.toast)
        assertEquals(setOf("jamendo:1"), s.downloadedKeys)
    }

    @Test
    fun taps_on_rows_in_wrong_state_are_noops() {
        jamendo.pages += listOf(SourceTrack("jamendo", "1", "曲一"))
        val model = newModel()
        startDownloadOfFirstResult(model) // jamendo:1 在下载中,未下载完成

        model.downloadedTap("jamendo:1") // 该键不在 downloadedKeys → no-op
        model.pauseTap("别的键") // 不在下载条目 → no-op

        assertNull(model.state.value.armedConfirm)
        assertTrue(pauseCalls.isEmpty())
        assertTrue(deleteCalls.isEmpty())
    }

    @Test
    fun armed_delete_confirm_expires_after_timeout_without_invoking_action() {
        fakeDownloadedKeys += "jamendo:1"
        val model = newModel(confirmTimeoutMs = 1L)
        awaitState(model) { it.downloadedKeys.isNotEmpty() }
        model.downloadedTap("jamendo:1")
        assertEquals(ArmedConfirm("jamendo:1"), model.state.value.armedConfirm)

        // 超时协程走 Main 测试调度器的虚拟时间:推进即解除武装,不执行动作
        testDispatcher.scheduler.advanceTimeBy(1_000.milliseconds)
        testDispatcher.scheduler.runCurrent()

        assertNull(model.state.value.armedConfirm)
        assertTrue(deleteCalls.isEmpty())
        // 解除后再次点击 = 重新武装(而非执行),仍是第一击
        model.downloadedTap("jamendo:1")
        assertEquals(ArmedConfirm("jamendo:1"), model.state.value.armedConfirm)
        assertTrue(deleteCalls.isEmpty())
    }

    private companion object {
        const val BASE_URL = "https://dav.example.com/music"

        /** 根目录:自身(/music/,应排除)+ 目录「音乐」+ 文件「晴天.mp3」。 */
        val ROOT_MULTISTATUS = """
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/music/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/music/%E9%9F%B3%E4%B9%90/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/music/%E6%99%B4%E5%A4%A9.mp3</D:href>
                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        /** /音乐/ 下钻:自身 + 目录内文件「晴天.mp3」。 */
        val SUBDIR_MULTISTATUS = """
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/music/%E9%9F%B3%E4%B9%90/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/music/%E9%9F%B3%E4%B9%90/%E6%99%B4%E5%A4%A9.mp3</D:href>
                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()
    }
}
