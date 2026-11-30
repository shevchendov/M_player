package com.mplayer.local.playback

import com.mplayer.local.ui.components.formatTime
import com.mplayer.local.ui.components.progressFraction
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTimeTest {

    @Test
    fun formatTime_minutes_seconds() {
        assertEquals("00:00", formatTime(0))
        assertEquals("01:24", formatTime(84_000))
        assertEquals("04:11", formatTime(251_000))
    }

    @Test
    fun formatTime_hour_level() {
        assertEquals("01:02:03", formatTime(3_723_000))
        assertEquals("10:00:00", formatTime(36_000_000))
    }

    @Test
    fun progress_fraction_clamped_to_unit_interval() {
        assertEquals(0f, progressFraction(0, 100_000))
        assertEquals(0.5f, progressFraction(50_000, 100_000))
        assertEquals(1f, progressFraction(100_000, 100_000))
        assertEquals(1f, progressFraction(150_000, 100_000)) // 越界钳到 1
        assertEquals(0f, progressFraction(-5, 100_000)) // 负值钳到 0
    }

    @Test
    fun progress_fraction_zero_duration_is_zero_not_crash() {
        assertEquals(0f, progressFraction(50_000, 0))
        assertEquals(0f, progressFraction(50_000, -1))
    }
}
