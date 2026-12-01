package com.mplayer.local.data.download

import android.app.Application
import android.app.DownloadManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.Looper
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.source.MusicSource
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.SourceTrack
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowMediaScannerConnection

/**
 * TrackDownloader 全链路测试(Robolectric shadow,不触外网):
 * - resolve 失败/平台不允许 → 对应 Result 且不 enqueue;
 * - 正常路径 → enqueue 参数(URL/标题/描述/目标文件名/鉴权头/计量网络);
 * - 完成广播 → 查本地路径并触发 MediaScanner 扫描(ShadowDownloadManager + ShadowMediaScannerConnection);
 * - 下载进度快照:注入假状态查询/假时钟,覆盖 RUNNING 百分比、总量未知、终态一次性上报、
 *   单任务查询异常隔离、入队宽限期、无键不跟踪、空闲零查询;
 * - 已下载登记:入队写 pending、完成广播/快照终态两路冗余登记 key→path、
 *   reconcilePending 按标题唯一匹配对账补录(歧义保守跳过);
 * - 取消在途:解除跟踪 + 清 pending,无条件收敛(重复取消/未入队键不崩);
 * - 删除阶梯:直删成功清理登记与媒体库旧行 / 登记缺失或文件已被外部删 → 纯清理 / 直删失败走
 *   MediaStore 回退(FakeMediaStoreProvider 假体,不触真媒体库);
 * - [DownloadFileName.from] 的解码/回退/非法字符/补扩展名规则。
 */
@RunWith(RobolectricTestRunner::class)
class TrackDownloaderTest {

    /** 可脚本化的单源:downloadUrl / downloadError 控制 resolveDownloadUrl 行为。 */
    private class FakeSource(
        override val id: String,
        override val displayName: String,
    ) : MusicSource {
        override val canDownload = true
        override val isConfigured = true
        var downloadUrl: String? = null
        var downloadError: SourceException? = null

        override suspend fun resolvePlayUrl(trackId: String): String = error("本测试不涉及播放")

        override suspend fun resolveDownloadUrl(trackId: String): String? {
            downloadError?.let { throw it }
            return downloadUrl
        }

        override suspend fun fetchLyrics(trackId: String): String? = error("本测试不涉及歌词")
    }

    private val source = FakeSource("webdav", "WebDAV")
    private val manager = SourceManager(listOf(source))
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val registry = DownloadRegistry(context)

