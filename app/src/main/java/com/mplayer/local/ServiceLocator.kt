package com.mplayer.local

import android.content.Context
import com.mplayer.local.data.db.ALL_MIGRATIONS
import com.mplayer.local.data.db.AppDatabase
import androidx.room.Room
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.mplayer.local.data.download.DownloadRegistry
import com.mplayer.local.data.download.TrackDownloader
import com.mplayer.local.data.source.HttpUrlTransport
import com.mplayer.local.data.subsonic.SubsonicClient
import com.mplayer.local.data.subsonic.SubsonicDefaults
import com.mplayer.local.data.subsonic.SubsonicRepository
import com.mplayer.local.playback.PlaybackController
import java.io.File

/** 手动 DI(设计 §9:单 module 手动 DI 即可)。 */
object ServiceLocator {

    /** 在线播放缓存上限(2026-12-30 设计评审定版):128k 转码 ≈ 1MB/分钟,512MB ≈ 8.5 小时。 */
    private const val SUBSONIC_CACHE_MAX_BYTES = 512L * 1024 * 1024

    @Volatile
    private var database: AppDatabase? = null

    @Volatile
    private var playbackController: PlaybackController? = null

    @Volatile
    private var subsonicRepository: SubsonicRepository? = null

    @Volatile
    private var subsonicCache: SimpleCache? = null

    @Volatile
    private var trackDownloader: TrackDownloader? = null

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

    /**
     * Subsonic 仓库单例(v0.5.0 唯一在线音源):配置来自构建期注入的 [SubsonicDefaults],
     * 未注入时 requireConfig() fail-fast(在线域显式失败,本地域功能不受影响)。
     * applicationContext 在**闭包外**解析(闭包存活于进程级单例,捕获原始 context 参数
     * 会永久滞留首个调用方,Task 5 泄漏教训)。
     */
    fun subsonicRepository(context: Context): SubsonicRepository =
        subsonicRepository ?: synchronized(this) {
            subsonicRepository ?: run {
                val appContext = context.applicationContext
                val (url, user, password) = SubsonicDefaults.requireConfig()
                SubsonicRepository(
                    SubsonicClient(
                        baseUrl = url,
                        user = user,
                        password = password,
                        transport = HttpUrlTransport(),
                    ),
                ).also { subsonicRepository = it }
            }
        }

    /**
     * 在线播放磁盘缓存单例(2026-12-30 缓存功能):SimpleCache 同目录双实例会互踢索引
     * (官方约束),必须进程级唯一——app 单进程(manifest 无 process 声明,复审确认)。
     * 位置 cacheDir/subsonic_media:系统存储紧张时可回收的私有目录,不算用户数据;
     * LRU 自动淘汰零 UI(零设置铁律)。单例随进程存活,不 release(与 database 同款)。
     */
    fun subsonicCache(context: Context): SimpleCache =
        subsonicCache ?: synchronized(this) {
            subsonicCache ?: SimpleCache(
                File(context.applicationContext.cacheDir, "subsonic_media"),
                LeastRecentlyUsedCacheEvictor(SUBSONIC_CACHE_MAX_BYTES),
            ).also { subsonicCache = it }
        }

    /**
     * 下载引擎单例(2026-12-30 下载功能):串行队列随进程存活,Activity/VM 重建不中断;
     * 登记表 = filesDir/download_registry.json(JSON 文件载体,原子替换)。
     * applicationContext 在**闭包外**解析(防泄漏,Task 5 教训,同 subsonicRepository)。
     */
    fun trackDownloader(context: Context): TrackDownloader =
        trackDownloader ?: synchronized(this) {
            trackDownloader ?: run {
                val appContext = context.applicationContext
                TrackDownloader(
                    context = appContext,
                    registry = DownloadRegistry(File(appContext.filesDir, "download_registry.json")),
                )
            }.also { trackDownloader = it }
        }
}
