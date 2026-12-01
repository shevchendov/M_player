package com.mplayer.local.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** 三视图分组维度(spec F1)。 */
enum class GroupBy { ARTIST, ALBUM, FOLDER }

/** 曲库查询抽象(VM 依赖此接口而非 Room DAO,便于 fake)。 */
interface DaoQueries {
    fun all(): Flow<List<TrackEntity>>

    fun byArtist(): Flow<List<TrackEntity>>

    fun byAlbum(): Flow<List<TrackEntity>>

    fun byFolder(): Flow<List<TrackEntity>>

    suspend fun search(q: String): List<TrackEntity>

    /** 单行删除(Round B 长按删除):文件删除成功后清 DB 行 —— LOCAL 行对账器也会清,但
     *  DOWNLOADED 行对账器**永不碰**(设计 §5),必须直删,否则列表留幽灵行。 */
    suspend fun deleteById(id: Long)
}

@Dao
interface TrackDao : DaoQueries {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Query("SELECT * FROM tracks ORDER BY folderPath, title")
    override fun all(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY artist IS NULL, artist, title")
    override fun byArtist(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY album IS NULL, album, artist, title")
    override fun byAlbum(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY folderPath IS NULL, folderPath, title")
    override fun byFolder(): Flow<List<TrackEntity>>

    @Query(
        "SELECT * FROM tracks WHERE title LIKE '%' || :q || '%' ESCAPE '\\' " +
            "OR artist LIKE '%' || :q || '%' ESCAPE '\\' OR album LIKE '%' || :q || '%' ESCAPE '\\'",
    )
    override suspend fun search(q: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE folderPath = :path ORDER BY title")
    suspend fun tracksByFolder(path: String): List<TrackEntity>

    @Query("SELECT * FROM tracks")
    suspend fun listAll(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE sourceUri = :uri LIMIT 1")
    suspend fun findByUri(uri: String): TrackEntity?

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun reconcileDelete(ids: List<Long>)

    @Query("DELETE FROM tracks WHERE id = :id")
    override suspend fun deleteById(id: Long)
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
