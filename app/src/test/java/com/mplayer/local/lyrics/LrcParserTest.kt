package com.mplayer.local.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun standard_centiseconds_line() {
        val lines = LrcParser.parse("[00:12.00]我乘着卫星穿过大气层")
        assertEquals(listOf(LrcLine(12_000, "我乘着卫星穿过大气层")), lines)
    }

    @Test
    fun millisecond_three_digits() {
        val lines = LrcParser.parse("[01:02.345]hello")
        assertEquals(listOf(LrcLine(62_345, "hello")), lines)
    }

    @Test
    fun no_fraction_field() {
        val lines = LrcParser.parse("[00:30]plain")
        assertEquals(listOf(LrcLine(30_000, "plain")), lines)
    }

    @Test
    fun multiple_timestamps_one_line_expand() {
        val lines = LrcParser.parse("[00:10.00][00:20.00]A")
        assertEquals(
            listOf(
                LrcLine(10_000, "A"),
                LrcLine(20_000, "A"),
            ),
            lines,
        )
    }

    @Test
    fun utf8_bom_is_stripped_first_line_not_lost() {
        // Windows 记事本导出常带 BOM(终审 I4):首行时间轴必须在行首才能解析
        val lines = LrcParser.parse("\uFEFF[00:12.00]我乘着卫星穿过大气层\n[00:20.00]B")
        assertEquals(
            listOf(LrcLine(12_000, "我乘着卫星穿过大气层"), LrcLine(20_000, "B")),
            lines,
        )
    }

    @Test
    fun gbk_bytes_decode_correctly() {
        val raw = "[00:01.00]我乘着卫星".toByteArray(charset("GBK"))
        val lines = LrcParser.parse(raw)
        assertEquals(listOf(LrcLine(1_000, "我乘着卫星")), lines)
    }

    @Test
    fun utf8_bytes_still_work() {
        val raw = "[00:01.00]我乘着卫星".toByteArray(charset("UTF-8"))
        val lines = LrcParser.parse(raw)
        assertEquals(listOf(LrcLine(1_000, "我乘着卫星")), lines)
    }

    @Test
    fun offset_tag_shifts_all_timestamps() {
        val lines = LrcParser.parse("[offset:500]\n[00:10.00]A\n[00:20.00]B")
        assertEquals(
            listOf(
                LrcLine(10_500, "A"),
                LrcLine(20_500, "B"),
            ),
            lines,
        )
    }

    @Test
    fun tag_lines_are_ignored() {
        val lines = LrcParser.parse("[ti:卫星]\n[ar:侯德健]\n[al:专辑]\n[by:maker]\n[00:01.00]X")
        assertEquals(listOf(LrcLine(1_000, "X")), lines)
    }

    @Test
    fun lines_without_timestamp_degrade_to_single_plain_line() {
        val text = "第一行\n第二行"
        val lines = LrcParser.parse(text)
        assertEquals(1, lines.size)
        assertEquals(0L, lines[0].timeMs)
        assertTrue(lines[0].text.contains("第一行"))
        assertTrue(lines[0].text.contains("第二行"))
    }

    @Test
    fun malformed_timestamp_text_is_kept_in_degraded_line() {
        val lines = LrcParser.parse("[abc]def")
        assertEquals(1, lines.size)
        assertEquals(0L, lines[0].timeMs)
        assertTrue(lines[0].text.contains("def"))
    }

    @Test
    fun result_is_sorted_by_time() {
        val lines = LrcParser.parse("[00:20.00]B\n[00:10.00]A")
        assertEquals(listOf(LrcLine(10_000, "A"), LrcLine(20_000, "B")), lines)
    }

    @Test
    fun empty_and_blank_lines_are_trimmed_at_edges() {
        val lines = LrcParser.parse("\n\n[00:01.00]A\n\n\n[00:02.00]B\n\n")
        assertEquals(
            listOf(LrcLine(1_000, "A"), LrcLine(2_000, "B")),
            lines,
        )
    }

    @Test
    fun empty_input_returns_empty_list() {
        assertEquals(emptyList<LrcLine>(), LrcParser.parse(""))
        assertEquals(emptyList<LrcLine>(), LrcParser.parse(ByteArray(0)))
    }
}
