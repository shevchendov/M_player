package com.mplayer.local.data.source.jamendo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import java.util.Collections

/** [JamendoSource] 行为测试:fake transport + JSON fixture,不触外网。 */
@RunWith(RobolectricTestRunner::class)
class JamendoSourceTest {

    /**
     * 记录请求并按「URL 子串 → (code, body)」脚本回放响应的假 transport;[failWith] 模拟断网,
     * [delaysMs] 按「URL 子串 → 毫秒」注入真实阻塞延迟构造乱序完成(PIN 1 测试用)。
     * 回退搜索已并行扇出:请求记录经 synchronizedList 线程安全(scripts/delaysMs 设置后只读,
     * 并发读安全)。
     */
    private class FakeTransport : HttpTransport {
        val requests: MutableList<HttpTransport.Request> = Collections.synchronizedList(mutableListOf())
        val scripts = mutableMapOf<String, Pair<Int, String>>()
        val delaysMs = mutableMapOf<String, Long>()
        var failWith: IOException? = null

        override fun execute(request: HttpTransport.Request): HttpTransport.Response {
            requests += request
            failWith?.let { throw it }
            delaysMs.entries.firstOrNull { request.url.contains(it.key) }?.let { Thread.sleep(it.value) }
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

    // ---------- 搜索:官方路径 ----------

    @Test
    fun search_builds_url_and_parses_tracks() = runTest {
        transport.scripts["&search="] = 200 to SEARCH_JSON
        val tracks = source.search("周杰伦", 0)

        // 官方路径非空:只发 1 次官方请求,不触发任何回退请求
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

    // ---------- 搜索:官方空 → 艺人/歌单回退 ----------

    @Test
    fun search_official_empty_falls_back_to_artists_then_playlists() = runTest {
        scriptFallbackSearch()

        val tracks = source.search("周杰伦", 0)

        // 官方探测 1 次(串行在前)+ 回退 5 请求(wave1 两路 namesearch 并行 + wave2 集合展开并行);
        // 扇出后请求到达顺序取决于调度,URL 集合断言(排序后全等):一个不少、一个不错
        assertEquals(6, transport.requests.size)
        assertEquals(
            "https://api.jamendo.com/v3.0/tracks/?client_id=test_client&format=json&limit=20&offset=0" +
                "&search=%E5%91%A8%E6%9D%B0%E4%BC%A6",
            transport.requests[0].url,
        )
        assertEquals(
            listOf(
                "https://api.jamendo.com/v3.0/artists?client_id=test_client&format=json&limit=3&offset=0" +
                    "&namesearch=%E5%91%A8%E6%9D%B0%E4%BC%A6",
                "https://api.jamendo.com/v3.0/artists/tracks?client_id=test_client&format=json&id=A100",
                "https://api.jamendo.com/v3.0/artists/tracks?client_id=test_client&format=json&id=A101",
                "https://api.jamendo.com/v3.0/playlists?client_id=test_client&format=json&limit=3&offset=0" +
                    "&namesearch=%E5%91%A8%E6%9D%B0%E4%BC%A6",
                "https://api.jamendo.com/v3.0/playlists/tracks?client_id=test_client&format=json&id=P200",
            ).sorted(),
            transport.requests.drop(1).map { it.url }.sorted(),
        )
        // 合并顺序(PIN 1:并行只改「取」,不改序):艺人曲目在前、歌单在后;按 trackId 首见
        // 去重(A101 与 P200 里的 t2 重复曲被丢弃);嵌套曲目缺 artist_name 时用所属集合名
        // 兜底,自带则保留;album_name 缺失为 null
        assertEquals(
            listOf(
                SourceTrack("jamendo", "t1", "歌一", "歌手甲", "专辑一", 200_000L),
                SourceTrack("jamendo", "t2", "歌二", "歌手甲", null, 180_000L),
                SourceTrack("jamendo", "t3", "歌三", "歌手乙", null, 150_000L),
                SourceTrack("jamendo", "t4", "歌四", "歌单丙", "专辑四", 220_000L),
            ),
            tracks,
        )
    }

    @Test
    fun search_fallback_collections_all_empty_returns_empty_list() = runTest {
        transport.scripts["&search="] = 200 to EMPTY_RESULTS_JSON
        transport.scripts["artists?"] = 200 to EMPTY_RESULTS_JSON
        transport.scripts["playlists?"] = 200 to EMPTY_RESULTS_JSON

        assertTrue(source.search("随便", 0).isEmpty())

        // 官方探测 + 两路 namesearch,均无集合可展开
        assertEquals(3, transport.requests.size)
    }

    @Test
    fun search_fallback_page1_skips_official_probe() = runTest {
        // 第 0 页判定为回退模式
        scriptFallbackSearch()
        source.search("周杰伦", 0)
        transport.requests.clear()

        source.search("周杰伦", 1)

        // 翻页:跳过官方 /tracks/? 探测,直接走回退路径
        assertFalse(transport.requests.any { it.url.contains("/tracks/?") })
        assertEquals(5, transport.requests.size)
        // namesearch offset = 3 * page
        val artistsUrl = transport.requests.first { it.url.contains("artists?") }.url
        assertTrue(artistsUrl, artistsUrl.contains("offset=3"))
        val playlistsUrl = transport.requests.first { it.url.contains("playlists?") }.url
        assertTrue(playlistsUrl, playlistsUrl.contains("offset=3"))
    }

    // ---------- 性能轮:探测下频(PIN 2)+ 并行扇出保序(PIN 1) ----------

    @Test
    fun search_probe_empty_sets_flag_and_next_page0_search_skips_probe() = runTest {
        scriptFallbackSearch()

        source.search("周杰伦", 0)

        // 第一次:恰好 1 次官方探测(返回空 → 标志置位)
        assertEquals(1, transport.requests.count { it.url.contains("/tracks/?") })
        transport.requests.clear()

        val tracks = source.search("周杰伦", 0)

        // 标志已置位:第二次第 0 页搜索零官方探测,直取回退(2 namesearch + 3 集合展开)
        assertEquals(0, transport.requests.count { it.url.contains("/tracks/?") })
        assertEquals(5, transport.requests.size)
        // 回退结果与首次完全一致(顺序语义不变)
        assertEquals(
            listOf(
                SourceTrack("jamendo", "t1", "歌一", "歌手甲", "专辑一", 200_000L),
                SourceTrack("jamendo", "t2", "歌二", "歌手甲", null, 180_000L),
                SourceTrack("jamendo", "t3", "歌三", "歌手乙", null, 150_000L),
                SourceTrack("jamendo", "t4", "歌四", "歌单丙", "专辑四", 220_000L),
            ),
            tracks,
        )
    }

    @Test
    fun search_probe_nonempty_keeps_probing_and_official_pagination() = runTest {
        transport.scripts["&search="] = 200 to SEARCH_JSON

        source.search("周杰伦", 0)
        assertEquals(1, transport.requests.count { it.url.contains("/tracks/?") }) // 首次探测
        transport.requests.clear()

        // 探测非空:标志**不置位**(PIN 2)→ 下一次第 0 页搜索(同查询)仍探测,保持官方模式
        source.search("周杰伦", 0)
        assertEquals(1, transport.requests.count { it.url.contains("/tracks/?") })

        // 官方模式记忆:同查询翻页走官方路径(offset=20),不发 namesearch
        transport.requests.clear()
        source.search("周杰伦", 1)
        assertEquals(1, transport.requests.size)
        val page1Url = transport.requests.single().url
        assertTrue(page1Url, page1Url.contains("/tracks/?") && page1Url.contains("offset=20"))
        assertFalse(page1Url, page1Url.contains("namesearch="))
    }

    @Test
    fun search_flag_set_page0_new_query_still_skips_probe() = runTest {
        transport.scripts["&search="] = 200 to EMPTY_RESULTS_JSON
        transport.scripts["artists?"] = 200 to EMPTY_RESULTS_JSON
        transport.scripts["playlists?"] = 200 to EMPTY_RESULTS_JSON

        source.search("周杰伦", 0) // 探测空 → 标志置位
        assertEquals(1, transport.requests.count { it.url.contains("/tracks/?") })

        source.search("新词", 0) // 换新查询:标志已置位 → 仍跳过探测直取回退

        // 探测计数不再增长(已置位后平台修复的感知推迟到下次启动,设计取舍)
        assertEquals(1, transport.requests.count { it.url.contains("/tracks/?") })
        assertTrue(transport.requests.any { it.url.contains("namesearch=%E6%96%B0%E8%AF%8D") })
    }

    @Test
    fun search_fallback_out_of_order_completion_keeps_serial_tree_order() = runTest {
        scriptFallbackSearch()
        // 注入真实阻塞延迟构造乱序完成:wave1 歌单路快于艺人路;wave2「后发起先完成」
        // (P200 ≈ 0ms → A101 150ms → A100 300ms)
        transport.delaysMs["artists?"] = 150
        transport.delaysMs["&id=A100"] = 300
        transport.delaysMs["&id=A101"] = 150
        transport.delaysMs["&id=P200"] = 0

        // 包 withContext(Dispatchers.IO):async 继承多线程池,真并行(生产同款 —— VM 侧即 IO)
        val tracks = withContext(Dispatchers.IO) { source.search("周杰伦", 0) }

        // 合并顺序与串行树序逐字节一致:艺人甲 t1/t2 → 艺人乙 t3 → 歌单丙 t4(t2 首见去重)
        assertEquals(
            listOf(
                SourceTrack("jamendo", "t1", "歌一", "歌手甲", "专辑一", 200_000L),
                SourceTrack("jamendo", "t2", "歌二", "歌手甲", null, 180_000L),
                SourceTrack("jamendo", "t3", "歌三", "歌手乙", null, 150_000L),
                SourceTrack("jamendo", "t4", "歌四", "歌单丙", "专辑四", 220_000L),
            ),
            tracks,
        )
        // 请求一个不少:探测 1 + namesearch 2 + 集合展开 3(并发记录不丢不重)
        assertEquals(6, transport.requests.size)
    }

    @Test
    fun search_fallback_caps_tracks_per_collection() = runTest {
        transport.scripts["&search="] = 200 to EMPTY_RESULTS_JSON
        transport.scripts["artists?"] = 200 to MANY_ARTISTS_JSON
        transport.scripts["&id=A900"] = 200 to ARTIST_A900_TRACKS_JSON
        transport.scripts["playlists?"] = 200 to EMPTY_RESULTS_JSON

        val tracks = source.search("多", 0)

        // 艺人有 12 首内嵌曲目,但每集合最多展开 10 首;歌单路为空,不再多发请求
        assertEquals(10, tracks.size)
        assertEquals("t01", tracks.first().trackId)
        assertEquals("t10", tracks.last().trackId)
    }

    // ---------- 播放/下载直链 ----------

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
    fun resolvePlayUrl_cache_miss_synthesizes_tokenless_url() = runTest {
        // 缓存未命中:平台按 id 查询已失效,不发任何请求,直接合成免签直链
        assertEquals(
            "https://prod-1.storage.jamendo.com/?trackid=42&format=mp31",
            source.resolvePlayUrl("42"),
        )
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun resolvePlayUrl_blank_audio_throws() = runTest {
        transport.scripts["&search="] = 200 to BLANK_URLS_JSON
        source.search("周杰伦", 0)
        try {
            source.resolvePlayUrl("42")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("播放地址缺失", e.message)
        }
    }

    @Test
    fun resolveDownloadUrl_cache_miss_returns_null_without_request() = runTest {
        // 缓存未命中:下载许可不可知,按「平台不允许」语义返回 null,不发请求
        assertNull(source.resolveDownloadUrl("42"))
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun resolveDownloadUrl_allowed_returns_audiodownload() = runTest {
        transport.scripts["&search="] = 200 to SEARCH_JSON
        source.search("周杰伦", 0)
        assertEquals("https://dl.example/42.mp3", source.resolveDownloadUrl("42"))
    }

    @Test
    fun resolveDownloadUrl_not_allowed_returns_null() = runTest {
        transport.scripts["&search="] = 200 to NOT_ALLOWED_JSON
        source.search("周杰伦", 0)
        assertNull(source.resolveDownloadUrl("42"))
    }

    @Test
    fun resolveDownloadUrl_allowed_but_blank_returns_null() = runTest {
        transport.scripts["&search="] = 200 to BLANK_URLS_JSON
        source.search("周杰伦", 0)
        assertNull(source.resolveDownloadUrl("42"))
    }

    @Test
    fun resolveDownloadUrl_missing_allowed_field_returns_null() = runTest {
        transport.scripts["&search="] = 200 to NO_ALLOWED_FIELD_JSON
        source.search("周杰伦", 0)
        assertNull(source.resolveDownloadUrl("42"))
    }

    // ---------- 错误语义 ----------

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

    /** 装配「官方空 → 艺人/歌单回退」全套响应脚本(两艺人 + 一歌单)。 */
    private fun scriptFallbackSearch() {
        transport.scripts["&search="] = 200 to EMPTY_RESULTS_JSON
        transport.scripts["artists?"] = 200 to ARTISTS_JSON
        transport.scripts["&id=A100"] = 200 to ARTIST_A100_TRACKS_JSON
        transport.scripts["&id=A101"] = 200 to ARTIST_A101_TRACKS_JSON
        transport.scripts["playlists?"] = 200 to PLAYLISTS_JSON
        transport.scripts["&id=P200"] = 200 to PLAYLIST_P200_TRACKS_JSON
    }

    private companion object {
        /** 官方搜索返回:单曲目、允许下载。 */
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

        /** results 为空:官方搜索无结果(触发回退判定)/ 集合列表为空。 */
        val EMPTY_RESULTS_JSON = """{"headers":{"status":"success"},"results":[]}"""

        /** 网关/代理劫持场景:HTTP 200 但响应体不是合法 JSON。 */
        val GATEWAY_HTML_BODY = """<html><body>502 Bad Gateway</body></html>"""

        /** 回退 namesearch 命中:两个艺人(A100 歌手甲 / A101 歌手乙)。 */
        val ARTISTS_JSON = """{
            "headers": {"status": "success"},
            "results": [
                {"id": "A100", "name": "歌手甲", "joindate": "2010-01-01"},
                {"id": "A101", "name": "歌手乙", "joindate": "2011-02-02"}
            ]
        }"""

        /** 回退 namesearch 命中:一个歌单(P200 歌单丙)。 */
        val PLAYLISTS_JSON = """{
            "headers": {"status": "success"},
            "results": [
                {"id": "P200", "name": "歌单丙", "creationdate": "2020-03-03"}
            ]
        }"""

        /** 艺人 A100 内嵌曲目:t1(缺 artist_name → 集合名兜底;有专辑)、t2(自带 artist_name;缺专辑)。 */
        val ARTIST_A100_TRACKS_JSON = """{
            "headers": {"status": "success"},
            "results": [{
                "id": "A100",
                "name": "歌手甲",
                "tracks": [
                    {
                        "id": "t1",
                        "name": "歌一",
                        "duration": "200",
                        "album_name": "专辑一",
                        "audio": "https://play.example/t1.mp3",
                        "audiodownload": "https://dl.example/t1.mp3",
                        "audiodownload_allowed": true
                    },
                    {
                        "id": "t2",
                        "name": "歌二",
                        "artist_name": "歌手甲",
                        "duration": "180",
                        "audio": "https://play.example/t2.mp3",
                        "audiodownload": "https://dl.example/t2.mp3",
                        "audiodownload_allowed": true
                    }
                ]
            }]
        }"""

        /** 艺人 A101 内嵌曲目:t2(与 A100 重复,应被去重)、t3(缺 artist_name → 集合名兜底)。 */
        val ARTIST_A101_TRACKS_JSON = """{
            "headers": {"status": "success"},
            "results": [{
                "id": "A101",
                "name": "歌手乙",
                "tracks": [
                    {
                        "id": "t2",
                        "name": "重复曲甲",
                        "artist_name": "歌手乙",
                        "duration": "111",
                        "audio": "https://play.example/t2dup.mp3",
                        "audiodownload": "",
                        "audiodownload_allowed": false
                    },
                    {
                        "id": "t3",
                        "name": "歌三",
                        "duration": "150",
                        "audio": "https://play.example/t3.mp3",
                        "audiodownload": "https://dl.example/t3.mp3",
                        "audiodownload_allowed": true
                    }
                ]
            }]
        }"""

        /** 歌单 P200 内嵌曲目:t2(再次重复,应被去重)、t4(缺 artist_name → 歌单名兜底;有专辑)。 */
        val PLAYLIST_P200_TRACKS_JSON = """{
            "headers": {"status": "success"},
            "results": [{
                "id": "P200",
                "name": "歌单丙",
                "tracks": [
                    {
                        "id": "t2",
                        "name": "重复曲乙",
                        "duration": "222",
                        "audio": "https://play.example/t2dup2.mp3",
                        "audiodownload_allowed": false
                    },
                    {
                        "id": "t4",
                        "name": "歌四",
                        "duration": "220",
                        "album_name": "专辑四",
                        "audio": "https://play.example/t4.mp3",
                        "audiodownload": "https://dl.example/t4.mp3",
                        "audiodownload_allowed": true
                    }
                ]
            }]
        }"""

        /** 回退 namesearch 命中:单个艺人(A900 多曲歌手)。 */
        val MANY_ARTISTS_JSON = """{
            "headers": {"status": "success"},
            "results": [
                {"id": "A900", "name": "多曲歌手"}
            ]
        }"""

        /** 艺人 A900 内嵌 12 首曲目(t01..t12):验证每集合最多展开 10 首。 */
        val ARTIST_A900_TRACKS_JSON = """{
            "headers": {"status": "success"},
            "results": [{
                "id": "A900",
                "name": "多曲歌手",
                "tracks": [
                    {"id": "t01", "name": "曲一", "duration": "100", "audio": "https://play.example/t01.mp3", "audiodownload_allowed": false},
                    {"id": "t02", "name": "曲二", "duration": "100", "audio": "https://play.example/t02.mp3", "audiodownload_allowed": false},
                    {"id": "t03", "name": "曲三", "duration": "100", "audio": "https://play.example/t03.mp3", "audiodownload_allowed": false},
                    {"id": "t04", "name": "曲四", "duration": "100", "audio": "https://play.example/t04.mp3", "audiodownload_allowed": false},
                    {"id": "t05", "name": "曲五", "duration": "100", "audio": "https://play.example/t05.mp3", "audiodownload_allowed": false},
                    {"id": "t06", "name": "曲六", "duration": "100", "audio": "https://play.example/t06.mp3", "audiodownload_allowed": false},
                    {"id": "t07", "name": "曲七", "duration": "100", "audio": "https://play.example/t07.mp3", "audiodownload_allowed": false},
                    {"id": "t08", "name": "曲八", "duration": "100", "audio": "https://play.example/t08.mp3", "audiodownload_allowed": false},
                    {"id": "t09", "name": "曲九", "duration": "100", "audio": "https://play.example/t09.mp3", "audiodownload_allowed": false},
                    {"id": "t10", "name": "曲十", "duration": "100", "audio": "https://play.example/t10.mp3", "audiodownload_allowed": false},
                    {"id": "t11", "name": "曲十一", "duration": "100", "audio": "https://play.example/t11.mp3", "audiodownload_allowed": false},
                    {"id": "t12", "name": "曲十二", "duration": "100", "audio": "https://play.example/t12.mp3", "audiodownload_allowed": false}
                ]
            }]
        }"""
    }
}
