package com.mplayer.local.data.source.jamendo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceTrack
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** [JamendoSource] 行为测试:fake transport + JSON fixture,不触外网。 */
@RunWith(RobolectricTestRunner::class)
class JamendoSourceTest {

    /** 记录请求并按「URL 子串 → (code, body)」脚本回放响应的假 transport;[failWith] 模拟断网。 */
    private class FakeTransport : HttpTransport {
        val requests = mutableListOf<HttpTransport.Request>()
        val scripts = mutableMapOf<String, Pair<Int, String>>()
        var failWith: IOException? = null

        override fun execute(request: HttpTransport.Request): HttpTransport.Response {
            requests += request
            failWith?.let { throw it }
            val (code, body) = scripts.entries.firstOrNull { request.url.contains(it.key) }
                ?.value ?: error("未配置响应脚本:${request.url}")
            return HttpTransport.Response(code = code, body = body.toByteArray(Charsets.UTF_8))
        }
    }

    private lateinit var store: SourceConfigStore
    private lateinit var transport: FakeTransport
    private lateinit var source: JamendoSource

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // 清空避免测试间串扰
        context.getSharedPreferences("source_config", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        store = SourceConfigStore(context)
        store.jamendoClientId = "test_client"
        transport = FakeTransport()
        source = JamendoSource(store, transport)
    }

    @Test
    fun search_builds_url_and_parses_tracks() = runTest {
        transport.scripts["&search="] = 200 to SEARCH_JSON
        val tracks = source.search("周杰伦", 0)

        assertEquals(1, transport.requests.size)
        val url = transport.requests.single().url
        assertTrue(url, url.startsWith("https://api.jamendo.com/v3.0/tracks/?"))
        assertTrue(url, url.contains("client_id=test_client"))
        assertTrue(url, url.contains("format=json"))
        assertTrue(url, url.contains("limit=20"))
        assertTrue(url, url.contains("offset=0"))
        // query 已 URL 编码
        assertTrue(url, url.contains("search=%E5%91%A8%E6%9D%B0%E4%BC%A6"))
        // id/name/artist_name/album_name/duration(秒→毫秒)逐字段对位
        assertEquals(
            listOf(SourceTrack("jamendo", "42", "曲名", "歌手", "专辑", 180_000L)),
            tracks,
        )
    }

    @Test
    fun search_page_maps_to_offset() = runTest {
        transport.scripts["&search="] = 200 to SEARCH_JSON
        source.search("周杰伦", 2)
        assertTrue(transport.requests.single().url, transport.requests.single().url.contains("offset=40"))
    }

    @Test
    fun search_empty_results_returns_empty_list() = runTest {
        transport.scripts["&search="] = 200 to EMPTY_RESULTS_JSON
        assertTrue(source.search("随便", 0).isEmpty())
    }

    @Test
    fun resolvePlayUrl_hits_cache_after_search() = runTest {
        transport.scripts["&search="] = 200 to SEARCH_JSON
        source.search("周杰伦", 0)
        assertEquals("https://play.example/42.mp3", source.resolvePlayUrl("42"))
        // 缓存命中,未再发请求
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun resolveDownloadUrl_hits_cache_after_search() = runTest {
        transport.scripts["&search="] = 200 to SEARCH_JSON
        source.search("周杰伦", 0)
        assertEquals("https://dl.example/42.mp3", source.resolveDownloadUrl("42"))
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun resolvePlayUrl_cache_miss_fetches_by_id() = runTest {
        transport.scripts["&id="] = 200 to SEARCH_JSON
        assertEquals("https://play.example/42.mp3", source.resolvePlayUrl("42"))
        assertEquals(1, transport.requests.size)
        val url = transport.requests.single().url
        assertTrue(url, url.contains("client_id=test_client"))
        assertTrue(url, url.contains("id=42"))
    }

    @Test
    fun resolvePlayUrl_unknown_track_throws() = runTest {
        transport.scripts["&id="] = 200 to EMPTY_RESULTS_JSON
        try {
            source.resolvePlayUrl("999")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("曲目不存在", e.message)
        }
    }

    @Test
    fun resolvePlayUrl_blank_audio_throws() = runTest {
        transport.scripts["&id="] = 200 to BLANK_URLS_JSON
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("播放地址缺失", e.message)
        }
    }

    @Test
    fun resolveDownloadUrl_allowed_returns_audiodownload() = runTest {
        transport.scripts["&id="] = 200 to SEARCH_JSON
        assertEquals("https://dl.example/42.mp3", source.resolveDownloadUrl("42"))
    }

    @Test
    fun resolveDownloadUrl_not_allowed_returns_null() = runTest {
        transport.scripts["&id="] = 200 to NOT_ALLOWED_JSON
        assertNull(source.resolveDownloadUrl("42"))
    }

    @Test
    fun resolveDownloadUrl_allowed_but_blank_returns_null() = runTest {
        transport.scripts["&id="] = 200 to BLANK_URLS_JSON
        assertNull(source.resolveDownloadUrl("42"))
    }

    @Test
    fun resolveDownloadUrl_missing_allowed_field_returns_null() = runTest {
        transport.scripts["&id="] = 200 to NO_ALLOWED_FIELD_JSON
        assertNull(source.resolveDownloadUrl("42"))
    }

    @Test
    fun network_error_wraps_as_source_exception() = runTest {
        transport.failWith = IOException("断网")
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("网络错误", e.message)
            assertEquals("断网", e.cause?.message)
        }
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun http_error_throws_source_exception() = runTest {
        transport.scripts["&search="] = 500 to """{"error":"boom"}"""
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("搜索失败(HTTP 500)", e.message)
        }
    }

