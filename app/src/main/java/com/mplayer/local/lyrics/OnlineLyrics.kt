package com.mplayer.local.lyrics

import com.mplayer.local.data.subsonic.SubsonicIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 在线曲歌词(v0.5.0 Subsonic,歌词优先级链最后一环:内嵌 > 本地 .lrc > 在线):
 * - mediaId 为 `sub:<songId>` 形态 → 按 songId 调 [fetch](SubsonicRepository 歌词两级回退);
 * - 其余(本地 UUID / null)→ null,由 NowPlayingScreen 走现有 LyricsResolver 路径;
 * - fetch 失败(网络/无歌词)视为无歌词 → null,不向 UI 层抛(「歌词缺失不是错误」哲学)。
 *
 * 线程模型(M3-1 修复沿用):调用方 LaunchedEffect 跑在主线程,[fetch] 链最终落到阻塞
 * transport.execute,必须在 [Dispatchers.IO] 上执行,否则 NetworkOnMainThreadException
 * 会被 runCatching 兜底吞成 null。CancellationException 原样上抛(结构化取消)。
 */
class OnlineLyrics(private val fetch: suspend (songId: String) -> String?) {

    suspend fun resolve(mediaId: String?): Lyrics? {
        val songId = SubsonicIds.fromMediaId(mediaId ?: return null) ?: return null
        // 评审修复(建议 12):取消必须原样上抛 —— runCatching 会把 CancellationException
        // 一并吞成 null,破坏结构化取消(已取消的协程看似正常完成)
        val text = try {
            withContext(Dispatchers.IO) { fetch(songId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        return lyricsFromText(text)
    }
}
