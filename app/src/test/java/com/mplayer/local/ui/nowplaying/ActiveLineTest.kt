package com.mplayer.local.ui.nowplaying

import com.mplayer.local.lyrics.LrcLine
import org.junit.Assert.assertEquals
import org.junit.Test

class ActiveLineTest {

    private val lines = listOf(
        LrcLine(1_000, "A"),
        LrcLine(5_000, "B"),
        LrcLine(9_000, "C"),
    )

    @Test
    fun before_first_line_returns_minus_one() {
        assertEquals(-1, activeLineIndex(lines, 0))
        assertEquals(-1, activeLineIndex(lines, 999))
    }

    @Test
    fun exact_line_start_hits_that_line() {
        assertEquals(0, activeLineIndex(lines, 1_000))
        assertEquals(1, activeLineIndex(lines, 5_000))
        assertEquals(2, activeLineIndex(lines, 9_000))
    }

    @Test
    fun between_lines_hits_previous() {
        assertEquals(0, activeLineIndex(lines, 4_999))
        assertEquals(1, activeLineIndex(lines, 8_999))
    }

    @Test
    fun after_last_line_clamps_to_last() {
        assertEquals(2, activeLineIndex(lines, 99_999))
    }

    @Test
    fun seek_backward_moves_highlight_back() {
        assertEquals(2, activeLineIndex(lines, 9_000))
        assertEquals(0, activeLineIndex(lines, 2_000))
    }

    @Test
    fun empty_lines_return_minus_one() {
        assertEquals(-1, activeLineIndex(emptyList(), 5_000))
    }
}
