package com.mplayer.local.data.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueSnapshotCodecTest {

    @Test
    fun roundtrip_preserves_all_fields() {
        val snapshot = QueueSnapshot(
            trackUris = listOf("content://media/1", "content://media/2", "content://media/3"),
            currentIndex = 1,
            positionMs = 84_000,
            repeatMode = 1,
            shuffleOn = true,
            titles = listOf("a", "b", "c"),
            artists = listOf("x", null, "z"),
        )
        val decoded = QueueSnapshotCodec.decode(QueueSnapshotCodec.encode(snapshot))
        assertEquals(snapshot, decoded)
    }

    @Test
    fun legacy_payload_without_metadata_decodes() {
        // 旧版本 payload(无 titles/artists)双向兼容
        val legacy = """{"trackUris":["u://1"],"currentIndex":0,"positionMs":0,"repeatMode":0,"shuffleOn":false}"""
        val decoded = QueueSnapshotCodec.decode(legacy)
        assertEquals(QueueSnapshot(listOf("u://1"), 0, 0, 0, false), decoded)
    }

    @Test
    fun bad_json_decodes_to_null() {
        assertNull(QueueSnapshotCodec.decode("not json at all {"))
    }

    @Test
    fun empty_queue_encodes_and_decodes() {
        val empty = QueueSnapshot(emptyList(), 0, 0, 0, false)
        assertEquals(empty, QueueSnapshotCodec.decode(QueueSnapshotCodec.encode(empty)))
    }

    // ---- mediaIds(v2,Task 5) ----

    @Test
    fun v1_payload_without_media_ids_decodes_with_empty_list() {
        // v1 旧 payload(含 titles/artists,无 mediaIds)→ 解码成功且 mediaIds 为空(全本地语义)
        val legacy = """
            {"trackUris":["u://1"],"currentIndex":0,"positionMs":0,"repeatMode":0,
             "shuffleOn":false,"titles":["a"],"artists":[null]}
        """.trimIndent().replace("\n", "")
        val decoded = QueueSnapshotCodec.decode(legacy)
        assertEquals(listOf("u://1"), decoded!!.trackUris)
        assertTrue(decoded.mediaIds.isEmpty())
    }

    @Test
    fun v2_roundtrip_with_nullable_media_ids() {
        // v2 往返:在线曲 mediaId=src:...,本地曲 null,与 trackUris 等长
        val snapshot = QueueSnapshot(
            trackUris = listOf("mplayer-src://jamendo/42", "content://media/1"),
            currentIndex = 0,
            positionMs = 1_000,
            repeatMode = 0,
            shuffleOn = false,
            mediaIds = listOf("src:jamendo:42", null),
        )
        assertEquals(snapshot, QueueSnapshotCodec.decode(QueueSnapshotCodec.encode(snapshot)))
    }
}
