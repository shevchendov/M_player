package com.mplayer.local.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class SourceTagConverter {
    @TypeConverter
    fun from(tag: SourceTag): String = tag.name

    @TypeConverter
    fun to(name: String): SourceTag = SourceTag.valueOf(name)
}

@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistEntryEntity::class,
        PlaylistOnlineEntryEntity::class,
        QueueSnapshotEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
@TypeConverters(SourceTagConverter::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun playlistEntryDao(): PlaylistEntryDao
    abstract fun playlistOnlineEntryDao(): PlaylistOnlineEntryDao
    abstract fun queueSnapshotDao(): QueueSnapshotDao

    companion object {
        const val NAME = "mplayer.db"
    }
}
