package com.mplayer.local.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.mplayer.local.data.db.TrackEntity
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

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncState(player)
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
        )
    }
}
