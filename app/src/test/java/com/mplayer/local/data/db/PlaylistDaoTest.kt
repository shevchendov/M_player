package com.mplayer.local.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.playback.PlayEntry
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.ui.playlist.PlaylistsViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaylistDaoTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun insertTracks(count: Int): List<TrackEntity> {
        val tracks = (1..count).map { i ->
            TrackEntity(
                mediaStoreId = null,
                sourceUri = "u$i",
                title = "t$i",
                artist = "a",
                album = "al",
                durationMs = 100_000,
                folderPath = "/Music",
                dataPath = null,
                sourceTag = SourceTag.LOCAL,
                addedAt = 1L,
            )
        }
        db.trackDao().upsertAll(tracks)
        return db.trackDao().listAll()
    }

    private suspend fun playlistWithEntries(trackIds: List<Long>, positions: List<Int> = trackIds.indices.toList()): Long {
        val pid = db.playlistDao().insert(PlaylistEntity(name = "p", createdAt = 1L))
        db.playlistEntryDao().insertAll(trackIds.mapIndexed { i, tid ->
            PlaylistEntryEntity(playlistId = pid, trackId = tid, position = positions[i])
        })
        return pid
    }

    @Test
    fun delete_playlist_cascades_entries() = runTest {
        val tracks = insertTracks(2)
        val pid = playlistWithEntries(tracks.map { it.id })
        assertEquals(2, db.playlistEntryDao().entriesFor(pid).size)

        db.playlistDao().delete(pid)
        assertTrue(db.playlistEntryDao().entriesFor(pid).isEmpty()) // CASCADE 生效
    }

    @Test
    fun entries_with_tracks_ordered_by_position() = runTest {
        val tracks = insertTracks(3)
        val pid = playlistWithEntries(tracks.map { it.id }, positions = listOf(2, 0, 1))
        val rows = db.playlistEntryDao().entriesWithTracks(pid).first()
        assertEquals(listOf(0, 1, 2), rows.map { it.entry.position })
        assertEquals(listOf("t2", "t3", "t1"), rows.map { it.track?.title })
    }

    @Test
    fun rename_updates_name() = runTest {
        val pid = db.playlistDao().insert(PlaylistEntity(name = "old", createdAt = 1L))
        db.playlistDao().rename(pid, "new")
        assertEquals("new", db.playlistDao().all().first().single().name)
    }

    @Test
    fun remove_entry_keeps_positions_with_holes() = runTest {
        val tracks = insertTracks(3)
        val pid = playlistWithEntries(tracks.map { it.id })
        db.playlistEntryDao().delete(pid, tracks[1].id)
        val rows = db.playlistEntryDao().entriesFor(pid)
        assertEquals(listOf(0, 2), rows.map { it.position }) // 剩余 position 保持原值(空洞允许)
    }

    @Test
    fun entry_referencing_missing_track_is_rejected_by_fk() = runTest {
        val tracks = insertTracks(1)
        val pid = playlistWithEntries(listOf(tracks[0].id))
        // v2 外键(trackId → tracks.id)生效:指向不存在曲目的条目必须被拒绝
        val threw = try {
            db.playlistEntryDao().insertAll(listOf(PlaylistEntryEntity(pid, 999L, 5)))
            false
        } catch (_: Exception) {
            true
        }
        assertTrue(threw)
    }

    @Test
    fun all_with_count_reports_zero_for_empty_and_counts_entries_in_createdAt_order() = runTest {
        val tracks = insertTracks(2)
        val emptyId = db.playlistDao().insert(PlaylistEntity(name = "empty", createdAt = 1L))
        val fullId = db.playlistDao().insert(PlaylistEntity(name = "full", createdAt = 2L))
        db.playlistEntryDao().insertAll(
            listOf(PlaylistEntryEntity(fullId, tracks[0].id, 0), PlaylistEntryEntity(fullId, tracks[1].id, 1)),
        )
        val rows = db.playlistDao().allWithCount().first()
        assertEquals(listOf("empty", "full"), rows.map { it.playlist.name }) // createdAt 序
        assertEquals(listOf(0, 2), rows.map { it.trackCount })               // LEFT JOIN 空歌单 0 首(R7)
    }

    @Test
    fun track_ids_in_streams_entry_ids_and_tracks_deletes() = runTest {
        val tracks = insertTracks(3)
        val pid = playlistWithEntries(tracks.map { it.id })
        assertEquals(tracks.map { it.id }, db.playlistEntryDao().trackIdsIn(pid).first())
        db.playlistEntryDao().delete(pid, tracks[1].id)
        assertEquals(listOf(tracks[0].id, tracks[2].id), db.playlistEntryDao().trackIdsIn(pid).first())
    }

    // ---- PlaylistsViewModel(经真实内存库验证编排逻辑) ----

    private suspend fun vm(
        tracks: List<TrackEntity> = emptyList(),
        captured: MutableList<List<PlayEntry>> = mutableListOf(),
    ): PlaylistsViewModel = PlaylistsViewModel(
        tracksProvider = { tracks },
        dao = db.playlistDao(),
        entryDao = db.playlistEntryDao(),
        onlineEntryDao = db.playlistOnlineEntryDao(),
        enqueueAll = { captured += it },
    )

    private fun entryTitle(e: PlayEntry): String = when (e) {
        is PlayEntry.Local -> e.track.title
        is PlayEntry.Online -> e.track.title
    }

    /** 直插一条在线条目(绕过 VM,构造混排场景)。 */
    private suspend fun insertOnlineEntry(
        playlistId: Long,
        songId: String,
        position: Int,
        title: String = songId,
    ) = db.playlistOnlineEntryDao().insertAll(
        listOf(
            PlaylistOnlineEntryEntity(
                playlistId = playlistId,
                songId = songId,
                position = position,
                title = title,
                artist = "oa",
                durationMs = 180_000L,
            ),
        ),
    )

    @Test
    fun create_with_all_tracks_appends_every_track_in_order() = runTest {
        val tracks = insertTracks(3)
        val model = vm(tracks)
        val pid = model.createWithAllTracks("mix")
        val rows = db.playlistEntryDao().entriesWithTracks(pid).first()
        assertEquals(tracks.map { it.id }, rows.map { it.entry.trackId })
        assertEquals(listOf(0, 1, 2), rows.map { it.entry.position })
    }

    @Test
    fun add_track_appends_at_end() = runTest {
        val tracks = insertTracks(2)
        val model = vm(tracks)
        val pid = model.createWithAllTracks("mix")
        model.addTrack(pid, tracks[0].id) // 已存在 → REPLACE 不增行
        model.addTrack(pid, tracks[1].id)
        val rows = db.playlistEntryDao().entriesFor(pid)
        assertEquals(2, rows.size)
        assertEquals(1, rows.maxOf { it.position })
    }

    @Test
    fun enqueue_passes_tracks_in_playlist_order() = runTest {
        val tracks = insertTracks(3)
        val pid = playlistWithEntries(tracks.map { it.id }, positions = listOf(2, 0, 1))
        val captured = mutableListOf<List<PlayEntry>>()
        val model = vm(captured = captured)
        model.enqueue(pid)
        assertEquals(listOf("t2", "t3", "t1"), captured.single().map { entryTitle(it) })
    }

    @Test
    fun enqueue_empty_playlist_is_noop() = runTest {
        val captured = mutableListOf<List<PlayEntry>>()
        val model = vm(captured = captured)
        val pid = db.playlistDao().insert(PlaylistEntity(name = "empty", createdAt = 1L))
        model.enqueue(pid)
        assertTrue(captured.isEmpty())
    }

    @Test
    fun add_tracks_reports_counts_and_appends_new_only_in_order() = runTest {
        val tracks = insertTracks(3)
        val pid = playlistWithEntries(listOf(tracks[0].id))
        val (added, existed) = vm().addTracks(pid, listOf(tracks[0].id, tracks[1].id, tracks[2].id))
        assertEquals(2, added)   // t1 t2 新增
        assertEquals(1, existed) // t0 已存在
        val rows = db.playlistEntryDao().entriesFor(pid)
        assertEquals(listOf(tracks[0].id, tracks[1].id, tracks[2].id), rows.map { it.trackId })
        assertEquals(listOf(0, 1, 2), rows.map { it.position }) // 连续追加,不动既有
    }

    @Test
    fun remove_tracks_deletes_only_given() = runTest {
        val tracks = insertTracks(3)
        val pid = playlistWithEntries(tracks.map { it.id })
        vm().removeTracks(pid, listOf(tracks[0].id, tracks[2].id))
        assertEquals(listOf(tracks[1].id), db.playlistEntryDao().entriesFor(pid).map { it.trackId })
    }

    // ---- 在线混排(v0.5.0 修订 3/5) ----

    @Test
    fun add_online_track_appends_at_global_max_and_dedupes() = runTest {
        val tracks = insertTracks(2)
        val pid = playlistWithEntries(tracks.map { it.id }, positions = listOf(0, 1))
        val model = vm()
        val online = SourceTrack("subsonic", "42", "在线曲", artist = "oa", durationMs = 180_000L)

        model.addOnlineTrack(pid, online)
        var rows = db.playlistOnlineEntryDao().entriesFor(pid)
        assertEquals(1, rows.size)
        // 全局序空间:追加位 = 本地 max+1 = 2;快照元数据落库
        assertEquals(2, rows.single().position)
        assertEquals("42", rows.single().songId)
        assertEquals("在线曲", rows.single().title)

        // 同 songId 再加 → no-op(不移动位置、不重复)
        model.addOnlineTrack(pid, online.copy(title = "改名了"))
        rows = db.playlistOnlineEntryDao().entriesFor(pid)
        assertEquals(1, rows.size)
        assertEquals("在线曲", rows.single().title)
    }

    @Test
    fun local_add_entries_start_after_online_entries_in_global_order() = runTest {
        // 终审 P1-1 回归:本地加歌入口(addTrack/addTracks)的 position 起点必须取两表全局 max+1;
        // 旧实现只看本地表 max,本地 [pos0] + 在线 [pos1] 时新本地条目会撞位 pos1
        // (归并平局本地在前 → 后加的本地曲排到先加的在线曲之前,「顺序=加歌顺序」失效)
        val tracks = insertTracks(2)
        val pid = playlistWithEntries(listOf(tracks[0].id), positions = listOf(0)) // 本地仅 t0
        val model = vm()
        model.addOnlineTrack(pid, SourceTrack("subsonic", "42", "在1")) // 在线 pos 1

        // 单曲入口:新本地条目应在全局尾 pos 2(旧 bug = 本地 max+1 = 1,撞位)
        model.addTrack(pid, tracks[1].id)
        var locals = db.playlistEntryDao().entriesFor(pid)
        assertEquals(2, locals.size)
        assertEquals(2, locals.last().position)

        // 批量入口:同款全局起点
        db.playlistEntryDao().delete(pid, tracks[1].id) // 还原:本地 [t0],在线 [pos1]
        model.addTracks(pid, listOf(tracks[1].id))
        locals = db.playlistEntryDao().entriesFor(pid)
        assertEquals(2, locals.size)
        assertEquals(2, locals.last().position)
    }

    @Test
    fun detail_rows_merge_local_and_online_by_position() = runTest {
        val tracks = insertTracks(2)
        val pid = playlistWithEntries(listOf(tracks[0].id), positions = listOf(0))
        insertOnlineEntry(pid, "s1", position = 1, title = "在1")
        db.playlistEntryDao().insertAll(
            listOf(PlaylistEntryEntity(pid, tracks[1].id, position = 2)),
        )

        val rows = vm().detailRows(pid).first()
        assertEquals(3, rows.size)
        assertEquals(listOf(0, 1, 2), rows.map { it.position })
        // 分型:local/online/local 恰一非空
        assertEquals(tracks[0].title, rows[0].local?.track?.title)
        assertEquals("在1", rows[1].online?.title)
        assertEquals(tracks[1].title, rows[2].local?.track?.title)
    }

    @Test
    fun enqueue_mixed_playlist_passes_both_kinds_in_order() = runTest {
        val tracks = insertTracks(2)
        val pid = playlistWithEntries(listOf(tracks[0].id), positions = listOf(0))
        insertOnlineEntry(pid, "s1", position = 1, title = "在1")
        db.playlistEntryDao().insertAll(
            listOf(PlaylistEntryEntity(pid, tracks[1].id, position = 2)),
        )
        val captured = mutableListOf<List<PlayEntry>>()
        vm(captured = captured).enqueue(pid)

        val entries = captured.single()
        assertEquals(3, entries.size)
        assertEquals(listOf("t1", "在1", "t2"), entries.map { entryTitle(it) })
        // 分型:本地曲 → Local(带 TrackEntity 全量),在线曲 → Online(songId 裸 id)
        assertTrue(entries[0] is PlayEntry.Local)
        val online = entries[1] as PlayEntry.Online
        assertEquals("s1", online.track.trackId)
        assertEquals(180_000L, online.track.durationMs)
        assertTrue(entries[2] is PlayEntry.Local)
    }

    @Test
    fun delete_playlist_cascades_online_entries() = runTest {
        val tracks = insertTracks(1)
        val pid = playlistWithEntries(tracks.map { it.id })
        insertOnlineEntry(pid, "s1", position = 1)
        db.playlistDao().delete(pid)
        assertTrue(db.playlistOnlineEntryDao().entriesFor(pid).isEmpty())
    }
}
