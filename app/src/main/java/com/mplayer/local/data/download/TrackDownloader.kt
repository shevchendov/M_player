package com.mplayer.local.data.download

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import androidx.core.content.ContextCompat
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.SourceTrack
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * 在线曲目下载器(M3 Task 6):复用系统 DownloadManager 把在线曲目下载到**公共音乐目录**
 * Music/M_PLAYER(setDestinationInExternalPublicDir,由系统下载进程写入;M3-2 修复:此前落在
 * Android/data/<pkg>/files/Music/M_PLAYER,该应用专属目录被 MediaScanner 排除,下载曲永远
 * 进不了曲库)。注意 API 26~29 上 DownloadProvider 校验**调用方** WRITE_EXTERNAL_STORAGE
 * (manifest 已声明,乐库首启与 READ 同组一并申请);下载完成后经 MediaScanner 扫描进入
 * MediaStore,曲库下次刷新自然可见。公共目录同名文件已存在时 DownloadManager 自动重命名,
 * 无需处理。
 *
 * 结果模型:UI 只看 [Result] —— resolve 抛 [com.mplayer.local.data.source.SourceException]
 * 或任何意外异常归 FAILED(不抛出);resolve 返回 null(平台不允许该曲)归 NOT_ALLOWED 且不 enqueue。
 *
 * 完成接收器:构造期在 app context 上注册一次(RECEIVER_NOT_EXPORTED),生产由 ServiceLocator
 * 单例保证进程内只注册一次。收到 ACTION_DOWNLOAD_COMPLETE 后只处理本类发起的 downloadId,
 * 查到成功任务的本地路径后触发 MediaScanner 扫描;广播与查询异常静默忽略,
 * 完成通知由 DownloadManager 自带(VISIBILITY_VISIBLE_NOTIFY_COMPLETED)。
 *
 * 下载进度(App 内百分比,方案 A):[download] 传 progressKey 时把 downloadId → (进度键, 入队时刻)
 * 记入跟踪表;[progressSnapshot] 由在线页 ticker 每秒调用,查询系统下载器回报百分比给 VM。
 * 终态(成功/失败/任务被清)恰好上报一次后即解除跟踪;真实查询整体 try/catch,
 * 任何 ROM 差异异常都收敛为「查不到」,由宽限期逻辑兜底,单个任务异常不炸整轮轮询。
 */
