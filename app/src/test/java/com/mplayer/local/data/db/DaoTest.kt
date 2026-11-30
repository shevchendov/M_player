package com.mplayer.local.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DaoTest {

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

    private fun track(uri: String) = TrackEntity(
        mediaStoreId = null,
        sourceUri = uri,
        title = "t-$uri",
        artist = "a",
        album = "al",
        durationMs = 100_000,
        folderPath = "/Music",
        dataPath = null,
        sourceTag = SourceTag.LOCAL,
        addedAt = 1L,
    )

    @Test
    fun upsert_then_all_returns_tracks() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(listOf(track("uri-1"), track("uri-2")))
        val all = dao.all().first()
        assertEquals(2, all.size)
        assertEquals("t-uri-1", all[0].title)
    }

    @Test
    fun upsert_same_uri_replaces_not_duplicates() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(listOf(track("uri-1")))
        dao.upsertAll(listOf(track("uri-1")))
        assertEquals(1, dao.listAll().size)
    }

    @Test
    fun reconcileDelete_removes_given_ids() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(listOf(track("uri-1"), track("uri-2")))
        val ids = dao.listAll().map { it.id }
        dao.reconcileDelete(listOf(ids[0]))
        assertEquals(1, dao.listAll().size)
    }

    @Test
    fun snapshot_save_then_load_roundtrip() = runTest {
        val dao = db.queueSnapshotDao()
        dao.save(QueueSnapshotEntity(payload = """{"a":1}""", updatedAt = 42L))
        val loaded = dao.load()
        assertTrue(loaded != null)
        assertEquals("""{"a":1}""", loaded!!.payload)
        assertEquals(42L, loaded.updatedAt)
    }

    @Test
    fun snapshot_load_when_absent_returns_null() = runTest {
        assertNull(db.queueSnapshotDao().load())
    }

    private fun track2(uri: String, artist: String? = "a", album: String? = "al", folder: String? = "/Music") =
        TrackEntity(
            mediaStoreId = null,
            sourceUri = uri,
            title = "t-$uri",
            artist = artist,
            album = album,
            durationMs = 100_000,
            folderPath = folder,
            dataPath = null,
            sourceTag = SourceTag.LOCAL,
            addedAt = 1L,
        )

    @Test
    fun byArtist_null_artist_grouped_last() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(
            listOf(
                track2("u1", artist = "b"),
                track2("u2", artist = null),
                track2("u3", artist = "a"),
            ),
        )
        val all = dao.byArtist().first()
        assertEquals(listOf("a", "b", null), all.map { it.artist }) // NULL 组最后
    }

    @Test
    fun byAlbum_orders_by_album_then_artist() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(
            listOf(
                track2("u1", album = "B", artist = "x"),
                track2("u2", album = "A", artist = "z"),
                track2("u3", album = "A", artist = "y"),
            ),
        )
        val all = dao.byAlbum().first()
        assertEquals(listOf("A", "A", "B"), all.map { it.album })
        assertEquals(listOf("y", "z", "x"), all.map { it.artist })
    }

    @Test
    fun byFolder_orders_by_folder_then_title() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(
            listOf(
                track2("u1", folder = "/B"),
                track2("u2", folder = "/A"),
            ),
        )
        val all = dao.byFolder().first()
        assertEquals(listOf("/A", "/B"), all.map { it.folderPath })
    }

    @Test
    fun search_hits_title_artist_album() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(
            listOf(
                track2("u1").copy(title = "南山南"),
                track2("u2").copy(artist = "马頔"),
                track2("u3").copy(album = "孤岛"),
                track2("u4").copy(title = "别的"),
            ),
        )
        val hits = dao.search("頔")
        assertEquals(1, hits.size)
        assertEquals("u2", hits[0].sourceUri)
        assertEquals(1, dao.search("南山").size)
        assertEquals(1, dao.search("孤岛").size)
        assertEquals(0, dao.search("不存在").size)
    }

    @Test
    fun tracksByFolder_exact_match_ordered_by_title() = runTest {
        val dao = db.trackDao()
        dao.upsertAll(
            listOf(
                track2("u1", folder = "/Music"),
                track2("u2", folder = "/Music"),
                track2("u3", folder = "/Other"),
            ),
        )
        val rows = dao.tracksByFolder("/Music")
        assertEquals(2, rows.size)
        assertEquals(listOf("t-u1", "t-u2"), rows.map { it.title })
    }
}
