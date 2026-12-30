package com.mplayer.local.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v1→v2 迁移测试(Review Focus #3):
 * 不依赖 MigrationTestHelper 的 assets 机制(Robolectric 下不可靠),
 * 手工按 1.json 建精确 v1 schema → Room 打开自动跑 MIGRATION_1_2;
 * Room 打开时强制校验迁移后 schema 与实体定义一致,失配即抛错。
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "migration-test.db"

    @Before
    fun setUp() {
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun createV1Database(): SQLiteDatabase {
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName), null)
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`mediaStoreId` INTEGER, `sourceUri` TEXT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT, " +
                "`album` TEXT, `durationMs` INTEGER NOT NULL, `folderPath` TEXT, `sourceTag` TEXT NOT NULL, " +
                "`addedAt` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_sourceUri` ON `tracks` (`sourceUri`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_sourceTag` ON `tracks` (`sourceTag`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_folderPath` ON `tracks` (`folderPath`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlist_entries` (`playlistId` INTEGER NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `position` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `trackId`))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entries_trackId` ON `playlist_entries` (`trackId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `queue_snapshot` (`id` INTEGER NOT NULL, `payload` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        )
        return db
    }

    @Test
    fun migrate1To2_preserves_tracks_and_playlist_entries() = runTest {
        createV1Database().use { db ->
            db.execSQL(
                "INSERT INTO tracks (mediaStoreId, sourceUri, title, artist, album, durationMs, folderPath, sourceTag, addedAt) " +
                    "VALUES (1, 'u1', 't1', 'a', 'al', 1000, '/Music', 'LOCAL', 1)",
            )
            db.execSQL("INSERT INTO playlists (name, createdAt) VALUES ('p1', 1)")
            db.execSQL("INSERT INTO playlist_entries (playlistId, trackId, position) VALUES (1, 1, 0)")
            db.version = 1
        }

        // Room 打开即执行迁移;迁移后 schema 与实体不符会直接抛 IllegalStateException。
        // v3 起实体含 playlist_online_entries(target version=3),须注册全量迁移路径(1→2→3 级联);
        // 2→3 是纯新增表零数据迁移,v1→v2 数据保全断言语义不变
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val rows = db.trackDao().listAll()
            assertEquals(1, rows.size)
            assertEquals("t1", rows[0].title)
            assertEquals("/Music", rows[0].folderPath)
            assertNull(rows[0].dataPath) // v2 新列默认 NULL,存量数据不受影响

            val entries = db.playlistEntryDao().entriesFor(playlistId = 1)
            assertEquals(1, entries.size)
            assertEquals(1L, entries[0].trackId) // entries 重建后数据保留

            val playlists = db.playlistDao().all()
            assertTrue(playlists.first().size == 1)
        } finally {
            db.close()
        }
    }
}
