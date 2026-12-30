package com.mplayer.local.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.mplayer.local.ServiceLocator
import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.data.subsonic.SubsonicIds
import com.mplayer.local.lyrics.EmbeddedLyricsReader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.random.Random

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
    /** 当前曲目 mediaId(在线曲 = `sub:<songId>`,歌词在线路由用;本地 = Media3 UUID)。 */
    val currentMediaId: String? = null,
    /** 播放失败提示(M3 Task 5;null=无错误;错误条 UI 由 Task 8 消费)。 */
    val playbackError: String? = null,
    /** 播放模式档位(syncState 由 repeatMode+shuffle 合成;UI 只读,切换走 cyclePlayMode)。 */
    val playMode: PlayMode = PlayMode.SEQUENCE,
)

/** 队列编辑行 UI 模型(队列页用);uri 供 LazyColumn 稳定 key(终审 M1);mediaId 供在线判定。 */
data class QueueItemUi(
    val index: Int,
    val title: String,
    val artist: String?,
    val isCurrent: Boolean,
    val uri: String?,
    /** 在线曲 = `sub:<songId>`;本地曲 = Media3 自动 UUID。 */
    val mediaId: String? = null,
)

/** 队列构建纯函数:isCurrent 标记 + title 缺省 `—`(fake timeline 可测)。 */
fun buildQueueItems(
    count: Int,
    titleAt: (Int) -> String?,
    artistAt: (Int) -> String?,
    currentIndex: Int,
    uriAt: (Int) -> String? = { null },
    mediaIdAt: (Int) -> String? = { null },
): List<QueueItemUi> = (0 until count).map { i ->
    QueueItemUi(
        index = i,
        title = titleAt(i) ?: "—",
        artist = artistAt(i),
        isCurrent = i == currentIndex,
        uri = uriAt(i),
        mediaId = mediaIdAt(i),
    )
}

/**
 * 队列行展示标题(Task 8 纯函数,QueueScreen 渲染调用):
 * mediaId 为 `sub:` 形态(在线曲)→「[在线] <标题|—>」;本地曲原样,标题缺失用 —。
 */
fun queueDisplayTitle(title: String?, mediaId: String?): String {
    val base = title ?: "—"
    return if (mediaId != null && SubsonicIds.fromMediaId(mediaId) != null) "[在线] $base" else base
}

/** 混排入队项(v0.5.0 修订 3:歌单可本地/在线混排):本地/在线二选一。 */
sealed interface PlayEntry {
    data class Local(val track: TrackEntity) : PlayEntry
    data class Online(val track: SourceTrack) : PlayEntry
}

/**
 * 曲库/歌单行是否当前播放曲(高亮判定):currentUri 与行 sourceUri 同源
 * (playTracks 以 sourceUri 建 MediaItem,syncState 回读 toString),字符串精确相等即匹配;
 * 守卫 currentUri 空/blank(未播放、清队列后);在线曲 uri = stream URL,与本地 sourceUri 恒不等。
 */
fun PlaybackUiState.isCurrentTrack(sourceUri: String?): Boolean =
    !currentUri.isNullOrBlank() && currentUri == sourceUri

/** 当前播放曲在曲目列表中的下标(返回列表定位用);不在列表返回 -1。 */
fun currentTrackIndexIn(tracks: List<TrackEntity>, state: PlaybackUiState): Int =
    tracks.indexOfFirst { state.isCurrentTrack(it.sourceUri) }

/** 越界钳制纯函数:move/remove 守卫复用(越界 no-op 不抛)。 */
fun validIndex(index: Int, count: Int): Boolean = index in 0 until count

/** 播放模式三档(UI 消费);与 Media3 两正交开关的映射见 playModeFrom/toPlayerParams。 */
enum class PlayMode {
    SEQUENCE, SHUFFLE, REPEAT_ONE;

