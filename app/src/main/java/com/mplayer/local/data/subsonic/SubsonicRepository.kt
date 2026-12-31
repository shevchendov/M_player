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

    /**
     * 每日推荐曲目(2026-12-31 设计定稿):getPlaylists 按名找「每日推荐」→ getPlaylist 拉曲目。
     * 歌单由笔记本流水线每日覆盖写;app 是哑终端——找不到歌单/歌单为空返回空表
     * (上层按「今日还没生成」空态处理),算法升级 app 零改动。
     * [DailyFeed.changedIso] = 歌单最后修改时间(复审 P1:头部据此区分「今天/昨日·生成中」)。
     */
    suspend fun dailyRecommend(): DailyFeed {
        val pl = client.getPlaylists().firstOrNull { it.name == DAILY_PLAYLIST_NAME } ?: return DailyFeed(emptyList(), null)
        val songs = client.getPlaylist(pl.id).map { toSourceTrack(it) }
        return DailyFeed(tracks = songs, changedIso = pl.changed)
    }

    // 库内搜索已移除(2026-12-30 全量列表改版):全库在 VM 内存过滤,服务端 search3
    // 仅余 browseAllSongs 通道(空查询=全量歌曲分页,测试覆盖同端点解析)。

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
        /**
         * 全库浏览单批拉取量(2026-12-31 技术评审定版):500 = Navidrome search3 实测
         * 一次返回 258 首/137ms(内网);此前 20/页 × 13 页串行 RTT 累积是首屏 5-6 秒元凶。
         * 单请求 ~110KB(gzip 后更小),READ_TIMEOUT 10s 余量充足;库超 500 由 VM 循环续页兜底,
         * 非 Navidrome 后端若不支持大 songCount 同样优雅降级(返回多少收多少,多几个往返不破功能)。
         */
        const val BROWSE_PAGE_SIZE = 500

        /** 每日推荐歌单名(与笔记本流水线 daily_pipeline.py 的 PLAYLIST_NAME 约定同步,勿单改一侧)。 */
        const val DAILY_PLAYLIST_NAME = "每日推荐"
    }
}
