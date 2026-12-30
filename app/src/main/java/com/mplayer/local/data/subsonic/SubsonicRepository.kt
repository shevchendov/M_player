package com.mplayer.local.data.subsonic

import com.mplayer.local.data.source.SourceTrack

/**
 * Subsonic 曲库仓库(设计 §2.1):浏览/搜索/歌词编排/模型归一。
 * 单服务器,SourceTrack.sourceId 恒为 [SubsonicIds.SOURCE_ID];在线行点击经
 * PlaybackController.onPlaySource 通道入队(消费侧 T5/T6 接线)。
 */
class SubsonicRepository(private val client: SubsonicClient) {

    /** 全部歌曲分页(search3 空查询,probe 实测 Navidrome 支持)。 */
    suspend fun browseAllSongs(size: Int, offset: Int): List<SourceTrack> =
        client.search3(query = "", songCount = size, songOffset = offset).map { toSourceTrack(it) }

    /** 原音质直链(下载专用;maxBitRate=0 = Subsonic 规范不转码,S2 用户拍板 2026-12-30)。 */
    fun streamUrlOriginal(songId: String): String = client.streamUrl(songId, maxBitRate = 0)

    /** 专辑分页(专辑网格入口)。 */
    suspend fun albums(size: Int, offset: Int): List<SubsonicAlbum> =
        client.getAlbumList2(size = size, offset = offset)

    /** 专辑内曲目(点专辑 → 该专辑全部歌)。 */
    suspend fun albumSongs(albumId: String): List<SourceTrack> =
        client.getAlbum(albumId).songs.map { toSourceTrack(it) }

    /** 库内搜索(page 从 0 起,search3 空查询=全量歌曲分页)。 */
    suspend fun search(query: String, page: Int): List<SourceTrack> =
        client.search3(query = query, songCount = SEARCH_PAGE_SIZE, songOffset = page * SEARCH_PAGE_SIZE)
            .map { toSourceTrack(it) }

    /**
     * 歌词编排:client 内部已两级回退(结构化→legacy),此处归一为文本——
     * synced 拼 LRC 时间轴([mm:ss.xx]),plain 按原样行;无歌词返回 null。
     */
    suspend fun fetchLyrics(songId: String): String? {
        val lyrics = client.getLyrics(songId) ?: return null
        return if (lyrics.synced) {
            lyrics.lines.joinToString("\n") { "[${lrcTimestamp(it.startMs)}]${it.text}" }
        } else {
            lyrics.lines.joinToString("\n") { it.text }
        }
    }

    /** 可播放直链(消费方:PlaybackController 拼 MediaItem.uri)。 */
    fun streamUrl(songId: String): String = client.streamUrl(songId)

    /** 归一为在线曲统一模型(duration 秒→毫秒)。 */
    fun toSourceTrack(song: SubsonicSong): SourceTrack = SourceTrack(
        sourceId = SubsonicIds.SOURCE_ID,
        trackId = song.id,
        title = song.title,
        artist = song.artist,
        album = song.album,
        durationMs = song.durationSec * 1000L,
    )

    private fun lrcTimestamp(ms: Long): String {
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        val hundredths = (ms % 1000) / 10
        // 裸时间戳(括号由调用方加,避免双括号)
        return "%02d:%02d.%02d".format(min, sec, hundredths)
    }

    companion object {
        const val SEARCH_PAGE_SIZE = 50

        /** 全库浏览分页(在线 Tab 首屏自动加载;用户拍板 2026-12-30:小库直出,加载更多按需)。 */
        const val BROWSE_PAGE_SIZE = 20
    }
}
