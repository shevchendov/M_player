package com.mplayer.local

import android.content.Context
import android.util.Base64
import com.mplayer.local.data.db.ALL_MIGRATIONS
import com.mplayer.local.data.db.AppDatabase
import androidx.room.Room
import com.mplayer.local.data.download.DownloadRegistry
import com.mplayer.local.data.download.TrackDownloader
import com.mplayer.local.data.source.HttpUrlTransport
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.playback.OnlineUriResolver
import com.mplayer.local.playback.PlaybackController

/** 手动 DI(设计 §9:单 module 手动 DI 即可)。 */
object ServiceLocator {

    @Volatile
    private var database: AppDatabase? = null

    @Volatile
    private var playbackController: PlaybackController? = null

    @Volatile
    private var sourceConfigStore: SourceConfigStore? = null

    @Volatile
    private var sourceManager: SourceManager? = null

    @Volatile
    private var onlineUriResolver: OnlineUriResolver? = null

    @Volatile
    private var trackDownloader: TrackDownloader? = null

    @Volatile
    private var downloadRegistry: DownloadRegistry? = null

    fun database(context: Context): AppDatabase =
        database ?: synchronized(this) {
            database ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                AppDatabase.NAME,
            )
                .addMigrations(*ALL_MIGRATIONS)
                .build().also { database = it }
        }

    /**
     * 进程级单例(终审 I2):Activity 重建(旋转/深浅色)后复用同一 controller,
     * 队列与连接状态不丢;MediaController 连接随进程存活,不在 Activity dispose 时断开。
     */
    fun playbackController(context: Context): PlaybackController =
        playbackController ?: synchronized(this) {
            playbackController
                ?: PlaybackController(context.applicationContext).also { playbackController = it }
        }

    /** 音源配置仓库单例(M3 Task 6 提取):sourceManager 的默认音源与 trackDownloader 的鉴权共用。 */
    fun sourceConfigStore(context: Context): SourceConfigStore =
        sourceConfigStore ?: synchronized(this) {
            sourceConfigStore
                ?: SourceConfigStore(context.applicationContext).also { sourceConfigStore = it }
        }

    /** 音源管理器单例(M3 Task 5;Task 6 下载、Task 7 设置页也消费)。 */
    fun sourceManager(context: Context): SourceManager =
        sourceManager ?: synchronized(this) {
            sourceManager
                ?: SourceManager(
                    sourceConfigStore(context.applicationContext),
                    HttpUrlTransport(),
                ).also { sourceManager = it }
        }

    /**
     * 在线伪 uri 解析器单例(M3 Task 5):PlaybackService 的 ResolvingDataSource 播放期取用;
     * T7 音源设置变更后调 [OnlineUriResolver.clearCache] 失效直链缓存。
     * 评审 round 1 Important #1:applicationContext 必须在**闭包外**解析——
     * 闭包存活于进程级单例,捕获原始 context 参数会永久滞留首个 PlaybackService。
     */
    fun onlineUriResolver(context: Context): OnlineUriResolver =
        onlineUriResolver ?: synchronized(this) {
            onlineUriResolver ?: run {
                val appContext = context.applicationContext
                OnlineUriResolver(
                    resolve = { sourceId, trackId ->
                        sourceManager(appContext).resolvePlayUrlFor(sourceId, trackId)
                    },
                    // 评审修复(播放 401):直链播放附 per-request 鉴权头 —— 复用与下载/歌词
                    // 相同的同源校验口径,凭证只发配置的 WebDAV 主机
                    httpRequestHeadersFor = { sourceId, url ->
                        webDavAuthHeader(appContext, sourceId, url)
                            ?.let { mapOf("Authorization" to it) }
                            ?: emptyMap()
                    },
                ).also { onlineUriResolver = it }
            }
        }

    /**
     * 曲目下载器单例(M3 Task 6):Task 8 搜索/浏览 UI 的下载入口消费。
     * Task 5 泄漏教训:applicationContext 必须在**闭包外**求值——
     * 闭包存活于进程级单例,捕获原始 context 参数会永久滞留首个调用方。
     */
    fun trackDownloader(context: Context): TrackDownloader =
        trackDownloader ?: synchronized(this) {
            trackDownloader ?: run {
                val appContext = context.applicationContext
                TrackDownloader(
                    context = appContext,
                    manager = sourceManager(appContext),
                    authHeaderFor = { sourceId, url ->
                        webDavAuthHeader(appContext, sourceId, url)
                    },
                    registry = downloadRegistry(appContext),
                ).also { trackDownloader = it }
            }
        }

    /** 已下载登记表单例(行尾三态 + 防重复下载;下载器写、VM 经注入读,共享同一份)。 */
    fun downloadRegistry(context: Context): DownloadRegistry =
        downloadRegistry ?: synchronized(this) {
            downloadRegistry
                ?: DownloadRegistry(context.applicationContext).also { downloadRegistry = it }
        }

    /**
     * WebDAV 源的 Basic 鉴权头(与 WebDavSource 同规则:账密均空 = 未配置 → null);其余源不带头。
     * 评审修复 A2:**目标 URL 必须与配置的 WebDAV 主机同源才发放凭证** ——
     * 否则恶意/被篡改的 trackId(队列快照恢复等途径)会把 NAS 账密打到任意主机。
     * 同源口径:scheme + host + port 全等(默认端口归一化、IPv6 字面量去括号)。
     */
    private fun webDavAuthHeader(appContext: Context, sourceId: String, url: String): String? {
        if (sourceId != WEBDAV_SOURCE_ID) return null
        val store = sourceConfigStore(appContext)
        if (!isSameOrigin(url, store.webDavUrl)) return null
        val user = store.webDavUser
        val password = store.webDavPassword
        if (user.isBlank() && password.isBlank()) return null
        val token = Base64.encodeToString(
            "$user:$password".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )
        return "Basic $token"
    }

    /** scheme+host+port 同源判定;URL 解析失败(脏 trackId)一律视为不同源。 */
    internal fun isSameOrigin(a: String, b: String): Boolean {
        val ua = runCatching { java.net.URL(a) }.getOrNull() ?: return false
        val ub = runCatching { java.net.URL(b) }.getOrNull() ?: return false
        if (ua.protocol != ub.protocol) return false
        // host 统一小写并去 IPv6 括号;默认端口(http=80/https=443)归一化
        fun norm(u: java.net.URL): String =
            u.host.lowercase().trim('[', ']') + ":" +
                (if (u.port == -1) (if (u.protocol == "https") 443 else 80) else u.port)
        return norm(ua) == norm(ub)
    }

    private const val WEBDAV_SOURCE_ID = "webdav"
}
