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
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * 在线曲目下载器(M3 Task 6):复用系统 DownloadManager 把在线曲目下载到应用专属外部目录
 * (getExternalFilesDir(Music)/M_PLAYER),无需存储权限;下载完成后经 MediaScanner 扫描进入
 * MediaStore,曲库下次刷新自然可见。
 *
 * 结果模型:UI 只看 [Result] —— resolve 抛 [com.mplayer.local.data.source.SourceException]
 * 或任何意外异常归 FAILED(不抛出);resolve 返回 null(平台不允许该曲)归 NOT_ALLOWED 且不 enqueue。
 *
 * 完成接收器:构造期在 app context 上注册一次(RECEIVER_NOT_EXPORTED),生产由 ServiceLocator
 * 单例保证进程内只注册一次。收到 ACTION_DOWNLOAD_COMPLETE 后只处理本类发起的 downloadId,
 * 查到成功任务的本地路径后触发 MediaScanner 扫描;广播与查询异常静默忽略,
 * 完成通知由 DownloadManager 自带(VISIBILITY_VISIBLE_NOTIFY_COMPLETED)。
 */
class TrackDownloader(
    context: Context,
    private val manager: SourceManager,
    private val authHeaderFor: (String) -> String? = { null },
) {

    enum class Result { STARTED, NOT_ALLOWED, FAILED }

    /** Task 5 泄漏教训:内部一律持有 applicationContext,不滞留外部传入的 context。 */
    private val appContext: Context = context.applicationContext

    private val downloadManager: DownloadManager =
        appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /** 本类发起过的 downloadId,完成广播先在此过滤,避免误处理未知任务。 */
    private val enqueuedIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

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
     */
    suspend fun download(track: SourceTrack): Result = try {
        val url = manager.resolveDownloadUrlFor(track.sourceId, track.trackId)
            ?: return Result.NOT_ALLOWED
        enqueuedIds.add(enqueueDownload(track, url))
        Result.STARTED
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.FAILED
    }

    /**
     * 查询下载成功任务的本地文件路径(file:// uri 转真实路径);
     * 查不到该任务、任务未成功或查询异常 → null。完成扫描的核心逻辑,可直测。
     */
    fun localPathOf(downloadId: Long): String? = try {
        queryLocalPath(downloadId)
    } catch (e: Exception) {
        null
    }

    // ---------- 私有工具 ----------

    private fun enqueueDownload(track: SourceTrack, url: String): Long {
        val externalMusic = appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            ?: error("外部存储不可用")
        val targetDir = File(externalMusic, DIR_NAME)
        if (!targetDir.exists()) targetDir.mkdirs()
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(track.title)
            .setDescription(track.artist ?: "")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setDestinationUri(
                Uri.fromFile(File(targetDir, DownloadFileName.from(url, track.trackId))),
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

    /**
     * file:// uri → 可扫描的本地绝对路径。
     * 设备上 POSIX 路径 → uri.path 恒有值;非 POSIX 宿主(如 Windows 跑 Robolectric)
     * 的反斜杠路径会被 Uri 当作 authority、path 为空,此时从 schemeSpecificPart 还原,
     * 避免把空串递给 MediaScanner 静默丢扫描。
     */
    private fun localPathOfUri(localUri: String): String? {
        val uri = Uri.parse(localUri)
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
    }
}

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
