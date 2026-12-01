package com.mplayer.local.data.download

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.source.MusicSource
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.SourceTrack
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * TrackDownloader 全链路测试(Robolectric + 假 transport,零真实 socket):
 * - resolve 失败/平台不允许 → 对应 Result 且不写 pending;
 * - 传输矩阵(评审 A1):206 → 从断点偏移追加;200 → 截断半截文件全量重下(续拼腐坏守卫);
 *   Content-Length 短读 → FAILED 且断点保留;恰好读满 → COMPLETED;
 *   鉴权头按源注入;Range 起点 = 断点长度;
 * - 暂停/取消(评审 A2):流耗尽后阻塞读,暂停/取消外部 close 强断 → 毫秒级退出;
 *   暂存断点 + pending 更新;取消删断点 + 清 pending + 状态除名(未知键/重复键不崩);
 * - 完成落盘(评审 A5):@Config(sdk) 版本分支 —— <29 File API 直拷公共 Music/M_PLAYER;
 *   >=29 MediaStore 插入(openOutputStream 假体收字节 + 回查 DATA);
 *   同名冲突加数字后缀 -1 不覆盖;MediaScanner 扫描;登记 + 清 pending;
 * - 断点恢复:pending + 断点在 → PAUSED(不自动续传);断点缺失 → 清 pending;
 *   v1 旧形态 pending 容忍不崩;
 * - 删除阶梯:直删成功清理登记与媒体库旧行 / 登记缺失或文件已被外部删 → 纯清理 / 直删失败走
 *   MediaStore 回退(FakeMediaStoreProvider 假体,不触真媒体库)/ 断点文件一并删除;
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

    /**
     * 假媒体库提供器(注册在 authority "media" 下):内存表 id→DATA,支持
     * 「DATA=? 过滤查询」「按行 id 查询/删除」「按 DATA 过滤删除」与**插入**
     * (DATA 由 RELATIVE_PATH + DISPLAY_NAME 派生,>=29 完成落盘回查 DATA 用)。
     * Robolectric 不自动 attachInfo,假体不使用 getContext()。
     */
    private class FakeMediaStoreProvider : ContentProvider() {
        val rows = LinkedHashMap<Long, String>()
        private var nextId = 1L

        /** 测试播种:直接登记一条媒体库行。 */
        fun insert(data: String) {
            rows[nextId++] = data
        }

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? {
            val display = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: return null
            val relative = values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH) ?: ""
            val id = nextId++
            rows[id] = "${relative.trimEnd('/')}/$display"
            return ContentUris.withAppendedId(uri, id)
        }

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
            val rowId = uri.lastPathSegment?.toLongOrNull()
            val matches = when {
                // 单行查询:content://media/…/<id>(完成落盘回查 DATA)
                rowId != null && rows.containsKey(rowId) -> rows.filterKeys { it == rowId }

                else -> {
                    val filter = args?.firstOrNull()
                    rows.filterValues { filter == null || it == filter }
                }
            }
            return MatrixCursor(arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA)).apply {
                matches.forEach { (id, data) -> addRow(arrayOf<Any>(id, data)) }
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

    /** 脚本化字节流:按序吐出 chunk;[blockWhenDrained] = 耗尽后阻塞直到 close()(慢网形态)。 */
    private class ScriptedStream(
        vararg chunks: String,
        private val blockWhenDrained: Boolean = false,
    ) : InputStream() {
        private val remaining = ArrayDeque(chunks.map { it.toByteArray(Charsets.UTF_8) })
        private val drained = CountDownLatch(1)

        override fun read(): Int = -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val next = remaining.removeFirstOrNull()
            if (next != null) {
                next.copyInto(b, off)
                return next.size
            }
            if (!blockWhenDrained) return -1
            // 模拟慢网:阻塞读,直到暂停/取消从外部 close() 强断(评审 A2 的可控形态)
            drained.await(10, TimeUnit.SECONDS)
            return -1
        }

        override fun close() {
            drained.countDown()
        }
    }

    /** 可脚本化假连接:回放响应码/长度/字节流;close 计数供「外部强断」断言。 */
    private class FakeConnection(
        private val code: Int,
        private val length: Long,
        private val stream: InputStream,
    ) : DownloadConnection {
        val closeCount = AtomicInteger(0)

        override fun responseCode(): Int = code

        override fun contentLength(): Long = length

        override fun stream(): InputStream = stream

        override fun close() {
            closeCount.incrementAndGet()
            runCatching { stream.close() }
        }
    }

    /** 可脚本化假 transport:按次序出队连接脚本(每次 open 取下一个),记录调用参数与打开的连接。 */
    private class FakeTransport(vararg connections: FakeConnection) : DownloadTransport {
        data class Call(val url: String, val headers: Map<String, String>, val rangeFrom: Long)

        val calls = mutableListOf<Call>()
        val opened = mutableListOf<FakeConnection>()
        private val scripts = ArrayDeque(connections.toList())

        override fun open(url: String, headers: Map<String, String>, rangeFrom: Long): DownloadConnection {
            calls += Call(url, headers, rangeFrom)
            return scripts.removeFirstOrNull()?.also { opened += it } ?: error("无更多连接脚本")
        }
    }

    /** 可切换 current 的包装 transport(M7 测试:先投 Error 炸弹再换好实现,证明消费者存活)。 */
    private class SwitchableTransport(initial: DownloadTransport) : DownloadTransport {
        @Volatile var current: DownloadTransport = initial

        override fun open(url: String, headers: Map<String, String>, rangeFrom: Long): DownloadConnection =
            current.open(url, headers, rangeFrom)
    }

    private lateinit var fakeMedia: FakeMediaStoreProvider

    /** >=29 完成落盘经 openOutputStream 写入的字节(注册到首个插入行 URI 的假输出流)。 */
    private lateinit var mediaStream: ByteArrayOutputStream

    @Before
    fun setUp() {
        // 登记表落 SharedPreferences,清空避免测试间串扰
        context.getSharedPreferences("download_registry", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        // 公共 Music/M_PLAYER 是真实文件系统路径,跨测试、跨构建运行共享:
        // 清掉此前测试落盘的残留(同名冲突后缀会累积),保证断言确定性
        finalPublicDir().takeIf { it.exists() }?.deleteRecursively()
        // 媒体库假体(完成落盘 >=29 插入/回查、删除阶梯回退共用),每次测试重注册
        fakeMedia = FakeMediaStoreProvider()
        ShadowContentResolver.registerProviderInternal("media", fakeMedia)
        mediaStream = ByteArrayOutputStream()
        // supplier 注册到静态 outputStreamMap,openOutputStream 默认路径首选消费;实例方法经 shadow 调用
        shadowOf(context.contentResolver)
            .registerOutputStreamSupplier(FIRST_INSERT_URI) { mediaStream }
    }

    /** 镜像生产闭包语义:仅 webdav 返回固定 Basic 头,其余源 null。 */
    private val webDavAuth: (String, String) -> String? =
        { sourceId, _ -> if (sourceId == "webdav") FAKE_BASIC else null }

    private fun downloader(
        transport: DownloadTransport = FakeTransport(),
        auth: (String, String) -> String? = webDavAuth,
        scan: ((Array<String>) -> Unit)? = { },
    ): TrackDownloader = TrackDownloader(
        context = context,
        manager = manager,
        authHeaderFor = auth,
        registry = registry,
        transport = transport,
        scanFilesOrNull = scan,
    )

    private fun track(sourceId: String) = SourceTrack(
        sourceId = sourceId,
        trackId = "42",
        title = "晴天",
        artist = "周杰伦",
    )

    /** 轮询等待条件成立(worker 在真实 IO 线程;超时即断言失败)。 */
    private fun awaitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(condition())
    }

    /** 轮询直到该键到达期望终态(终态恰好回报一次:捕获进断言变量后不再出现在快照)。 */
    private fun awaitTerminal(downloader: TrackDownloader, key: String, expected: Phase): DownloadState {
        var terminal: DownloadState? = null
        awaitUntil {
            downloader.snapshot()[key]?.let { if (it.phase == expected) terminal = it }
            terminal != null
        }
        return terminal!!
    }

    /** 在应用私有目录造一个真实存在的文件(downloadedKeys 存在性校验用)。 */
    private fun realFile(name: String): File =
        File(context.filesDir, name).apply {
            parentFile?.mkdirs()
            writeText("x")
        }

    // ---------- Result 路由 ----------

    @Test
    fun resolve_failure_returns_failed_and_writes_no_pending() = runTest {
        source.downloadError = SourceException("获取下载地址失败")

        val result = downloader().download(track("webdav"), "webdav:42")

        assertEquals(TrackDownloader.Result.FAILED, result)
        assertTrue(registry.pendingRecords().isEmpty())
    }

    @Test
    fun resolve_null_returns_not_allowed_and_writes_no_pending() = runTest {
        source.downloadUrl = null

        val result = downloader().download(track("webdav"), "webdav:42")

        assertEquals(TrackDownloader.Result.NOT_ALLOWED, result)
        assertTrue(registry.pendingRecords().isEmpty())
    }

    @Test
    fun download_with_key_writes_pending_with_partial_path() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"

        downloader().download(track("webdav"), "webdav:42")

        // pending 先于返回落盘:断点路径入档,进程死亡后凭它恢复暂停态
        val record = registry.pendingRecords()["webdav:42"]
        assertEquals("晴天", record?.title)
        assertEquals(
            downloader().partialFile("webdav:42").absolutePath,
            record?.partialPath,
        )
    }

    // ---------- 传输矩阵(评审 A1) ----------

    @Test
    @Config(sdk = [26])
    fun partial_response_206_appends_at_offset() = runTest {
        source.downloadUrl = "https://dl.example.com/partial206.mp3"
        // 播种 100 字节断点("A"×100):模拟上一轮下载到 100 字节时被暂停
        val transport = FakeTransport(FakeConnection(206, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY)))
        val downloader = downloader(transport = transport)
        downloader.partialFile("webdav:42").apply {
            parentFile?.mkdirs()
            writeText("A".repeat(100))
        }

        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.COMPLETED)

        // Range 从断点起;206 = 续传命中 → 追加不截断
        assertEquals(100L, transport.calls.single().rangeFrom)
        assertEquals("A".repeat(100) + AUDIO_BODY, finalPublicFile("partial206.mp3").readText())
    }

    @Test
    @Config(sdk = [26])
    fun plain_200_truncates_stale_partial_instead_of_appending() = runTest {
        source.downloadUrl = "https://dl.example.com/plain200.mp3"
        // 服务器忽略 Range(200):若续拼断点将损坏文件 —— 必须全量重下(评审 A1 腐坏守卫)
        val transport = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY)))
        val downloader = downloader(transport = transport)
        downloader.partialFile("webdav:42").apply {
            parentFile?.mkdirs()
            writeText("A".repeat(100))
        }

        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.COMPLETED)

        assertEquals(100L, transport.calls.single().rangeFrom) // 请求照发,服务器说了算
        assertEquals(AUDIO_BODY, finalPublicFile("plain200.mp3").readText()) // 无 "A" 前缀 = 未续拼
    }

    @Test
    fun short_read_fails_and_keeps_partial_for_retry() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val downloader = downloader(
            transport = FakeTransport(FakeConnection(200, 1_000, ScriptedStream("A".repeat(100)))),
        )

        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.FAILED)

        // 短读(实收 100 < 应收 1000)= 传输不完整:FAILED,断点保留(⬇ 再点自动续传)
        assertEquals(100L, downloader.partialFile("webdav:42").length())
        assertEquals("晴天", registry.pendingRecords()["webdav:42"]?.title)
    }

    @Test
    fun exact_read_completes_and_consumes_terminal_exactly_once() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val transport = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY)))
        val downloader = downloader(transport)

        downloader.download(track("webdav"), "webdav:42")

        val terminal = awaitTerminal(downloader, "webdav:42", Phase.COMPLETED)
        assertEquals(AUDIO_BODY.length.toLong(), terminal.bytesSoFar)
        assertEquals(AUDIO_BODY.length.toLong(), terminal.bytesTotal)
        // 终态恰好回报一次:已除名,之后快照为空
        assertTrue(downloader.snapshot().isEmpty())
    }

    @Test
    fun auth_header_passed_to_transport_only_for_configured_source() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val transport = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY)))
        val downloader = downloader(transport = transport)

        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.COMPLETED)

        // 仅配置鉴权的源携带 Basic 头
        assertEquals(FAKE_BASIC, transport.calls.single().headers["Authorization"])
    }

    @Test
    fun no_auth_header_for_source_without_credentials() = runTest {
        val jamendo = FakeSource("jamendo", "Jamendo")
        val jamendoManager = SourceManager(listOf(jamendo))
        jamendo.downloadUrl = "https://dl.example.com/42.mp3"
        val transport = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY)))
        val downloader = TrackDownloader(context, jamendoManager, webDavAuth, registry, transport)

        downloader.download(SourceTrack("jamendo", "42", "晴天"), "jamendo:42")
        awaitTerminal(downloader, "jamendo:42", Phase.COMPLETED)

        assertNull(transport.calls.single().headers["Authorization"])
    }

    // ---------- 暂停 / 取消(评审 A2) ----------

    @Test
    fun pause_midstream_saves_partial_flips_paused_and_breaks_connection() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val transport = FakeTransport(
            FakeConnection(200, 1_000, ScriptedStream("A".repeat(100), blockWhenDrained = true)),
        )
        val downloader = downloader(transport)
        downloader.download(track("webdav"), "webdav:42")
        awaitUntil { (downloader.snapshot()["webdav:42"]?.bytesSoFar ?: 0L) > 0 }

        downloader.pause("webdav:42")

        // 暂停生效:状态翻转 + 断点落盘 + pending 更新 + 连接被外部强断
        awaitUntil { downloader.snapshot()["webdav:42"]?.phase == Phase.PAUSED }
        assertEquals(100L, downloader.partialFile("webdav:42").length())
        assertEquals("晴天", registry.pendingRecords()["webdav:42"]?.title)
        assertTrue(transport.opened.single().closeCount.get() >= 1)

        // 暂停态持久在快照(行尾持续显示 ▶),不随轮询消失
        assertEquals(Phase.PAUSED, downloader.snapshot()["webdav:42"]?.phase)
    }

    @Test
    fun pause_before_start_yields_paused_without_bytes() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val transport = FakeTransport(
            FakeConnection(200, 1_000, ScriptedStream(blockWhenDrained = true)),
        )
        val downloader = downloader(transport)
        downloader.download(track("webdav"), "webdav:42")

        // 排队中即暂停(意图先于启动):worker 入口检查标志,零字节直接转暂停
        downloader.pause("webdav:42")
        awaitUntil { downloader.snapshot()["webdav:42"]?.phase == Phase.PAUSED }

        assertEquals(0L, downloader.snapshot()["webdav:42"]?.bytesSoFar)
    }

    @Test
    fun pause_queued_task_converges_paused_without_opening_a_connection() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        // 队列形态:任务 A 占住唯一活跃位(阻塞读不动),任务 B 排在其后 → 对 B 暂停
        val transport = FakeTransport(
            FakeConnection(200, 1_000, ScriptedStream("A".repeat(100), blockWhenDrained = true)),
            FakeConnection(200, 1_000, ScriptedStream("B".repeat(100), blockWhenDrained = true)),
        )
        val downloader = downloader(transport)
        downloader.download(track("webdav"), "key:a")
        downloader.download(track("webdav"), "key:b")
        awaitUntil { (downloader.snapshot()["key:a"]?.bytesSoFar ?: 0L) > 0 } // A 已活跃

        // A 阻塞期间给 B 打暂停标,再放 A 走(否则 B 的入口检查永远轮不到):B 被 worker
        // 从队列拾起时入口即收敛 —— 慢网下最多 10s 的 connect 白等必须省掉
        downloader.pause("key:b")
        downloader.pause("key:a")
        awaitUntil { downloader.snapshot()["key:b"]?.phase == Phase.PAUSED }
        awaitUntil { downloader.snapshot()["key:a"]?.phase == Phase.PAUSED }

        // M1 硬化:恰好只有 A 那一次 open —— B 从未开过连接(无硬化时会开第 2 条)
        assertEquals(1, transport.calls.size)
    }

    @Test
    fun consumer_survives_fatal_transport_error_and_keeps_serving_queue() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        // 第一发:open 直接抛 Error —— Error 不属于 Exception,process 的分诊接不住,
        // 没有消费者护栏时唯一消费者会死、后续下载全部永久滞留 QUEUED
        val switchable = SwitchableTransport(
            DownloadTransport { _, _, _ -> throw AssertionError("boom") },
        )
        val downloader = downloader(switchable)
        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.FAILED) // 护栏兜底收敛为 FAILED(断点保留)

        // 第二发:同一 downloader(消费者必须还活着)换好实现 → 任务继续跑完
        switchable.current = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY)))
        source.downloadUrl = "https://dl.example.com/good.mp3"
        downloader.download(track("webdav"), "webdav:42") // FAILED 已被快照消费除名 → 可再入队
        awaitTerminal(downloader, "webdav:42", Phase.COMPLETED) // 消费者死了会在此超时

        assertEquals(AUDIO_BODY, finalPublicFile("good.mp3").readText())
    }

    @Test
    fun cancel_midstream_deletes_partial_clears_pending_and_state() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val transport = FakeTransport(
            FakeConnection(200, 1_000, ScriptedStream("A".repeat(100), blockWhenDrained = true)),
        )
        val downloader = downloader(transport)
        downloader.download(track("webdav"), "webdav:42")
        awaitUntil { (downloader.snapshot()["webdav:42"]?.bytesSoFar ?: 0L) > 0 }

        downloader.cancel("webdav:42")

        // 取消收敛:断点删除 + pending 清除 + 状态除名 + 连接被外部强断
        awaitUntil { downloader.snapshot().isEmpty() }
        assertFalse(downloader.partialFile("webdav:42").exists())
        assertTrue(registry.pendingRecords().isEmpty())
        assertTrue(transport.opened.single().closeCount.get() >= 1)
    }

    @Test
    fun cancel_paused_or_unknown_keys_converge_idempotently() = runTest {
        source.downloadUrl = "https://dl.example.com/42.mp3"
        val downloader = downloader()
        downloader.partialFile("webdav:42").apply {
            parentFile?.mkdirs()
            writeText("A".repeat(50))
        }
        registry.recordPending("webdav:42", "晴天", downloader.partialFile("webdav:42").absolutePath)
        downloader.cancel("webdav:42") // 暂停态键(无 worker):直接收敛

        assertFalse(downloader.partialFile("webdav:42").exists())
        assertTrue(registry.pendingRecords().isEmpty())

        // 未知键 / 重复取消:幂等不崩
        downloader.cancel("webdav:42")
        downloader.cancel("从没入队过的键")
        assertTrue(downloader.snapshot().isEmpty())
    }

    // ---------- 完成落盘(评审 A5,版本分支) ----------

    @Test
    @Config(sdk = [26])
    fun completion_copies_into_public_music_on_legacy_storage() = runTest {
        source.downloadUrl = "https://dl.example.com/copied26.mp3"
        val scanned = mutableListOf<String>()
        val downloader = downloader(
            transport = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY))),
            scan = { scanned += it.single() },
        )

        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.COMPLETED)

        // <29:File API 直拷公共 Music/M_PLAYER,内容完整、断点已清、登记/扫描到位
        val public = finalPublicFile("copied26.mp3")
        assertTrue(public.exists())
        assertEquals(AUDIO_BODY, public.readText())
        assertEquals(public.absolutePath, registry.pathOf("webdav:42"))
        assertEquals(listOf(public.absolutePath), scanned)
        assertFalse(downloader.partialFile("webdav:42").exists())
        assertTrue(registry.pendingRecords().isEmpty())
    }

    @Test
    @Config(sdk = [34])
    fun completion_via_mediastore_insert_on_scoped_storage() = runTest {
        // 显式 sdk>=29(项目默认 Robolectric sdk=26,会走 File 分支):强制分区存储 MediaStore 路径
        source.downloadUrl = "https://dl.example.com/scoped34.mp3"
        val scanned = mutableListOf<String>()
        val downloader = downloader(
            transport = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY))),
            scan = { scanned += it.single() },
        )

        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.COMPLETED)

        // >=29:MediaStore 插入(RELATIVE_PATH = Music/M_PLAYER)→ 输出流收到全量字节 → 回查 DATA 登记
        val expectedPath = "Music/M_PLAYER/scoped34.mp3"
        assertEquals(expectedPath, fakeMedia.rows[1L])
        assertEquals(AUDIO_BODY, mediaStream.toString("UTF-8"))
        assertEquals(expectedPath, registry.pathOf("webdav:42"))
        assertEquals(listOf(expectedPath), scanned)
        assertFalse(downloader.partialFile("webdav:42").exists())
        assertTrue(registry.pendingRecords().isEmpty())
    }

    @Test
    @Config(sdk = [26])
    fun filename_conflict_gets_numeric_suffix_and_never_overwrites() = runTest {
        source.downloadUrl = "https://dl.example.com/%E6%99%B4%E5%A4%A9.mp3"
        val existing = finalPublicFile("晴天.mp3").apply {
            parentFile?.mkdirs()
            writeText("原始内容,不许覆盖")
        }
        val downloader = downloader(
            transport = FakeTransport(FakeConnection(200, AUDIO_BODY.length.toLong(), ScriptedStream(AUDIO_BODY))),
        )

        downloader.download(track("webdav"), "webdav:42")
        awaitTerminal(downloader, "webdav:42", Phase.COMPLETED)

        // 同名不覆盖(原 DownloadManager 行为):新文件加 -1 后缀,原文件原样
        val renamed = finalPublicFile("晴天-1.mp3")
        assertTrue(renamed.exists())
        assertEquals(AUDIO_BODY, renamed.readText())
        assertEquals("原始内容,不许覆盖", existing.readText())
        assertEquals(renamed.absolutePath, registry.pathOf("webdav:42"))
    }

    // ---------- 断点恢复 ----------

    @Test
    fun restore_marks_paused_when_partial_exists() = runTest {
        val downloader = downloader()
        val partial = downloader.partialFile("k1").apply {
            parentFile?.mkdirs()
            writeText("A".repeat(10))
        }
        registry.recordPending("k1", "晴天", partial.absolutePath)

        downloader.restoreInterrupted()

        // 断点在 → 恢复为暂停态(行尾 ▶;不自动续传,等用户点按)
        val state = downloader.snapshot()["k1"]
        assertEquals(Phase.PAUSED, state?.phase)
        assertEquals(10L, state?.bytesSoFar)
        assertEquals("晴天", registry.pendingRecords()["k1"]?.title)
    }

    @Test
    fun restore_clears_pending_when_partial_missing() = runTest {
        val downloader = downloader()
        registry.recordPending("k1", "晴天", "/no/such/partial.bin")

        downloader.restoreInterrupted()

        // 断点已不在(用户清理):清 pending,该键回 ⬇ 可重下
        assertTrue(registry.pendingRecords().isEmpty())
        assertTrue(downloader.snapshot().isEmpty())
    }

    @Test
    fun restore_tolerates_v1_pending_json_without_partial_path() = runTest {
        val downloader = downloader()
        context.getSharedPreferences("download_registry", Context.MODE_PRIVATE)
            .edit()
            .putString("pending", """{"k1":"晴天"}""") // v1 旧形态:无 partialPath
            .apply()

        downloader.restoreInterrupted() // 容忍不崩:旧记录已被登记表层优雅丢弃

        assertTrue(registry.pendingRecords().isEmpty())
        assertTrue(downloader.snapshot().isEmpty())
    }

    // ---------- 删除已下载(三级阶梯) ----------

    @Test
    fun delete_existing_file_deletes_file_registry_and_mediastore_row() = runTest {
        val file = realFile("M_PLAYER/晴天.mp3")
        fakeMedia.insert(file.absolutePath) // 媒体库已索引该文件(直删后旧行要清)
        registry.record("k1", file.absolutePath)
        val downloader = downloader()

        val deleted = downloader.deleteDownloaded("k1")

        // 阶梯 1:文件在 → 直删成功 → 清登记 + 尽力清媒体库旧行
        assertTrue(deleted)
        assertFalse(file.exists())
        assertNull(registry.pathOf("k1"))
        assertTrue(fakeMedia.rows.isEmpty())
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
        fakeMedia.insert(dir.absolutePath)
        registry.record("k1", dir.absolutePath)
        val downloader = downloader()

        val deleted = downloader.deleteDownloaded("k1")

        // 回退删除成功:登记清掉(目录本体由假体管理,不触真文件系统)
        assertTrue(deleted)
        assertNull(registry.pathOf("k1"))
        assertTrue(fakeMedia.rows.isEmpty())
    }

    @Test
    fun delete_downloaded_also_removes_partial_file() = runTest {
        val downloader = downloader()
        val partial = downloader.partialFile("k1").apply {
            parentFile?.mkdirs()
            writeText("A".repeat(10))
        }

        assertTrue(downloader.deleteDownloaded("k1")) // 阶梯 1(无登记):纯清理

        // 断点文件一并删除(设计要求):取消残留的半截文件不得占空间
        assertFalse(partial.exists())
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

    // ---------- 私有工具 ----------

    /** 公共落点目录:Music/M_PLAYER(<29 分支真实落盘;>=29 由假体派生 DATA,不触真文件系统)。 */
    private fun finalPublicDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
        "M_PLAYER",
    )

    /** 公共落点:Music/M_PLAYER/<name>(<29 分支的真实文件;>=29 由假体派生路径,不触真文件系统)。 */
    private fun finalPublicFile(name: String): File = File(finalPublicDir(), name)

    private companion object {
        const val FAKE_BASIC = "Basic ZmFrZTpzZWNyZXQ="

        /**
         * 模拟真实音频体(评审修复 A8):≥512B 且非 HTML/JSON/XML 头,可过错误页黑名单 ——
         * 真实音频不存在 3~6 字节的体量,fixture 必须对齐真实场景。
         */
        val AUDIO_BODY = "AUD" + "0".repeat(600)

        /** 假体首个插入行的确定性 URI(fake provider 的 nextId 从 1 起)。 */
        val FIRST_INSERT_URI: Uri = Uri.parse("content://media/external/audio/media/1")
    }
}
