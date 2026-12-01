package com.mplayer.local.data.download

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.File
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 已下载登记表:进度键 → 本地文件路径 的持久化映射,以及「已入队、完成未确认」的 pending 记录。
 * 用途:在线页行尾多态(⬇ 未下载 → 百分比+⏸ 下载中 → ▶ 暂停 → ✓ 已下载)与防重复下载守卫。
 *
 * 持久化:SharedPreferences("download_registry") + kotlinx-serialization JSON,
 * 与 [com.mplayer.local.data.source.SourceConfigStore] 同款载体(登记表是纯增强,零新依赖);
 * 已下载表为 key→path 平面 JSON;pending 表为 v2 形态 key→{title, partialPath} 对象
 * (断点文件路径入档,进程死亡后凭它恢复暂停态),**v1 兼容**:旧形态 key→标题字符串
 * 缺 partialPath,加载时 fail-soft 丢弃(与快照 codec 的容错口径一致,绝不因旧版本数据崩)。
 *
 * 线程模型:登记写入来自下载 worker(IO)、快照消费(IO)、断点恢复(IO)、取消/删除清理(IO)
 * 等多路并发写方;全部公开方法(含读改写复合操作)走**单锁串行**,
 * 防「读-改-写-持久化」并发丢更新(锁对象为实例内 [lock],非 Mutex)。
 *
 * 懒清理:[downloadedKeys] 逐条校验 File(path).exists() —— 文件被用户经系统文件管理器删除
 * → 剔除出返回集合并持久化移除,行尾自动恢复 ⬇ 可再次下载;
 * [pathOf] 不做存在性校验(删除阶梯第一步自判),[remove]/[clearPending] 均幂等。
 */
class DownloadRegistry(context: Context) {

    /** pending 记录(v2 形态):曲目标题(展示用)+ 断点文件路径(进程死亡恢复用)。 */
    data class PendingRecord(val title: String, val partialPath: String)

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

    /**
     * 记一条「已入队、完成未确认」:key → (标题, 断点路径)。入队路径同步写入,进程死亡后
     * [TrackDownloader.restoreInterrupted] 凭 [DownloadRegistry.PendingRecord.partialPath]
     * 把该键恢复为暂停态;暂停时也会重写(断点路径即当前 partial 文件)。
     */
    fun recordPending(key: String, title: String, partialPath: String) {
        synchronized(lock) {
            val map = loadPending()
            map[key] = PendingRecord(title, partialPath)
            persistPending(map)
        }
    }

    /**
     * 当前全部 pending 的只读快照(key → 记录);**不清空** —— 旧对账流程已随 DownloadManager
     * 引擎移除,pending 由恢复(读)、完成(clearPending)、取消/删除(clearPending)各自收敛,
     * 断点记录必须存活到动作发生,读清语义会让进程死亡恢复失效。
     */
    fun pendingRecords(): Map<String, PendingRecord> = synchronized(lock) { loadPending() }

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
            val map = loadPending()
            if (map.remove(key) != null) persistPending(map)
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

    /**
     * 读 pending 表(v2 形态 key→{title, partialPath} 对象;逐条 fail-soft 解析):
     * **v1 兼容** —— 旧形态的 key→标题字符串(非对象/缺 partialPath)整条优雅丢弃,
     * 不崩、不误恢复(没有断点路径的记录对本引擎无意义,丢弃后由下载键自然回 ⬇)。
     */
    private fun loadPending(): MutableMap<String, PendingRecord> = try {
        val raw = prefs.getString(KEY_PENDING, null)
        if (raw == null) {
            mutableMapOf()
        } else {
            json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, element) ->
                runCatching {
                    val obj = element.jsonObject
                    val title = obj[FIELD_TITLE]?.jsonPrimitive?.content ?: return@runCatching null
                    val partial = obj[FIELD_PARTIAL]?.jsonPrimitive?.content ?: return@runCatching null
                    key to PendingRecord(title, partial)
                }.getOrNull()
            }.toMap().toMutableMap()
        }
    } catch (e: Exception) {
        mutableMapOf()
    }

    private fun persistPending(map: Map<String, PendingRecord>) {
        val obj = buildJsonObject {
            for ((key, rec) in map) {
                put(
                    key,
                    buildJsonObject {
                        put(FIELD_TITLE, rec.title)
                        put(FIELD_PARTIAL, rec.partialPath)
                    },
                )
            }
        }
        prefs.edit { putString(KEY_PENDING, obj.toString()) }
    }

    private fun persist(prefKey: String, map: Map<String, String>) {
        prefs.edit { putString(prefKey, json.encodeToString(entriesSerializer, map)) }
    }

    private companion object {
        const val PREFS_NAME = "download_registry"
        const val KEY_DOWNLOADED = "downloaded"
        const val KEY_PENDING = "pending"
        const val FIELD_TITLE = "title"
        const val FIELD_PARTIAL = "partialPath"
    }
}
