package com.mplayer.local.ui.library

import com.mplayer.local.data.db.DaoQueries
import com.mplayer.local.data.db.GroupBy
import com.mplayer.local.data.db.SourceTag
import com.mplayer.local.data.db.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryGroupingTest {

    private val dispatcher = StandardTestDispatcher()
    private val tracksFlow = MutableStateFlow(emptyList<TrackEntity>())
    private val searchHits = MutableStateFlow(emptyList<TrackEntity>())

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeQueries(
        private val flow: Flow<List<TrackEntity>>,
        private val hits: Flow<List<TrackEntity>>,
    ) : DaoQueries {
        override fun all(): Flow<List<TrackEntity>> = flow
        override fun byArtist(): Flow<List<TrackEntity>> = flow
        override fun byAlbum(): Flow<List<TrackEntity>> = flow
        override fun byFolder(): Flow<List<TrackEntity>> = flow
        override suspend fun search(q: String): List<TrackEntity> = hits.first()

        override suspend fun deleteById(id: Long) {
            // 长按删除收尾(本测试不触达,占位实现)
        }
    }

    private fun track(
        uri: String,
        artist: String? = "a",
        album: String? = "al",
        folder: String? = "/Music",
    ) = TrackEntity(
        mediaStoreId = null,
        sourceUri = uri,
        title = "t-$uri",
        artist = artist,
        album = album,
        durationMs = 100_000,
        folderPath = folder,
        dataPath = null,
        sourceTag = SourceTag.LOCAL,
        addedAt = 1L,
    )

    private suspend fun TestScope.readyModel(): LibraryViewModel {
        val model = LibraryViewModel(FakeQueries(tracksFlow, searchHits), refresh = { })
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        return model
    }

    @Test
    fun mode_starts_flat_and_switches_grouped() = runTest(dispatcher) {
        val model = readyModel()
        assertEquals(Mode.Flat, model.mode.value)

        tracksFlow.value = listOf(track("u1", artist = "a"))
        model.setMode(Mode.Grouped(GroupBy.ARTIST))
        advanceUntilIdle()
        assertEquals(Mode.Grouped(GroupBy.ARTIST), model.mode.value)
        val state = model.state.value
        assertTrue(state is LibraryUiState.Ready && state.tracks.isNotEmpty())
    }

    @Test
    fun folder_mode_uses_folder_flow() = runTest(dispatcher) {
        val model = readyModel()
        tracksFlow.value = listOf(track("u1", folder = "/Music"))
        model.setMode(Mode.Grouped(GroupBy.FOLDER))
        advanceUntilIdle()
        assertTrue(model.state.value is LibraryUiState.Ready)
    }

    @Test
    fun search_emits_results_blank_returns_flat() = runTest(dispatcher) {
        val model = readyModel()
        searchHits.value = listOf(track("hit"))
        model.search("keyword")
        advanceUntilIdle()
        assertTrue(model.mode.value is Mode.Search)
        val state = model.state.value
        assertTrue(state is LibraryUiState.Ready && state.tracks.size == 1)

        model.search("")
        advanceUntilIdle()
        assertEquals(Mode.Flat, model.mode.value)
    }

    @Test
    fun grouping_puts_unknown_last_and_sorts_groups() = runTest {
        val tracks = listOf(
            track("u1", artist = "bob"),
            track("u2", artist = null),
            track("u3", artist = "alice"),
            track("u4", artist = "alice"),
        )
        val groups = LibraryGroups.group(tracks, GroupBy.ARTIST)
        assertEquals(listOf("alice", "bob", "(unknown)"), groups.map { it.first })
        assertEquals(2, groups[0].second.size)
    }

    @Test
    fun grouping_by_folder_normalizes_display() = runTest {
        val tracks = listOf(track("u1", folder = "/Music/Pop"), track("u2", folder = "/Music"))
        val groups = LibraryGroups.group(tracks, GroupBy.FOLDER)
        assertEquals(listOf("/Music", "/Music/Pop"), groups.map { it.first })
    }

    @Test
    fun grouping_by_album() = runTest {
        val tracks = listOf(track("u1", album = "B"), track("u2", album = "A"))
        val groups = LibraryGroups.group(tracks, GroupBy.ALBUM)
        assertEquals(listOf("A", "B"), groups.map { it.first })
    }

    // ---- 库内子级导航状态(终审 I3:随 VM 存活) ----

    @Test
    fun nav_sublevel_lifecycle() = runTest(dispatcher) {
        val model = readyModel()
        assertFalse(model.nav.value.subLevelActive)

        model.openSearch()
        assertTrue(model.nav.value.showSearch)
        model.clearSubLevel()
        assertFalse(model.nav.value.subLevelActive)

        model.setTab(3)
        assertEquals(3, model.nav.value.selectedTab)
        model.openGroup("/Music")
        assertEquals("/Music", model.nav.value.selectedGroup)
        assertTrue(model.nav.value.subLevelActive)

        // 切 Tab 清除组选中,但不关搜索以外的子级
        model.setTab(1)
        assertNull(model.nav.value.selectedGroup)
        model.closeSearch()
        assertFalse(model.nav.value.subLevelActive)
    }
}
