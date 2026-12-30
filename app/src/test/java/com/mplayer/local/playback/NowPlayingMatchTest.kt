package com.mplayer.local.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 当前曲匹配纯函数:曲库/歌单行高亮判定(同源精确相等;在线 stream URL 恒不匹配本地行)。 */
class NowPlayingMatchTest {
    private val LOCAL = "content://media/external/audio/media/9"

    @Test fun `同 uri 匹配`() =
        assertTrue(PlaybackUiState(currentUri = LOCAL).isCurrentTrack(LOCAL))

    @Test fun `不同 uri 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = LOCAL).isCurrentTrack("content://media/external/audio/media/10"))

    @Test fun `currentUri 为 null 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = null).isCurrentTrack(LOCAL))

    @Test fun `currentUri 为空串 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = "").isCurrentTrack(LOCAL))

    @Test fun `行 sourceUri 为 null 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = LOCAL).isCurrentTrack(null))

    @Test fun `在线 stream URL 不误匹配本地行`() =
        assertFalse(PlaybackUiState(currentUri = "http://host:4533/rest/stream?u=u&id=42").isCurrentTrack(LOCAL))

    @Test fun `暂停时仍视为当前曲`() =
        assertTrue(PlaybackUiState(isPlaying = false, currentUri = LOCAL).isCurrentTrack(LOCAL))
}
