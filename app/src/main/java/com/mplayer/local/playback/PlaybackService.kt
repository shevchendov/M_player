package com.mplayer.local.playback

import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.mplayer.local.MainActivity
import com.mplayer.local.ServiceLocator
import com.mplayer.local.data.queue.QueueSnapshotCodec
import com.mplayer.local.data.subsonic.SubsonicDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * 播放前台服务(设计 F2):媒体通知、蓝牙 AVRCP、音频焦点、
 * 拔耳机暂停均由 Media3/MediaSession 机制提供;
 * 启动时从 DB 快照恢复队列,恢复为**暂停态**(设计 F2 断点恢复)。
 * v0.5.0:在线曲 uri = 拼好的 stream URL(长期有效),回归普通 ProgressiveMediaSource
 * 直播 URL——ResolvingDataSource 懒解析管线随旧多源时代拆除。
 * 2026-12-30 缓存功能(三轮评审+对抗性复审通过):数据源层透明渐进缓存——
 * CacheDataSource 套 http 上游(file:// 本地曲走 FileDataSource 分支天然绕过,零代码分支);
 * 缓存键 = id@maxBitRate@t 凭据指纹([cacheKeyFor],R1:改密毒缓存隔离);播放错误
 * 清当前键自愈(R2:服务器删歌残留条目防永久毒缓存)。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var queuePersistence: QueuePersistence? = null

    // ExoPlayer 仅允许在创建线程(主线程)访问:snapshot/restore 的 player 操作必须走 Main;
    // Room suspend DAO 自身切 IO,不会阻塞主线程。
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        // 在线播放磁盘缓存(v0.5.1 设计):ServiceLocator 进程级单例;键见 [cacheKeyFor]
        val cache = ServiceLocator.subsonicCache(this)
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // 评审修复(建议 8):锁屏休眠时保持 CPU/网络唤醒,在线流后台播放不断流
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // 播放管线(2026-12-30 缓存版):CacheDataSource 包 http 上游,命中段走磁盘、
            // 未命中段回源并顺带落盘;file:// 本地曲由 DefaultDataSource 分支处理不进缓存;
            // http 委托 DefaultHttpDataSource:允许跨协议重定向(CF 边缘常见 https→https
            // 换域),UA 与 HttpUrlTransport 一致
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    DefaultDataSource.Factory(
                        this,
                        CacheDataSource.Factory()
                            .setCache(cache)
                            .setUpstreamDataSourceFactory(
                                DefaultHttpDataSource.Factory()
                                    .setUserAgent("M_PLAYER/0.1")
                                    .setAllowCrossProtocolRedirects(true),
                            )
                            .setCacheKeyFactory { dataSpec -> cacheKeyFor(dataSpec.uri) },
                    ),
                ),
            )
            .build()
        // R2 自愈(对抗性复审):服务器删歌 → 200+错误 body 被 200 视为成功缓存 →
        // 该条目永久播不出;播放错误时清当前条目缓存键兜底。removeResource 是磁盘 I/O,
        // 切 IO 线程(与 persistSnapshotBestEffort 同款独立 scope);网络抖动误伤的
        // 部分缓存由重播自然重建,正确性 > 缓存效率
        player.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val uri = player.currentMediaItem?.localConfiguration?.uri ?: return
                    val key = cacheKeyFor(uri)
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        runCatching { cache.removeResource(key) }
                    }
                }
            },
        )
        // Session 侧 player 用队尾环回包装(2026-12-29 修复后半):通知栏/锁屏/蓝牙 AVRCP
        // 的「下一首」由 MediaSession 直达此 player,不经 app 侧 PlaybackController.next()
        val sessionPlayer = QueueEndLoopPlayer(player)
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            // 评审修复(建议 10):通知/锁屏卡片点回 App 的目标 Activity;缺省时部分设备
            // 点媒体通知无反应(setSessionActivity 官方必配项)
            .setSessionActivity(
                android.app.PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    android.app.PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setCallback(
                object : MediaSession.Callback {
                    // 评审修复 A6(埋雷排除):当前 exported="false" 仅本应用可连,此校验恒真;
                    // 若未来按官方模板放开 exported,非本包 controller 在此被拒 ——
                    // 防止外部 app 经 MediaController 注入任意 MediaItem(含 file:// 本地读取)
                    override fun onConnect(
                        session: MediaSession,
                        controller: MediaSession.ControllerInfo,
                    ): MediaSession.ConnectionResult {
                        if (controller.packageName != packageName) {
                            return MediaSession.ConnectionResult.reject()
                        }
                        // media3 1.11:必须用带参 builder —— 无参 ctor 授予的是
                        // SessionCommands.EMPTY + Player.Commands.EMPTY(字节码核实),
                        // 会导致本 app 的 MediaController 读不到 timeline、所有命令被拒
                        // (「僵尸 controller」回归);带参版本继承 session 默认全量命令集
                        return MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
                    }
                },
            )
            .build()
        queuePersistence = QueuePersistence(
            player,
            ServiceLocator.database(this).queueSnapshotDao(),
            serviceScope,
        )
        serviceScope.launch { restoreQueue(player) }
    }

    /**
     * 流 URL 缓存键(设计 R1):`id@maxBitRate@t` 三段。
     * - `t`(凭据指纹 = md5(pass+salt(songId)),依赖 stream salt 确定性派生):
     *   同密码同歌 → 键稳定命中;服务器改密 → t 全变 → 旧键孤儿化被 LRU 淘汰,
     *   毒缓存(200+错误 body)永不命中;
     * - `id`:songId 显式入键,防 12 位 salt 理论撞车(48 位生日界)跨歌污染;
     * - `maxBitRate`:码率入键(当前恒 128,未来若有音质档位不串缓存)。
     * 非流 URL(防御性回落;当前 app 内不存在)→ URI 字符串原样作键。
     */
    private fun cacheKeyFor(uri: Uri): String {
        val id = uri.getQueryParameter("id")
        val token = uri.getQueryParameter("t")
        val rate = uri.getQueryParameter("maxBitRate")
        return if (id != null && token != null && rate != null) "$id@$rate@$token" else uri.toString()
    }

    private suspend fun restoreQueue(player: Player) {
        // 守卫(评审 I6):用户已先点歌/controller 已介入时放弃恢复,避免旧快照顶掉新队列
        if (player.playbackState != Player.STATE_IDLE || player.mediaItemCount > 0) return

        val entity = runCatching {
            ServiceLocator.database(this).queueSnapshotDao().load()
        }.getOrNull() ?: return
        val snapshot = QueueSnapshotCodec.decode(entity.payload) ?: return

        // uri 探测为磁盘 I/O,切 IO 线程(评审 I7);在线 URL 重拼为纯字符串拼接,同场安全;
        // player 变更回 Main。未配置构建(CI 无 Secrets)不重拼:在线条目保留快照原 URL,
        // requireConfig() 的 fail-fast 不进恢复路径(否则恢复流程被配置异常炸掉)
        val restored = withContext(Dispatchers.IO) {
            QueueRestore.restore(
                snapshot,
                AndroidUriReadable(this@PlaybackService),
                streamUrlOf = if (SubsonicDefaults.isConfigured) {
                    { songId -> ServiceLocator.subsonicRepository(this@PlaybackService).streamUrl(songId) }
                } else {
                    null
                },
            )
        } ?: return

        val items = restored.trackUris.mapIndexed { i, uri ->
            val builder = MediaItem.Builder()
                .setUri(uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(restored.titles.getOrNull(i))
                        .setArtist(restored.artists.getOrNull(i))
                        .build(),
                )
            // 在线条目回挂 sub: mediaId(队列快照再捕获用);本地曲不设(Media3 自动生成)
            restored.mediaIds.getOrNull(i)?.let { builder.setMediaId(it) }
            builder.build()
        }
        withContext(Dispatchers.Main) {
            // 回 Main 后再查一次:探测期间用户可能已点歌(I6)
            if (player.playbackState != Player.STATE_IDLE || player.mediaItemCount > 0) return@withContext
            player.repeatMode = restored.repeatMode
            player.shuffleModeEnabled = restored.shuffleOn
            player.setMediaItems(items, restored.currentIndex, restored.positionMs)
            player.prepare()
            // 不调用 play():保持暂停态,等用户点击恢复(设计 F2)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            persistSnapshotBestEffort()
            stopSelf()
        }
    }

    /** 同步读(此刻 player 未释放)+ 异步落库(评审 I5)。
     *  评审修复(建议 2):落库改挂**独立 IO scope** —— onDestroy 后 serviceScope 立即取消,
     *  挂在它上面的落库协程可能未及执行就被取消,快照丢失 = 进程死亡丢进度。 */
    private fun persistSnapshotBestEffort() {
        val persistence = queuePersistence ?: return
        val snapshot = persistence.captureSnapshot() ?: return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { persistence.saveSnapshot(snapshot) }
        }
    }

    override fun onDestroy() {
        persistSnapshotBestEffort()
        queuePersistence?.release()
        queuePersistence = null
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        // 评审修复(建议 2):服务销毁后取消 serviceScope —— restoreQueue 等在途协程不再
        // 操作已 release 的 player(media3 对 released player 写操作未写入 API 契约)
        serviceScope.cancel()
        super.onDestroy()
    }
}

