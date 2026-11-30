package com.mplayer.local.data.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        )
        val decoded = QueueSnapshotCodec.decode(QueueSnapshotCodec.encode(snapshot))
        assertEquals(snapshot, decoded)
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
}
