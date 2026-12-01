package com.mplayer.local.data.source

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.source.webdav.WebDavSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SourceManagerTest {

    /** 记录收到的 trackId,供路由断言。 */
    private class FakeSource(
        override val id: String,
        override val displayName: String,
    ) : MusicSource {
        override val canDownload = true
        override val isConfigured = true
        val playIds = mutableListOf<String>()
        val downloadIds = mutableListOf<String>()
        val lyricIds = mutableListOf<String>()
        var playUrl = "https://play.example/$id"
        var downloadUrl: String? = null
        var lyric: String? = null

        override suspend fun resolvePlayUrl(trackId: String): String {
            playIds += trackId
            return playUrl
        }

        override suspend fun resolveDownloadUrl(trackId: String): String? {
            downloadIds += trackId
            return downloadUrl
        }

        override suspend fun fetchLyrics(trackId: String): String? {
            lyricIds += trackId
            return lyric
        }
    }

    private val jamendo = FakeSource("jamendo", "Jamendo")
    private val webdav = FakeSource("webdav", "WebDAV")
    private val custom = FakeSource("custom", "自定义")
    private val manager = SourceManager(listOf(jamendo, webdav, custom))

    @Test
    fun all_fixed_order() {
        assertEquals(listOf("jamendo", "webdav", "custom"), manager.all.map { it.id })
    }

    @Test
    fun byId_found_and_missing() {
        assertEquals("WebDAV", manager.byId("webdav")?.displayName)
        assertNull(manager.byId("nope"))
    }

    @Test
    fun resolvePlayUrlFor_routes_to_matching_source() = runTest {
        assertEquals("https://play.example/webdav", manager.resolvePlayUrlFor("webdav", "42"))
        assertEquals(listOf("42"), webdav.playIds) // fake 收到 trackId
        assertTrue(jamendo.playIds.isEmpty()) // 未误路由
        assertTrue(custom.playIds.isEmpty())
    }

    @Test
    fun resolveDownloadUrlFor_routes_and_passes_null_through() = runTest {
        webdav.downloadUrl = "https://dl.example/a.mp3"
        assertEquals("https://dl.example/a.mp3", manager.resolveDownloadUrlFor("webdav", "42"))
        assertEquals(listOf("42"), webdav.downloadIds)
        // 平台不允许该曲 → null 原样透传
        assertNull(manager.resolveDownloadUrlFor("jamendo", "42"))
        assertEquals(listOf("42"), jamendo.downloadIds)
    }

    @Test
    fun fetchLyricsFor_routes_to_matching_source() = runTest {
        custom.lyric = "[00:01.00]测试"
        assertEquals("[00:01.00]测试", manager.fetchLyricsFor("custom", "7"))
        assertEquals(listOf("7"), custom.lyricIds)
        assertTrue(webdav.lyricIds.isEmpty())
    }

    @Test(expected = SourceException::class)
    fun unknown_source_throws() = runTest {
        manager.resolvePlayUrlFor("nope", "42")
    }

    /** 不触网的空 transport:仅用于生产构造的注册验证。 */
    private class NoopTransport : HttpTransport {
        override fun execute(request: HttpTransport.Request) =
            HttpTransport.Response(code = 200, body = ByteArray(0))
    }

    @Test
    fun production_constructor_registers_webdav_second() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("source_config", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        val manager = SourceManager(SourceConfigStore(context), NoopTransport())
        assertEquals(listOf("jamendo", "webdav", "custom"), manager.all.map { it.id })
        assertTrue(manager.byId("webdav") is WebDavSource)
    }
}