    /** 下一档:顺序→随机→单曲循环→顺序。 */
    fun next(): PlayMode = when (this) {
        SEQUENCE -> SHUFFLE
        SHUFFLE -> REPEAT_ONE
        REPEAT_ONE -> SEQUENCE
    }
}

/** 由 player 两开关合成 UI 档位(全函数):ONE 无视 shuffle;shuffle 开 → SHUFFLE(含 ALL+shuffle);余 → SEQUENCE。 */
fun playModeFrom(repeatMode: Int, shuffleOn: Boolean): PlayMode = when {
    repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
    shuffleOn -> PlayMode.SHUFFLE
    else -> PlayMode.SEQUENCE
}

/** 档位写回 player 的完整参数对(repeatMode to shuffleOn):切档时两开关恒双写,防残留。 */
fun PlayMode.toPlayerParams(): Pair<Int, Boolean> = when (this) {
    PlayMode.SEQUENCE -> Player.REPEAT_MODE_OFF to false
    PlayMode.SHUFFLE -> Player.REPEAT_MODE_OFF to true
    PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE to false
}

/** 队列操作抽象(QueueViewModel 依赖;PlaybackController 实现,主线程访问)。 */
interface QueueOps {
    val queueItems: StateFlow<List<QueueItemUi>>

    fun moveItem(from: Int, to: Int)

    fun removeAt(index: Int)

    fun clear()

    fun jumpTo(index: Int)
}

/**
 * UI → 播放服务的桥(MediaController,设计 F2):
 * UI 层不感知 ExoPlayer,只依赖本类签名。
 */
