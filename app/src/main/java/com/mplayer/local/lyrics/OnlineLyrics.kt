package com.mplayer.local.lyrics

import com.mplayer.local.data.source.OnlineTrackId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 在线曲歌词(M3 Task 5,歌词优先级链最后一级:内嵌 > 本地 .lrc > 在线):
 * - uri 以 `mplayer-src:` 开头(在线伪 uri)→ [OnlineTrackId.parseUri] → [fetch] → [lyricsFromText];
 * - 其余(本地 uri / null / 解析不到)→ null,由 NowPlayingScreen 走现有 LyricsResolver 路径;
 * - fetch 失败(网络/未知音源抛异常)视为无歌词 → null,不向 UI 层抛(与 WebDav「歌词缺失不是错误」同哲学)。
 *
 * 线程模型(M3-1 修复):调用方 LaunchedEffect 跑在主线程,而 [fetch] 链最终落到音源的阻塞
 * transport.execute,必须在 [Dispatchers.IO] 上执行;否则 NetworkOnMainThreadException 会被
 * 下面的 runCatching 兜底吞成 null,表现为在线曲恒显「暂无歌词」。runCatching 兜底语义不变:
 * 离线/未知源等失败仍静默 null(歌词缺失不是错误)。
 */
class OnlineLyrics(private val fetch: suspend (sourceId: String, trackId: String) -> String?) {

    suspend fun resolve(uri: String?): Lyrics? {
        if (uri == null || !uri.startsWith(ONLINE_URI_PREFIX)) return null
        val (sourceId, trackId) = OnlineTrackId.parseUri(uri) ?: return null
        val text = runCatching {
            withContext(Dispatchers.IO) { fetch(sourceId, trackId) }
        }.getOrNull() ?: return null
        return lyricsFromText(text)
    }

    private companion object {
        const val ONLINE_URI_PREFIX = OnlineTrackId.URI_SCHEME + ":"
    }
}
