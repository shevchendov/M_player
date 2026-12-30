package com.mplayer.local.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [DownloadRegistry] 行为回归:JSON 文件载体(纯 java.io,零 Android 依赖直测)、
 * 幂等登记/移除、懒清理(文件失踪自动对齐)、原子写(半写不损表)。
 */
class DownloadRegistryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var storeFile: File

    @Before
    fun setUp() {
        storeFile = File(tmp.root, "download_registry.json")
    }

    @Test
    fun record_and_readback_persist_across_instances() {
        val registry = DownloadRegistry(storeFile)
        registry.record("42", "/sdcard/Music/M_PLAYER/晴天.mp3")

        // 新实例从盘上读 = 持久化生效(进程重启同路径)
        assertEquals("/sdcard/Music/M_PLAYER/晴天.mp3", DownloadRegistry(storeFile).pathOf("42"))
    }

    @Test
    fun record_is_idempotent_and_value_overwrites() {
        val registry = DownloadRegistry(storeFile)
        registry.record("42", "/a.mp3")
        registry.record("42", "/a.mp3")
        registry.record("42", "/b.mp3")

        assertEquals("/b.mp3", registry.pathOf("42"))
    }

    @Test
    fun remove_is_idempotent() {
        val registry = DownloadRegistry(storeFile)
        registry.record("42", "/a.mp3")
        registry.remove("42")
        registry.remove("42") // 无登记再删:不抛不损表

        assertNull(registry.pathOf("42"))
        assertTrue(DownloadRegistry(storeFile).downloadedKeys().isEmpty())
    }

    @Test
    fun downloadedKeys_lazily_drops_entries_whose_file_vanished() {
        val registry = DownloadRegistry(storeFile)
        val kept = File(tmp.root, "kept.mp3").apply { writeText("x") }
        val gone = File(tmp.root, "gone.mp3").apply { writeText("x") }
        registry.record("1", kept.absolutePath)
        registry.record("2", gone.absolutePath)

        assertTrue(gone.delete()) // 用户经系统文件管理器删除
        assertEquals(setOf("1"), registry.downloadedKeys())

        // 失踪键顺手持久化移除:新实例读到的也是对齐后的表
        assertNull(DownloadRegistry(storeFile).pathOf("2"))
        assertEquals(setOf("1"), DownloadRegistry(storeFile).downloadedKeys())
    }

    @Test
    fun corrupted_store_fails_soft_to_empty_table() {
        storeFile.writeText("{ 不是 JSON ")
        val registry = DownloadRegistry(storeFile)

        assertTrue(registry.downloadedKeys().isEmpty()) // 不崩:丢登记优于崩下载
        registry.record("42", "/a.mp3") // 损表后仍可正常写读
        assertEquals("/a.mp3", registry.pathOf("42"))
    }

    @Test
    fun empty_store_file_reads_as_empty_table() {
        val registry = DownloadRegistry(storeFile)
        assertTrue(registry.downloadedKeys().isEmpty())
        assertFalse(storeFile.exists()) // 惰性建盘:只读不写不落盘
    }
}
