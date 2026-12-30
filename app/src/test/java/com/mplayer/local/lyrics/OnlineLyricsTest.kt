package com.mplayer.local.lyrics

import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.subsonic.SubsonicIds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OnlineLyrics:在线歌词链最后一级(仅 `sub:` mediaId 生效;失败/缺失一律 null,不抛)。 */
class OnlineLyricsTest {

    @Test
    fun synced_when_lrc_has_timestamps() = runTest {
        var called: String? = null
        val lyrics = OnlineLyrics { songId -> called = songId; "[00:01.00]第一句\n[00:02.50]第二句" }
            .resolve(SubsonicIds.mediaId("42"))
        val synced = lyrics as Lyrics.Synced
        assertEquals(2, synced.lines.size)
        assertEquals(1_000, synced.lines[0].timeMs)
        assertEquals("第一句", synced.lines[0].text)
        assertEquals("42", called)
    }

    @Test
    fun plain_when_text_has_no_timestamps() = runTest {
        val lyrics = OnlineLyrics { _ -> "第一行\n第二行" }.resolve(SubsonicIds.mediaId("42"))
        // LrcParser 无时间轴 → 单行 timeMs=0 → Plain
        val plain = lyrics as Lyrics.Plain
        assertEquals("第一行\n第二行", plain.text)
    }

    @Test
    fun null_when_fetch_returns_null() = runTest {
        assertNull(OnlineLyrics { _ -> null }.resolve(SubsonicIds.mediaId("42")))
    }

    @Test
    fun fetch_failure_treated_as_no_lyrics_not_thrown() = runTest {
        // 歌词缺失不是错误(与本地 .lrc 同哲学):网络/服务器异常 → null,不向 UI 层抛
        assertNull(
            OnlineLyrics { _ -> throw SourceException("获取歌词失败") }
                .resolve(SubsonicIds.mediaId("42")),
        )
    }

    @Test
    fun null_for_local_media_id_without_calling_fetch() = runTest {
        var calls = 0
        val lyrics = OnlineLyrics { _ -> calls++; "[00:01.00]x" }
            .resolve("media3-uuid-local") // 本地曲 = Media3 自动 UUID,无 sub: 前缀
        assertNull(lyrics)
        assertEquals(0, calls)
    }

    @Test
    fun null_for_null_media_id() = runTest {
        assertNull(OnlineLyrics { _ -> "[00:01.00]x" }.resolve(null))
    }

    @Test
    fun fetch_executes_off_caller_thread() = runTest {
        // M3-1 回归:resolve 由主线程(LaunchedEffect)调用,fetch 必须切到 IO 调度器执行。
        // 若仍占用调用方线程,真机上阻塞网络 IO 会抛 NetworkOnMainThreadException 且被 runCatching
        // 吞成 null → 在线曲恒显「暂无歌词」(Robolectric/单测不设主线程网络检查,只能在线程上断言)。
        val callerThread = Thread.currentThread()
        var fetchThread: Thread? = null
        val lyrics = OnlineLyrics { _ -> fetchThread = Thread.currentThread(); "[00:01.00]第一句" }
            .resolve(SubsonicIds.mediaId("42"))

        assertEquals(1, (lyrics as Lyrics.Synced).lines.size)
        assertNotNull(fetchThread)
        val thread = fetchThread!!
        assertTrue(
            "fetch 不得占用调用方线程,实际:${thread.name}",
            thread !== callerThread && !thread.name.startsWith("Test worker"),
        )
    }
}
