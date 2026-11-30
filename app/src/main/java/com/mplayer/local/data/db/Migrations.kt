package com.mplayer.local.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v1 → v2(M2):
 * 1. tracks 增加 dataPath 列(歌词 .lrc 查找用);
 * 2. playlist_entries 重建并补外键(v1 无外键,歌单删除残留孤儿行);
 *    Room 生成 DDL 原样复刻,schema 校验才可通过。
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `tracks` ADD COLUMN `dataPath` TEXT")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlist_entries_new` (" +
                "`playlistId` INTEGER NOT NULL, `trackId` INTEGER NOT NULL, `position` INTEGER NOT NULL, " +
                "PRIMARY KEY(`playlistId`, `trackId`), " +
                "FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL("INSERT INTO `playlist_entries_new` (playlistId, trackId, position) SELECT playlistId, trackId, position FROM `playlist_entries`")
        db.execSQL("DROP TABLE `playlist_entries`")
        db.execSQL("ALTER TABLE `playlist_entries_new` RENAME TO `playlist_entries`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entries_trackId` ON `playlist_entries` (`trackId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entries_playlistId` ON `playlist_entries` (`playlistId`)")
    }
}

val ALL_MIGRATIONS = arrayOf<Migration>(MIGRATION_1_2)
