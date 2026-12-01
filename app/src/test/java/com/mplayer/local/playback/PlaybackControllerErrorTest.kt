package com.mplayer.local.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 播放错误路径回归(评审 round 1 Important #2):
 * 解析成功但直链本身 404/过期时,坏 URL 坐在 TTL 缓存里,重试会确定性复用——
 * onPlayerError 必须先逐出直链缓存,再置错误态。
 * listener.onPlayerError → [PlaybackController.handlePlayerError] 一行委托,测试直接打统一入口。
 */
@RunWith(RobolectricTestRunner::class)
class PlaybackControllerErrorTest {

    @Test
    fun player_error_evicts_online_url_cache_and_sets_error_state() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var evictions = 0
        val controller = PlaybackController(context, clearUrlCacheOnError = { evictions++ })

        controller.handlePlayerError()

        assertEquals(1, evictions) // 缓存逐出动作被触发(下次播放必然重新解析)
        assertEquals("播放失败", controller.state.value.playbackError) // 错误态仍正确设置
    }
}
