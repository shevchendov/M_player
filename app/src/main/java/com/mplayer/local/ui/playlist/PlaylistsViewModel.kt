package com.mplayer.local.ui.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.db.PlaylistDao
import com.mplayer.local.data.db.PlaylistEntity
import com.mplayer.local.data.db.PlaylistEntryDao
import com.mplayer.local.data.db.PlaylistEntryEntity
import com.mplayer.local.data.db.PlaylistEntryWithTrack
import com.mplayer.local.data.db.PlaylistWithCount
import com.mplayer.local.data.db.TrackEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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

    /** 歌单行带条目数(歌单 Tab R7);既有 [playlists] 流不动(AddToPlaylistSheet/MainActivity 零影响)。 */
    val playlistsWithCount: Flow<List<PlaylistWithCount>> = dao.allWithCount()

    /** 歌单内曲目 id 集(乐库筛选 R2/技术要点);Room flow 自动跟随条目增删。 */
    fun trackIdsIn(playlistId: Long): Flow<Set<Long>> = entryDao.trackIdsIn(playlistId).map { it.toSet() }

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

    /** UI 用异步包装:移出单条(长按滑出 2026-12-08),完成后回调(移出 toast 时序)。 */
    fun removeEntryAsync(playlistId: Long, trackId: Long, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            entryDao.delete(playlistId, trackId)
            onDone()
        }
    }

    /**
     * 批量追加:单遍查重+连续追加,返回 (新增数, 已存在数)——批量 toast 三分支的数据来源。
     * 口径(评审 D3/技术评审点9):added = trackIds 中不在现有条目的数量,existed = size - added;
     * 追加 position 从 max+1 连续递增(对齐 addTrack);输入不重复(乐库选区是 id 集合,详情页 PK 保证)。
     * insertAll 单调用 Room 原子写;REPLACE 冲突副作用:预过滤后并发漏网会删旧插新移动 position(自用可接受)。
     */
    suspend fun addTracks(playlistId: Long, trackIds: List<Long>): Pair<Int, Int> {
        val entries = entryDao.entriesFor(playlistId)
        val existingIds = entries.map { it.trackId }.toSet()
        val newIds = trackIds.filter { it !in existingIds }
        if (newIds.isNotEmpty()) {
            val start = (entries.maxOfOrNull { it.position } ?: -1) + 1
            entryDao.insertAll(newIds.mapIndexed { i, tid -> PlaylistEntryEntity(playlistId, tid, start + i) })
        }
        return newIds.size to (trackIds.size - newIds.size)
    }

    /** 批量移出条目(曲留乐库);剩余 position 保留空洞(对齐 removeEntry)。 */
    suspend fun removeTracks(playlistId: Long, trackIds: List<Long>) {
        trackIds.forEach { entryDao.delete(playlistId, it) }
    }

    /** UI 用异步包装:批量追加,完成后回调(added, existed)(评审 M3:对齐 addToPlaylistAsync 先例)。 */
    fun addTracksAsync(playlistId: Long, trackIds: List<Long>, onDone: (Int, Int) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            val (added, existed) = addTracks(playlistId, trackIds)
            onDone(added, existed)
        }
    }

    /** UI 用异步包装:拉全库曲目(选歌器数据源,加歌 2026-12-08);C1 裁决:suspend 不得 UI 直调。 */
    fun libraryTracksAsync(onLoaded: (List<TrackEntity>) -> Unit = {}) {
        viewModelScope.launch { onLoaded(tracksProvider()) }
    }

    /** UI 用异步包装:批量移出,完成后回调。 */
    fun removeTracksAsync(playlistId: Long, trackIds: List<Long>, onDone: () -> Unit = {}) {
        viewModelScope.launch { removeTracks(playlistId, trackIds); onDone() }
    }

    /** UI 用异步包装:新建空歌单并批量加入(弹层「+新建并加入」批量版);单协程保「加完才 toast/关层」时序。
     *  终审 I-1:isBlank 卫命中也回调 (0, trackIds.size),防调用方 batchWriting 卡「写入中…」禁用
     *  (当前不可达:弹层 enabled = newName.isNotBlank() 保证 trim 后非空;契约显式化)。 */
    fun createEmptyAndAddTracksAsync(name: String, trackIds: List<Long>, onDone: (Int, Int) -> Unit = { _, _ -> }) {
        if (name.isBlank()) {
            onDone(0, trackIds.size)
            return
        }
        viewModelScope.launch {
            val id = createEmpty(name.trim())
            val (added, existed) = addTracks(id, trackIds)
            onDone(added, existed)
        }
    }

    /** 整表加入队列(按 position 序);空歌单 no-op。 */
    suspend fun enqueue(playlistId: Long) {
        val tracks = entryDao.entriesWithTracks(playlistId).first().mapNotNull { it.track }
        if (tracks.isNotEmpty()) enqueueAll(tracks)
    }
}
