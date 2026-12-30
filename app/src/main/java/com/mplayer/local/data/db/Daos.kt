package com.mplayer.local.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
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
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTrack(track: TrackEntity): Long

    @Update
    suspend fun updateTrack(track: TrackEntity): Int

    /**
     * 手写 upsert(评审修复 S1):原 @Insert(REPLACE) 在冲突时是「删旧行 + 插新行」,
     * 外键启用时隐式 DELETE 会级联清空 playlist_entries —— 曲库刷新只要字段变化
     * (重打标签/移动文件/RELATIVE_PATH 语义切换)即触发,歌单内容静默丢失。
     * 改为按主键 UPDATE + 缺行 INSERT:
     * - id 已知(对账器保留原 id)→ 直接 UPDATE;不命中(悬空 id 异常数据)降级 INSERT;
     * - id 未知(0)→ 按 sourceUri 找旧行,命中则 UPDATE 并**保留原 id**(歌单引用不断链);
     * 内容语义对齐 REPLACE(更新不重复),仅消除隐式删除与 id 重分配;IGNORE 防
     * 并发插入同 uri 时唯一索引冲突抛异常(REPLACE 时代为静默覆盖)。
     */
    @Transaction
    suspend fun upsertAll(tracks: List<TrackEntity>) {
        for (track in tracks) {
            val targetId = if (track.id != 0L) track.id else findByUri(track.sourceUri)?.id ?: 0L
            if (targetId != 0L && updateTrack(track.copy(id = targetId)) > 0) continue
            insertTrack(track)
        }
    }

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

    /** 歌单行带条目数(乐库歌单筛选 2026-12-07,R7):LEFT JOIN 保无条目歌单 count=0。 */
    @Query(
        "SELECT playlists.*, COUNT(playlist_entries.trackId) + " +
            "(SELECT COUNT(*) FROM playlist_online_entries WHERE playlistId = playlists.id) AS trackCount " +
            "FROM playlists LEFT JOIN playlist_entries ON playlists.id = playlist_entries.playlistId " +
            "GROUP BY playlists.id ORDER BY playlists.createdAt",
    )
    fun allWithCount(): Flow<List<PlaylistWithCount>>

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun delete(id: Long)
}

/** 歌单条目带曲目元数据(Task 5 消费)。 */
data class PlaylistEntryWithTrack(
    @Embedded val entry: PlaylistEntryEntity,
    @Relation(parentColumn = "trackId", entityColumn = "id")
    val track: TrackEntity?,
)

/** 歌单行带条目计数(歌单 Tab R7;LEFT JOIN 保空歌单 0 首)。 */
data class PlaylistWithCount(
    @Embedded val playlist: PlaylistEntity,
    val trackCount: Int,
)

@Dao
interface PlaylistEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<PlaylistEntryEntity>)

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position")
    suspend fun entriesFor(playlistId: Long): List<PlaylistEntryEntity>

    /** 歌单内曲目 id 流(乐库筛选 2026-12-07,R2):Room flow 自动跟随条目增删。 */
    @Query("SELECT trackId FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position")
    fun trackIdsIn(playlistId: Long): Flow<List<Long>>

    @Transaction
    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position")
    fun entriesWithTracks(playlistId: Long): Flow<List<PlaylistEntryWithTrack>>

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun delete(playlistId: Long, trackId: Long)
}

/** 歌单在线条目 DAO(v0.5.0 修订 5):增删查 + 详情混排流。 */
@Dao
interface PlaylistOnlineEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<PlaylistOnlineEntryEntity>)

    @Query("SELECT * FROM playlist_online_entries WHERE playlistId = :playlistId ORDER BY position")
    suspend fun entriesFor(playlistId: Long): List<PlaylistOnlineEntryEntity>

    /** 详情页混排行数据源(Room flow,条目增删自动重发射)。 */
    @Query("SELECT * FROM playlist_online_entries WHERE playlistId = :playlistId ORDER BY position")
    fun entriesForFlow(playlistId: Long): Flow<List<PlaylistOnlineEntryEntity>>

    @Query("DELETE FROM playlist_online_entries WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun delete(playlistId: Long, songId: String)
}

@Dao
interface QueueSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(snapshot: QueueSnapshotEntity)

    @Query("SELECT * FROM queue_snapshot WHERE id = 1")
    suspend fun load(): QueueSnapshotEntity?

    /** 评审修复(建议 3):用户主动清空队列后删除残留快照,防重启时旧队列「复活」。 */
    @Query("DELETE FROM queue_snapshot")
    suspend fun deleteAll()
}
