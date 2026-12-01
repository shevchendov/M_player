package com.mplayer.local.common

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 文本字节解码(评审修复 S2):UTF-8 严格校验失败回退 GBK(大陆 .lrc / 老 NAS /
 * 自建 API 常见编码)。
 *
 * 关键约束:音源必须在返回 String **之前**完成编码降级 —— 若源内直接
 * `decodeToString()`(默认 UTF-8 宽松模式),GBK 字节会被不可逆替换为 U+FFFD,
 * 下游 [com.mplayer.local.lyrics.LrcParser] 的 GBK 降级一次也不会触发。
 * 供 [com.mplayer.local.lyrics.LrcParser] 与各在线音源共用,单一实现。
 * 剥 UTF-8 BOM(原 LrcParser 语义,GBK 解码路径同样剥)。
 */
object TextCharsets {

    fun decodeUtf8OrGbk(raw: ByteArray): String {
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
