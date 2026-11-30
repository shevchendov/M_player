package com.mplayer.local.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.mplayer.local.data.db.QueueSnapshotDao
import com.mplayer.local.data.db.QueueSnapshotEntity
import com.mplayer.local.data.queue.QueueSnapshot
import com.mplayer.local.data.queue.QueueSnapshotCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 队列快照监听器(设计 F2):
 * - 切歌立即写;进度/循环/随机变化防抖 2s 合并写。
 */
class QueuePersistence(
    private val player: Player,
    private val dao: QueueSnapshotDao,
    private val scope: CoroutineScope,
) {

    private var debounceJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            snapshotNow()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                )
            ) {
                debounceSnapshot()
            }
        }
    }

    init {
        player.addListener(listener)
    }

    fun snapshotNow() {
        scope.launch {
            val uris = (0 until player.mediaItemCount).mapNotNull {
                player.getMediaItemAt(it).localConfiguration?.uri?.toString()
            }
            val snapshot = QueueSnapshot(
                trackUris = uris,
                currentIndex = player.currentMediaItemIndex,
                positionMs = player.currentPosition,
                repeatMode = player.repeatMode,
                shuffleOn = player.shuffleModeEnabled,
            )
            dao.save(
                QueueSnapshotEntity(
                    payload = QueueSnapshotCodec.encode(snapshot),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun debounceSnapshot() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(2_000)
            snapshotNow()
        }
    }

    fun release() {
        debounceJob?.cancel()
        player.removeListener(listener)
    }
}
