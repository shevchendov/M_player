package com.mplayer.local.data.scanner

import com.mplayer.local.data.db.SourceTag
import com.mplayer.local.data.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryReconcilerTest {

    private fun existing(uri: String, id: Long = 0, durationMs: Long = 100_000, tag: SourceTag = SourceTag.LOCAL) =
        TrackEntity(
            id = id,
            mediaStoreId = uri.hashCode().toLong(),
            sourceUri = uri,
            title = "t-$uri",
            artist = "a",
            album = "al",
            durationMs = durationMs,
            folderPath = "/Music",
            sourceTag = tag,
            addedAt = 1L,
        )

    private fun scanned(uri: String, durationMs: Long = 100_000) = ScanItem(
        mediaStoreId = uri.hashCode().toLong(),
        uri = uri,
        title = "t-$uri",
        artist = "a",
        album = "al",
        durationMs = durationMs,
        folderPath = "/Music",
    )

    @Test
    fun new_scanned_items_become_upserts() {
        val plan = LibraryReconciler.reconcile(existing = emptyList(), scanned = listOf(scanned("u1")), nowMs = 5L)
        assertEquals(1, plan.toUpsert.size)
        assertTrue(plan.toDeleteIds.isEmpty())
    }

    @Test
    fun vanished_items_become_deletes() {
        val plan = LibraryReconciler.reconcile(
            existing = listOf(existing("u1", id = 7)),
            scanned = emptyList(),
            nowMs = 5L,
        )
        assertTrue(plan.toUpsert.isEmpty())
        assertEquals(listOf(7L), plan.toDeleteIds)
    }

    @Test
    fun unchanged_items_produce_no_upsert_and_no_delete() {
        val plan = LibraryReconciler.reconcile(
            existing = listOf(existing("u1", id = 7)),
            scanned = listOf(scanned("u1")),
            nowMs = 5L,
        )
        assertTrue(plan.toUpsert.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
    }

    @Test
    fun empty_media_library_produces_empty_plan_not_exception() {
        val plan = LibraryReconciler.reconcile(existing = emptyList(), scanned = emptyList(), nowMs = 5L)
        assertTrue(plan.toUpsert.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
    }

    @Test
    fun duration_change_updates_existing_row_keeping_id() {
        val plan = LibraryReconciler.reconcile(
            existing = listOf(existing("u1", id = 7, durationMs = 100_000)),
            scanned = listOf(scanned("u1", durationMs = 200_000)),
            nowMs = 5L,
        )
        assertEquals(1, plan.toUpsert.size)
        assertEquals(200_000L, plan.toUpsert[0].durationMs)
        assertEquals(7L, plan.toUpsert[0].id)
    }

    @Test
    fun addedAt_is_preserved_for_known_rows() {
        val plan = LibraryReconciler.reconcile(
            existing = listOf(existing("u1", id = 7, durationMs = 100_000)),
            scanned = listOf(scanned("u1", durationMs = 200_000)),
            nowMs = 5L,
        )
        assertEquals(1L, plan.toUpsert[0].addedAt)
    }

    @Test
    fun downloaded_tracks_are_never_deleted_even_if_not_in_media_store() {
        val plan = LibraryReconciler.reconcile(
            existing = listOf(existing("dl-1", id = 9, tag = SourceTag.DOWNLOADED)),
            scanned = emptyList(),
            nowMs = 5L,
        )
        assertTrue(plan.toDeleteIds.isEmpty())
        assertTrue(plan.toUpsert.isEmpty())
    }
}