    @Before
    fun clearRegistryPrefs() {
        // 登记表落 SharedPreferences,清空避免测试间串扰
        context.getSharedPreferences("download_registry", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    /** 可脚本化的状态查询假体:按 downloadId 回放 [DownloadStatus](未配置 = 游标空),记录查询次数。 */
    private class FakeStatusQuery {
        val queries = mutableListOf<Long>()
        private val statuses = mutableMapOf<Long, DownloadStatus>()

        fun put(id: Long, status: DownloadStatus) {
            statuses[id] = status
        }

        operator fun invoke(id: Long): DownloadStatus? {
            queries += id
            return statuses[id]
        }
    }

    /**
     * 假媒体库提供器(注册在 authority "media" 下,供 MediaStore 删除阶梯回退测试):
     * 内存表 id→DATA,支持「DATA=? 过滤查询」与「按行 id / 按 DATA 过滤删除」,
     * 只实现删除阶梯用到的最小面。Robolectric 不自动 attachInfo,假体不使用 getContext()。
     */
    private class FakeMediaStoreProvider : ContentProvider() {
        val rows = LinkedHashMap<Long, String>()
        private var nextId = 1L

        fun insert(data: String) {
            rows[nextId++] = data
        }

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            args: Array<out String>?,
        ): Int = 0

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            args: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val filter = args?.firstOrNull()
            return MatrixCursor(arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA)).apply {
                rows.filterValues { filter == null || it == filter }
                    .forEach { (id, data) -> addRow(arrayOf<Any>(id, data)) }
            }
        }

        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            // 单行删除:content://media/external/file/<id>;集合删除:按 DATA 过滤
            val rowId = uri.lastPathSegment?.toLongOrNull()
            return if (rowId != null) {
                if (rows.remove(rowId) != null) 1 else 0
            } else {
                val filter = args?.firstOrNull()
                val victims = rows.filterValues { it == filter }.keys
                victims.forEach { rows.remove(it) }
                victims.size
            }
        }
    }

    @Before
    fun grantSelfDeclaredReceiverPermission() {
        // RECEIVER_NOT_EXPORTED 在 API < 34 由 androidx 用自声明 signature 权限模拟;
        // 真实平台安装期自动授予,Robolectric 不模拟 → 测试显式授予(等价平台行为)
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
    }

    /** 镜像生产闭包语义:仅 webdav 返回固定 Basic 头,其余源 null。 */
    private val webDavAuth: (String) -> String? = { if (it == "webdav") FAKE_BASIC else null }

    private fun downloader(auth: (String) -> String? = webDavAuth): TrackDownloader =
        TrackDownloader(context, manager, auth, registry)

    private fun systemDownloadManager(): DownloadManager =
        context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private fun requestOf(id: Long): DownloadManager.Request =
        shadowOf(systemDownloadManager()).getRequest(id)!!

    private fun completeIntent(id: Long): Intent =
        Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            .putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, id)

    private fun track(sourceId: String) = SourceTrack(
        sourceId = sourceId,
        trackId = "42",
        title = "晴天",
        artist = "周杰伦",
    )

    // ---------- Result 路由 ----------

    @Test
    fun resolve_failure_returns_failed_without_enqueue() = runTest {
        source.downloadError = SourceException("获取下载地址失败")

        val result = downloader().download(track("webdav"))

        assertEquals(TrackDownloader.Result.FAILED, result)
        assertEquals(0, shadowOf(systemDownloadManager()).getRequestCount())
    }

    @Test
    fun resolve_null_returns_not_allowed_without_enqueue() = runTest {
        source.downloadUrl = null

        val result = downloader().download(track("webdav"))

        assertEquals(TrackDownloader.Result.NOT_ALLOWED, result)
        assertEquals(0, shadowOf(systemDownloadManager()).getRequestCount())
    }

    // ---------- enqueue 参数 ----------

    @Test
    fun webdav_download_enqueues_with_decoded_target_and_auth_header() = runTest {
        source.downloadUrl = "https://dav.example.com/music/%E6%99%B4%E5%A4%A9%20%E7%89%88.mp3"

        val result = downloader().download(track("webdav"))

        assertEquals(TrackDownloader.Result.STARTED, result)
        val shadow = shadowOf(requestOf(0L))
        assertEquals(
            Uri.parse("https://dav.example.com/music/%E6%99%B4%E5%A4%A9%20%E7%89%88.mp3"),
            shadow.getUri(),
        )
        assertEquals("晴天", shadow.getTitle().toString())
        assertEquals("周杰伦", shadow.getDescription().toString())
        // 中文/空格解码进目标文件名,落在公共音乐目录 M_PLAYER 子目录(M3-2:系统下载进程
        // 直写公共目录,MediaScanner 不排除;与框架 setDestinationInExternalPublicDir 的
        // withAppendedPath 语义一致,故用同构断言)
        val publicMusic = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        assertEquals(
            Uri.withAppendedPath(Uri.fromFile(publicMusic), "M_PLAYER/晴天 版.mp3"),
            shadow.getDestination(),
        )
        // 仅 webdav 携带 Basic 头(fake authHeaderFor)
        val headers = shadow.getRequestHeaders()
        assertEquals(1, headers.size)
        assertEquals("Authorization", headers[0].first)
        assertEquals(FAKE_BASIC, headers[0].second)
        // 系统下载完成通知 + 允许移动网络
        assertEquals(
            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
            shadow.getNotificationVisibility(),
        )
        assertTrue(shadow.getAllowedOverMetered())
    }

    @Test
    fun non_webdav_download_has_no_auth_header() = runTest {
        val jamendo = FakeSource("jamendo", "Jamendo")
        jamendo.downloadUrl = "https://dl.example.com/42.mp3"
        val jamendoManager = SourceManager(listOf(jamendo))

        val result = TrackDownloader(context, jamendoManager, webDavAuth, registry)
            .download(track("jamendo"))

        assertEquals(TrackDownloader.Result.STARTED, result)
        assertTrue(shadowOf(requestOf(0L)).getRequestHeaders().isEmpty())
    }

    // ---------- 完成广播 → MediaStore 扫描 ----------

    @Test
    fun download_complete_broadcast_triggers_media_scan() = runTest {
        source.downloadUrl = "https://dav.example.com/music/%E6%99%B4%E5%A4%A9%20%E7%89%88.mp3"
        val downloader = downloader()

        // download 只回 Result;shadow 首次 enqueue 的 downloadId 固定为 0
        downloader.download(track("webdav"))
        shadowOf(requestOf(0L)).setStatus(DownloadManager.STATUS_SUCCESSFUL)
        context.sendBroadcast(completeIntent(0L))
        shadowOf(Looper.getMainLooper()).idle() // 广播经主 looper 队列分发

        assertTrue(
            ShadowMediaScannerConnection.getSavedPaths().any {
                it.endsWith("晴天 版.mp3") && it.contains("M_PLAYER")
            },
        )
    }

    @Test
    fun broadcast_before_download_success_does_not_scan() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        downloader().download(track("webdav"))
        // shadow 默认 status=0(未成功),不应触发扫描
        context.sendBroadcast(completeIntent(0L))
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(ShadowMediaScannerConnection.getSavedPaths().isEmpty())
    }

    @Test
    fun broadcast_for_unknown_id_does_not_scan() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        downloader().download(track("webdav"))

        context.sendBroadcast(completeIntent(999L))
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(ShadowMediaScannerConnection.getSavedPaths().isEmpty())
    }

    @Test
    fun localPathOf_returns_null_unfinished_and_path_when_successful() = runTest {
        source.downloadUrl = "https://dav.example.com/music/%E6%99%B4%E5%A4%A9%20%E7%89%88.mp3"
        val downloader = downloader()
        downloader.download(track("webdav")) // downloadId = 0

        assertNull(downloader.localPathOf(0L)) // 未成功

        shadowOf(requestOf(0L)).setStatus(DownloadManager.STATUS_SUCCESSFUL)
        assertEquals("晴天 版.mp3", File(downloader.localPathOf(0L)!!).name)
    }

    // ---------- 下载进度快照(progressSnapshot) ----------

    /** 进度测试公共前置:URL 可解析 + 注入假状态查询/假时钟,发起一个带进度键的下载(downloadId = 0)。 */
    private fun progressDownloader(
        query: FakeStatusQuery,
        now: () -> Long = { 1_000L },
    ): TrackDownloader {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        return TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            queryStatusOrNull = { query(it) },
            nowMs = now,
        )
    }

    @Test
    fun progress_running_reports_byte_ratio_percent() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)
        downloader.download(track("webdav"), "webdav:42") // downloadId = 0
        query.put(0L, DownloadStatus(DownloadManager.STATUS_RUNNING, 340L, 1_000L))

        assertEquals(mapOf("webdav:42" to 34), downloader.progressSnapshot())

        // 非终态不解除跟踪:下一拍继续在途,可反复回报
        query.put(0L, DownloadStatus(DownloadManager.STATUS_RUNNING, 990L, 1_000L))
        assertEquals(mapOf("webdav:42" to 99), downloader.progressSnapshot())
    }

    @Test
    fun progress_bytes_over_total_clamps_to_99() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)
        downloader.download(track("webdav"), "webdav:42")
        // 真机 ROM 可能上报已下载字节 > 总字节:钳到 99,终态 100 只由 STATUS_SUCCESSFUL 给出
        query.put(0L, DownloadStatus(DownloadManager.STATUS_RUNNING, 1_500L, 1_000L))

        assertEquals(mapOf("webdav:42" to 99), downloader.progressSnapshot())
    }

    @Test
    fun progress_unknown_total_reports_zero_without_crash() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)
        downloader.download(track("webdav"), "k1") // downloadId = 0
        downloader.download(track("webdav"), "k2") // downloadId = 1
        query.put(0L, DownloadStatus(DownloadManager.STATUS_RUNNING, 100L, 0L))
        query.put(1L, DownloadStatus(DownloadManager.STATUS_RUNNING, 100L, -1L))

        // 总量未知(-1/0,真机 ROM 常见):报 0,除零不可能发生
        assertEquals(mapOf("k1" to 0, "k2" to 0), downloader.progressSnapshot())
    }

    @Test
    fun progress_successful_reports_100_exactly_once_then_untracks() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)
        downloader.download(track("webdav"), "webdav:42")
        query.put(0L, DownloadStatus(DownloadManager.STATUS_SUCCESSFUL, 1_000L, 1_000L))

        assertEquals(mapOf("webdav:42" to 100), downloader.progressSnapshot())

        // 终态恰好上报一次:已解除跟踪,第二次为空且走快路径零查询
        val queriesAfterFirst = query.queries.size
        assertTrue(downloader.progressSnapshot().isEmpty())
        assertEquals(queriesAfterFirst, query.queries.size)
    }

    @Test
    fun progress_failed_reports_minus1_exactly_once_then_untracks() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)
        downloader.download(track("webdav"), "webdav:42")
        query.put(0L, DownloadStatus(DownloadManager.STATUS_FAILED, 100L, 1_000L))

        assertEquals(mapOf("webdav:42" to -1), downloader.progressSnapshot())

        val queriesAfterFirst = query.queries.size
        assertTrue(downloader.progressSnapshot().isEmpty())
        assertEquals(queriesAfterFirst, query.queries.size)
    }

    @Test
    fun progress_query_throw_for_one_id_skips_only_that_id() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        // 注入「id 0 必抛、其余正常回报」的查询假体(单任务异常不得炸整轮轮询)
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            queryStatusOrNull = { id ->
                if (id == 0L) throw IllegalStateException("ROM 查询炸了")
                DownloadStatus(DownloadManager.STATUS_RUNNING, 500L, 1_000L)
            },
        )
        downloader.download(track("webdav"), "k1") // downloadId = 0(该任务查询必抛)
        downloader.download(track("webdav"), "k2") // downloadId = 1

        assertEquals(mapOf("k2" to 50), downloader.progressSnapshot())
    }

    @Test
    fun progress_cursor_empty_within_grace_skips_without_false_failure() = runTest {
        val query = FakeStatusQuery() // 恒查不到 = 游标空
        var now = 1_000L
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            queryStatusOrNull = { query(it) },
            nowMs = { now },
        )
        source.downloadUrl = "https://dl.example.com/42.mp3"
        downloader.download(track("webdav"), "webdav:42")
        now = 10_999L // 入队后 10s 内:宽限期

        assertTrue(downloader.progressSnapshot().isEmpty())
        assertTrue(query.queries.isNotEmpty()) // 查了,但宽限期内不误报失败
    }

    @Test
    fun progress_cursor_empty_after_grace_reports_failed_once() = runTest {
        val query = FakeStatusQuery() // 恒查不到 = 游标空(任务被系统清除等)
        var now = 1_000L
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            queryStatusOrNull = { query(it) },
            nowMs = { now },
        )
        source.downloadUrl = "https://dl.example.com/42.mp3"
        downloader.download(track("webdav"), "webdav:42")
        now = 11_000L // 恰好满 10s:宽限期已过

        assertEquals(mapOf("webdav:42" to -1), downloader.progressSnapshot())

        // 一次性上报后解除跟踪:第二次空且零查询
        val queriesAfterFirst = query.queries.size
        assertTrue(downloader.progressSnapshot().isEmpty())
        assertEquals(queriesAfterFirst, query.queries.size)
    }

    @Test
    fun download_without_progress_key_is_never_tracked() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)
        downloader.download(track("webdav")) // 无进度键:历史调用形态
        query.put(0L, DownloadStatus(DownloadManager.STATUS_RUNNING, 500L, 1_000L))

        assertTrue(downloader.progressSnapshot().isEmpty())
        assertTrue(query.queries.isEmpty()) // 快路径:零查询
    }

    @Test
    fun progress_snapshot_without_tracked_downloads_queries_nothing() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)

        assertTrue(downloader.progressSnapshot().isEmpty())
        assertTrue(query.queries.isEmpty()) // 快路径:空闲零开销
    }

    // ---------- 已下载登记(pending / 完成双路登记 / 对账补录) ----------

    /** 在应用私有目录造一个真实存在的文件(downloadedKeys 存在性校验用)。 */
    private fun realFile(name: String): File =
        File(context.filesDir, name).apply {
            parentFile?.mkdirs()
            writeText("x")
        }

    @Test
    fun download_with_key_writes_pending_record() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"

        downloader().download(track("webdav"), "webdav:42")

        // pending 先于 download 返回落盘:进程死亡后可凭标题对账补录
        assertEquals(mapOf("webdav:42" to "晴天"), registry.pendingRecords())
    }

    @Test
    fun download_without_key_writes_no_pending() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"

        downloader().download(track("webdav")) // 无进度键

        assertTrue(registry.pendingRecords().isEmpty())
    }

    @Test
    fun download_complete_broadcast_records_registry_entry() = runTest {
        source.downloadUrl = "https://dav.example.com/music/%E6%99%B4%E5%A4%A9%20%E7%89%88.mp3"
        val downloader = downloader()

        downloader.download(track("webdav"), "webdav:42")
        shadowOf(requestOf(0L)).setStatus(DownloadManager.STATUS_SUCCESSFUL)
        context.sendBroadcast(completeIntent(0L))
        shadowOf(Looper.getMainLooper()).idle()

        // 广播路(1/2):id→key 对账登记 key→path;MediaScanner 扫描行为不受影响
        val path = downloader.localPathOf(0L)!!
        File(path).parentFile?.mkdirs()
        File(path).writeText("x")
        assertEquals(setOf("webdav:42"), downloader.downloadedKeys())
        assertTrue(
            ShadowMediaScannerConnection.getSavedPaths().any {
                it.endsWith("晴天 版.mp3") && it.contains("M_PLAYER")
            },
        )
    }

    @Test
    fun progress_successful_records_registry_and_broadcast_path_is_idempotent() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val query = FakeStatusQuery()
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            queryStatusOrNull = { query(it) },
        )
        downloader.download(track("webdav"), "webdav:42")
        // 注入查询与 shadow 双双置成功:注入假体驱动 100 上报,shadow 供 localPathOf 取真实路径
        query.put(0L, DownloadStatus(DownloadManager.STATUS_SUCCESSFUL, 1_000L, 1_000L))
        shadowOf(requestOf(0L)).setStatus(DownloadManager.STATUS_SUCCESSFUL)

        assertEquals(mapOf("webdav:42" to 100), downloader.progressSnapshot())
        val path = downloader.localPathOf(0L)!!
        File(path).parentFile?.mkdirs()
        File(path).writeText("x")
        assertEquals(setOf("webdav:42"), downloader.downloadedKeys())

        // 广播路冗余双写:record 幂等,登记仍是一条;扫描照常触发
        context.sendBroadcast(completeIntent(0L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(setOf("webdav:42"), downloader.downloadedKeys())
        assertTrue(ShadowMediaScannerConnection.getSavedPaths().isNotEmpty())
    }

    @Test
    fun reconcile_unique_title_match_records_and_consumes_pending() = runTest {
        val file = realFile("M_PLAYER/晴天.mp3")
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            successfulTasksOrNull = { listOf("晴天" to file.absolutePath) },
        )
        registry.recordPending("k1", "晴天")

        downloader.reconcilePending()

        // 唯一匹配:登记生效,pending 被消费(读+清空后未重录)
        assertEquals(setOf("k1"), downloader.downloadedKeys())
        assertTrue(registry.pendingRecords().isEmpty())
    }

    @Test
    fun reconcile_duplicate_task_titles_are_skipped_conservatively() = runTest {
        val file = realFile("M_PLAYER/晴天.mp3")
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            // 两个成功任务同标题:归属歧义,错误打 ✓ 比漏打 ✓ 更糟 → 全部跳过
            successfulTasksOrNull = {
                listOf("晴天" to file.absolutePath, "晴天" to file.absolutePath)
            },
        )
        registry.recordPending("k1", "晴天")

        downloader.reconcilePending()

        assertEquals(mapOf("k1" to "晴天"), registry.pendingRecords()) // 保留待下次
        assertTrue(downloader.downloadedKeys().isEmpty())
    }

    @Test
    fun reconcile_duplicate_pending_titles_are_skipped_conservatively() = runTest {
        val file = realFile("M_PLAYER/晴天.mp3")
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            successfulTasksOrNull = { listOf("晴天" to file.absolutePath) },
        )
        registry.recordPending("k1", "晴天")
        registry.recordPending("k2", "晴天")

        downloader.reconcilePending()

        // 两条 pending 共享标题:无法断言 key↔任务 对应关系 → 全部保留、一条不登
        assertEquals(mapOf("k1" to "晴天", "k2" to "晴天"), registry.pendingRecords())
        assertTrue(downloader.downloadedKeys().isEmpty())
    }

    @Test
    fun reconcile_no_matching_task_keeps_pending() = runTest {
        val downloader = TrackDownloader(
            context = context,
            manager = manager,
            authHeaderFor = webDavAuth,
            registry = registry,
            successfulTasksOrNull = { listOf("别的歌" to "/nonexistent/other.mp3") },
        )
        registry.recordPending("k1", "晴天")

        downloader.reconcilePending()

        // 无匹配(可能仍在下载/进程死亡前未完成):pending 原样保留
        assertEquals(mapOf("k1" to "晴天"), registry.pendingRecords())
        assertTrue(downloader.downloadedKeys().isEmpty())
    }

    // ---------- 取消在途下载 ----------

    @Test
    fun cancel_untracks_key_clears_pending_and_converges_unconditionally() = runTest {
        val query = FakeStatusQuery()
        val downloader = progressDownloader(query)
        downloader.download(track("webdav"), "webdav:42")
        query.put(0L, DownloadStatus(DownloadManager.STATUS_RUNNING, 340L, 1_000L))
        assertEquals(mapOf("webdav:42" to 34), downloader.progressSnapshot())

        downloader.cancel("webdav:42")

        // 系统侧 remove + 无条件收敛:跟踪表清空 → 快照不再回报;pending 一并清掉
        assertTrue(downloader.progressSnapshot().isEmpty())
        assertTrue(registry.pendingRecords().isEmpty())

        // 无条件收敛:重复取消(反查不到 id)、从没入队过的键,均不崩且状态保持干净
        downloader.cancel("webdav:42")
        downloader.cancel("从没入队过的键")
        assertTrue(downloader.progressSnapshot().isEmpty())
        assertTrue(registry.pendingRecords().isEmpty())
    }

    @Test
    fun cancel_removes_task_from_system_download_manager() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val downloader = downloader()
        downloader.download(track("webdav"), "webdav:42") // downloadId = 0

        downloader.cancel("webdav:42")

        // 系统侧任务已移除:再查本地路径取不到(任务行已删)
        assertNull(downloader.localPathOf(0L))
    }

    // ---------- 删除已下载(三级阶梯) ----------

    @Test
    fun delete_existing_file_deletes_file_registry_and_mediastore_row() = runTest {
        val file = realFile("M_PLAYER/晴天.mp3")
        val fake = FakeMediaStoreProvider()
        ShadowContentResolver.registerProviderInternal("media", fake)
        fake.insert(file.absolutePath) // 媒体库已索引该文件(直删后旧行要清)
        registry.record("k1", file.absolutePath)

        val deleted = downloader().deleteDownloaded("k1")

        // 阶梯 1:文件在 → 直删成功 → 清登记 + 尽力清媒体库旧行
        assertTrue(deleted)
        assertFalse(file.exists())
        assertNull(registry.pathOf("k1"))
        assertTrue(fake.rows.isEmpty())
    }

    @Test
    fun delete_missing_entry_or_stale_path_is_cleanup_only_and_returns_true() = runTest {
        val downloader = downloader()

        // 形态 A:登记表根本没有该键(懒清理过/从未登记)→ 纯清理,幂等返回 true
        assertTrue(downloader.deleteDownloaded("k1"))

        // 形态 B:登记的路径指向不存在的文件(文件被外部删除、懒清理尚未触达)
        val stale = File(context.filesDir, "M_PLAYER/gone.mp3") // 不创建
        registry.record("k2", stale.absolutePath)
        assertTrue(downloader.deleteDownloaded("k2"))
        assertNull(registry.pathOf("k2"))
    }

    @Test
    fun delete_undeletable_file_falls_back_to_mediastore_and_returns_true() = runTest {
        // 非空目录:File.delete() 必败 → 走 MediaStore 回退(经媒体库删行)
        val dir = File(context.filesDir, "M_PLAYER/stubborn").apply {
            mkdirs()
            File(this, "child.txt").writeText("x")
        }
        val fake = FakeMediaStoreProvider()
        ShadowContentResolver.registerProviderInternal("media", fake)
        fake.insert(dir.absolutePath)
        registry.record("k1", dir.absolutePath)

        val deleted = downloader().deleteDownloaded("k1")

        // 回退删除成功:登记清掉(目录本体由假体管理,不触真文件系统)
        assertTrue(deleted)
        assertNull(registry.pathOf("k1"))
        assertTrue(fake.rows.isEmpty())
    }

    // ---------- DownloadFileName ----------

    @Test
    fun filename_decodes_chinese_spaces_and_drops_query() {
        assertEquals(
            "晴天 版.mp3",
            DownloadFileName.from("https://dav.example.com/music/%E6%99%B4%E5%A4%A9%20%E7%89%88.mp3", "42"),
        )
        assertEquals("a.mp3", DownloadFileName.from("https://x/a.mp3?token=1&name=%2Fetc", "42"))
    }

    @Test
    fun filename_falls_back_when_last_segment_missing_or_illegal() {
        assertEquals("mplayer_42.mp3", DownloadFileName.from("https://dav.example.com/music/", "42"))
        assertEquals("mplayer_42.mp3", DownloadFileName.from("", "42"))
        // 非法百分号编码(URLDecoder 抛错)→ 回退
        assertEquals("mplayer_42.mp3", DownloadFileName.from("https://x/%zz.mp3", "42"))
        // 回退名里的 trackId 也要清洗非法字符
        assertEquals("mplayer_a_b_c.mp3", DownloadFileName.from("https://x/", "a:b/c"))
    }

    @Test
    fun filename_replaces_illegal_characters_and_appends_mp3() {
        // %2F=/、%3A=:、%5C=\ 与 * 均为非法 → 替换为 _,无扩展名补 .mp3
        assertEquals("a_b_c_d_e.mp3", DownloadFileName.from("https://x/a%2Fb*c%3Ad%5Ce", "42"))
        assertEquals(
            "无扩展名.mp3",
            DownloadFileName.from("https://x/%E6%97%A0%E6%89%A9%E5%B1%95%E5%90%8D", "42"),
        )
    }

    private companion object {
        const val FAKE_BASIC = "Basic ZmFrZTpzZWNyZXQ="
    }
}
