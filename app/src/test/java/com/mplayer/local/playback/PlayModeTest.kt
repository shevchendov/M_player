package com.mplayer.local.playback

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/** 播放模式纯函数:全域映射/轮转/双写参数对(spec 评审 I1/I2)。 */
class PlayModeTest {
    // from 全域矩阵:外部控制器(蓝牙 AVRCP)可设出任意混合态
    @Test fun `OFF无shuffle返回SEQUENCE`() = assertEquals(PlayMode.SEQUENCE, playModeFrom(Player.REPEAT_MODE_OFF, false))
    @Test fun `OFF有shuffle返回SHUFFLE`() = assertEquals(PlayMode.SHUFFLE, playModeFrom(Player.REPEAT_MODE_OFF, true))
    @Test fun `ONE无视shuffle返回REPEAT_ONE`() {
        assertEquals(PlayMode.REPEAT_ONE, playModeFrom(Player.REPEAT_MODE_ONE, false))
        assertEquals(PlayMode.REPEAT_ONE, playModeFrom(Player.REPEAT_MODE_ONE, true))
    }
    @Test fun `ALL按shuffle归一化`() {
        assertEquals(PlayMode.SEQUENCE, playModeFrom(Player.REPEAT_MODE_ALL, false))
        assertEquals(PlayMode.SHUFFLE, playModeFrom(Player.REPEAT_MODE_ALL, true))
    }

    @Test fun `轮转顺序`() {
        assertEquals(PlayMode.SHUFFLE, PlayMode.SEQUENCE.next())
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.SHUFFLE.next())
        assertEquals(PlayMode.SEQUENCE, PlayMode.REPEAT_ONE.next())
    }
    @Test fun `轮转闭合_任意档next三回原档`() =
        PlayMode.entries.forEach { m -> assertEquals(m, m.next().next().next()) }

    // 双写语义:参数对必须完整,防残留(spec I2)
    @Test fun `写回完整参数对`() {
        assertEquals(Player.REPEAT_MODE_OFF to false, PlayMode.SEQUENCE.toPlayerParams())
        assertEquals(Player.REPEAT_MODE_OFF to true, PlayMode.SHUFFLE.toPlayerParams())
        assertEquals(Player.REPEAT_MODE_ONE to false, PlayMode.REPEAT_ONE.toPlayerParams())
    }
    @Test fun `恒等_from反演toPlayerParams`() =
        PlayMode.entries.forEach { m ->
            val (rm, sh) = m.toPlayerParams()
            assertEquals(m, playModeFrom(rm, sh))
        }
}