/**
 * Session 侧队尾环回包装(2026-12-29 修复后半,终审 🟡1):通知栏/锁屏/蓝牙 AVRCP 的
 * 「下一首」由 MediaSession 直达本包装 player,不经 app 侧 [PlaybackController.next]。
 * 逻辑与 PlaybackController.next() 镜像:有下一首照跳;队尾按播放模式环回——
 * 顺序/单曲循环回首曲(随机档随机跳排除当前);单曲队列重播自己。
 * 另将 COMMAND_SEEK_TO_NEXT 恒置可用([isCommandAvailable]/[getAvailableCommands] 双覆写):
 * 否则 REPEAT_MODE_OFF 队尾时命令不可用,通知的下一首键被置灰,环回无从触发。
 * 播放模式直接读 player 实际值(repeatMode/shuffleModeEnabled),比镜像状态更权威。
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class QueueEndLoopPlayer(wrapped: Player) : ForwardingPlayer(wrapped) {

    override fun seekToNext() {
        if (hasNextMediaItem()) {
            super.seekToNext()
            return
        }
        val count = mediaItemCount
        if (count <= 0) return
        if (count == 1) {
            seekTo(0, 0)
            return
        }
        if (shuffleModeEnabled) {
            var target = Random.nextInt(count)
            if (target == currentMediaItemIndex) target = (target + 1) % count
            seekTo(target, 0)
        } else {
            seekTo(0, 0)
        }
    }

    /** 命令 8 防御(终审 🟡1):当前无路径直达(字节码核实通知/蓝牙均归到命令 9),但
     *  seekToNextMediaItem 是公开 API——未来新 controller 直接发命令 8 时,未覆写会
     *  委托裸 player 在队尾 no-op,豁口重开。统一归到 seekToNext() 同逻辑。 */
    override fun seekToNextMediaItem() {
        seekToNext()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        command == Player.COMMAND_SEEK_TO_NEXT || super.isCommandAvailable(command)

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon()
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .build()
}
