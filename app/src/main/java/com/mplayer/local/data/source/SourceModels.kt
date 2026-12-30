package com.mplayer.local.data.source

/**
 * 在线曲归一模型与统一异常(v0.5.0 拆除后仅存数据类;原名 MusicSource.kt 的
 * 多源接口体系随旧 Jamendo/Custom/WebDAV 时代移除,git rename 保留历史)。
 */

/** 在线曲源条目(统一模型:SubsonicRepository 产出,播放/队列/歌单消费)。 */
data class SourceTrack(
    val sourceId: String,
    val trackId: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long = 0L,
)

/** 音源操作统一异常(message 面向用户,中文)。 */
class SourceException(message: String, cause: Throwable? = null) : Exception(message, cause)
