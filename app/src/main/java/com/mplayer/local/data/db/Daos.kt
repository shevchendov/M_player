package com.mplayer.local.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Query("SELECT * FROM tracks ORDER BY folderPath, title")
    fun all(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY artist IS NULL, artist, title")
    fun byArtist(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY album IS NULL, album, artist, title")
    fun byAlbum(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY folderPath IS NULL, folderPath, title")
    fun byFolder(): Flow<List<TrackEntity>>

    @Query(
        "SELECT * FROM tracks WHERE title LIKE '%' || :q || '%' " +
            "OR artist LIKE '%' || :q || '%' OR album LIKE '%' || :q || '%'",
    )
    suspend fun search(q: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE folderPath = :path ORDER BY title")
    suspend fun tracksByFolder(path: String): List<TrackEntity>

    @Query("SELECT * FROM tracks")
    suspend fun listAll(): List<TrackEntity>

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun reconcileDelete(ids: List<Long>)
}

@Dao
interface PlaylistDao {
    @Insert
    suspend fun insert(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("SELECT * FROM playlists ORDER BY createdAt")
    fun all(): Flow<List<PlaylistEntity>>

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun delete(id: Long)
}

/** 歌单条目带曲目元数据(Task 5 消费)。 */
data class PlaylistEntryWithTrack(
    @Embedded val entry: PlaylistEntryEntity,
    @Relation(parentColumn = "trackId", entityColumn = "id")
    val track: TrackEntity?,
)

@Dao
interface PlaylistEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<PlaylistEntryEntity>)

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position")
    suspend fun entriesFor(playlistId: Long): List<PlaylistEntryEntity>

    @Transaction
    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position")
    fun entriesWithTracks(playlistId: Long): Flow<List<PlaylistEntryWithTrack>>

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun delete(playlistId: Long, trackId: Long)
}

@Dao
interface QueueSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(snapshot: QueueSnapshotEntity)

    @Query("SELECT * FROM queue_snapshot WHERE id = 1")
    suspend fun load(): QueueSnapshotEntity?
}
