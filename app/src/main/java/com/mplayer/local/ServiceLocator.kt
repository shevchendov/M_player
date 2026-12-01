package com.mplayer.local

import android.content.Context
import com.mplayer.local.data.db.ALL_MIGRATIONS
import com.mplayer.local.data.db.AppDatabase
import androidx.room.Room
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
    private var sourceManager: SourceManager? = null

    @Volatile
    private var onlineUriResolver: OnlineUriResolver? = null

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

    /** 音源管理器单例(M3 Task 5;Task 6 下载、Task 7 设置页也消费)。 */
    fun sourceManager(context: Context): SourceManager =
        sourceManager ?: synchronized(this) {
            sourceManager
                ?: SourceManager(
                    SourceConfigStore(context.applicationContext),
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
                ).also { onlineUriResolver = it }
            }
        }
}
