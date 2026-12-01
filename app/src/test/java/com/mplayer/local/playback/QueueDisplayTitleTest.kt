package com.mplayer.local.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/** [queueDisplayTitle] 纯函数测试(Task 8):本地原样 / 在线加前缀 / 标题缺失兜底。 */
class QueueDisplayTitleTest {

    @Test
    fun local_title_shown_as_is() {
        assertEquals("晴天", queueDisplayTitle("晴天", "file:///music/a.mp3"))
    }

    @Test
    fun online_title_gets_prefix() {
        assertEquals("[在线] 晴天", queueDisplayTitle("晴天", "mplayer-src://jamendo/123"))
    }

    @Test
    fun online_null_title_shows_dash_with_prefix() {
        assertEquals("[在线] —", queueDisplayTitle(null, "mplayer-src://webdav/x"))
    }

    @Test
    fun local_null_title_shows_dash() {
        assertEquals("—", queueDisplayTitle(null, "file:///music/a.mp3"))
    }

    @Test
    fun null_uri_treated_as_local() {
        assertEquals("晴天", queueDisplayTitle("晴天", null))
    }
}
