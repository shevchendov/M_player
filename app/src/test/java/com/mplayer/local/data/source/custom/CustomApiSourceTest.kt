package com.mplayer.local.data.source.custom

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

/** [CustomApiSource] 行为测试:fake transport + JSON fixture,两种协议档位各一组,不触外网。 */
@RunWith(RobolectricTestRunner::class)
class CustomApiSourceTest {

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
    private lateinit var source: CustomApiSource

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // 清空避免测试间串扰
        context.getSharedPreferences("source_config", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        store = SourceConfigStore(context)
        store.customApiUrl = "https://api.example.com"
        transport = FakeTransport()
        source = CustomApiSource(store, transport)
    }

    // ---------- GENERIC 档位 ----------

    @Test
    fun search_generic_builds_url_and_parses_tracks() = runTest {
        transport.scripts["/search?"] = 200 to GENERIC_SEARCH_JSON
        val tracks = source.search("周杰伦", 0)

        assertEquals(1, transport.requests.size)
        val url = transport.requests.single().url
        assertTrue(url, url.startsWith("https://api.example.com/search?"))
        assertTrue(url, url.contains("q=%E5%91%A8%E6%9D%B0%E4%BC%A6"))
        assertTrue(url, url.contains("page=0"))
        // id/title/artist/album/durationMs(原值)逐字段对位
        assertEquals(
            listOf(SourceTrack("custom", "42", "曲名", "歌手", "专辑", 180_000L)),
            tracks,
        )
    }

    @Test
    fun search_generic_page_maps_directly() = runTest {
        transport.scripts["/search?"] = 200 to GENERIC_SEARCH_JSON
        source.search("周杰伦", 2)
        assertTrue(transport.requests.single().url, transport.requests.single().url.contains("page=2"))
    }

