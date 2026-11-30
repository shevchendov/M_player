package com.mplayer.local.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

data class LrcLine(val timeMs: Long, val text: String)

/**
 * 宽松 LRC 解析(spec F3 / §8):
 * - 标准 `[mm:ss]`/`[mm:ss.xx]`/`[mm:ss.xxx]`;一行多时间轴展开;`[offset:ms]` 全局平移;
 * - 标签行 `[ti:][ar:][al:][by:]` 忽略;无时间轴/坏格式 → 整段降级为单行(timeMs=0);
 * - 字节层:UTF-8 严格校验失败按 GBK 解码(大陆 .lrc 常见编码)。
 */
object LrcParser {

    private val TS = Regex("""\[(\d+):(\d+)(?:[.:](\d+))?\]""")
    private val TAG = Regex("""^\[(ti|ar|al|by|offset):([^\]]*)\]${'$'}""", RegexOption.IGNORE_CASE)

    fun parse(raw: ByteArray): List<LrcLine> = parse(decode(raw))

    fun parse(text: String): List<LrcLine> {
        var offset = 0L
        val timed = mutableListOf<LrcLine>()
        val plain = mutableListOf<String>()

        for (rawLine in text.removePrefix("\uFEFF").lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            val tag = TAG.matchEntire(line)
            if (tag != null) {
                if (tag.groupValues[1].equals("offset", ignoreCase = true)) {
                    offset = tag.groupValues[2].toLongOrNull() ?: 0L
                }
                continue
            }

            // 行首连续时间轴(变体:一行多个)
            val stamps = mutableListOf<Long>()
            var rest = line
            while (true) {
                val m = TS.find(rest) ?: break
                if (m.range.first != 0) break
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val fracStr = m.groupValues[3]
                val frac = when (fracStr.length) {
                    0 -> 0L
                    1 -> fracStr.toLong() * 100
                    2 -> fracStr.toLong() * 10
                    else -> fracStr.take(3).toLong()
                }
                stamps += min * 60_000 + sec * 1_000 + frac
                rest = rest.substring(m.range.last + 1)
            }

            if (stamps.isEmpty()) {
                plain += line
            } else {
                val content = rest.trim()
                for (t in stamps) timed += LrcLine(t + offset, content)
            }
        }

        if (timed.isEmpty()) {
            if (plain.isEmpty()) return emptyList()
            return listOf(LrcLine(0, plain.joinToString("\n")))
        }

        val sorted = timed.sortedBy { it.timeMs }
        val first = sorted.indexOfFirst { it.text.isNotEmpty() }
        val last = sorted.indexOfLast { it.text.isNotEmpty() }
        if (first < 0) return emptyList()
        return sorted.subList(first, last + 1)
    }

    /** 字节层解码:UTF-8 严格校验失败按 GBK(LyricsResolver 复用);剥 UTF-8 BOM(终审 I4)。 */
    fun decode(raw: ByteArray): String {
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString()
                .removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            String(raw, charset("GBK")).removePrefix("\uFEFF")
        }
    }
}
