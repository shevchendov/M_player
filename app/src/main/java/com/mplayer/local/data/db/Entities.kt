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

/** 队列快照单例行(id 恒为 1,设计 F2 断点恢复)。 */
@Entity(tableName = "queue_snapshot")
data class QueueSnapshotEntity(
    @PrimaryKey val id: Int = 1,
    val payload: String,
    val updatedAt: Long,
)
