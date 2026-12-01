package com.mplayer.local.lyrics

/** 解析后的歌词两种形态(spec F3):带时间轴逐行 / 纯文本整段。 */
sealed interface Lyrics {
    data class Synced(val lines: List<LrcLine>) : Lyrics
    data class Plain(val text: String) : Lyrics
}

/**
 * 歌词来源解析(优先级:内嵌 > 同目录 .lrc,spec F3):
 * - 内嵌含有效时间轴 → Synced;无时间轴 → Plain(不再回落 .lrc);
 * - 内嵌缺失时查同目录 .lrc(GBK 降级由 LrcParser 处理);
 * - 两路皆无 → null(UI 显 暂无歌词)。
 * lrcBytes 生产端注入:候选 = 同名.lrc 与 同标题.lrc。
 */
class LyricsResolver(
    private val lrcBytes: suspend (dataPath: String, titleHint: String?) -> ByteArray?,
) {

    suspend fun resolve(dataPath: String?, embedded: String?, titleHint: String? = null): Lyrics? {
        embedded?.takeIf { it.isNotBlank() }?.let { text ->
            return lyricsFromText(text)
        }

        if (dataPath == null) return null
        val raw = lrcBytes(dataPath, titleHint) ?: return null
        return lyricsFromText(LrcParser.decode(raw))
    }
}

/** lrc 文本 → Lyrics 共享映射(Task 5 提取,LyricsResolver 与 OnlineLyrics 复用):空 → Plain、单行 timeMs=0 → Plain、否则 Synced。 */
internal fun lyricsFromText(text: String): Lyrics {
    val parsed = LrcParser.parse(text)
    return when {
        parsed.isEmpty() -> Lyrics.Plain(text.trim())
        parsed.size == 1 && parsed[0].timeMs == 0L -> Lyrics.Plain(parsed[0].text)
        else -> Lyrics.Synced(parsed)
    }
}
