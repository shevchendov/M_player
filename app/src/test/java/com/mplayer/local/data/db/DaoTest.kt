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
}
