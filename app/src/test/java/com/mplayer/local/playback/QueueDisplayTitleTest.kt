package com.mplayer.local.playback

import com.mplayer.local.data.subsonic.SubsonicIds
import org.junit.Assert.assertEquals
import org.junit.Test

/** [queueDisplayTitle] 纯函数测试(v0.5.0):本地原样 / `sub:` mediaId 加前缀 / 标题缺失兜底。 */
class QueueDisplayTitleTest {

    @Test
    fun local_title_shown_as_is() {
        assertEquals("晴天", queueDisplayTitle("晴天", null))
    }

    @Test
    fun online_title_gets_prefix() {
        assertEquals("[在线] 晴天", queueDisplayTitle("晴天", SubsonicIds.mediaId("42")))
    }

    @Test
    fun online_null_title_shows_dash_with_prefix() {
        assertEquals("[在线] —", queueDisplayTitle(null, SubsonicIds.mediaId("42")))
    }

    @Test
    fun local_null_title_shows_dash() {
        assertEquals("—", queueDisplayTitle(null, null))
    }

    @Test
    fun non_sub_media_id_treated_as_local() {
        // 本地曲 mediaId = Media3 自动 UUID,无 sub: 前缀 → 原样
        assertEquals("晴天", queueDisplayTitle("晴天", "0f3a2c-uuid"))
    }
}
