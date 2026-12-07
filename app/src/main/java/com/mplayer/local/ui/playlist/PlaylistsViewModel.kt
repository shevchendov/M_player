package com.mplayer.local.ui.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.db.PlaylistDao
import com.mplayer.local.data.db.PlaylistEntity
import com.mplayer.local.data.db.PlaylistEntryDao
import com.mplayer.local.data.db.PlaylistEntryEntity
import com.mplayer.local.data.db.PlaylistEntryWithTrack
import com.mplayer.local.data.db.TrackEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 播放列表管理(spec F2):
 * 新建(空/全部加入)、改名、删除(CASCADE)、增删条目、整表加入队列。
 * enqueueAll 注入:Task 6 接 PlaybackController.enqueueAll 前,UI 侧临时以「从头播放」等价注入。
 */
class PlaylistsViewModel(
    private val tracksProvider: suspend () -> List<TrackEntity>,
    private val dao: PlaylistDao,
    private val entryDao: PlaylistEntryDao,
    private val enqueueAll: suspend (List<TrackEntity>) -> Unit = {},
) : ViewModel() {

    val playlists: Flow<List<PlaylistEntity>> = dao.all()

    fun entriesWithTracks(playlistId: Long): Flow<List<PlaylistEntryWithTrack>> =
        entryDao.entriesWithTracks(playlistId)

    /** 新建歌单并把当前曲库全部曲目按序加入;返回新歌单 id。 */
    suspend fun createWithAllTracks(name: String): Long {
        val pid = dao.insert(PlaylistEntity(name = name, createdAt = System.currentTimeMillis()))
        val tracks = tracksProvider()
        if (tracks.isNotEmpty()) {
            entryDao.insertAll(tracks.mapIndexed { i, t -> PlaylistEntryEntity(pid, t.id, i) })
        }
        return pid
    }

    suspend fun createEmpty(name: String): Long =
        dao.insert(PlaylistEntity(name = name, createdAt = System.currentTimeMillis()))

    /** UI 用异步包装:新建空歌单,完成后回调(通常导航到详情)。 */
    fun createEmptyAsync(name: String, onCreated: (Long) -> Unit = {}) {
        if (name.isBlank()) return
        viewModelScope.launch { onCreated(createEmpty(name.trim())) }
    }

    /** UI 用异步包装:新建歌单并加入全部曲目,完成后回调。 */
    fun createWithAllTracksAsync(name: String, onCreated: (Long) -> Unit = {}) {
        if (name.isBlank()) return
        viewModelScope.launch { onCreated(createWithAllTracks(name.trim())) }
    }

    fun rename(id: Long, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { dao.rename(id, name.trim()) }
    }

    fun delete(id: Long) {
        viewModelScope.launch { dao.delete(id) } // entries 随外键 CASCADE 删除
    }

    /** 追加单曲到歌单末尾;已存在则 no-op(不移动位置)。 */
    suspend fun addTrack(playlistId: Long, trackId: Long) {
        val existing = entryDao.entriesFor(playlistId)
        if (existing.any { it.trackId == trackId }) return
        val next = (existing.maxOfOrNull { it.position } ?: -1) + 1
        entryDao.insertAll(listOf(PlaylistEntryEntity(playlistId, trackId, next)))
    }

    /** UI 用异步包装:追加单曲,完成后回调(添加到歌单弹层 toast+关层;评审 C1:addTrack 是 suspend,UI 不能直调)。 */
    fun addToPlaylistAsync(playlistId: Long, trackId: Long, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            addTrack(playlistId, trackId)
            onDone()
        }
    }

    /** UI 用异步包装:新建空歌单并加入单曲(弹层「+新建并加入」),完成后回调——单协程保证「加完才 toast/关层」时序。 */
    fun createEmptyAndAddAsync(name: String, trackId: Long, onDone: () -> Unit = {}) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = createEmpty(name.trim())
            addTrack(id, trackId)
            onDone()
        }
    }

    fun removeEntry(playlistId: Long, trackId: Long) {
        viewModelScope.launch { entryDao.delete(playlistId, trackId) } // 剩余 position 保留空洞
    }

    /** 整表加入队列(按 position 序);空歌单 no-op。 */
    suspend fun enqueue(playlistId: Long) {
        val tracks = entryDao.entriesWithTracks(playlistId).first().mapNotNull { it.track }
        if (tracks.isNotEmpty()) enqueueAll(tracks)
    }
}
