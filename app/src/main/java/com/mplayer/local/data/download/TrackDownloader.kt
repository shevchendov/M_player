package com.mplayer.local.data.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.mplayer.local.data.source.SourceTrack
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** 单键下载阶段(S1 简化:无暂停/断点):QUEUED 排队 → DOWNLOADING 下载中 → COMPLETED | FAILED。 */
enum class Phase { QUEUED, DOWNLOADING, COMPLETED, FAILED }

/** 单键下载状态快照;[DownloadState.bytesTotal] <= 0 = 总量未知(UI 守卫,除零不可能发生)。 */
data class DownloadState(val phase: Phase, val bytesSoFar: Long, val bytesTotal: Long)

/**
 * 在线曲目下载引擎(2026-12-30,参考旧版移植 + S1 简化):
 * - 串行队列:恰有一个活跃下载,后来排队;scope **进程级**(SupervisorJob + IO),
 *   下载不随 VM/Activity 销毁而停,只有进程死亡才中断(S1:无断点,重来即可);
 * - 传输:URL 自含认证(Subsonic 直链,原音质 maxBitRate=0,S2),无需鉴权头注入;
 * - 错误页黑名单(A8):服务器对失效直链返回 200 + HTML/JSON → 判非音频 FAILED,
 *   防错误页被当音频落盘(与播放缓存毒缓存同源问题);
 * - 完成落盘(A5,版本分支):API < 29 File API 直拷公共 Music/M_PLAYER;API >= 29
 *   MediaStore 插入(RELATIVE_PATH = Music/M_PLAYER,分区存储免权限),写后回查 DATA;
 *   同名冲突不覆盖,加数字后缀 -1/-2…(DownloadManager 行为);
 *   完成 → MediaScanner 扫描 → **下载的歌自动进乐库**(旧版核心心智);
 * - 删除([deleteDownloaded]):三级阶梯(直删 → MediaStore 回退 → 诚实失败)。
 * - 单写者模型:每键状态的唯一写者是该下载自己的 worker;[cancel] 只置 @Volatile
 *   标志并强断连接(A2:阻塞中的 read 立刻退出),绝不直改状态。
 */
