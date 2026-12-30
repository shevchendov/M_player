package com.mplayer.local.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 曲目来源标记(设计 F5:下载曲目带来源标记)。 */
enum class SourceTag { LOCAL, DOWNLOADED }

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["sourceUri"], unique = true),
        Index("sourceTag"),
        Index("folderPath"),
    ],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaStoreId: Long?,
    val sourceUri: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val folderPath: String?,
    /** v2:原始文件绝对路径(MediaStore DATA),用于同目录 .lrc 歌词查找(spec F3)。 */
    val dataPath: String?,
    val sourceTag: SourceTag,
    val addedAt: Long,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "playlist_entries",
    primaryKeys = ["playlistId", "trackId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("trackId"), Index("playlistId")],
)
data class PlaylistEntryEntity(
    val playlistId: Long,
    val trackId: Long,
    val position: Int,
)

/**
 * 歌单在线条目(v0.5.0 修订 3/5):在线曲入歌单的持久化行,与本地 [PlaylistEntryEntity]
 * 平行(后者外键级联到 tracks,在线曲无 DB 行装不进)。
 * - 主键 (playlistId, songId):同曲去重(REPLACE);songId 存裸 id(在线类型由表本身表达,
 *   mediaId 播放期经 SubsonicIds 派生);
 * - **position 与本地条目共享一个全局序空间**:追加取两表 max+1(PlaylistsViewModel),
 *   详情页按 position 归并(修订 3:歌单可本地/在线混排,顺序 = 加歌顺序);
 * - title/artist/album/durationMs 为**加歌时快照缓存**:详情页浏览零网络,播放元数据用
 *   快照(songId 永久,stream URL 播放期重拼 —— 修订 5,与队列快照同范式);
 * - 外键 CASCADE 到 playlists:删歌单清在线条目(与本地 entries 同款)。
 */
@Entity(
    tableName = "playlist_online_entries",
    primaryKeys = ["playlistId", "songId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("playlistId")],
)
data class PlaylistOnlineEntryEntity(
    val playlistId: Long,
    val songId: String,
    val position: Int,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long = 0L,
)

/** 队列快照单例行(id 恒为 1,设计 F2 断点恢复)。 */
@Entity(tableName = "queue_snapshot")
data class QueueSnapshotEntity(
    @PrimaryKey val id: Int = 1,
    val payload: String,
    val updatedAt: Long,
)
