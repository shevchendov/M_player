package com.mplayer.local.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.mplayer.local.data.db.QueueSnapshotDao
import com.mplayer.local.data.db.QueueSnapshotEntity
import com.mplayer.local.data.queue.QueueSnapshot
import com.mplayer.local.data.queue.QueueSnapshotCodec
import com.mplayer.local.data.source.OnlineTrackId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 队列快照监听器(设计 F2):
 * - 切歌立即写;进度/循环/随机/时间线变化防抖 2s 合并写;
 * - 播放中每 5s 周期性写(否则杀进程丢失整段进度,评审 I4)。
 */
class QueuePersistence(
    private val player: Player,
    private val dao: QueueSnapshotDao,
    private val scope: CoroutineScope,
) {

    private var debounceJob: Job? = null
    private var tickJob: Job? = null

    /**
     * 清空守卫(评审修复 建议 3 自审补强):clearSnapshot 的 deleteAll 与在途 saveSnapshot
     * 同在 IO 线程池并发,顺序不定 —— 清空瞬间恰有在途写时,旧快照可能**晚于删除落库**,
     * 重启时旧队列「复活」。置位后所有落库协程拒绝写入;timeline 重建(非空)时复位。
     */
    @Volatile
    private var cleared = false

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            snapshotNow()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            // 评审修复(建议 3):timeline 变空 = 用户主动清空(clear=stop+clearMediaItems)
            // 或逐条删光 —— 必须删除残留快照,否则重启时旧队列「复活」;空 timeline 无
            // 「瞬时抖动」形态,不会误删有效快照。原 captureSnapshot 的空队列 null 防护
            // 只防「写坏」,防不了「删不掉」。
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                if (player.mediaItemCount == 0) {
                    clearSnapshot()
                    return
                }
                // 队列重建(入队/恢复/替换):解除清空守卫,写路径恢复正常
                cleared = false
            }
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                if (player.isPlaying) startTicker() else stopTicker()
            }
            if (events.containsAny(
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED,
                )
            ) {
                debounceSnapshot()
            }
        }
    }

    init {
        player.addListener(listener)
    }

    /**
     * 同步读 player 组装快照。**必须在 player 所属线程(主线程)调用,
     * 且 player 未释放**(评审 I5:release 后读 player 行为未定义,会以坏数据覆盖好快照)。
     * 空队列返回 null(不落库,避免清掉有效快照)。
     */
    fun captureSnapshot(): QueueSnapshot? {
        if (player.mediaItemCount == 0) return null
        val count = player.mediaItemCount
        val uris = ArrayList<String>(count)
        val titles = ArrayList<String?>(count)
        val artists = ArrayList<String?>(count)
        val mediaIds = ArrayList<String?>(count)
        for (i in 0 until count) {
            val item = player.getMediaItemAt(i)
            uris += item.localConfiguration?.uri?.toString() ?: continue
            titles += item.mediaMetadata.title?.toString()
            artists += item.mediaMetadata.artist?.toString()
            // 仅存在线曲的 src: mediaId;本地曲 Media3 自动生成 UUID,不存(M3 Task 5)
            mediaIds += item.mediaId.takeIf { it.startsWith(OnlineTrackId.MEDIA_PREFIX) }
        }
        return QueueSnapshot(
            trackUris = uris,
            currentIndex = player.currentMediaItemIndex,
            positionMs = player.currentPosition,
            repeatMode = player.repeatMode,
            shuffleOn = player.shuffleModeEnabled,
            titles = titles,
            artists = artists,
            mediaIds = mediaIds,
        )
    }

    /** 落库(纯 I/O,与 player 无关,可在任意线程执行)。 */
    suspend fun saveSnapshot(snapshot: QueueSnapshot) {
        dao.save(
            QueueSnapshotEntity(
                payload = QueueSnapshotCodec.encode(snapshot),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** 常规路径:主线程读 + 异步落库(listener 回调保证主线程)。 */
    fun snapshotNow() {
        val snapshot = captureSnapshot() ?: return
        scope.launch {
            // 落库协程内复查守卫:launch 已在途、clearSnapshot 晚于本 launch 提交时,
            // 入口检查拦不住 —— 必须在真正落库的瞬间再判一次(评审 建议 3 自审补强)
            if (!cleared) saveSnapshot(snapshot)
        }
    }

    private fun startTicker() {
        stopTicker()
        tickJob = scope.launch {
            while (isActive && player.isPlaying) {
                delay(5_000)
                snapshotNow()
            }
        }
    }

    private fun stopTicker() {
        tickJob?.cancel()
        tickJob = null
    }

    private fun debounceSnapshot() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(2_000)
            snapshotNow()
        }
    }

    /** 清空队列后的快照删除(评审修复 建议 3):一并取消在途防抖写,防「先删后写」回填。 */
    fun clearSnapshot() {
        cleared = true // 先置守卫再删:并发在途写以标志为准,两个执行序都安全
        debounceJob?.cancel()
        debounceJob = null
        scope.launch { runCatching { dao.deleteAll() } }
    }

    fun release() {
        stopTicker()
        debounceJob?.cancel()
        player.removeListener(listener)
    }
}