    @Test
    fun search_invalid_json_wraps_as_source_exception() = runTest {
        transport.scripts["&search="] = 200 to GATEWAY_HTML_BODY
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("解析失败", e.message)
            // 原始解析异常保留为 cause
            assertTrue(e.cause is SerializationException)
        }
    }

    @Test
    fun resolvePlayUrl_invalid_json_wraps_as_source_exception() = runTest {
        transport.scripts["&id="] = 200 to GATEWAY_HTML_BODY
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("解析失败", e.message)
            assertTrue(e.cause is SerializationException)
        }
    }

    @Test
    fun not_configured_throws_before_any_request() = runTest {
        store.jamendoClientId = ""
        assertFalse(source.isConfigured)
        for (action in listOf<(suspend () -> Unit)>(
            { source.search("x", 0) },
            { source.resolvePlayUrl("42") },
            { source.resolveDownloadUrl("42") },
        )) {
            try {
                action()
                fail("应抛 SourceException")
            } catch (e: SourceException) {
                assertEquals("音源未配置", e.message)
            }
        }
        // 未触网
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun source_flags_and_fetchLyrics() = runTest {
        assertEquals("jamendo", source.id)
        assertEquals("Jamendo", source.displayName)
        assertTrue(source.canDownload)
        assertTrue(source.isConfigured)
        // Jamendo 无歌词源,固定 null
        assertNull(source.fetchLyrics("42"))
        assertTrue(transport.requests.isEmpty())
    }

    private companion object {
        /** search 与按 id 查询共用:单曲目、允许下载。 */
        val SEARCH_JSON = """{
            "headers": {"status": "success"},
            "results": [{
                "id": "42",
                "name": "曲名",
                "artist_name": "歌手",
                "album_name": "专辑",
                "duration": "180",
                "audio": "https://play.example/42.mp3",
                "audiodownload": "https://dl.example/42.mp3",
                "audiodownload_allowed": true
            }]
        }"""

        /** 平台禁止下载:audiodownload_allowed=false。 */
        val NOT_ALLOWED_JSON = """{
            "results": [{
                "id": "42",
                "name": "曲名",
                "artist_name": "歌手",
                "album_name": "专辑",
                "duration": "180",
                "audio": "https://play.example/42.mp3",
                "audiodownload": "https://dl.example/42.mp3",
                "audiodownload_allowed": false
            }]
        }"""

        /** audio/audiodownload 均为空串:播放抛异常,下载按不可下载处理。 */
        val BLANK_URLS_JSON = """{
            "results": [{
                "id": "42",
                "name": "曲名",
                "artist_name": "歌手",
                "album_name": "专辑",
                "duration": "180",
                "audio": "",
                "audiodownload": "",
                "audiodownload_allowed": true
            }]
        }"""

        /** 缺 audiodownload_allowed 字段:按 false 处理。 */
        val NO_ALLOWED_FIELD_JSON = """{
            "results": [{
                "id": "42",
                "name": "曲名",
                "artist_name": "歌手",
                "album_name": "专辑",
                "duration": "180",
                "audio": "https://play.example/42.mp3",
                "audiodownload": "https://dl.example/42.mp3"
            }]
        }"""

        /** results 为空:曲目不存在 / 搜索无结果。 */
        val EMPTY_RESULTS_JSON = """{"headers":{"status":"success"},"results":[]}"""

        /** 网关/代理劫持场景:HTTP 200 但响应体不是合法 JSON。 */
        val GATEWAY_HTML_BODY = """<html><body>502 Bad Gateway</body></html>"""
    }
}
