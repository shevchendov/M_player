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
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.SourceTrack
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * 单键下载阶段(状态机):QUEUED 排队 → DOWNLOADING 下载中 → PAUSED 暂停(断点保留)
 * | COMPLETED 完成 | FAILED 失败(断点保留,⬇ 再点自动续传)。终态由 [TrackDownloader.snapshot]
 * 恰好回报一次后移出活动表。
 */
enum class Phase { QUEUED, DOWNLOADING, PAUSED, COMPLETED, FAILED }

/**
 * 单键下载状态快照([TrackDownloader.snapshot] 的返回元素):
 * [DownloadState.bytesTotal] <= 0 = 总量未知(VM 守卫报 0%,除零不可能发生)。
 */
data class DownloadState(val phase: Phase, val bytesSoFar: Long, val bytesTotal: Long)

/**
 * 在线曲目下载器(M3 Round A 引擎重做):App 内下载引擎(HttpURLConnection + Range 断点续传),
 * 取代系统 DownloadManager —— 系统下载器没有暂停 API,无法满足「下载中点 ⏸ 暂停、暂停行点 ▶
 * 断点续传」的用户习惯;App 内引擎还能把进度/暂停态完全收进应用,进程死亡 = 下载中断但断点
 * 保留(filesDir/partial),重启后行尾显示 ▶,点按才续传(不自动跑流量)。
 *
 * 作用域与队列:[scope] 为**进程级**(SupervisorJob + IO),下载不随 VM/Activity 销毁而停,
 * 只有进程死亡才中断;[queue] 串行 —— 恰有一个活跃下载,后来的排队。
 *
 * 单写者模型:每键状态([states])的唯一写者是该下载自己的 worker 协程;VM 经
 * [download]/[pause]/[cancel]/[deleteDownloaded] 只提交**意图**(置 @Volatile 标志/强断连接),
 * 绝不直改下载状态 —— 暂停/取消同时 close 活动连接(评审 A2),阻塞中的 read 立刻退出,
 * worker 在每轮迭代与异常分诊两处收敛意图。
 *
 * 断点正确性(评审 A1):206 = 服务器续传命中,从断点偏移**追加**;200 = 服务器忽略 Range,
 * 半截文件作废**全量重下**(续拼必损坏);Content-Length 校验,短读 = FAILED(断点保留可重试),
 * 恰好读满 = COMPLETED。
 *
 * 完成落盘(评审 A5,版本分支):API < 29 走 File API 直拷公共 Music/M_PLAYER(≤28 已授
 * WRITE_EXTERNAL_STORAGE,manifest maxSdkVersion=29 对齐);API >= 29 走 MediaStore 插入
 * (RELATIVE_PATH = Music/M_PLAYER,分区存储免权限),写后回查 DATA 记录真实路径。
 * 同名冲突一律**不覆盖**,加数字后缀 -1、-2…(原 DownloadManager 的行为)。
 * 完成后 MediaScanner 扫描 + [DownloadRegistry.record] 登记 + 清 pending。
 *
 * 结果模型:UI 只看 [Result] —— resolve 抛 [com.mplayer.local.data.source.SourceException]
 * 或任何意外异常归 FAILED(不抛出);resolve 返回 null(平台不允许该曲)归 NOT_ALLOWED 且不入队。
 *
 * 删除([deleteDownloaded]):三级删除阶梯不变(直删 → MediaStore 回退 → 诚实失败),
 * 另加:无论走哪级都顺带删除该键的断点文件。
 */
