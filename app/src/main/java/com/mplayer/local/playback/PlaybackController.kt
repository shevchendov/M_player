package com.mplayer.local.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.lyrics.EmbeddedLyricsReader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 播放状态(UI 只读)。 */
data class PlaybackUiState(
    val isPlaying: Boolean = false,
    val currentIndex: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val title: String? = null,
    val artist: String? = null,
    val queueSize: Int = 0,
    /** 当前曲目 sourceUri(歌词 .lrc 查找经 DB 反查 dataPath 用;快照恢复路径兼容)。 */
    val currentUri: String? = null,
)

/**
 * UI → 播放服务的桥(MediaController,设计 F2):
 * UI 层不感知 ExoPlayer,只依赖本类签名。
 */
class PlaybackController(context: Context) {

    private val appContext = context.applicationContext
    private var controller: MediaController? = null

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    /** 当前曲目的内嵌歌词(spec F3;换曲先清空,由 onMetadata 重新填充)。 */
    private val _embeddedLyrics = MutableStateFlow<String?>(null)
    val embeddedLyrics: StateFlow<String?> = _embeddedLyrics.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncState(player)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _embeddedLyrics.value = null
        }

        override fun onMetadata(metadata: Metadata) {
            _embeddedLyrics.value = EmbeddedLyricsReader.extract(metadata)
        }
    }

    suspend fun connect() {
        if (controller != null) return
        return suspendCancellableCoroutine { cont ->
            val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
            val future = MediaController.Builder(appContext, token).buildAsync()
            // 等待期间协程被取消(快速进出 Activity)时释放未完成的 future,防泄漏(评审 minor 4)
            cont.invokeOnCancellation { MediaController.releaseFuture(future) }
            future.addListener({
                runCatching { future.get() }
                    .onSuccess { c ->
                        controller = c
                        c.addListener(listener)
                        syncState(c)
                        if (cont.isActive) cont.resume(Unit)
                    }
                    .onFailure { if (cont.isActive) cont.resume(Unit) }
            }, Runnable::run)
        }
    }

    fun disconnect() {
        controller?.removeListener(listener)
        controller?.release()
        controller = null
    }

    fun playTracks(tracks: List<TrackEntity>, startIndex: Int) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        val items = tracks.map { t ->
            MediaItem.Builder()
                .setUri(t.sourceUri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(t.title)
                        .setArtist(t.artist)
                        .build(),
                )
                .build()
        }
        c.setMediaItems(items, startIndex.coerceIn(0, items.lastIndex), 0)
        c.prepare()
        c.play()
    }

    fun togglePlayPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    fun next() { controller?.seekToNext() }
    fun previous() { controller?.seekToPrevious() }
    fun seekTo(positionMs: Long) { controller?.seekTo(positionMs) }

    /** 播放页轮询:主线程读当前位置写入 state(MediaController 仅主线程访问,台账裁决)。 */
    fun refreshPosition() {
        val c = controller ?: return
        _state.value = _state.value.copy(
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.coerceAtLeast(0),
        )
    }

    /** 队列内移动(越界 no-op 不抛)。 */
    fun moveItem(from: Int, to: Int) {
        val c = controller ?: return
        val count = c.mediaItemCount
        if (from !in 0 until count || to !in 0 until count || from == to) return
        c.moveMediaItem(from, to)
    }

    /** 删除队列指定位置(越界 no-op 不抛)。 */
    fun removeAt(index: Int) {
        val c = controller ?: return
        if (index !in 0 until c.mediaItemCount) return
        c.removeMediaItem(index)
    }

    /** 清空队列(停止播放)。 */
    fun clear() {
        val c = controller ?: return
        c.stop()
        c.clearMediaItems()
    }

    /** 追加到现有队列尾部,不打断当前播放;空列表 no-op。 */
    fun enqueueAll(tracks: List<TrackEntity>) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        val items = tracks.map { t ->
            MediaItem.Builder()
                .setUri(t.sourceUri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(t.title)
                        .setArtist(t.artist)
                        .build(),
                )
                .build()
        }
        c.addMediaItems(items)
        if (!c.isPlaying) {
            // 队列原本为空/停止态:从新段起点开始播
            if (c.mediaItemCount == items.size) c.prepare()
            c.play()
        }
    }

    private fun syncState(player: Player) {
        val item = player.currentMediaItem
        _state.value = PlaybackUiState(
            isPlaying = player.isPlaying,
            currentIndex = player.currentMediaItemIndex,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.coerceAtLeast(0),
            title = item?.mediaMetadata?.title?.toString(),
            artist = item?.mediaMetadata?.artist?.toString(),
            queueSize = player.mediaItemCount,
            currentUri = item?.localConfiguration?.uri?.toString(),
        )
    }
}
