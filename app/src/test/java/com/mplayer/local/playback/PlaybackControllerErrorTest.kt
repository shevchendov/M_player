package com.mplayer.local.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 播放错误路径回归(v0.5.0):stream URL 长期有效(密码派生 token),无直链缓存逐出语义——
 * onPlayerError 仅置错误态,重试由用户决定。
 * listener.onPlayerError → [PlaybackController.handlePlayerError] 一行委托,测试直接打统一入口。
 */
@RunWith(RobolectricTestRunner::class)
class PlaybackControllerErrorTest {

    @Test
    fun player_error_sets_error_state() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = PlaybackController(context)

        controller.handlePlayerError()

        assertEquals("播放失败", controller.state.value.playbackError)
    }
}
