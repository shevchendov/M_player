package com.mplayer.local.data.download

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 已下载登记表(2026-12-30 下载功能,S1 简化版):songId → 本地文件路径 的持久化映射。
 * 行尾「✓ 已下载」展示与防重复下载守卫用;长按删除入口按它定位文件。
 *
 * 载体改为 **JSON 文件**(旧版 SharedPreferences):纯 java.io 读写,单测可用临时目录
 * 直测(零 Robolectric);写入 = 全量重写 + [File.renameTo] 原子替换(半写不损表)。
 *
 * 线程模型:登记写入来自下载 worker(IO)、删除清理(IO)、VM 装载等多路并发,
 * 全部公开方法**单锁串行**,防「读-改-写-持久化」并发丢更新。
 *
 * 懒清理:[downloadedKeys] 逐条校验 File(path).exists() — 文件被用户经系统文件
 * 管理器删除 → 剔除出返回集合并持久化移除,行尾自动恢复 ⬇ 可再次下载。
 * [pathOf] 不做存在性校验(删除阶梯第一步自判);[remove] 幂等。
 */
class DownloadRegistry(private val storeFile: File) {

    @Serializable
    private data class Table(val downloaded: Map<String, String> = emptyMap())

    private val lock = Any()

    private val json = Json { ignoreUnknownKeys = true }

    /** 登记一条已完成下载:key = songId,value = 公共 Music/M_PLAYER 下真实路径(幂等)。 */
    fun record(key: String, path: String) {
        synchronized(lock) {
            val table = load()
            store(Table(table.downloaded + (key to path)))
        }
    }

    /** 移除登记(幂等):删除成功/文件已不在时调用,行尾恢复未下载态。 */
    fun remove(key: String) {
        synchronized(lock) {
            val table = load()
            if (table.downloaded.containsKey(key)) store(Table(table.downloaded - key))
        }
    }

    /** 查登记路径(删除阶梯用);无登记返回 null。 */
    fun pathOf(key: String): String? = synchronized(lock) { load().downloaded[key] }

    /**
     * 已下载键集合(行尾「✓」与防重复守卫):逐条懒校验文件在盘,
     * 失踪键顺手剔除出表(外部删除 → 登记自动对齐)。
     */
    fun downloadedKeys(): Set<String> = synchronized(lock) {
        val table = load()
        val alive = table.downloaded.filterValues { File(it).exists() }
        if (alive.size != table.downloaded.size) store(Table(alive))
        alive.keys
    }

    // —— 私有:全量读 + 原子写 ——

    private fun load(): Table = runCatching {
        if (storeFile.exists()) json.decodeFromString<Table>(storeFile.readText()) else Table()
    }.getOrDefault(Table()) // 损表 fail-soft:丢登记优于崩下载(可重下,口径同旧版容错)

    private fun store(table: Table) {
        storeFile.parentFile?.mkdirs()
        val tmp = File(storeFile.absolutePath + ".tmp")
        tmp.writeText(json.encodeToString(table))
        if (!tmp.renameTo(storeFile)) {
            // rename 跨 fs 失败兜底:直接覆写(非原子,比丢表好)
            tmp.copyTo(storeFile, overwrite = true)
            tmp.delete()
        }
    }
}
