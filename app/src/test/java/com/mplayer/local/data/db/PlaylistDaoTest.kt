package com.mplayer.local.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
        captured: MutableList<List<TrackEntity>> = mutableListOf(),
    ): PlaylistsViewModel = PlaylistsViewModel(
        tracksProvider = { tracks },
        dao = db.playlistDao(),
        entryDao = db.playlistEntryDao(),
        enqueueAll = { captured += it },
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
        val captured = mutableListOf<List<TrackEntity>>()
        val model = vm(captured = captured)
        model.enqueue(pid)
        assertEquals(listOf("t2", "t3", "t1"), captured.single().map { it.title })
    }

    @Test
    fun enqueue_empty_playlist_is_noop() = runTest {
        val captured = mutableListOf<List<TrackEntity>>()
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
}