class TrackDownloader(
    context: Context,
    private val manager: SourceManager,
    private val authHeaderFor: (String) -> String? = { null },
    /** 单任务状态查询注入点(单测用):null = 走真实 DownloadManager 查询(见 [queryStatus])。 */
    private val queryStatusOrNull: ((Long) -> DownloadStatus?)? = null,
    /** 时钟注入点(单测用):入队宽限期判定取当前时刻。 */
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    enum class Result { STARTED, NOT_ALLOWED, FAILED }

    /** Task 5 泄漏教训:内部一律持有 applicationContext,不滞留外部传入的 context。 */
    private val appContext: Context = context.applicationContext

    private val downloadManager: DownloadManager =
        appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /** 本类发起过的 downloadId,完成广播先在此过滤,避免误处理未知任务。 */
    private val enqueuedIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** 进度跟踪表:downloadId → (进度键, 入队时刻)。仅 [download] 带 progressKey 时记录。 */
    private val tracked: ConcurrentHashMap<Long, Enqueued> = ConcurrentHashMap()

    /** 进度跟踪条目:[Enqueued.key] = UI 展示/去重键,[Enqueued.enqueuedAtMs] = 入队时刻(宽限期判定)。 */
    private data class Enqueued(val key: String, val enqueuedAtMs: Long)

    /** 完成广播处理:查成功任务的本地路径 → MediaScanner 扫描(仅胶水,核心在 [localPathOf])。 */
    private val downloadCompleteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id < 0 || id !in enqueuedIds) return
            val path = localPathOf(id) ?: return
            MediaScannerConnection.scanFile(appContext, arrayOf(path), arrayOf("audio/*"), null)
        }
    }

    init {
        // 生产:ServiceLocator 进程级单例 → 构造期注册即进程内一次;app context + NOT_EXPORTED
        ContextCompat.registerReceiver(
            appContext,
            downloadCompleteReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /**
     * 发起下载;任何异常收敛为 [Result.FAILED],不向 UI 抛出。
     * 注意 resolve 含阻塞网络 IO,调用方应放在合适的协程上下文执行。
     * [progressKey] 非空时记录 downloadId → 进度键映射([progressSnapshot] 据此回报百分比);
     * 为空(历史调用方默认)则完全不跟踪进度。
     */
    suspend fun download(track: SourceTrack, progressKey: String? = null): Result = try {
        val url = manager.resolveDownloadUrlFor(track.sourceId, track.trackId)
            ?: return Result.NOT_ALLOWED
        val id = enqueueDownload(track, url)
        enqueuedIds.add(id)
        if (progressKey != null) tracked[id] = Enqueued(progressKey, nowMs())
        Result.STARTED
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.FAILED
    }

    /**
     * 查询下载成功任务的本地文件路径(file:// 转真实路径,content:// 原样透传,见 [localPathOfUri]);
     * 查不到该任务、任务未成功或查询异常 → null。完成扫描的核心逻辑,可直测。
     */
    fun localPathOf(downloadId: Long): String? = try {
        queryLocalPath(downloadId)
    } catch (e: Exception) {
        null
    }

    // ---------- 下载进度(App 内百分比) ----------

    /**
     * 在途下载进度快照:进度键 → 展示百分比。在线页 ticker 每秒调一次(经 VM 切 IO 调度)。
     *
     * 语义与防御:
     * - 快路径:无在途任务直接返回空表,**不做任何查询**(空闲零开销);
     * - 终态恰好上报一次:STATUS_SUCCESSFUL → 100、STATUS_FAILED → -1,上报后立即解除跟踪,
     *   之后快照不再含该键(UI 恢复 ⬇ 图标,绝不重复 toast);
     * - PENDING/RUNNING/PAUSED → 字节比取整并 clamp 0..99:总量未知(真机 ROM 常见 -1/0)时报 0;
     *   终态 100/-1 永不经过除法,除零不可能发生;
     * - 游标为空:入队后 [ENQUEUE_GRACE_MS] 内系统查询可能还看不到任务(入队可见性竞态),
     *   宽限期内跳过该任务不误报;超期仍查不到 → 视为任务已被系统清除,报 -1 并解除跟踪;
     * - 单个任务的查询异常只跳过该任务,不影响其余(直接迭代 ConcurrentHashMap,弱一致,
     *   迭代期间移除安全)。
     *
     * 线程要求:**必须在非主线程调用** —— DownloadManager.query 是 binder 调用,
     * 主线程直呼会卡顿乃至 ANR(VM 侧已包 Dispatchers.IO)。
     */
    fun progressSnapshot(): Map<String, Int> {
        if (tracked.isEmpty()) return emptyMap()
        val snapshot = LinkedHashMap<String, Int>()
        for ((id, enqueued) in tracked) {
            val status = try {
                statusQuery(id)
            } catch (e: Exception) {
                continue // 该任务查询本身抛异常(ROM 差异/测试假体):只跳过它
            }
            if (status == null) {
                // 游标空:宽限期内视为入队可见性竞态,静默跳过;超期 → 任务被清,一次性报失败
                if (nowMs() - enqueued.enqueuedAtMs < ENQUEUE_GRACE_MS) continue
                snapshot[enqueued.key] = PROGRESS_FAILED
                tracked.remove(id)
                continue
            }
            when (status.status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    snapshot[enqueued.key] = PROGRESS_DONE
                    tracked.remove(id)
                }

                DownloadManager.STATUS_FAILED -> {
                    snapshot[enqueued.key] = PROGRESS_FAILED
                    tracked.remove(id)
                }

                else -> {
                    // PENDING/RUNNING/PAUSED:总量未知(≤0)时报 0;否则字节比 clamp 0..99
                    // (Long 运算防溢出,coerce 用 Long 边界,回传 Int 展示值)
                    val percent = if (status.bytesTotal <= 0) {
                        0
                    } else {
                        ((status.bytesSoFar * 100) / status.bytesTotal)
                            .coerceIn(0L, 99L)
                            .toInt()
                    }
                    snapshot[enqueued.key] = percent
                }
            }
        }
        return snapshot
    }

    // ---------- 私有工具 ----------

    private fun enqueueDownload(track: SourceTrack, url: String): Long {
        // 落公共 Music/M_PLAYER(M3-2):系统下载进程直写公共目录,应用无需存储权限;
        // MediaScanner 不排除该目录,扫描后可进曲库
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(track.title)
            .setDescription(track.artist ?: "")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_MUSIC,
                "$DIR_NAME/${DownloadFileName.from(url, track.trackId)}",
            )
        authHeaderFor(track.sourceId)?.let { request.addRequestHeader(AUTH_HEADER, it) }
        return downloadManager.enqueue(request)
    }

    private fun queryLocalPath(downloadId: Long): String? {
        downloadManager.query(DownloadManager.Query().setFilterById(downloadId)).use { cursor ->
            if (!cursor.moveToFirst()) return null
            if (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) !=
                DownloadManager.STATUS_SUCCESSFUL
            ) {
                return null
            }
            val localUri = cursor.getString(
                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI),
            ) ?: return null
            return localPathOfUri(localUri)
        }
    }

    /** 单任务状态查询:注入优先(单测),否则走真实实现。 */
    private fun statusQuery(id: Long): DownloadStatus? {
        val injected = queryStatusOrNull ?: return queryStatus(id)
        return injected(id)
    }

    /**
     * 真实状态实现:DownloadManager 查单任务的 status/已下载字节/总字节;
     * 整体 try/catch,任何异常(ROM 差异、列缺失)收敛为 null,由宽限期逻辑兜底。
     */
    private fun queryStatus(id: Long): DownloadStatus? = try {
        downloadManager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                DownloadStatus(
                    status = cursor.getInt(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS),
                    ),
                    bytesSoFar = cursor.getLong(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                    ),
                    bytesTotal = cursor.getLong(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                    ),
                )
            }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * 本地 uri → 可扫描路径。file://(公共 Music/M_PLAYER 落点的常规形态,真机 DownloadProvider
     * 对 DESTINATION_FILE_URI 上报 file uri)直接取路径;content://(个别系统版本上报媒体 uri)
     * 原样交给 MediaScanner(M3-2 验证口径:Robolectric shadow 的 COLUMN_LOCAL_URI 恒为请求
     * destination 即 file://,content 分支为防御性兜底,单测不可达)。设备上 POSIX 路径 → uri.path
     * 恒有值;非 POSIX 宿主(如 Windows 跑 Robolectric)的反斜杠路径会被 Uri 当作 authority、
     * path 为空,此时从 schemeSpecificPart 还原,避免把空串递给 MediaScanner 静默丢扫描。
     */
    private fun localPathOfUri(localUri: String): String? {
        val uri = Uri.parse(localUri)
        if (uri.scheme == "content") return uri.toString()
        uri.path?.takeIf { it.isNotEmpty() }?.let { return it }
        if (uri.scheme == "file") {
            return uri.schemeSpecificPart
                ?.removePrefix("//")
                ?.takeIf { it.isNotEmpty() }
        }
        return null
    }

    private companion object {
        const val DIR_NAME = "M_PLAYER"
        const val AUTH_HEADER = "Authorization"

        /** 入队可见性宽限期:刚入队的任务在系统查询中可能暂不可见,期间游标空不误报失败。 */
        const val ENQUEUE_GRACE_MS = 10_000L

        /** 进度终态信号:100 = 完成,-1 = 失败(一次性上报后解除跟踪)。 */
        const val PROGRESS_DONE = 100
        const val PROGRESS_FAILED = -1
    }
}

