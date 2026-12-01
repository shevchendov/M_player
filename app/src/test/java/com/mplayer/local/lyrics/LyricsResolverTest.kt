package com.mplayer.local.lyrics

import com.mplayer.local.data.db.SourceTag
import com.mplayer.local.data.db.TrackEntity
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsResolverTest {

    private fun track(dataPath: String? = "/storage/t1.mp3") = TrackEntity(
        mediaStoreId = null,
        sourceUri = "u1",
        title = "t1",
        artist = "a",
        album = "al",
        durationMs = 100_000,
        folderPath = "/Music",
        dataPath = dataPath,
        sourceTag = SourceTag.LOCAL,
        addedAt = 1L,
    )

    @Test
    fun embedded_takes_priority_over_lrc_file() = runTest {
        val lrc = "[00:01.00]from file".toByteArray()
        val resolver = LyricsResolver(lrcBytes = { _, _ -> lrc })
        val result = resolver.resolve(dataPath = "/x.mp3", embedded = "[00:02.00]from embedded")
        val synced = result as Lyrics.Synced
        assertEquals("from embedded", synced.lines.single().text)
    }

    @Test
    fun embedded_without_timestamps_becomes_plain() = runTest {
        val resolver = LyricsResolver(lrcBytes = { _, _ -> null })
        val result = resolver.resolve(dataPath = "/x.mp3", embedded = "第一段\n第二段")
        val plain = result as Lyrics.Plain
        assertEquals("第一段\n第二段", plain.text)
    }

    @Test
    fun embedded_null_lrc_gbk_bytes_become_synced() = runTest {
        val gbk = "[00:01.00]我乘着卫星".toByteArray(charset("GBK"))
        val resolver = LyricsResolver(lrcBytes = { _, _ -> gbk })
        val result = resolver.resolve(dataPath = "/x.mp3", embedded = null)
        val synced = result as Lyrics.Synced
        assertEquals(1_000, synced.lines.single().timeMs)
        assertEquals("我乘着卫星", synced.lines.single().text)
    }

    @Test
    fun both_sources_absent_returns_null() = runTest {
        val resolver = LyricsResolver(lrcBytes = { _, _ -> null })
        assertNull(resolver.resolve(dataPath = "/x.mp3", embedded = null))
    }

    @Test
    fun no_data_path_skips_lrc_lookup() = runTest {
        var lookedUp = false
        val resolver = LyricsResolver(lrcBytes = { _, _ -> lookedUp = true; null })
        resolver.resolve(dataPath = null, embedded = null, titleHint = "t")
        assertEquals(false, lookedUp)
    }

    @Test
    fun title_hint_forwarded_to_producer() = runTest {
        var hinted: String? = null
        val resolver = LyricsResolver(lrcBytes = { _, title -> hinted = title; null })
        resolver.resolve(dataPath = "/x.mp3", embedded = null, titleHint = "卫星")
        assertEquals("卫星", hinted)
    }

    // ---- EmbeddedLyricsReader ----

    @Test
    fun uslt_utf8_frame_extracted() {
        val text = "[00:01.00]内嵌歌词"
        val head = byteArrayOf(3) + "chi".toByteArray(Charsets.US_ASCII) + byteArrayOf(0) // enc=3 UTF-8, 空 desc
        val frame = BinaryFrame("USLT", head + text.toByteArray(Charsets.UTF_8))
        assertEquals(text, EmbeddedLyricsReader.extract(Metadata(frame)))
    }

    @Test
    fun uslt_gbk_fallback_decoded() {
        val text = "我乘着卫星"
        val head = byteArrayOf(0) + "chi".toByteArray(Charsets.US_ASCII) + byteArrayOf(0) // enc=0(声称 ISO,实为 GBK)
        val frame = BinaryFrame("USLT", head + text.toByteArray(charset("GBK")))
        assertEquals(text, EmbeddedLyricsReader.extract(Metadata(frame)))
    }

    @Test
    fun txxx_lyrics_frame_extracted() {
        // 评审修复(提示级):value 单值构造已弃用,改 values 列表构造(语义等价)
        val frame = TextInformationFrame("TXXX", "LYRICS", listOf("[00:01.00]内嵌歌词"))
        assertEquals("[00:01.00]内嵌歌词", EmbeddedLyricsReader.extract(Metadata(frame)))
    }

    @Test
    fun vorbis_lyrics_frame_extracted() {
        val frame = VorbisComment("LYRICS", "[00:01.00]内嵌歌词")
        assertEquals("[00:01.00]内嵌歌词", EmbeddedLyricsReader.extract(Metadata(frame)))
    }

    @Test
    fun unrelated_frames_return_null() {
        assertNull(EmbeddedLyricsReader.extract(null))
        assertNull(
            EmbeddedLyricsReader.extract(
                Metadata(BinaryFrame("USLT", byteArrayOf(3, 'c'.code.toByte(), 'h'.code.toByte(), 'i'.code.toByte(), 0, 0))),
            ),
        )
        assertNull(EmbeddedLyricsReader.extract(Metadata(VorbisComment("TITLE", "x"))))
    }
}
