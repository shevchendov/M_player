package com.mplayer.local.data.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnlineTrackIdTest {

    @Test
    fun mediaId_format() {
        assertEquals("src:jamendo:42", OnlineTrackId.mediaId("jamendo", "42"))
    }

    @Test
    fun fromMediaId_roundtrip() {
        // 含 trackId 带冒号/斜杠/中文空格的情形,均须无损往返
        val cases = listOf(
            "jamendo" to "42",
            "webdav" to "a/b.mp3",
            "custom" to "track:1",
            "jamendo" to "周杰伦 晴天",
        )
        for ((sourceId, trackId) in cases) {
            val parsed = OnlineTrackId.fromMediaId(OnlineTrackId.mediaId(sourceId, trackId))
            assertEquals(sourceId to trackId, parsed)
        }
    }

    @Test
    fun fromMediaId_not_online_returns_null() {
        assertNull(OnlineTrackId.fromMediaId("42")) // 本地 mediaId,无 src: 前缀
        assertNull(OnlineTrackId.fromMediaId("content://media/external/audio/1"))
        assertNull(OnlineTrackId.fromMediaId("src:")) // 有前缀但缺 sourceId
    }

    @Test
    fun pseudoUri_parseUri_roundtrip_chinese_and_space() {
        val uri = OnlineTrackId.pseudoUri("custom", "周杰伦 晴天.flac")
        assertEquals("custom" to "周杰伦 晴天.flac", OnlineTrackId.parseUri(uri))
    }

    @Test
    fun parseUri_invalid_scheme_returns_null() {
        assertNull(OnlineTrackId.parseUri("https://jamendo/42")) // 错误 scheme
        assertNull(OnlineTrackId.parseUri("mplayer-src:/jamendo/42")) // 单斜杠
        assertNull(OnlineTrackId.parseUri("mplayer-src://jamendo")) // 缺 path
        assertNull(OnlineTrackId.parseUri("mplayer-src://jamendo/a/b")) // path 含原始 '/'
    }

    @Test
    fun parseUri_malformed_escape_returns_null() {
        // 非法 % 序列,URLDecoder 抛异常 → null
        assertNull(OnlineTrackId.parseUri("mplayer-src://jamendo/%E4%"))
    }
}
