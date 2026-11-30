package com.mplayer.local.playback

import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.mplayer.local.ServiceLocator
import com.mplayer.local.data.queue.QueueSnapshotCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 播放前台服务(设计 F2):媒体通知、蓝牙 AVRCP、音频焦点、
 * 拔耳机暂停均由 Media3/MediaSession 机制提供;
 * 启动时从 DB 快照恢复队列,恢复为**暂停态**(设计 F2 断点恢复)。
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var queuePersistence: QueuePersistence? = null

    // ExoPlayer 仅允许在创建线程(主线程)访问:snapshot/restore 的 player 操作必须走 Main;
    // Room suspend DAO 自身切 IO,不会阻塞主线程。
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        mediaSession = MediaSession.Builder(this, player).build()
        queuePersistence = QueuePersistence(
            player,
            ServiceLocator.database(this).queueSnapshotDao(),
            serviceScope,
        )
        serviceScope.launch { restoreQueue(player) }
    }

    private suspend fun restoreQueue(player: Player) {
        val entity = runCatching {
            ServiceLocator.database(this).queueSnapshotDao().load()
        }.getOrNull() ?: return
        val snapshot = QueueSnapshotCodec.decode(entity.payload) ?: return
        val restored = QueueRestore.restore(snapshot, AndroidUriReadable(this)) ?: return

        val items = restored.trackUris.map { MediaItem.fromUri(it) }
        player.repeatMode = restored.repeatMode
        player.shuffleModeEnabled = restored.shuffleOn
        player.setMediaItems(items, restored.currentIndex, restored.positionMs)
        player.prepare()
        // 不调用 play():保持暂停态,等用户点击恢复(设计 F2)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            queuePersistence?.snapshotNow()
            stopSelf()
        }
    }

    override fun onDestroy() {
        queuePersistence?.run {
            snapshotNow()
            release()
        }
        queuePersistence = null
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }
}
