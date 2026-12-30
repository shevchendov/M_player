package com.mplayer.local.data.subsonic

/** Subsonic song 条目(client 解析产物,Repository 归一为 SourceTrack)。 */
data class SubsonicSong(
    val id: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val durationSec: Int = 0,
    val coverArt: String? = null,
)

/** 专辑摘要(getAlbumList2)。 */
data class SubsonicAlbum(
    val id: String,
    val name: String,
    val artist: String? = null,
    val songCount: Int = 0,
    val coverArt: String? = null,
)

/** 专辑详情(getAlbum):摘要 + 曲目列表。 */
data class SubsonicAlbumDetail(
    val album: SubsonicAlbum,
    val songs: List<SubsonicSong>,
)

/**
 * 歌词归一(两形态,设计 §二 实查点 2):
 * - synced=true:[Line] 带 startMs 时间轴,可拼 LRC 文本;
 * - synced=false:纯文本行(startMs 恒 0),显示级按纯文本处理。
 */
data class SubsonicLyrics(
    val synced: Boolean,
    val lines: List<Line>,
) {
    data class Line(val startMs: Long, val text: String)
}
