package com.mplayer.local.playback

import com.mplayer.local.data.db.SourceTag
import com.mplayer.local.data.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** 定位下标纯函数:乐库/二级页返回时定位到正在播放的行。 */
class NowPlayingLocateTest {
    private val LOCAL = "content://media/external/audio/media/9"
    private val state = PlaybackUiState(currentUri = LOCAL)

    private fun track(uri: String) = TrackEntity(
        mediaStoreId = null, sourceUri = uri, title = "t-$uri", artist = "a", album = "al",
        durationMs = 100_000, folderPath = "/Music", dataPath = null,
        sourceTag = SourceTag.LOCAL, addedAt = 1L,
    )

    @Test fun `命中返回下标`() =
        assertEquals(1, currentTrackIndexIn(listOf(track("content://media/external/audio/media/8"), track(LOCAL)), state))

    @Test fun `不在列表返回-1`() =
        assertEquals(-1, currentTrackIndexIn(listOf(track("content://media/external/audio/media/8")), state))

    @Test fun `空列表返回-1`() =
        assertEquals(-1, currentTrackIndexIn(emptyList(), state))

    @Test fun `在线曲不误匹配`() =
        assertEquals(-1, currentTrackIndexIn(listOf(track(LOCAL)), PlaybackUiState(currentUri = "http://host:4533/rest/stream?u=u&id=42")))
}