class TrackDownloader(
    context: Context,
    private val manager: SourceManager,
    /** 鉴权头注入缝(评审修复 A2):sourceId + 目标 URL —— 实现方据此做同源校验后再发凭证。 */
    private val authHeaderFor: (String, String) -> String? = { _, _ -> null },
    /** 已下载登记表(ServiceLocator 单例注入):入队记 pending(带断点路径),完成记 key→path。 */
    private val registry: DownloadRegistry,
    /** 传输缝(评审指定):生产 HttpURLConnection,单测注入假体回放响应,不触真网。 */
    private val transport: DownloadTransport = HttpUrlDownloadTransport(),
    /** MediaScanner 扫描注入点(单测断言用):null = 走真实扫描。 */
    private val scanFilesOrNull: ((Array<String>) -> Unit)? = null,
    /** 作用域注入点(单测用):生产 = 进程级 SupervisorJob + IO,下载仅随进程死亡而中断。 */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    enum class Result { STARTED, NOT_ALLOWED, FAILED }

    /** 单键运行态:唯一写者是该下载的 worker 协程;暂停/取消意图只置 @Volatile 标志(跨线程可见)。 */
    private class DownloadRun {
        @Volatile var phase: Phase = Phase.QUEUED

        @Volatile var bytesSoFar: Long = 0

        @Volatile var bytesTotal: Long = 0

        @Volatile var pauseRequested: Boolean = false

        @Volatile var cancelRequested: Boolean = false
    }

    /** 队列条目:进度键 + 曲目(完成登记/暂停续记 pending 用)+ 已解析直链。 */
    private data class Spec(val key: String, val track: SourceTrack, val url: String)

    /** 单次传输的终局走向(worker 收敛分支的内部信号)。 */
    private enum class Outcome { COMPLETED, PAUSED, CANCELLED, FAILED }

    /** Task 5 泄漏教训:内部一律持有 applicationContext,不滞留外部传入的 context。 */
    private val appContext: Context = context.applicationContext

    /** MediaScanner 扫描:生产走真实扫描,单测注入记录。 */
    private val scanner: (Array<String>) -> Unit =
        scanFilesOrNull ?: { paths -> MediaScannerConnection.scanFile(appContext, paths, null, null) }

    /** 每键状态机(单写者 = worker;其余只读或置 @Volatile 意图标志)。 */
    private val states = ConcurrentHashMap<String, DownloadRun>()

    /** 每键活动连接:暂停/取消从外部强断阻塞读的通道(评审 A2);worker 结束时移除。 */
    private val connections = ConcurrentHashMap<String, DownloadConnection>()

    /** 串行下载队列:恰有一个消费者协程依次处理,后来者排队(设计强制:同时只有一个活跃下载)。 */
    private val queue = Channel<Spec>(Channel.UNLIMITED)

    init {
        // 队列消费者随进程存活;进程死亡 → scope 取消 → 全部在途下载中断,断点文件保留
        scope.launch {
            for (spec in queue) {
                // 单消费者护栏:process 意外抛出绝不能杀死唯一消费者(SupervisorJob 不保护单子协程,
                // 消费者一死,队列里所有后续下载永久滞留 QUEUED)—— 兜底把该任务收敛为 FAILED
                // (断点保留,⬇ 再点重试)并继续消费;键若已被取消收敛除名则无事可做。
                // 接 Throwable(含 Error)才叫「活过任何东西」;CancellationException 仍须穿透:
                // 作用域取消时循环要正常结束。
                try {
                    process(spec)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 评审修复(建议 4):convergeXxx 中途抛异常时,该键的活动连接条目残留在
                    // connections 里(进程级单例,map 只增不减 → 缓慢泄漏);此处兜底移除
                    runCatching { connections.remove(spec.key) }
                    states[spec.key]?.phase = Phase.FAILED
                }
            }
        }
    }

    // ---------- 发起 / 续传 ----------

    /**
     * 发起下载(调用方在 IO;resolve 含阻塞网络 IO):任何异常收敛为 [Result.FAILED],不向 UI 抛出。
     * - resolve 返回 null(平台不允许该曲)→ [Result.NOT_ALLOWED],不入队;
     * - 该键 QUEUED/DOWNLOADING → 幂等去重,直接返回 [Result.STARTED] 不重复入队;
     * - 该键 PAUSED(断点在)→ **断点续传**:重新解析直链(取新 URL 亦可),worker 从
     *   partial 长度处带 Range 续传;FAILED(断点在)同理 —— ⬇ 再点即自动续传;
     * - [progressKey] 为空(历史调用形态)→ 以 `sourceId:trackId` 派生键跟踪(仍可暂停/续传)。
     *
     * pending 先于返回落盘(带断点路径):入队后立刻进程死亡也能恢复暂停态。
     */
    suspend fun download(track: SourceTrack, progressKey: String? = null): Result = try {
        val url = manager.resolveDownloadUrlFor(track.sourceId, track.trackId)
            ?: return Result.NOT_ALLOWED
        val key = progressKey ?: derivedKey(track)
        // 查重 + 建立运行态必须是原子复合操作(compute 按键加锁):否则同键并发双击
        // 可能双双通过查重 → 双重入队 → 串行 worker 跑两遍,产生重复文件
        var duplicate = false
        states.compute(key) { _, existing ->
            if (existing != null && (existing.phase == Phase.QUEUED || existing.phase == Phase.DOWNLOADING)) {
                duplicate = true
                existing // 在途/排队:幂等去重,保留现运行态
            } else {
                (existing ?: DownloadRun()).apply {
                    pauseRequested = false
                    cancelRequested = false
                    phase = Phase.QUEUED
                }
            }
        }
        if (duplicate) return Result.STARTED
        registry.recordPending(key, track.title, partialFile(key).absolutePath)
        queue.trySend(Spec(key, track, url))
        Result.STARTED
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.FAILED
    }

    // ---------- 暂停 / 取消 / 快照 / 断点恢复 ----------

    /**
     * 暂停下载(幂等意图;QUEUED 也生效 —— worker 入口检查标志,排队任务直接转暂停):
     * 置 [DownloadRun.pauseRequested] **并强断活动连接** —— 阻塞中的 read 立刻退出,
     * worker 保存断点转 PAUSED(评审 A2:只置标志不断流,慢网下响应可能滞后 30s 读超时)。
     * 未知键 no-op,绝不抛出。
     */
    fun pause(progressKey: String) {
        val run = states[progressKey] ?: return
        run.pauseRequested = true
        connections[progressKey]?.close()
    }

    /**
     * 取消下载(幂等,绝不抛出):从队列除名或停止在途(close 流),**删除断点文件**、
     * 清 pending、移除状态。在途/排队键交给唯一写者(worker)收敛;非在途键
     * (暂停/失败/终态未消费/无记录)由本方法直接收敛 —— worker 若因时序竞态已在跑,
     * cancelRequested 照样置上,其下一轮迭代自行收敛,绝不会复活成活跃下载。
     */
    fun cancel(progressKey: String) {
        val run = states[progressKey]
        if (run != null && (run.phase == Phase.QUEUED || run.phase == Phase.DOWNLOADING)) {
            run.cancelRequested = true
            connections[progressKey]?.close()
        } else {
            // 非在途键直接收敛,同样先清盘、后除名(与 convergeCancelled 口径一致)
            run?.cancelRequested = true
            runCatching { partialFile(progressKey).delete() }
            registry.clearPending(progressKey)
            states.remove(progressKey)
        }
    }

    /**
     * 单键状态快照(在线页 ticker 每秒经 VM 切 IO 调):**终态(COMPLETED/FAILED)恰好回报
     * 一次后即移出活动表** —— 之后快照不再含该键(UI 恢复 ⬇/✓,绝不重复 toast);
     * QUEUED/DOWNLOADING/PAUSED 持久在表(暂停行必须持续显示 ▶)。
     * 直接迭代 ConcurrentHashMap(弱一致,迭代期间移除安全),空闲零开销。
     */
    fun snapshot(): Map<String, DownloadState> {
        val out = LinkedHashMap<String, DownloadState>()
        for ((key, run) in states) {
            out[key] = DownloadState(run.phase, run.bytesSoFar, run.bytesTotal)
            if (run.phase == Phase.COMPLETED || run.phase == Phase.FAILED) states.remove(key)
        }
        return out
    }

    /**
     * 断点恢复(在线页 VM init 在 IO 调一次):扫 pending 登记,断点文件在 → 恢复为
     * **PAUSED**(行尾显示 ▶,点按才续传 —— 不自动续传,避免无谓流量/计量网络意外);
     * 断点文件已不在(用户清理/损坏)→ 清 pending,该键回 ⬇ 可重下。v1 旧形态 pending
     * 已在登记表层优雅丢弃(见 [DownloadRegistry.pendingRecords]),此处只见 v2 记录。
     */
    fun restoreInterrupted() {
        for ((key, rec) in registry.pendingRecords()) {
            val partial = File(rec.partialPath)
            if (partial.exists()) {
                states.putIfAbsent(
                    key,
                    DownloadRun().apply {
                        phase = Phase.PAUSED
                        bytesSoFar = partial.length()
                        // 总量未知:重启后首次续传时由响应头校准,UI 守卫报 0%
                    },
                )
            } else {
                registry.clearPending(key)
            }
        }
    }

    /** 已下载登记键集(在线页行尾「✓ 已下载」与防重复下载守卫用)。 */
    fun downloadedKeys(): Set<String> = registry.downloadedKeys()

    // ---------- 删除已下载 ----------

    /**
     * 删除已下载文件并清理登记(调用方在 IO),三级阶梯、每一级外部调用各自 try/catch,异常不外抛:
     * 1. 登记无路径(懒清理过/从未登记)→ 纯清理登记并返回 true(文件本就不在,行尾回 ⬇);
     * 2. 文件在 → 直删 [File.delete](本应用贡献的文件,公共 Music 目录有写权限);失败
     *    → MediaStore 回退:按 `DATA = path` 查出媒体库行 → [ContentResolver.delete](直删失败常见于
     *    媒体库持有句柄/共享存储限制,经媒体库删本应用贡献的行是标准兜底);
     * 3. 删除成功 → 清登记 + 尽力按路径清媒体库旧行(乐库条目立即消失;该步失败不影响结果)。
     * 再失败 → 返回 false:VM 保留 ✓ 并提示「删除失败」,引导用户走系统文件管理器 ——
     * 诚实的失败优于静默丢状态(登记还在,✓ 与文件现状一致)。
     * 另:无论走哪级,该键的**断点文件一并删除**(设计要求;失败尽力而为不阻断主阶梯)。
     */
    fun deleteDownloaded(progressKey: String): Boolean {
        runCatching { partialFile(progressKey).delete() }
        val path = registry.pathOf(progressKey)
        if (path == null) {
            // 登记已无路径:纯清理(幂等),行尾回 ⬇
            registry.remove(progressKey)
            return true
        }
        val file = File(path)
        if (!file.exists()) {
            // 登记陈旧(文件已被外部删除,懒清理尚未触达):同「无路径」纯清理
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
            false // 诚实失败:✓ 保留、toast 提示,可用系统文件管理器删除
        }
    }

    /** 删除成功后的清理:清登记(必须成功)+ 尽力清媒体库旧行(失败不影响删除结果)。 */
    private fun cleanupAfterDelete(progressKey: String, path: String) {
        registry.remove(progressKey)
        try {
            // 直删的文件在媒体库的旧行要等下次扫描才消失:按路径主动清,乐库条目立即消失
            appContext.contentResolver.delete(
                mediaCollection(),
                "${MediaStore.MediaColumns.DATA} = ?",
                arrayOf(path),
            )
        } catch (e: Exception) {
            // 尽力而为:未索引/ROM 差异等场景忽略,下次曲库刷新自然对齐
        }
    }

    /** MediaStore 回退删除:按 `DATA = path` 查行 → 按行 id 单删;查不到/删 0 行 → false。 */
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
     * 媒体库 external files 集合(含 downloads 子集;API 26 起可用 ——
     * MediaStore.Downloads 为 API 29+,minSdk 26 不可引用)。
     */
    private fun mediaCollection(): Uri = MediaStore.Files.getContentUri("external")

    // ---------- 串行 worker(单写者) ----------

    /** 队列消费者处理单个任务:入口先收敛取消/暂停意图,再跑传输,最后按终局收敛状态。 */
    private fun process(spec: Spec) {
        val run = states[spec.key] ?: return // 已被取消收敛除名:无事可做
        if (run.cancelRequested) {
            convergeCancelled(spec.key)
            return
        }
        // 排队任务在启动前被暂停:零连接直接收敛为暂停态 —— 不 open 连接(慢网下可省去
        // 最多 10s 的 connect 超时白等),断点文件此刻不变,pending 照常入档可恢复
        if (run.pauseRequested) {
            convergePaused(spec, partialFile(spec.key))
            return
        }
        run.phase = Phase.DOWNLOADING
        val partial = partialFile(spec.key)
        val outcome = try {
            runTransfer(spec, run, partial)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 阻塞读被外部 close() 打断也落在这里:按意图分诊(评审 A2),否则算真失败
            when {
                run.cancelRequested -> Outcome.CANCELLED
                run.pauseRequested -> Outcome.PAUSED
                else -> Outcome.FAILED
            }
        }
        when (outcome) {
            Outcome.COMPLETED -> convergeCompleted(spec, partial)
            Outcome.PAUSED -> convergePaused(spec, partial)
            Outcome.CANCELLED -> convergeCancelled(spec.key)
            Outcome.FAILED -> run.phase = Phase.FAILED // 断点保留:⬇ 再点自动续传
        }
        connections.remove(spec.key)
    }

    /**
     * 单次传输:打开连接 → 206/200 分诊(评审 A1)→ 逐块读 + 每轮迭代检查意图(评审 A2)
     * → Content-Length 校验(短读 = FAILED 保断点,恰好读满 = 成功)。
     */
    private fun runTransfer(spec: Spec, run: DownloadRun, partial: File): Outcome {
        val resumeFrom = if (partial.exists()) partial.length() else 0L
        val headers = buildMap {
            // 评审修复 A2:带目标 URL 参与鉴权判定 —— 只对配置主机的同源请求发 Basic 凭证
            authHeaderFor(spec.track.sourceId, spec.url)?.let { put(AUTH_HEADER, it) }
        }
        val conn = transport.open(spec.url, headers, resumeFrom)
        connections[spec.key] = conn
        try {
            if (run.cancelRequested) return Outcome.CANCELLED
            if (run.pauseRequested) return Outcome.PAUSED
            val code = conn.responseCode()
            // 206 且确有断点 = 续传命中,追加;其余(200 等)= 全量重下,从 0 截断写
            val append = code == HTTP_PARTIAL && resumeFrom > 0
            val base = if (append) resumeFrom else 0L
            val contentLength = conn.contentLength()
            // 总量 = 基线 + 本次响应长度;Content-Length 缺失(<0)→ 总量未知,UI 守卫报 0%
            run.bytesTotal = if (contentLength >= 0) base + contentLength else 0L
            run.bytesSoFar = base
            val input: InputStream = conn.stream()
            partial.parentFile?.mkdirs()
            FileOutputStream(partial, append).use { out ->
                val buf = ByteArray(BUFFER_BYTES)
                var written = 0L
                while (true) {
                    // 每轮迭代先看意图:配合外部 close(),暂停/取消毫秒级生效(评审 A2)
                    if (run.cancelRequested) return Outcome.CANCELLED
                    if (run.pauseRequested) return Outcome.PAUSED
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    written += n
                    run.bytesSoFar = base + written
                }
                // 循环出口(EOF)再看一次意图:暂停/取消恰好发生在阻塞读结束的瞬间时,
                // 意图优先于短读判定 —— 否则 close 导致的 EOF 会被误判成传输短读 FAILED
                if (run.cancelRequested) return Outcome.CANCELLED
                if (run.pauseRequested) return Outcome.PAUSED
                out.flush()
                // 短读 = 传输不完整:FAILED(断点保留可重试);恰好读满才算成功(评审 A1)
                if (contentLength >= 0 && base + written < run.bytesTotal) return Outcome.FAILED
                // 评审修复 A8:错误页黑名单 —— 服务器对失效直链返回 200 + HTML/JSON/XML
                // 时,字节已污染断点(续传会拼出损坏文件),判 FAILED 并清除断点。
                // 只拒「确定是错误页」的特征,不做音频魔数白名单(零误杀冷门格式)
                if (!looksLikeAudio(partial)) {
                    runCatching { partial.delete() }
                    return Outcome.FAILED
                }
            }
            return Outcome.COMPLETED
        } finally {
            runCatching { conn.close() } // 幂等;正常路径也收尾,防句柄泄漏
        }
    }

    /**
     * 错误页黑名单(评审修复 A8):文件头/体积呈 HTML/JSON/XML 错误页特征或过小(<512B,
     * 正常音频不存在)判非音频。黑名单式 —— 特征不匹配一律放行,保证零误杀。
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

    /** 完成收敛:落盘公共目录 → MediaScanner → 登记 key→path → 清 pending → COMPLETED(恰报一次)。 */
    private fun convergeCompleted(spec: Spec, partial: File) {
        val run = states[spec.key] ?: return
        // 取消意图优先:用户在传输刚结束时点了取消,不再落盘发布(半截文件一并清掉)
        if (run.cancelRequested) {
            convergeCancelled(spec.key)
            return
        }
        try {
            val publicPath = publishToMusic(spec, partial)
            // 扫描失败非致命:文件已落盘,扫描只是让系统媒体库尽快可见 —— 失败不能反悔成
            // FAILED(此时断点已删,重下只会产生重复文件);登记/清 pending 仍视为致命
            runCatching { scanner(arrayOf(publicPath)) }
            registry.record(spec.key, publicPath)
            registry.clearPending(spec.key)
            run.phase = Phase.COMPLETED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 落盘失败:断点保留(FAILED 可重试),绝不能丢用户已下载的字节
            run.phase = Phase.FAILED
        }
    }

    /** 暂停收敛:转 PAUSED(快照持续显示)+ pending 重写断点路径(进程死亡后可恢复暂停态)。 */
    private fun convergePaused(spec: Spec, partial: File) {
        val run = states[spec.key] ?: return
        // 取消意图优先于暂停:取消与暂停收敛竞态时,不能把已取消的键留在暂停表里复活
        if (run.cancelRequested) {
            convergeCancelled(spec.key)
            return
        }
        run.phase = Phase.PAUSED
        registry.recordPending(spec.key, spec.track.title, partial.absolutePath)
    }

    /** 取消收敛(唯一写者执行):删断点文件 + 清 pending + 除名 —— 行尾立即回 ⬇。
     *  顺序有意为先清盘、后除名:外部一旦观察到状态消失(快照无此键),断点必然已删。 */
    private fun convergeCancelled(key: String) {
        runCatching { partialFile(key).delete() }
        registry.clearPending(key)
        states.remove(key)
    }

    // ---------- 完成落盘(评审 A5) ----------

    /**
     * 完成落盘,版本分支:API < 29 File API 直拷(公共 Music/M_PLAYER);API >= 29 MediaStore
     * 插入(RELATIVE_PATH = Music/M_PLAYER,免权限),写后回查 DATA 记录真实路径。
     * 同名冲突不覆盖,数字后缀 -1、-2…(原 DownloadManager 行为);失败上抛 → FAILED 保断点。
     */
    private fun publishToMusic(spec: Spec, partial: File): String {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            DIR_NAME,
        )
        dir.mkdirs()
        val target = uniqueTarget(dir, DownloadFileName.from(spec.url, spec.track.trackId))
        return if (Build.VERSION.SDK_INT >= 29) {
            publishViaMediaStore(partial, target)
        } else {
            // ≤28 已授 WRITE_EXTERNAL_STORAGE(manifest maxSdkVersion=29 对齐),File API 直拷
            partial.copyTo(target, overwrite = false)
            partial.delete()
            target.absolutePath
        }
    }

    /**
     * API >= 29 落盘:插入空行(DISPLAY_NAME + RELATIVE_PATH)→ openOutputStream 写入
     * (失败删半成品行,不留 0 字节垃圾)→ 回查 DATA(媒体库可能改名,记录真实落点;
     * 回查失败用计算路径兜底)。
     */
    private fun publishViaMediaStore(partial: File, target: File): String {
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
                partial.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("MediaStore 输出流打开失败")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        partial.delete()
        return resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            val idx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            if (c.moveToFirst()) c.getString(idx) else null
        } ?: target.absolutePath
    }

    /** 同名冲突不覆盖:晴天.mp3 在 → 晴天-1.mp3,再撞 → 晴天-2.mp3……(原 DownloadManager 行为)。 */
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

    /** 扩展名 → MIME(未知回退 application/octet-stream;媒体库插入必填)。 */
    private fun mimeTypeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    // ---------- 私有工具 ----------

    /**
     * 断点文件:app 私有 `filesDir/partial/<清洗后的键>-<稳定指纹>`(键含 `/`、`:` 等路径字符,
     * 必须清洗防目录穿越;指纹用 String.hashCode —— Java 规范固定公式,跨进程稳定)。
     * 断点只在取消/删除时清,失败与进程死亡均保留。internal 仅供单测直接断言/播种。
     */
    internal fun partialFile(progressKey: String): File =
        File(File(appContext.filesDir, PARTIAL_DIR), sanitizeKey(progressKey))

    private fun sanitizeKey(key: String): String =
        "${key.replace(ILLEGAL_KEY_CHARS, "_").take(80)}-${Integer.toHexString(key.hashCode())}"

    /** 历史调用形态(无进度键)的派生键:与 UI 的 `sourceId:trackId` 规则一致。 */
    private fun derivedKey(track: SourceTrack): String = "${track.sourceId}:${track.trackId}"

    private companion object {
        const val DIR_NAME = "M_PLAYER"
        const val RELATIVE_DIR = "Music/M_PLAYER"
        const val AUTH_HEADER = "Authorization"
        const val PARTIAL_DIR = "partial"

        /** 读写缓冲:64KB 兼顾吞吐与暂停响应粒度(每 64KB 至少检查一次意图)。 */
        const val BUFFER_BYTES = 64 * 1024

        /** 错误页黑名单(评审 A8):正常音频最小体积阈值与文件头探测字节数。 */
        const val MIN_AUDIO_BYTES = 512
        const val HEAD_PROBE_BYTES = 64

        /** HTTP 206 Partial Content:服务器接受 Range,从断点追加。 */
        const val HTTP_PARTIAL = 206

        val ILLEGAL_KEY_CHARS = Regex("""[/\\:*?"<>|]""")
    }
}

/**
 * 下载文件名推导:URL 去 query 取末段并 URL 解码(还原中文/空格);
 * 空/非法回退 "mplayer_<清洗后的 trackId>";统一清洗非法字符,无扩展名补 .mp3。
 * 同名冲突由完成落盘阶段([TrackDownloader] uniqueTarget)加数字后缀,此处不处理。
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

    // 评审修复 A7:追加控制字符(\x00-\x1F、\x7F)——URL 解码产物(如 %00)会让 ext4
    // 文件名非法,落盘恒失败且无可读错误
    private val ILLEGAL_CHARS = Regex("""[/\\:*?"<>|\p{Cntrl}]""")
}