class PlaybackController(
    context: Context,
    /** 在线曲 stream URL 拼接(songId → 直链);测试注入 fake,缺省 null → 生产走 ServiceLocator 单例(见 urlOf)。 */
    private val streamUrlOf: ((songId: String) -> String)? = null,
) : QueueOps {

    private val appContext = context.applicationContext

    /** 在线直链拼接入口:测试注入优先,生产回落 ServiceLocator 单例。 */
    private fun urlOf(songId: String): String =
        streamUrlOf?.invoke(songId) ?: ServiceLocator.subsonicRepository(appContext).streamUrl(songId)

    private var controller: MediaController? = null

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    /** 当前曲目的内嵌歌词(spec F3;换曲先清空,由 onMetadata 重新填充)。 */
    private val _embeddedLyrics = MutableStateFlow<String?>(null)
    val embeddedLyrics: StateFlow<String?> = _embeddedLyrics.asStateFlow()

    private val _queueItems = MutableStateFlow(emptyList<QueueItemUi>())
    override val queueItems: StateFlow<List<QueueItemUi>> = _queueItems.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncState(player)
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_MEDIA_METADATA_CHANGED) ||
                events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
            ) {
                rebuildQueue(player)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _embeddedLyrics.value = null
            clearPlaybackError()
        }

        /** 播放恢复就绪(含 retryCurrent 成功路径)→ 清空错误态(M3 Task 5)。 */
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) clearPlaybackError()
        }

        /** 解析/加载失败(在线直链失效等)→ 置错误态;不自动跳曲,由用户决定重试(Task 8 错误条)。 */
        override fun onPlayerError(error: PlaybackException) {
            handlePlayerError()
        }

        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        override fun onMetadata(metadata: Metadata) {
            _embeddedLyrics.value = EmbeddedLyricsReader.extract(metadata)
        }
    }

    /**
     * 播放错误统一处理(listener.onPlayerError 一行委托,测试可直接打本入口):
     * 置错误态"播放失败"。stream URL 长期有效(token 密码派生),无需直链缓存逐出——
     * 播放失败多为网络抖动/服务器不可达,重试由用户决定。
     */
    internal fun handlePlayerError() {
        _state.value = _state.value.copy(playbackError = "播放失败")
    }

    private fun clearPlaybackError() {
        if (_state.value.playbackError != null) {
            _state.value = _state.value.copy(playbackError = null)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun rebuildQueue(player: Player) {
        _queueItems.value = buildQueueItems(
            count = player.mediaItemCount,
            titleAt = { i -> player.getMediaItemAt(i).mediaMetadata.title?.toString() },
            artistAt = { i -> player.getMediaItemAt(i).mediaMetadata.artist?.toString() },
            currentIndex = player.currentMediaItemIndex,
            uriAt = { i -> player.getMediaItemAt(i).localConfiguration?.uri?.toString() },
            mediaIdAt = { i -> player.getMediaItemAt(i).mediaId },
        )
    }

    private val connectMutex = Mutex()

    suspend fun connect() {
        if (controller != null) return
        // 评审修复(建议 5):首连挂起期间(suspendCancellableCoroutine 等待 future)controller
        // 仍为 null,Activity 旋转重建的第二个组合重入 connect() 会并发建第二个 MediaController
        // future —— 旧 future 完成后的 controller 被覆盖引用,永不 release 且双 listener。
        // Mutex 守卫:后来者等待同一连接,拿到锁时先复查已连即退出。
        connectMutex.withLock {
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
    }

    fun disconnect() {
        controller?.removeListener(listener)
        controller?.release()
        controller = null
    }

    fun playTracks(tracks: List<TrackEntity>, startIndex: Int) =
        playEntries(tracks.map { PlayEntry.Local(it) }, startIndex)

    /**
     * 在线曲入队播放(v0.5.0 Subsonic):委托 [playEntries]。
     */
    fun playSourceTracks(tracks: List<SourceTrack>, startIndex: Int) =
        playEntries(tracks.map { PlayEntry.Online(it) }, startIndex)

    /**
     * 混排入队播放(v0.5.0 修订 3/5:歌单本地/在线混排):空列表 no-op;startIndex 越界钳制。
     * 本地行 = uri 挂 sourceUri(Media3 自动 mediaId);在线行 = **零解析**直接挂 stream URL
     * (id+认证参数本地可拼、长期有效)+ mediaId 挂 `sub:<songId>`。UI 线程安全。
     */
    fun playEntries(entries: List<PlayEntry>, startIndex: Int) {
        val c = controller ?: return
        if (entries.isEmpty()) return
        val items = entries.map { it.toMediaItem() }
        c.setMediaItems(items, startIndex.coerceIn(0, items.lastIndex), 0)
        c.prepare()
        c.play()
    }

    /** 单条混排项 → MediaItem(本地/在线分型;playEntries 与 enqueueEntries 共用)。 */
    private fun PlayEntry.toMediaItem(): MediaItem = when (this) {
        is PlayEntry.Local -> MediaItem.Builder()
            .setUri(track.sourceUri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .build(),
            )
            .build()

        is PlayEntry.Online -> MediaItem.Builder()
            .setUri(urlOf(track.trackId))
            .setMediaId(SubsonicIds.mediaId(track.trackId))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .build(),
            )
            .build()
    }

    /** 错误条「重试」(Task 8 接线):回到当前曲从头播;成功 → STATE_READY 自动清错误态。 */
    fun retryCurrent() {
        val c = controller ?: return
        c.seekTo(c.currentMediaItemIndex, 0)
        c.prepare()
        c.play()
    }

    fun togglePlayPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    /** 下一首:有下一首照跳;**队尾环回**(修 bug 2026-12-29:Media3 REPEAT_MODE_OFF 下
     *  seekToNext 在队尾 no-op,app 内入口共用本方法)。按播放模式:顺序/单曲循环回首曲
     *  (手动环回,顺序模式播完自动停的语义不变);随机档随机跳排除当前;单曲队列重播自己。
     *  通知栏/锁屏/蓝牙的 next 不经此处,走 service 侧 QueueEndLoopPlayer 同逻辑镜像
     *  (PlaybackService.kt,终审 🟡1)。 */
    fun next() {
        val c = controller ?: return
        if (c.hasNextMediaItem()) {
            c.seekToNext()
            return
        }
        val count = c.mediaItemCount
        if (count <= 0) return
        if (count == 1) {
            c.seekTo(0, 0)
            return
        }
        if (_state.value.playMode == PlayMode.SHUFFLE) {
            var target = Random.nextInt(count)
            if (target == c.currentMediaItemIndex) target = (target + 1) % count
            c.seekTo(target, 0)
        } else {
            c.seekTo(0, 0)
        }
    }
    fun previous() { controller?.seekToPrevious() }
    fun seekTo(positionMs: Long) { controller?.seekTo(positionMs) }

    /** 切换播放模式(四档轮转);两开关恒双写,防残留(spec 评审 I2)。 */
    fun cyclePlayMode() {
        val c = controller ?: return
        val (rm, sh) = _state.value.playMode.next().toPlayerParams()
        c.repeatMode = rm
        c.shuffleModeEnabled = sh
    }

    /** 播放页轮询:主线程读当前位置写入 state(MediaController 仅主线程访问,台账裁决)。 */
    fun refreshPosition() {
        val c = controller ?: return
        _state.value = _state.value.copy(
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.coerceAtLeast(0),
        )
    }

    /** 队列内移动(越界 no-op 不抛)。 */
    override fun moveItem(from: Int, to: Int) {
        val c = controller ?: return
        val count = c.mediaItemCount
        if (!validIndex(from, count) || !validIndex(to, count) || from == to) return
        c.moveMediaItem(from, to)
    }

    /** 删除队列指定位置(越界 no-op 不抛)。 */
    override fun removeAt(index: Int) {
        val c = controller ?: return
        if (!validIndex(index, c.mediaItemCount)) return
        c.removeMediaItem(index)
    }

    /** 清空队列(停止播放)。 */
    override fun clear() {
        val c = controller ?: return
        c.stop()
        c.clearMediaItems()
        // 评审修复(建议 7):同步清内嵌歌词 —— 下一首播放前 NowPlaying 仍显示上一首
        // 的内嵌歌词(onMetadata 只在切曲时触发,清空队列不产生 transition 事件)
        _embeddedLyrics.value = null
    }

    /** 跳转到队列指定曲目(切曲,从头播);越界 no-op。 */
    override fun jumpTo(index: Int) {
        val c = controller ?: return
        if (!validIndex(index, c.mediaItemCount)) return
        c.seekTo(index, 0)
        c.play()
    }

    /** 追加到现有队列尾部,不打断当前播放(暂停态保持暂停,终审 M10);空列表 no-op。 */
    fun enqueueAll(tracks: List<TrackEntity>) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        val wasEmpty = c.mediaItemCount == 0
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
        if (wasEmpty) {
            // 队列原本为空:从新段起点开始播;非空时尊重当前暂停态
            c.prepare()
            c.play()
        }
    }

    /** 追加混排段到现有队列尾部(v0.5.0 歌单混排扩展);语义同 [enqueueAll]。 */
    fun enqueueEntries(entries: List<PlayEntry>) {
        val c = controller ?: return
        if (entries.isEmpty()) return
        val wasEmpty = c.mediaItemCount == 0
        c.addMediaItems(entries.map { it.toMediaItem() })
        if (wasEmpty) {
            c.prepare()
            c.play()
        }
    }

    private fun syncState(player: Player) {
        val item = player.currentMediaItem
        // copy 而非重建:onEvents 在 onPlayerError 之后派发,重建会抹掉错误态(保 playbackError)
        _state.value = _state.value.copy(
            isPlaying = player.isPlaying,
            currentIndex = player.currentMediaItemIndex,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.coerceAtLeast(0),
            title = item?.mediaMetadata?.title?.toString(),
            artist = item?.mediaMetadata?.artist?.toString(),
            queueSize = player.mediaItemCount,
            currentUri = item?.localConfiguration?.uri?.toString(),
            currentMediaId = item?.mediaId,
            playMode = playModeFrom(player.repeatMode, player.shuffleModeEnabled),
        )
    }
}