/**
 * 单个下载任务的状态快照(进度查询注入点的返回类型,取值与 DownloadManager.Cursor 列一一对应)。
 * 声明为 `public` 仅为编译约束:公开构造器签名暴露此类型,private/internal 均报
 * EXPOSED_PARAMETER_TYPE;本体只是不可变数据载体,语义仍属模块内实现细节,勿在别处滥用。
 */
data class DownloadStatus(
    val status: Int,
    val bytesSoFar: Long,
    val bytesTotal: Long,
)

/**
 * 下载文件名推导:URL 去 query 取末段并 URL 解码(还原中文/空格);
 * 空/非法回退 "mplayer_<清洗后的 trackId>";统一清洗非法字符,无扩展名补 .mp3。
 * 同名冲突由 DownloadManager 自动加后缀,此处不处理。
 */
object DownloadFileName {

    fun from(url: String, trackId: String): String {
        val raw = runCatching { lastSegmentOf(url) }.getOrDefault("")
        val base = if (raw.isBlank()) "mplayer_${sanitize(trackId)}" else sanitize(raw)
        return if (base.lastIndexOf('.') > 0) base else "$base.mp3"
    }

    /** URL 去 query 后的最后一段并解码;缺失/解码失败交由调用方回退。 */
    private fun lastSegmentOf(url: String): String =
        URLDecoder.decode(url.substringBefore('?').substringAfterLast('/'), "UTF-8").trim()

    private fun sanitize(name: String): String = name.replace(ILLEGAL_CHARS, "_")

    private val ILLEGAL_CHARS = Regex("""[/\\:*?"<>|]""")
}