class TrackDownloader(
    context: Context,
    /** 已下载登记表(ServiceLocator 单例注入):完成时 key→path;删除时定位。 */
    private val registry: DownloadRegistry,
    /** 传输缝(评审指定):生产 HttpURLConnection,单测注入假体回放响应,不触真网。 */
    private val transport: DownloadTransport = HttpUrlDownloadTransport(),
    /** MediaScanner 扫描注入缝:单测断言用;null = 走真实扫描。 */
    private val scanFilesOrNull: ((Array<String>) -> Unit)? = null,
    /**
     * 落盘缝(单测注入假体免 Robolectric 媒体库):临时文件 → 公共路径;
     * 生产 = [publishToMusic]。构造后不可变(init 期缺省绑定成员函数)。
     */
    publish: ((temp: File, track: SourceTrack, contentType: String?) -> String)? = null,
    /** 作用域注入点(单测):生产 = 进程级 SupervisorJob + IO。 */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    enum class Result { STARTED, FAILED }

    /** 单键运行态(唯一写者 = worker;[cancelRequested] 为 @Volatile 跨线程意图标志)。 */
    private class DownloadRun {
        @Volatile var phase: Phase = Phase.QUEUED

        @Volatile var bytesSoFar: Long = 0

        @Volatile var bytesTotal: Long = 0

        @Volatile var cancelRequested: Boolean = false
    }

    /** 队列条目:进度键(songId)+ 曲目(完成命名/登记)+ 已解析直链。 */
    private data class Spec(val key: String, val track: SourceTrack, val url: String)

    /** 单次传输的终局走向(worker 收敛分支的内部信号;S1 无暂停分支)。 */
    private enum class Outcome { COMPLETED, CANCELLED, FAILED }

    /** Task 5 泄漏教训:内部一律持有 applicationContext,不滞留外部传入的 context。 */
    private val appContext: Context = context.applicationContext

    /** 落盘函数(init 期绑定:构造默认参数不能引用 this 成员,单测注入点为可空参数)。 */
    private val publishFn: (File, SourceTrack, String?) -> String =
        publish ?: { temp, track, contentType -> publishToMusic(temp, track, contentType) }

    /** MediaScanner 扫描:生产走真实扫描;单测注入记录。 */
    private val scanner: (Array<String>) -> Unit =
        scanFilesOrNull ?: { paths -> MediaScannerConnection.scanFile(appContext, paths, null, null) }

    /** 每键状态机(单写者 = worker;其余只读或置 @Volatile 意图标志)。 */
    private val states = ConcurrentHashMap<String, DownloadRun>()

    /** 每键活动连接:取消从外部强断阻塞读的通道(A2);worker 结束时移除。 */
    private val connections = ConcurrentHashMap<String, DownloadConnection>()

    /** 串行下载队列:恰有一个消费者协程依次处理,后来者排队。 */
    private val queue = Channel<Spec>(Channel.UNLIMITED)

    init {
        // 队列消费者随进程存活;单消费者护体:process 意外抛出绝不能杀死唯一消费者
        // (否则队列里所有后续下载永久滞留 QUEUED)——兜底收敛 FAILED 并继续消费。
        scope.launch {
            for (spec in queue) {
                try {
                    process(spec)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 兜底:connections 残留条目移除(进程级单例 map 只增不减 = 缓慢泄漏)
                    runCatching { connections.remove(spec.key) }
                    states[spec.key]?.phase = Phase.FAILED
                }
            }
        }
    }

    // ---------- 发起 / 取消 / 快照 ----------

    /**
     * 发起下载(调用方在 IO;任意异常收敛 [Result.FAILED] 不向 UI 抛出):
     * - 该键 QUEUED/DOWNLOADING → 幂等去重(查重+建运行态经 compute 按键加锁原子,
     *   防同键并发双击双重入队);登记在案 → 不重复下载;
     * - 入队成功 → [Result.STARTED],进度经 [snapshot] 流出。
     */
    suspend fun download(songId: String, track: SourceTrack, url: String): Result = try {
        val key = songId
        // 登记守卫先行(零残留):若先建运行态再发现已登记,zombie QUEUED 会让
        // 该键此后永远判重、再也无法重下 —— 顺序不可颠倒
        if (key in registry.downloadedKeys()) return Result.STARTED
        var duplicate = false
        states.compute(key) { _, existing ->
            if (existing != null && (existing.phase == Phase.QUEUED || existing.phase == Phase.DOWNLOADING)) {
                duplicate = true
                existing
            } else {
                (existing ?: DownloadRun()).apply {
                    cancelRequested = false
                    phase = Phase.QUEUED
                }
            }
        }
        if (duplicate) return Result.STARTED
        queue.trySend(Spec(key, track, url))
        Result.STARTED
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.FAILED
    }

    /**
     * 取消下载(S1:下载中点按钮 = 取消,替代旧暂停):在途键置意图 + 强断连接
     * (worker 收敛除名);非在途键直接除名。幂等,绝不抛出。
     */
    fun cancel(progressKey: String) {
        val run = states[progressKey] ?: return
        run.cancelRequested = true
        connections[progressKey]?.close()
    }

    /**
     * 单键状态快照(UI 每 500ms 拉取):**终态(COMPLETED/FAILED)恰好回报一次后
     * 即移出活动表** — 之后快照不再含该键,UI 恢复 ⬇、绝不重复 toast。
     */
    fun snapshot(): Map<String, DownloadState> {
        val out = LinkedHashMap<String, DownloadState>()
        for ((key, run) in states) {
            out[key] = DownloadState(run.phase, run.bytesSoFar, run.bytesTotal)
            if (run.phase == Phase.COMPLETED || run.phase == Phase.FAILED) states.remove(key)
        }
        return out
    }

    /** 已下载登记键集合(行尾「✓ 已下载」与防重复下载守卫用;懒校验文件在盘)。 */
    fun downloadedKeys(): Set<String> = registry.downloadedKeys()

    // ---------- 删除已下载 ----------

    /**
     * 删除已下载文件并清理登记(调用方在 IO),三级阶梯、每级各自 try/catch 不外抛:
     * 1. 登记无路径/文件已不在(懒清理尚未触发)→ 纯清理登记返回 true;
     * 2. 直删 [File.delete];失败 → MediaStore 回退(DATA 查行 → 按行删);
     * 3. 删除成功 → 清登记 + 尽力清媒体库旧行(乐库条目立即消失);
     *    再失败 → 返回 false:登记保留,VM 提示走系统文件管理器(诚实失败优于静默丢状态)。
     */
    fun deleteDownloaded(progressKey: String): Boolean {
        val path = registry.pathOf(progressKey)
        if (path == null) {
            registry.remove(progressKey)
            return true
        }
        val file = File(path)
        if (!file.exists()) {
            registry.remove(progressKey)
            return true
        }
        val deletedDirectly = try {
            file.delete()
        } catch (e: Exception) {
            false
        }
        if (deletedDirectly) {
            cleanupAfterDelete(progressKey, path)
            return true
        }
        val deletedViaMediaStore = try {
            deleteViaMediaStore(path)
        } catch (e: Exception) {
            false
        }
        return if (deletedViaMediaStore) {
            cleanupAfterDelete(progressKey, path)
            true
        } else {
            false
        }
    }

    /** 删除成功后的清理:清登记(必须成功)+ 尽力清媒体库旧行(失败不影响删除结果)。 */
    private fun cleanupAfterDelete(progressKey: String, path: String) {
        registry.remove(progressKey)
        try {
            appContext.contentResolver.delete(
                mediaCollection(),
                "${MediaStore.MediaColumns.DATA} = ?",
                arrayOf(path),
            )
        } catch (e: Exception) {
            // 尽力而为:未索引/ROM 差异场景忽略,下次曲库刷新自然对齐
        }
    }

    /** MediaStore 回退删除:按 DATA 查行 → 按行 id 单删;查不到(=0)→ false。 */
    private fun deleteViaMediaStore(path: String): Boolean {
        val collection = mediaCollection()
        val id = appContext.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(path),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else null
        } ?: return false
        return appContext.contentResolver.delete(
            ContentUris.withAppendedId(collection, id),
            null,
            null,
        ) > 0
    }

    /**
     * 媒体库 external files 集合(非 Downloads 子集;MediaStore.Downloads 是 API 29+,
     * minSdk 26 不可引用——与旧版同口径)。
     */
    private fun mediaCollection(): Uri = MediaStore.Files.getContentUri("external")

    // ---------- 串行 worker(单写者) ----------

    /** 队列消费者处理单个任务:入口收敛取消意图 → 传输 → 按终局收敛。 */
    private fun process(spec: Spec) {
        val run = states[spec.key] ?: return // 已被取消收敛除名:无事可做
        if (run.cancelRequested) {
            convergeCancelled(spec.key)
            return
        }
        run.phase = Phase.DOWNLOADING
        val temp = tempFile(spec.key)
        val outcome = try {
            runTransfer(spec, run, temp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 阻塞读被外部 close() 打断也落在这 — 按意图分诊(A2),否则算真失败
            if (run.cancelRequested) Outcome.CANCELLED else Outcome.FAILED
        }
        when (outcome) {
            Outcome.COMPLETED -> convergeCompleted(spec, temp)
            Outcome.CANCELLED -> convergeCancelled(spec.key)
            Outcome.FAILED -> {
                // S1 无断点:失败清临时文件,行尾回退下载键,再点全量重试
                runCatching { temp.delete() }
                run.phase = Phase.FAILED
            }
        }
        connections.remove(spec.key)
    }

    /**
     * 单次传输:打开连接 → 200 校验(本引擎不发 Range,206 等一律失败)→ 逐块写 +
     * 每轮迭代检查取消意图(A2)→ Content-Length 校验(短读 = FAILED)→ 错误页黑名单。
     */
    private fun runTransfer(spec: Spec, run: DownloadRun, temp: File): Outcome {
        val conn = transport.open(spec.url)
        connections[spec.key] = conn
        try {
            if (run.cancelRequested) return Outcome.CANCELLED
            val code = conn.responseCode()
            if (code != HTTP_OK) return Outcome.FAILED
            val contentLength = conn.contentLength()
            // 总量未知(<0,分块响应)= UI 守卫显示;原音质直链正常都带 Content-Length
            run.bytesTotal = if (contentLength >= 0) contentLength else 0L
            run.bytesSoFar = 0L
            val contentType = conn.contentType()
            val input: InputStream = conn.stream()
            temp.parentFile?.mkdirs()
            FileOutputStream(temp, false).use { out ->
                val buf = ByteArray(BUFFER_BYTES)
                var written = 0L
                while (true) {
                    // 每轮迭代先看意图:配合外部 close(),取消毫秒级生效(A2)
                    if (run.cancelRequested) return Outcome.CANCELLED
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    written += n
                    run.bytesSoFar = written
                }
                // 循环出口(EOF)再看一次意图:取消恰好发生在阻塞读结束的瞬间时,意图优先
                if (run.cancelRequested) return Outcome.CANCELLED
                out.flush()
                // 短读 = 传输不完整 → FAILED(S1 无断点:全量重试)
                if (contentLength >= 0 && written < contentLength) return Outcome.FAILED
                // A8 错误页黑名单:200 + 错误 body 不得落盘为"音频"
                if (!looksLikeAudio(temp)) return Outcome.FAILED
            }
            return Outcome.COMPLETED
        } finally {
            runCatching { conn.close() } // 幂等;正常路径也收尾,防句柄泄漏
        }
    }

    /**
     * 错误页黑名单(A8):体积过小(<512B,正常音频不存在)或文件头呈 HTML/JSON/XML
     * 特征判非音频。黑名单制 — 特征不匹配一律放行,零误杀冷门格式。
     */
    private fun looksLikeAudio(file: File): Boolean {
        if (file.length() < MIN_AUDIO_BYTES) return false
        val head = file.inputStream().use { input ->
            val buf = ByteArray(HEAD_PROBE_BYTES)
            val n = input.read(buf)
            if (n <= 0) return false
            String(buf, 0, n, Charsets.US_ASCII).trimStart().lowercase(Locale.ROOT)
        }
        return !(
            head.startsWith("<!doctype") || head.startsWith("<html") ||
                head.startsWith("<?xml") || head.startsWith("<rss") ||
                head.startsWith("{") || head.startsWith("[{")
            )
    }

    /** 完成收敛:落盘公共目录 → MediaScanner → 登记 key→path → COMPLETED(恰报一次)。 */
    private fun convergeCompleted(spec: Spec, temp: File) {
        val run = states[spec.key] ?: return
        // 取消意图优先:用户在传输刚结束时点了取消 → 不再落盘发布
        if (run.cancelRequested) {
            convergeCancelled(spec.key)
            return
        }
        try {
            val publicPath = publishFn(temp, spec.track, null)
            // 扫描失败非致命:文件已落盘,失败不能反悔为 FAILED(登记仍视为致命)
            runCatching { scanner(arrayOf(publicPath)) }
            registry.record(spec.key, publicPath)
            run.phase = Phase.COMPLETED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // S1 无断点:落盘失败清临时文件,FAILED 可全量重试
            runCatching { temp.delete() }
            run.phase = Phase.FAILED
        }
        runCatching { temp.delete() } // 幂等:真实现已删;单测假体可能留残 → 统一收尾
    }

    /** 取消收敛(唯一写者执行):删临时文件 + 除名 — 行尾立即回 ⬇。 */
    private fun convergeCancelled(key: String) {
        runCatching { tempFile(key).delete() }
        states.remove(key)
    }

    // ---------- 完成落盘(A5) ----------

    /**
     * 完成落盘,版本分支:API < 29 File API 直拷(公共 Music/M_PLAYER,WRITE_EXTERNAL
     *_STORAGE 已授);API >= 29 MediaStore 插入(RELATIVE_PATH 分区存储免权限),写后
     * 回查 DATA 记录真实落点。同名冲突不覆盖,加数字后缀。失败上抛 → FAILED。
     * 扩展名取响应 Content-Type(S2 原音质:格式随源文件,可能是 flac/m4a 而非 mp3)。
     */
    private fun publishToMusic(temp: File, track: SourceTrack, contentType: String?): String {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            DIR_NAME,
        )
        dir.mkdirs()
        val ext = extensionOf(contentType)
        val target = uniqueTarget(dir, "${DownloadFileName.from(track)}.$ext")
        return if (Build.VERSION.SDK_INT >= 29) {
            publishViaMediaStore(temp, target)
        } else {
            temp.copyTo(target, overwrite = false)
            temp.delete()
            target.absolutePath
        }
    }

    /**
     * API >= 29 落盘:插入空行(DISPLAY_NAME + RELATIVE_PATH)→ openOutputStream 写入
     * (失败删半成品,不留 0 字节垃圾)→ 回查 DATA(媒体库可能改名,记录真实落点;
     * 回查失败用计算路径兜底)。
     */
    private fun publishViaMediaStore(temp: File, target: File): String {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, target.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeTypeOf(target.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$RELATIVE_DIR/")
        }
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri("external"), values)
            ?: throw IllegalStateException("MediaStore 插入返回 null")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                temp.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("MediaStore 输出流打开失败")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        temp.delete()
        return resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            val idx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            if (c.moveToFirst()) c.getString(idx) else null
        } ?: target.absolutePath
    }

    /** 同名冲突不覆盖:晴天.flac → 晴天-1.flac,再撞 → 晴天-2.flac…(DownloadManager 行为)。 */
    private fun uniqueTarget(dir: File, baseName: String): File {
        var candidate = File(dir, baseName)
        var suffix = 1
        while (candidate.exists()) {
            val dot = baseName.lastIndexOf('.')
            candidate = if (dot > 0) {
                File(dir, "${baseName.substring(0, dot)}-$suffix${baseName.substring(dot)}")
            } else {
                File(dir, "$baseName-$suffix")
            }
            suffix++
        }
        return candidate
    }

    /** 扩展名推导(S2 原音质):显式 MIME 表 → MimeTypeMap 兜底 → mp3 终底。 */
    private fun extensionOf(contentType: String?): String {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: ""
        EXPLICIT_EXT[ct]?.let { return it }
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(ct) ?: "mp3"
    }

    /** 扩展名 → MIME(未知回退 application/octet-stream;媒体库插入必填)。 */
    private fun mimeTypeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    // ---------- 私有工具 ----------

    /**
     * 临时文件:app 私有 `cacheDir/download_tmp/<清洗后的键>-<稳定指纹>`(键含路径字符
     * 必须清洗防目录穿越;指纹 = String.hashCode 固定公式,跨进程稳定)。S1:临时文件
     * 不需要进程死亡存活(无断点),放 cacheDir 系统可回收。internal 仅供单测断言清理。
     */
    internal fun tempFile(progressKey: String): File =
        File(File(appContext.cacheDir, TEMP_DIR), sanitizeKey(progressKey))

    private fun sanitizeKey(key: String): String =
        "${key.replace(ILLEGAL_KEY_CHARS, "_").take(80)}-${Integer.toHexString(key.hashCode())}"

    private companion object {
        const val DIR_NAME = "M_PLAYER"
        const val RELATIVE_DIR = "Music/M_PLAYER"
        const val TEMP_DIR = "download_tmp"

        /** 读写缓冲:64KB 兼顾吞吐与取消响应粒度(64KB 内至少检查一次意图)。 */
        const val BUFFER_BYTES = 64 * 1024

        /** 错误页黑名单(A8):正常音频最小体积阈值与文件头探测字节数。 */
        const val MIN_AUDIO_BYTES = 512
        const val HEAD_PROBE_BYTES = 64

        const val HTTP_OK = 200

        val ILLEGAL_KEY_CHARS = Regex("""[/\\:*?"<>|]""")

        /** 常见音频 MIME → 扩展名(MimeTypeMap 各 ROM 覆盖不齐,显式表兜底)。 */
        val EXPLICIT_EXT = mapOf(
            "audio/mpeg" to "mp3",
            "audio/flac" to "flac",
            "audio/x-flac" to "flac",
            "audio/mp4" to "m4a",
            "audio/aac" to "aac",
            "audio/ogg" to "ogg",
            "audio/opus" to "opus",
            "audio/x-wav" to "wav",
            "audio/wav" to "wav",
            "audio/x-ms-wma" to "wma",
        )
    }
}

/**
 * 下载文件名推导(S2 原音质):「艺术家 - 标题」清洗非法字符(含控制字符防 ext4
 * 非法名);信息缺失回退 mplayer_<trackId>。扩展名由完成落盘按 Content-Type 决定,
 * 此处不拼。同名冲突由 [TrackDownloader] 的 uniqueTarget 加数字后缀,此处不处理。
 */
object DownloadFileName {

    fun from(track: SourceTrack): String {
        val raw = listOf(track.artist, track.title)
            .filterNotNull()
            .joinToString(" - ")
            .ifBlank { "mplayer_${track.trackId}" }
        return sanitize(raw)
    }

    private fun sanitize(name: String): String = name.replace(ILLEGAL_CHARS, "_")

    private val ILLEGAL_CHARS = Regex("""[/\\:*?"<>|\p{Cntrl}]""")
}
