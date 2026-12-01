package com.mplayer.local.data.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [DownloadRegistry] 持久化测试(SourceConfigStoreTest 同款手法,Robolectric 真 SharedPreferences):
 * - record 读回 / 跨实例持久化 / 幂等覆盖;
 * - 文件被删 → downloadedKeys 剔除 + 移除持久化(懒清理);
 * - pending v2 形态(key→{title, partialPath})读写回、**只读快照不清空**;
 * - v1 旧形态(缺 partialPath)fail-soft 优雅丢弃;remove/clearPending 幂等且持久化,
 *   pathOf 不校验存在性;
 * - 并发锤:双线程各 25 次并发 record,单锁串行下 50 条全在(防「读-改-写-持久化」丢更新);
 * - 脏 JSON → 空表起步不崩(登记表是增强,异常绝不外抛)。
 */
@RunWith(RobolectricTestRunner::class)
class DownloadRegistryTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // 清空避免测试间串扰
        context.getSharedPreferences("download_registry", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    /** 在应用私有目录造一个真实存在的文件(登记表存在性校验用)。 */
    private fun realFile(name: String): File =
        File(context.filesDir, name).apply {
            parentFile?.mkdirs()
            writeText("x")
        }

    @Test
    fun record_then_downloaded_keys_read_back() {
        val registry = DownloadRegistry(context)
        val f1 = realFile("M_PLAYER/a.mp3")
        val f2 = realFile("M_PLAYER/b.mp3")

        registry.record("k1", f1.absolutePath)
        registry.record("k2", f2.absolutePath)

        assertEquals(setOf("k1", "k2"), registry.downloadedKeys())
    }

    @Test
    fun persistence_across_instances() {
        val f = realFile("M_PLAYER/a.mp3")
        DownloadRegistry(context).record("k1", f.absolutePath)

        // 新实例(模拟进程重启)读回
        assertEquals(setOf("k1"), DownloadRegistry(context).downloadedKeys())
    }

    @Test
    fun record_is_idempotent_and_last_path_wins() {
        val registry = DownloadRegistry(context)
        val f1 = realFile("M_PLAYER/a.mp3")
        val f2 = realFile("M_PLAYER/b.mp3")

        registry.record("k1", f1.absolutePath)
        registry.record("k1", f2.absolutePath)

        assertEquals(setOf("k1"), registry.downloadedKeys())
    }

    @Test
    fun deleted_file_is_dropped_and_removal_persisted() {
        val registry = DownloadRegistry(context)
        val kept = realFile("M_PLAYER/keep.mp3")
        val deleted = realFile("M_PLAYER/deleted.mp3")
        registry.record("k1", kept.absolutePath)
        registry.record("k2", deleted.absolutePath)

        // 用户在系统文件管理器删除 k2 的文件 → 懒清理剔除
        assertTrue(deleted.delete())
        assertEquals(setOf("k1"), registry.downloadedKeys())

        // 移除已持久化:新实例不再看到 k2
        assertEquals(setOf("k1"), DownloadRegistry(context).downloadedKeys())
    }

    @Test
    fun pending_record_read_back_without_draining() {
        val registry = DownloadRegistry(context)
        registry.recordPending("k1", "晴天", "/data/partial/k1")
        registry.recordPending("k2", "雾中灯塔", "/data/partial/k2")

        // v2 形态读回:title + partialPath 都在
        assertEquals(
            mapOf(
                "k1" to DownloadRegistry.PendingRecord("晴天", "/data/partial/k1"),
                "k2" to DownloadRegistry.PendingRecord("雾中灯塔", "/data/partial/k2"),
            ),
            registry.pendingRecords(),
        )
        // 只读快照**不清空**(pending 必须存活到完成/取消/恢复消费,读清会让断点恢复失效):
        // 第二次读结果一致
        assertEquals(
            mapOf(
                "k1" to DownloadRegistry.PendingRecord("晴天", "/data/partial/k1"),
                "k2" to DownloadRegistry.PendingRecord("雾中灯塔", "/data/partial/k2"),
            ),
            registry.pendingRecords(),
        )
        // 覆盖写:暂停时重写断点路径取最新值
        registry.recordPending("k1", "晴天", "/data/partial/k1-new")
        assertEquals(
            DownloadRegistry.PendingRecord("晴天", "/data/partial/k1-new"),
            registry.pendingRecords()["k1"],
        )
    }

    @Test
    fun pending_v1_shape_without_partial_path_is_dropped_fail_soft() {
        // v1 旧形态:key → 标题字符串(无 partialPath)—— 升级场景,必须容忍不崩且整条丢弃
        context.getSharedPreferences("download_registry", Context.MODE_PRIVATE)
            .edit()
            .putString("pending", """{"k1":"晴天","k2":"雾中灯塔"}""")
            .apply()

        val registry = DownloadRegistry(context)
        assertTrue(registry.pendingRecords().isEmpty())

        // 丢弃后写入自愈:新形态正常读写
        registry.recordPending("k3", "新歌", "/data/partial/k3")
        assertEquals(
            DownloadRegistry.PendingRecord("新歌", "/data/partial/k3"),
            registry.pendingRecords()["k3"],
        )
    }

    @Test
    fun pending_and_downloaded_are_independent_tables() {
        val registry = DownloadRegistry(context)
        val f = realFile("M_PLAYER/a.mp3")
        registry.record("k1", f.absolutePath)
        registry.recordPending("k1", "晴天", "/data/partial/k1")

        assertEquals(setOf("k1"), registry.downloadedKeys())
        assertEquals(
            DownloadRegistry.PendingRecord("晴天", "/data/partial/k1"),
            registry.pendingRecords()["k1"],
        )
    }

    @Test
    fun remove_is_idempotent_and_persisted() {
        val registry = DownloadRegistry(context)
        val f = realFile("M_PLAYER/a.mp3")
        registry.record("k1", f.absolutePath)
        registry.record("k2", f.absolutePath)

        registry.remove("k1")

        assertEquals(setOf("k2"), registry.downloadedKeys())
        registry.remove("k1") // 幂等:再删一次不崩、不误伤
        assertEquals(setOf("k2"), registry.downloadedKeys())
        // 移除已持久化:新实例(模拟进程重启)不再看到 k1
        assertEquals(setOf("k2"), DownloadRegistry(context).downloadedKeys())
    }

    @Test
    fun clear_pending_is_idempotent_and_persisted() {
        val registry = DownloadRegistry(context)
        registry.recordPending("k1", "晴天", "/data/partial/k1")
        registry.recordPending("k2", "雾中灯塔", "/data/partial/k2")

        registry.clearPending("k1")

        assertEquals(setOf("k2"), registry.pendingRecords().keys)

        registry.clearPending("k1") // 幂等:对已不存在的键再清一次不崩

        // 移除已持久化:新实例(模拟进程重启)验证 k1 不复现
        assertEquals(setOf("k2"), DownloadRegistry(context).pendingRecords().keys)
    }

    @Test
    fun path_of_returns_registered_path_without_existence_check() {
        val registry = DownloadRegistry(context)
        assertNull(registry.pathOf("k1")) // 未登记 → null

        // 登记的路径不校验存在性(删除阶梯第一步由调用方判定文件现状)
        registry.record("k1", "/no/such/file.mp3")
        assertEquals("/no/such/file.mp3", registry.pathOf("k1"))

        // 覆盖登记:取最新值
        registry.record("k1", "/other.mp3")
        assertEquals("/other.mp3", registry.pathOf("k1"))
    }

    @Test
    fun concurrent_record_from_two_threads_all_survive() {
        val registry = DownloadRegistry(context)
        val f = realFile("M_PLAYER/a.mp3")

        // 并发锤:登记表共有五个并发写方(worker/快照/断点恢复/取消/删除),
        // 单锁串行下「读-改-写-持久化」不丢更新 —— 50 条必须全在
        val t1 = Thread { repeat(25) { i -> registry.record("t1-$i", f.absolutePath) } }
        val t2 = Thread { repeat(25) { i -> registry.record("t2-$i", f.absolutePath) } }
        t1.start()
        t2.start()
        t1.join()
        t2.join()

        assertEquals(50, registry.downloadedKeys().size)
    }

    @Test
    fun corrupt_json_starts_from_empty_without_crash() {
        context.getSharedPreferences("download_registry", Context.MODE_PRIVATE)
            .edit()
            .putString("downloaded", "not-a-json{")
            .putString("pending", "][")
            .apply()

        val registry = DownloadRegistry(context)
        assertTrue(registry.downloadedKeys().isEmpty())
        assertTrue(registry.pendingRecords().isEmpty())

        // 脏数据后写入自然覆盖,功能自愈
        val f = realFile("M_PLAYER/a.mp3")
        registry.record("k1", f.absolutePath)
        assertEquals(setOf("k1"), registry.downloadedKeys())
    }
}
