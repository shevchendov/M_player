package com.mplayer.local.playback

import com.mplayer.local.data.queue.QueueSnapshot
import com.mplayer.local.data.subsonic.SubsonicIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRestoreTest {

    private val allReadable = UriReadable { true }
    private val readableSet = setOf("u://ok-1", "u://ok-2", "u://ok-3")
    private val onlyOkReadable = UriReadable { it in readableSet }

    private fun snapshot(
        uris: List<String>,
        index: Int = 0,
        positionMs: Long = 5_000,
        repeatMode: Int = 1,
        shuffleOn: Boolean = false,
    ) = QueueSnapshot(uris, index, positionMs, repeatMode, shuffleOn)

    @Test
    fun restore_returns_queue_when_all_uris_readable() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://ok-2", "u://ok-3"), index = 1, positionMs = 84_000, repeatMode = 2, shuffleOn = true),
            allReadable,
        )
        assertTrue(restored != null)
        assertEquals(3, restored!!.trackUris.size)
        assertEquals(1, restored.currentIndex)
        assertEquals(84_000, restored.positionMs)
        assertEquals(2, restored.repeatMode)
        assertTrue(restored.shuffleOn)
    }

    @Test
    fun index_maps_back_when_bad_items_before_index() {
        // [A(死),B,C,D] index=3(D)→ good=[B,C,D],应恢复到 D(index 2)而非 C
        val restored = QueueRestore.restore(
            snapshot(listOf("u://dead", "u://ok-1", "u://ok-2", "u://ok-3"), index = 3),
            onlyOkReadable,
        )
        assertTrue(restored != null)
        assertEquals(listOf("u://ok-1", "u://ok-2", "u://ok-3"), restored!!.trackUris)
        assertEquals(2, restored.currentIndex)
    }

    @Test
    fun index_unchanged_when_bad_items_after_index() {
        // [A,B,C(死),D] index=1(B)→ good=[A,B,D],B 位置不变
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://ok-2", "u://dead", "u://ok-3"), index = 1),
            onlyOkReadable,
        )
        assertTrue(restored != null)
        assertEquals(listOf("u://ok-1", "u://ok-2", "u://ok-3"), restored!!.trackUris)
        assertEquals(1, restored.currentIndex)
    }

    @Test
    fun bad_uris_are_silently_removed() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://dead", "u://ok-2"), index = 0),
            onlyOkReadable,
        )
        assertTrue(restored != null)
        assertEquals(listOf("u://ok-1", "u://ok-2"), restored!!.trackUris)
    }

    @Test
    fun index_clamped_when_out_of_range_after_removal() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1", "u://ok-2"), index = 99),
            allReadable,
        )
        assertEquals(1, restored!!.currentIndex)
    }

    @Test
    fun index_clamped_to_zero_when_negative() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1"), index = -3),
            allReadable,
        )
        assertEquals(0, restored!!.currentIndex)
    }

    @Test
    fun returns_null_when_all_uris_bad() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://dead-1", "u://dead-2")),
            onlyOkReadable,
        )
        assertNull(restored)
    }

    @Test
    fun returns_null_when_no_snapshot() {
        assertNull(QueueRestore.restore(snapshot = null, readable = allReadable))
    }

    @Test
    fun negative_position_coerced_to_zero() {
        val restored = QueueRestore.restore(
            snapshot(listOf("u://ok-1"), positionMs = -5),
            allReadable,
        )
        assertEquals(0, restored!!.positionMs)
    }

    // ---- mediaIds 感知(v0.5.0:在线曲 `sub:` 跳过本地可读性探测;URL 恢复期重拼) ----

    /** 快照里的旧 stream URL(服务地址/密码可变,仅兜底)。 */
    private val snapshotUri = "http://old-host:4533/rest/stream.view?u=u&id=42"
    private val onlineMediaId = SubsonicIds.mediaId("42")

    @Test
    fun online_entries_skip_readable_check_and_are_kept() {
        // stream URL 本就可能不可读(canRead 全 false):带 sub: mediaId 的条目须保留
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf(snapshotUri),
                currentIndex = 0,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(onlineMediaId),
            ),
            UriReadable { false },
        )
        assertEquals(listOf(snapshotUri), restored!!.trackUris)
        assertEquals(listOf(onlineMediaId), restored.mediaIds)
    }

    @Test
    fun online_urls_are_rebuilt_with_injected_stream_url_of() {
        // 恢复期重拼:按当前配置拼新 URL(评审修订 1;服务地址/密码变更后旧快照仍可用)
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf(snapshotUri),
                currentIndex = 0,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(onlineMediaId),
            ),
            UriReadable { false },
            streamUrlOf = { songId -> "http://new-host/rest/stream.view?u=u&id=$songId" },
        )
        assertEquals(listOf("http://new-host/rest/stream.view?u=u&id=42"), restored!!.trackUris)
    }

    @Test
    fun online_urls_keep_snapshot_uri_when_stream_url_of_absent() {
        // streamUrlOf = null(测试缺省/未配置构建):在线条目保留快照原 URL
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf(snapshotUri),
                currentIndex = 0,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(onlineMediaId),
            ),
            UriReadable { false },
        )
        assertEquals(listOf(snapshotUri), restored!!.trackUris)
    }

    @Test
    fun local_entries_still_checked_when_media_ids_present() {
        // 混合队列:本地条目仍走 readable,坏本地剔除,在线条目无视探测保留
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf("u://dead", snapshotUri, "u://ok"),
                currentIndex = 0,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                titles = listOf("a", "b", "c"),
                mediaIds = listOf(null, onlineMediaId, null),
            ),
            UriReadable { it == "u://ok" },
        )
        assertEquals(listOf(snapshotUri, "u://ok"), restored!!.trackUris)
        assertEquals(listOf(onlineMediaId, null), restored.mediaIds)
        assertEquals(listOf("b", "c"), restored.titles)
    }

    @Test
    fun index_shifts_forward_when_dead_local_before_current() {
        // [local(死), online, local-ok] index=2 → good=[online, local-ok],currentIndex 前移到 1
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf("u://dead", snapshotUri, "u://ok"),
                currentIndex = 2,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(null, onlineMediaId, null),
            ),
            UriReadable { it == "u://ok" },
        )
        assertEquals(listOf(snapshotUri, "u://ok"), restored!!.trackUris)
        assertEquals(1, restored.currentIndex)
    }

    @Test
    fun index_clamped_for_online_only_queue() {
        // 全在线队列:剔除语义不变,越界 index 照旧钳制
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf(snapshotUri, "http://old-host/other"),
                currentIndex = 99,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf(onlineMediaId, SubsonicIds.mediaId("ab")),
            ),
            UriReadable { false },
        )
        assertEquals(1, restored!!.currentIndex)
    }

    @Test
    fun legacy_src_media_ids_are_silently_dropped() {
        // v0.5.0 前快照:src: 形态 mediaId 无法识别 → 按本地探测 → 伪 uri 必不可读 →
        // 自动静默剔除(评审修订 1,无需专用代码);其后本地条目照常保留
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf("mplayer-src://jamendo/42", "u://ok"),
                currentIndex = 1,
                positionMs = 0,
                repeatMode = 0,
                shuffleOn = false,
                mediaIds = listOf("src:jamendo:42", null),
            ),
            UriReadable { it == "u://ok" },
        )
        assertEquals(listOf("u://ok"), restored!!.trackUris)
        assertEquals(listOf<String?>(null), restored.mediaIds)
        assertEquals(0, restored.currentIndex) // 剔除发生在 index 之前 → 前移
    }

    @Test
    fun v1_snapshot_with_empty_media_ids_behaves_as_local_only() {
        // v1 旧快照(空 mediaIds)全部走本地探测:既有剔除/前移语义零回归
        val restored = QueueRestore.restore(
            QueueSnapshot(
                trackUris = listOf("u://ok-1", "u://dead", "u://ok-2"),
                currentIndex = 2,
                positionMs = 5_000,
                repeatMode = 1,
                shuffleOn = false,
            ),
            onlyOkReadable,
        )
        assertEquals(listOf("u://ok-1", "u://ok-2"), restored!!.trackUris)
        assertEquals(1, restored.currentIndex)
        // 与 trackUris 等长,本地条目位为 null(而非空列表):与 captureSnapshot 的存储形态对齐
        assertEquals(listOf<String?>(null, null), restored.mediaIds)
    }
}
