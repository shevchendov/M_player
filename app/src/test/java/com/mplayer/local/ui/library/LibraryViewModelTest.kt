package com.mplayer.local.ui.library

import com.mplayer.local.data.db.DaoQueries
import com.mplayer.local.data.db.SourceTag
import com.mplayer.local.data.db.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private var refreshCount = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        refreshCount = 0
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(uri: String) = TrackEntity(
        mediaStoreId = null,
        sourceUri = uri,
        title = "t-$uri",
        artist = "a",
        album = "al",
        durationMs = 100_000,
        folderPath = "/Music",
        dataPath = null,
        sourceTag = SourceTag.LOCAL,
        addedAt = 1L,
    )

    private class FakeQueries(
        private val flow: Flow<List<TrackEntity>>,
    ) : DaoQueries {
        /** deleteById 调用记录(onSongFileDeleted 断言用)。 */
        val deletedIds = mutableListOf<Long>()

        override fun all(): Flow<List<TrackEntity>> = flow
        override fun byArtist(): Flow<List<TrackEntity>> = flow
        override fun byAlbum(): Flow<List<TrackEntity>> = flow
        override fun byFolder(): Flow<List<TrackEntity>> = flow
        override suspend fun search(q: String): List<TrackEntity> = flow.first()

        override suspend fun deleteById(id: Long) {
            deletedIds += id
            // 模拟真实 DB 行删除:底层为可变表时同步移除该行 —— F1 修复路径
            // (Search 一次性 flow 重跑)读到的是删除后的新结果
            (flow as? MutableStateFlow<List<TrackEntity>>) ?.let { db ->
                db.value = db.value.filterNot { it.id == id }
            }
        }
    }

    private fun vm(tracks: MutableStateFlow<List<TrackEntity>>) = LibraryViewModel(
        queries = FakeQueries(tracks),
        refresh = { refreshCount++ },
    )

    @Test
    fun permission_denied_state_emitted_when_permission_not_granted() = runTest(dispatcher) {
        val model = vm(MutableStateFlow(emptyList()))
        model.onPermissionResult(granted = false)
        advanceUntilIdle()
        assertTrue(model.state.value is LibraryUiState.PermissionDenied)
    }

    @Test
    fun ready_empty_when_permission_granted_and_library_empty() = runTest(dispatcher) {
        val model = vm(MutableStateFlow(emptyList()))
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        val state = model.state.value
        assertTrue(state is LibraryUiState.Ready && state.tracks.isEmpty())
    }

    @Test
    fun ready_with_tracks_when_library_has_tracks() = runTest(dispatcher) {
        val model = vm(MutableStateFlow(listOf(track("u1"), track("u2"))))
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        val state = model.state.value
        assertTrue(state is LibraryUiState.Ready)
        assertEquals(2, (state as LibraryUiState.Ready).tracks.size)
    }

    @Test
    fun refresh_invoked_once_on_permission_grant() = runTest(dispatcher) {
        val model = vm(MutableStateFlow(emptyList()))
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        assertEquals(1, refreshCount)
    }

    @Test
    fun repeated_permission_grant_does_not_rescan() = runTest(dispatcher) {
        val model = vm(MutableStateFlow(emptyList()))
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        assertEquals(1, refreshCount)
    }

    @Test
    fun flow_error_becomes_error_state_not_empty_library() = runTest(dispatcher) {
        val failing = kotlinx.coroutines.flow.flow<List<com.mplayer.local.data.db.TrackEntity>> {
            throw RuntimeException("db down")
        }
        val model = LibraryViewModel(queries = FakeQueries(failing), refresh = { refreshCount++ })
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        assertTrue(model.state.value is LibraryUiState.Error)
    }

    @Test
    fun on_song_file_deleted_refreshes_one_shot_search_results() = runTest(dispatcher) {
        val a = track("uri-a").copy(id = 1L)
        val b = track("uri-b").copy(id = 2L)
        val queries = FakeQueries(MutableStateFlow(listOf(a, b)))
        val model = LibraryViewModel(queries = queries, refresh = { refreshCount++ })
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        model.search("a") // 进入搜索模式(一次性 flow)
        advanceUntilIdle()
        assertEquals(listOf(a, b), (model.state.value as LibraryUiState.Ready).tracks)

        model.onSongFileDeleted(trackId = 1L)
        advanceUntilIdle()

        // F1 修复:Search flow emit 一次即完成,Room 失效通知不会重跑查询;
        // 删除收尾重进 collectCurrent 重跑 search —— 陈旧行必须从结果消失
        // (修复前:结果仍含 a,播放命中缺文件、再删报「删除失败」)
        assertEquals(listOf(b), (model.state.value as LibraryUiState.Ready).tracks)
        assertEquals(listOf(1L), queries.deletedIds)
    }

    @Test
    fun on_song_file_deleted_removes_db_row_and_rescans() = runTest(dispatcher) {
        val queries = FakeQueries(MutableStateFlow(emptyList<TrackEntity>()))
        val model = LibraryViewModel(queries = queries, refresh = { refreshCount++ })
        model.onPermissionResult(granted = true)
        advanceUntilIdle()
        val baselineRefresh = refreshCount // 首启已扫描一次;断言删除收尾的**增量**

        model.onSongFileDeleted(trackId = 42L)
        advanceUntilIdle()

        // 收尾两步:直删 DB 行(DOWNLOADED 行对账器不碰,必须直删防幽灵行)+ 重扫对账
        assertEquals(listOf(42L), queries.deletedIds)
        assertEquals(baselineRefresh + 1, refreshCount)
    }
}
