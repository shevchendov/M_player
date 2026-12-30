package com.mplayer.local.data.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [TrackDownloader] 行为回归(2026-12-30 S1 简化版):引擎为 Context 依赖(Robolectric 供
 * cacheDir)+ 传输/落盘/扫描三注入缝,假体回放不触真网;scope 真实 IO,断言用
 * awaitFlag 轮询(真实时间,非虚拟时钟)。
 *
 * 覆盖:成功落盘登记(A5)、200 错误页黑名单(A8)、非 200 失败、短读失败、
 * 取消收敛(A2 阻塞读打断)、防重复下载、终态恰报一次、文件名清洗。
 */
@RunWith(RobolectricTestRunner::class)
class TrackDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var registry: DownloadRegistry
    private lateinit var publishDir: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        registry = DownloadRegistry(File(tmp.root, "registry.json"))
        publishDir = tmp.newFolder("published")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    // ---------- 假体 ----------

    /** 可编程连接:回放响应码/字节/类型;onClose 供取消用例打断阻塞读。 */
    private class FakeConn(
        private val code: Int,
        private val body: ByteArray,
        private val contentType: String? = "audio/mpeg",
        private val lengthOverride: Long? = null,
        private val onClose: (() -> Unit)? = null,
    ) : DownloadConnection {
        var closed = false
        override fun responseCode() = code
        override fun contentLength() = lengthOverride ?: body.size.toLong()
        override fun contentType() = contentType
        override fun stream(): InputStream = ByteArrayInputStream(body)
        override fun close() {
            closed = true
            onClose?.invoke()
        }
    }

    /** 阻塞流:read 挂在闭锁上,close 时放行(模拟慢网阻塞读被取消强断)。 */
    private class BlockingConn(private val body: ByteArray) : DownloadConnection {
        private val release = CountDownLatch(1)
        private val stream = object : InputStream() {
            override fun read(): Int {
                release.await()
                return -1
            }
        }
        override fun responseCode() = 200
        override fun contentLength() = body.size.toLong()
        override fun contentType(): String? = "audio/mpeg"
        override fun stream(): InputStream = stream
        override fun close() = release.countDown()
    }

    private class FakeTransport(private val script: (String) -> DownloadConnection) : DownloadTransport {
        val opened = mutableListOf<String>()
        override fun open(url: String): DownloadConnection {
            opened += url
            return script(url)
        }
    }

    /** 落盘假体:拷临时文件到 publishDir(模拟 publishToMusic 的真实路径产物)。 */
    private fun publishFake(): (File, com.mplayer.local.data.source.SourceTrack, String?) -> String =
        { temp, track, _ ->
            val target = File(publishDir, "${track.trackId}.bin")
            temp.copyTo(target, overwrite = true)
            temp.delete()
            target.absolutePath
        }

    private fun downloaderOf(transport: FakeTransport) = TrackDownloader(
        context = ApplicationProvider.getApplicationContext<Context>(),
        registry = registry,
        transport = transport,
        scanFilesOrNull = { }, // 假扫描:不触 MediaScanner
        publish = publishFake(),
        scope = scope,
    )

    private fun awaitFlag(get: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!get()) {
            check(System.currentTimeMillis() < deadline) { "awaitFlag 超时" }
            Thread.sleep(10)
        }
    }

    /** 512B+ 伪音频体(过 A8 体积与文件头黑名单):非 HTML/JSON 开头。 */
    private fun audioBody(): ByteArray = ByteArray(1024) { 0x49.toByte() } // "III..."(ID3 邻近域,非标记)

    // ---------- 用例 ----------

    @Test
    fun download_completes_publishes_records_and_converges_once() {
        val transport = FakeTransport { FakeConn(200, audioBody()) }
        val downloader = downloaderOf(transport)
        val track = com.mplayer.local.data.source.SourceTrack("subsonic", "42", "晴天")

        val result = runBlocking { downloader.download("42", track, "http://x/42") }
        assertEquals(TrackDownloader.Result.STARTED, result)

        awaitFlag { "42" in downloader.downloadedKeys() } // 引擎登记完成
        // 终态恰好回报一次:首次快照含 COMPLETED,再次快照键消失(防重复 toast 的引擎保证)
        val snap = downloader.snapshot()
        assertEquals(Phase.COMPLETED, snap["42"]?.phase)
        assertFalse("42" in downloader.snapshot().keys)

        // 落盘产物在 publishDir + 登记路径一致 + 临时文件已清(S1 无断点)
        val path = registry.pathOf("42")!!
        assertTrue(path.startsWith(publishDir.absolutePath))
        assertTrue(File(path).exists())
        assertFalse(downloader.tempFile("42").exists())
    }

    @Test
    fun download_rejects_error_page_as_audio_a8() {
        // 服务器 200 + HTML 错误页(体积也小于阈值):不得落盘为音频
        val transport = FakeTransport { FakeConn(200, "<html>Not Found</html>".toByteArray()) }
        val downloader = downloaderOf(transport)
        val track = com.mplayer.local.data.source.SourceTrack("subsonic", "42", "晴天")

        runBlocking { downloader.download("42", track, "http://x/42") }
        // FAILED 收敛后键即除名(引擎恰报一次);登记与临时文件双双为空
        awaitFlag { "42" !in downloader.snapshot().keys }

        assertNull(registry.pathOf("42"))
        assertTrue(downloader.downloadedKeys().isEmpty())
        // 临时文件清理(S1 无断点)
        assertFalse(downloader.tempFile("42").exists())
    }

    @Test
    fun download_fails_on_non_200() {
        val transport = FakeTransport { FakeConn(404, ByteArray(0)) }
        val downloader = downloaderOf(transport)

        runBlocking { downloader.download("42", com.mplayer.local.data.source.SourceTrack("subsonic", "42", "晴天"), "u") }
        awaitFlag { "42" !in downloader.snapshot().keys }

        assertNull(registry.pathOf("42"))
        assertTrue(downloader.downloadedKeys().isEmpty())
    }

    @Test
    fun download_fails_on_short_read() {
        // Content-Length 声明 2048,实发 1024:传输不完整 → FAILED
        val transport = FakeTransport { FakeConn(200, audioBody(), lengthOverride = 2048) }
        val downloader = downloaderOf(transport)

        runBlocking { downloader.download("42", com.mplayer.local.data.source.SourceTrack("subsonic", "42", "晴天"), "u") }
        awaitFlag { "42" !in downloader.snapshot().keys }

        assertNull(registry.pathOf("42"))
    }

    @Test
    fun cancel_during_transfer_converges_and_removes_state() {
        val transport = FakeTransport { BlockingConn(audioBody()) }
        val downloader = downloaderOf(transport)

        runBlocking { downloader.download("42", com.mplayer.local.data.source.SourceTrack("subsonic", "42", "晴天"), "u") }
        // 等传输真正开始(连接已打开 = worker 在阻塞读)
        awaitFlag { transport.opened.isNotEmpty() }
        downloader.cancel("42")

        // 取消收敛:状态除名 + 登记为空(未完成不落盘)
        awaitFlag { "42" !in downloader.snapshot().keys }
        assertNull(registry.pathOf("42"))
        assertTrue(downloader.downloadedKeys().isEmpty())
    }

    @Test
    fun duplicate_download_is_deduped() {
        val transport = FakeTransport { BlockingConn(audioBody()) }
        val downloader = downloaderOf(transport)
        val track = com.mplayer.local.data.source.SourceTrack("subsonic", "42", "晴天")

        val first = runBlocking { downloader.download("42", track, "u") }
        val second = runBlocking { downloader.download("42", track, "u") }
        assertEquals(TrackDownloader.Result.STARTED, first)
        assertEquals(TrackDownloader.Result.STARTED, second) // 幂等:不二次入队

        // 只打开过一次连接(串行队列内仅一份任务)
        awaitFlag { transport.opened.isNotEmpty() }
        Thread.sleep(50) // 给潜在重复任务留暴露窗口
        assertEquals(1, transport.opened.size)
        downloader.cancel("42")
    }

    @Test
    fun download_after_registry_record_is_skipped() {
        registry.record("42", publishDir.resolve("42.bin").absolutePath)
        val transport = FakeTransport { FakeConn(200, audioBody()) }
        val downloader = downloaderOf(transport)

        val result = runBlocking { downloader.download("42", com.mplayer.local.data.source.SourceTrack("subsonic", "42", "晴天"), "u") }

        assertEquals(TrackDownloader.Result.STARTED, result) // 静默幂等,不报错
        assertTrue(transport.opened.isEmpty()) // 未触网:登记守卫先行
    }

    @Test
    fun deleteDownloaded_removes_file_and_registry() {
        val file = File(publishDir, "42.bin").apply { writeBytes(audioBody()) }
        registry.record("42", file.absolutePath)
        val downloader = downloaderOf(FakeTransport { FakeConn(200, audioBody()) })

        assertTrue(downloader.deleteDownloaded("42"))
        assertFalse(file.exists())
        assertNull(registry.pathOf("42"))
    }

    @Test
    fun deleteDownloaded_with_missing_file_clears_registry_only() {
        registry.record("42", File(publishDir, "gone.bin").absolutePath) // 文件已不在
        val downloader = downloaderOf(FakeTransport { FakeConn(200, audioBody()) })

        assertTrue(downloader.deleteDownloaded("42"))
        assertNull(registry.pathOf("42"))
    }

    @Test
    fun downloadFileName_sanitizes_illegal_chars_and_falls_back() {
        assertEquals(
            "周杰_伦 - 晴天",
            DownloadFileName.from(com.mplayer.local.data.source.SourceTrack("subsonic", "1", "晴天", "周杰/伦")),
        )
        assertEquals(
            "mplayer_42",
            DownloadFileName.from(com.mplayer.local.data.source.SourceTrack("subsonic", "42", "", null)),
        )
    }
}
