package com.mplayer.local.lyrics

import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 内嵌歌词提取(spec F3)。media3 1.11.1 不解析 USLT(落为 BinaryFrame),按帧类型分派:
 * - ID3 `USLT`(BinaryFrame):手工解析 [enc][lang][desc\0][text],enc=0 时 UTF-8→GBK 降级;
 * - ID3 `TXXX`(TextInformationFrame):description == "LYRICS";
 * - VorbisComment:键 == "LYRICS"(FLAC/OGG)。
 */
@androidx.annotation.OptIn(UnstableApi::class)
object EmbeddedLyricsReader {

    private const val VORBIS_LYRICS_KEY = "LYRICS"
    private const val ID_USLT = "USLT"
    private const val ID_TXXX = "TXXX"
    private const val DESC_LYRICS = "lyrics"

    fun extract(metadata: Metadata?): String? {
        if (metadata == null) return null
        for (i in 0 until metadata.length()) {
            when (val frame = metadata.get(i)) {
                is BinaryFrame -> if (frame.id.equals(ID_USLT, ignoreCase = true)) {
                    parseUslt(frame.data)?.let { return it }
                }

                is TextInformationFrame -> if (frame.id.equals(ID_TXXX, ignoreCase = true) &&
                    frame.description.equals(DESC_LYRICS, ignoreCase = true)
                ) {
                    // 评审修复(提示级):TextInformationFrame.value 已弃用(media3 多值化
                    // 后以 values 数组替代),values 首元素即原 value 语义
                    val text = frame.values.firstOrNull()
                    if (!text.isNullOrBlank()) return text
                }

                is VorbisComment -> if (frame.key.equals(VORBIS_LYRICS_KEY, ignoreCase = true) &&
                    !frame.value.isNullOrBlank()
                ) {
                    return frame.value
                }
            }
        }
        return null
    }

    /** USLT 原始字节:[encoding:1][language:3][description\0][text];容忍缺描述/坏编码。 */
    private fun parseUslt(data: ByteArray?): String? {
        if (data == null || data.size < 5) return null
        val enc = data[0].toInt() and 0xFF
        val charsetName = when (enc) {
            0 -> "ISO-8859-1"
            1 -> "UTF-16"
            2 -> "UTF-16BE"
            else -> "UTF-8"
        }
        val termLen = if (enc == 1 || enc == 2) 2 else 1

        // 跳过描述字段(终止符:termLen 个 0 字节)
        var i = 4
        var terminated = false
        while (i + termLen <= data.size) {
            val isTerm = if (termLen == 2) {
                data[i].toInt() == 0 && data[i + 1].toInt() == 0
            } else {
                data[i].toInt() == 0
            }
            if (isTerm) {
                i += termLen
                terminated = true
                break
            }
            i += termLen
        }
        if (!terminated || i >= data.size) return null

        val text = String(data.copyOfRange(i, data.size), charset(charsetName))
            .trim('\u0000')
            .trim()
        if (text.isEmpty()) return null

        return if (enc == 0) {
            // enc=0 声称 ISO-8859-1,但中文标签常见 GBK 直写:UTF-8 严格校验失败则按 GBK
            try {
                strictUtf8(data.copyOfRange(i, data.size)) ?: String(
                    data.copyOfRange(i, data.size),
                    charset("GBK"),
                ).trim('\u0000').trim()
            } catch (_: Exception) {
                text
            }
        } else {
            text
        }
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
            .trim('\u0000')
            .trim()
            .ifEmpty { null }
    } catch (_: CharacterCodingException) {
        null
    }
}
