package com.mplayer.local.data.download

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * 已下载登记表:进度键 → 本地文件路径 的持久化映射,以及「已入队、完成未确认」的 pending 记录。
 * 用途:在线页行尾三态(⬇ 未下载 → 百分比 下载中 → ✓ 已下载)与防重复下载守卫
 * (系统下载器对同名文件自动重命名,重复下载只会白白占空间)。
 *
 * 持久化:SharedPreferences("download_registry") + kotlinx-serialization JSON,
 * 与 [com.mplayer.local.data.source.SourceConfigStore] 同款载体(登记表是纯增强,零新依赖);
 * 已下载/分表各存一个 JSON 键,整表读写替换,条目量级 = 下载曲数,无性能顾虑。
 *
 * 线程模型:登记写入来自完成广播(主线程)、进度快照(IO)、对账补录(IO)、取消/删除清理(IO)
 * 等多路并发写方;全部公开方法(含读改写复合操作)走**单锁串行**,
 * 防「读-改-写-持久化」并发丢更新(锁对象为实例内 [lock],非 Mutex —— 广播接收器不可挂起)。
 *
 * 懒清理:[downloadedKeys] 逐条校验 File(path).exists() —— 文件被用户经系统文件管理器删除
 * → 剔除出返回集合并持久化移除,行尾自动恢复 ⬇ 可再次下载;
 * [pathOf] 不做存在性校验(删除阶梯第一步自判),[remove]/[clearPending] 均幂等。
 */
class DownloadRegistry(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 读写互斥锁:登记表无内存缓存,每次读改写均落 prefs,锁保证复合操作原子。 */
    private val lock = Any()

    private val json = Json
    private val entriesSerializer = MapSerializer(String.serializer(), String.serializer())

    /** 登记一条已完成下载:key → 本地路径(幂等,完成广播与进度快照两路冗余双写)。 */
    fun record(key: String, path: String) {
        synchronized(lock) {
            val map = load(KEY_DOWNLOADED)
            map[key] = path
            persist(KEY_DOWNLOADED, map)
        }
    }

    /**
     * 当前已下载的键:逐条校验文件仍存在;文件缺失 → 剔除出返回集合并持久化移除
     * (懒清理,语义见类 KDoc)。
     */
    fun downloadedKeys(): Set<String> = synchronized(lock) {
        val map = load(KEY_DOWNLOADED)
        val missing = map.filterValues { !File(it).exists() }.keys
        if (missing.isNotEmpty()) {
            persist(KEY_DOWNLOADED, map - missing)
        }
        map.keys - missing
    }

    /** 记一条「已入队、完成未确认」:key → 曲目标题。入队路径同步写入,进程死亡后可对账补录。 */
    fun recordPending(key: String, title: String) {
        synchronized(lock) {
            val map = load(KEY_PENDING)
            map[key] = title
            persist(KEY_PENDING, map)
        }
    }

    /**
     * 读出全部 pending 并**清空**(对账入口,防陈旧记录堆积);对账后需保留的条目
     * (无匹配/歧义)由对账方 [TrackDownloader.reconcilePending] 重写回登记表。
     */
    fun pendingRecords(): Map<String, String> = synchronized(lock) {
        val map = load(KEY_PENDING)
        if (map.isNotEmpty()) persist(KEY_PENDING, emptyMap())
        map
    }

    /** 移除一条已下载登记(删除文件成功后的清理);key 不存在 = 幂等无操作。 */
    fun remove(key: String) {
        synchronized(lock) {
            val map = load(KEY_DOWNLOADED)
            if (map.remove(key) != null) persist(KEY_DOWNLOADED, map)
        }
    }

    /** 移除一条 pending(取消下载后的收敛清理);key 不存在 = 幂等无操作。 */
    fun clearPending(key: String) {
        synchronized(lock) {
            val map = load(KEY_PENDING)
            if (map.remove(key) != null) persist(KEY_PENDING, map)
        }
    }

    /**
     * 查登记的本地路径(在线页删除阶梯第一步);未登记 → null。
     * **不做文件存在性校验** —— 删除阶梯由调用方判定文件现状后走对应分支。
     */
    fun pathOf(key: String): String? = synchronized(lock) { load(KEY_DOWNLOADED)[key] }

    // ---------- 私有工具 ----------

    /** 读整表:脏数据/版本差异 → 空表起步(登记表是增强,异常绝不外抛),下次写入自然覆盖。 */
    private fun load(prefKey: String): MutableMap<String, String> = try {
        prefs.getString(prefKey, null)
            ?.let { json.decodeFromString(entriesSerializer, it) }
            ?.toMutableMap()
            ?: mutableMapOf()
    } catch (e: Exception) {
        mutableMapOf()
    }

    private fun persist(prefKey: String, map: Map<String, String>) {
        prefs.edit().putString(prefKey, json.encodeToString(entriesSerializer, map)).apply()
    }

    private companion object {
        const val PREFS_NAME = "download_registry"
        const val KEY_DOWNLOADED = "downloaded"
        const val KEY_PENDING = "pending"
    }
}