    @Test
    fun search_generic_top_level_not_array_throws() = runTest {
        // 错误形态的合法 JSON(顶层非数组)不许静默返回空
        transport.scripts["/search?"] = 200 to """{"error":"boom"}"""
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("解析失败", e.message)
        }
    }

    @Test
    fun resolvePlayUrl_generic_parses_url_field() = runTest {
        transport.scripts["/url?"] = 200 to GENERIC_URL_JSON
        assertEquals("https://cdn.example/42.mp3", source.resolvePlayUrl("42"))
        val url = transport.requests.single().url
        assertTrue(url, url.startsWith("https://api.example.com/url?"))
        assertTrue(url, url.contains("id=42"))
    }

    @Test
    fun resolvePlayUrl_generic_blank_url_throws() = runTest {
        transport.scripts["/url?"] = 200 to """{"url":""}"""
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("该曲目不可播放", e.message)
        }
    }

    @Test
    fun resolveDownloadUrl_returns_same_as_play_url() = runTest {
        transport.scripts["/url?"] = 200 to GENERIC_URL_JSON
        // 直链为普通 GET URL 可存:下载与播放同值;不缓存 → 各发一次请求
        assertEquals(
            source.resolvePlayUrl("42"),
            source.resolveDownloadUrl("42"),
        )
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun fetchLyrics_generic_parses_lyric_field() = runTest {
        transport.scripts["/lyric?"] = 200 to GENERIC_LYRIC_JSON
        assertEquals("[00:01.00] generic 歌词", source.fetchLyrics("42"))
        val url = transport.requests.single().url
        assertTrue(url, url.startsWith("https://api.example.com/lyric?"))
        assertTrue(url, url.contains("id=42"))
    }

    @Test
    fun fetchLyrics_generic_missing_or_blank_returns_null() = runTest {
        transport.scripts["/lyric?"] = 200 to """{}"""
        assertNull(source.fetchLyrics("42"))
        transport.scripts["/lyric?"] = 200 to """{"lyric":""}"""
        assertNull(source.fetchLyrics("42"))
    }

    // ---------- NETEASE 档位 ----------

    @Test
    fun search_netease_builds_url_and_parses_tracks() = runTest {
        store.customApiProfile = "NETEASE"
        transport.scripts["/search?"] = 200 to NETEASE_SEARCH_JSON
        val tracks = source.search("周杰伦", 0)

        assertEquals(1, transport.requests.size)
        val url = transport.requests.single().url
        assertTrue(url, url.startsWith("https://api.example.com/search?"))
        assertTrue(url, url.contains("keywords=%E5%91%A8%E6%9D%B0%E4%BC%A6"))
        assertTrue(url, url.contains("limit=30"))
        assertTrue(url, url.contains("offset=0"))
        // id/name/artists[0]/album.name 对位;duration 已是毫秒,不再乘 1000
        assertEquals(
            listOf(SourceTrack("custom", "42", "歌名", "歌手A", "专辑名", 210_000L)),
            tracks,
        )
    }

    @Test
    fun search_netease_page_maps_to_offset() = runTest {
        store.customApiProfile = "NETEASE"
        transport.scripts["/search?"] = 200 to NETEASE_SEARCH_JSON
        source.search("周杰伦", 2)
        assertTrue(transport.requests.single().url, transport.requests.single().url.contains("offset=60"))
    }

    @Test
    fun search_netease_error_body_throws() = runTest {
        // 顶层非零 code 的错误结构 / result.songs 缺失,均不许静默返回空
        store.customApiProfile = "NETEASE"
        transport.scripts["/search?"] = 200 to """{"code":400,"msg":"拒绝"}"""
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("搜索失败", e.message)
        }
        transport.scripts["/search?"] = 200 to """{"code":200,"result":{}}"""
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("搜索失败", e.message)
        }
    }

    @Test
    fun search_netease_empty_songs_returns_empty_list() = runTest {
        store.customApiProfile = "NETEASE"
        transport.scripts["/search?"] = 200 to """{"code":200,"result":{"songs":[]}}"""
        assertTrue(source.search("随便", 0).isEmpty())
    }

    @Test
    fun resolvePlayUrl_netease_parses_data_first_url() = runTest {
        store.customApiProfile = "NETEASE"
        transport.scripts["/song/url?"] = 200 to NETEASE_URL_JSON
        assertEquals("https://cdn.example/42.mp3", source.resolvePlayUrl("42"))
        val url = transport.requests.single().url
        assertTrue(url, url.startsWith("https://api.example.com/song/url?"))
        assertTrue(url, url.contains("id=42"))
    }

    @Test
    fun resolvePlayUrl_netease_empty_data_or_blank_url_throws() = runTest {
        store.customApiProfile = "NETEASE"
        transport.scripts["/song/url?"] = 200 to """{"data":[]}"""
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("该曲目不可播放", e.message)
        }
        transport.scripts["/song/url?"] = 200 to """{"data":[{"url":""}]}"""
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("该曲目不可播放", e.message)
        }
    }

    @Test
    fun fetchLyrics_netease_parses_lrc_lyric() = runTest {
        store.customApiProfile = "NETEASE"
        transport.scripts["/lyric?"] = 200 to NETEASE_LYRIC_JSON
        assertEquals("[00:01.00] netease 歌词", source.fetchLyrics("42"))
    }

    @Test
    fun fetchLyrics_netease_missing_lrc_returns_null() = runTest {
        store.customApiProfile = "NETEASE"
        transport.scripts["/lyric?"] = 200 to """{"code":200}"""
        assertNull(source.fetchLyrics("42"))
    }

    // ---------- 档位切换 ----------

    @Test
    fun profile_switch_applies_immediately_on_same_instance() = runTest {
        // 默认缺省档位 = GENERIC
        transport.scripts["/search?"] = 200 to GENERIC_SEARCH_JSON
        source.search("周杰伦", 0)
        assertTrue(transport.requests.last().url, transport.requests.last().url.contains("q="))
        assertFalse(transport.requests.last().url, transport.requests.last().url.contains("keywords="))

        // 切到 NETEASE:同一实例即时生效
        transport.scripts.clear()
        transport.scripts["/search?"] = 200 to NETEASE_SEARCH_JSON
        store.customApiProfile = "NETEASE"
        source.search("周杰伦", 0)
        assertTrue(transport.requests.last().url, transport.requests.last().url.contains("keywords="))
        assertTrue(transport.requests.last().url, transport.requests.last().url.contains("limit=30"))

        // 切回 GENERIC
        transport.scripts.clear()
        transport.scripts["/search?"] = 200 to GENERIC_SEARCH_JSON
        store.customApiProfile = "GENERIC"
        source.search("周杰伦", 0)
        assertTrue(transport.requests.last().url, transport.requests.last().url.contains("q="))

        // 非法档位取值回落 GENERIC
        store.customApiProfile = "BOGUS"
        source.search("周杰伦", 0)
        assertTrue(transport.requests.last().url, transport.requests.last().url.contains("q="))
        assertFalse(transport.requests.last().url, transport.requests.last().url.contains("keywords="))
    }

    // ---------- 统一错误映射 ----------

    @Test
    fun search_invalid_json_wraps_as_source_exception() = runTest {
        // 网关/代理劫持场景:HTTP 200 但响应体不是合法 JSON
        transport.scripts["/search?"] = 200 to """<html><body>502 Bad Gateway</body></html>"""
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("解析失败", e.message)
            assertTrue(e.cause is SerializationException)
        }
    }

    @Test
    fun resolvePlayUrl_invalid_json_wraps_as_source_exception() = runTest {
        transport.scripts["/url?"] = 200 to """<html><body>502 Bad Gateway</body></html>"""
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("解析失败", e.message)
            assertTrue(e.cause is SerializationException)
        }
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
    fun http_error_throws_search_failure() = runTest {
        transport.scripts["/search?"] = 500 to """{"error":"boom"}"""
        try {
            source.search("周杰伦", 0)
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("搜索失败(HTTP 500)", e.message)
        }
    }

    @Test
    fun resolvePlayUrl_http_error_throws_fetch_failure() = runTest {
        transport.scripts["/url?"] = 500 to """{"error":"boom"}"""
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("获取播放地址失败(HTTP 500)", e.message)
        }
    }

    @Test
    fun fetchLyrics_http_error_throws_fetch_failure() = runTest {
        transport.scripts["/lyric?"] = 500 to """{"error":"boom"}"""
        try {
            source.fetchLyrics("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("获取歌词失败(HTTP 500)", e.message)
        }
    }

    @Test
    fun not_configured_throws_before_any_request() = runTest {
        store.customApiUrl = ""
        assertFalse(source.isConfigured)
        for (action in listOf<(suspend () -> Unit)>(
            { source.search("x", 0) },
            { source.resolvePlayUrl("42") },
            { source.resolveDownloadUrl("42") },
            { source.fetchLyrics("42") },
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
    fun source_flags() = runTest {
        assertEquals("custom", source.id)
        assertEquals("自定义", source.displayName)
        assertTrue(source.canDownload)
        assertTrue(source.isConfigured)
    }

    private companion object {
        /** GENERIC 搜索:顶层数组,durationMs 为毫秒原值。 */
        val GENERIC_SEARCH_JSON = """[
            {"id": "42", "title": "曲名", "artist": "歌手", "album": "专辑", "durationMs": 180000}
        ]"""

        /** GENERIC 直链:{"url":"..."}。 */
        val GENERIC_URL_JSON = """{"url":"https://cdn.example/42.mp3"}"""

        /** GENERIC 歌词:{"lyric":"..."}。 */
        val GENERIC_LYRIC_JSON = """{"lyric":"[00:01.00] generic 歌词"}"""

        /** NETEASE 搜索:result.songs,duration 已是毫秒;artists 取首个非空名。 */
        val NETEASE_SEARCH_JSON = """{
            "code": 200,
            "result": {"songs": [{
                "id": 42,
                "name": "歌名",
                "artists": [{"name": "歌手A"}, {"name": "歌手B"}],
                "album": {"name": "专辑名"},
                "duration": 210000
            }]}
        }"""

        /** NETEASE 直链:data[0].url。 */
        val NETEASE_URL_JSON = """{"data":[{"url":"https://cdn.example/42.mp3","code":200}]}"""

        /** NETEASE 歌词:lrc.lyric。 */
        val NETEASE_LYRIC_JSON = """{"code":200,"lrc":{"lyric":"[00:01.00] netease 歌词"}}"""
    }
}
