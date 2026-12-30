package com.mplayer.local.data.subsonic

/**
 * 在线曲(本服务器)统一标识,沿用 OnlineTrackId 集中式范式(设计 §2.2):
 * - mediaId:`sub:<songId>`,挂 MediaItem.mediaId,队列快照断点恢复用;
 * - 队列快照只存 songId,恢复期按当前配置重拼 stream URL(服务地址/密码可变);
 * - stream URL 不在此拼(需认证参数,由 [SubsonicClient.streamUrl] 负责)。
 */
object SubsonicIds {
    const val MEDIA_PREFIX = "sub:"
    const val SOURCE_ID = "subsonic"

    fun mediaId(songId: String): String = "$MEDIA_PREFIX$songId"

    /** 非在线曲(null/无前缀/前缀后为空)→ null。 */
    fun fromMediaId(mediaId: String?): String? {
        if (mediaId == null || !mediaId.startsWith(MEDIA_PREFIX)) return null
        val songId = mediaId.substring(MEDIA_PREFIX.length)
        return songId.ifEmpty { null }
    }
}
