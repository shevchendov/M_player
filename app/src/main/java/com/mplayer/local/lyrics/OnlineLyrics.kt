package com.mplayer.local.lyrics

import com.mplayer.local.data.source.OnlineTrackId

/**
 * 在线曲歌词(M3 Task 5,歌词优先级链最后一级:内嵌 > 本地 .lrc > 在线):
 * - uri 以 `mplayer-src:` 开头(在线伪 uri)→ [OnlineTrackId.parseUri] → [fetch] → [lyricsFromText];
 * - 其余(本地 uri / null / 解析不到)→ null,由 NowPlayingScreen 走现有 LyricsResolver 路径;
 * - fetch 失败(网络/未知音源抛异常)视为无歌词 → null,不向 UI 层抛(与 WebDav「歌词缺失不是错误」同哲学)。
 */
class OnlineLyrics(private val fetch: suspend (sourceId: String, trackId: String) -> String?) {

    suspend fun resolve(uri: String?): Lyrics? {
        if (uri == null || !uri.startsWith(ONLINE_URI_PREFIX)) return null
        val (sourceId, trackId) = OnlineTrackId.parseUri(uri) ?: return null
        val text = runCatching { fetch(sourceId, trackId) }.getOrNull() ?: return null
        return lyricsFromText(text)
    }

    private companion object {
        const val ONLINE_URI_PREFIX = OnlineTrackId.URI_SCHEME + ":"
    }
}
