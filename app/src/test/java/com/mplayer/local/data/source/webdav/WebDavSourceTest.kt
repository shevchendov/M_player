package com.mplayer.local.data.source.webdav

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceEntry
import com.mplayer.local.data.source.SourceException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.util.Base64

/** [WebDavSource] 行为测试:fake transport + 207 multistatus fixture,不触外网。 */
@RunWith(RobolectricTestRunner::class)
class WebDavSourceTest {

    /** 记录请求并按「method+URL 精确相等」脚本回放响应的假 transport;[failWith] 模拟断网。 */
    private class FakeTransport : HttpTransport {
        val requests = mutableListOf<HttpTransport.Request>()
        private val scripts = mutableMapOf<Pair<String, String>, Pair<Int, String>>()
        private val scriptsBytes = mutableMapOf<Pair<String, String>, Pair<Int, ByteArray>>()
        var failWith: IOException? = null

        /** 注册脚本:method+URL 完全相等才命中,避免子串匹配的次序陷阱。 */
        fun script(method: String, url: String, code: Int, body: String) {
            scripts[method to url] = code to body
        }

        /** 注册原始字节脚本(GBK 歌词等非 UTF-8 响应)。 */
        fun scriptBytes(method: String, url: String, code: Int, body: ByteArray) {
            scriptsBytes[method to url] = code to body
        }

        override fun execute(request: HttpTransport.Request): HttpTransport.Response {
            requests += request
            failWith?.let { throw it }
            scriptsBytes[request.method to request.url]?.let { (code, body) ->
                return HttpTransport.Response(code = code, body = body)
            }
            val (code, body) = scripts[request.method to request.url]
                ?: error("未配置响应脚本:${request.method} ${request.url}")
            return HttpTransport.Response(code = code, body = body.toByteArray(Charsets.UTF_8))
        }
    }

    private lateinit var store: SourceConfigStore
    private lateinit var transport: FakeTransport
    private lateinit var source: WebDavSource

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // 清空避免测试间串扰
        context.getSharedPreferences("source_config", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        store = SourceConfigStore(context)
        store.webDavUrl = BASE_URL
        transport = FakeTransport()
        source = WebDavSource(store, transport)
    }

    @Test
    fun browse_root_lists_mixed_entries_and_excludes_self() = runTest {
        transport.script("PROPFIND", "${BASE_URL}/", 207, ROOT_MULTISTATUS)

        val entries = source.browse("")

        assertEquals(1, transport.requests.size)
        val request = transport.requests.single()
        assertEquals("PROPFIND", request.method)
        assertEquals("${BASE_URL}/", request.url)
        assertEquals("1", request.headers["Depth"])
        // 自身条目(/music/)被排除;目录/文件按 href 与 collection 标记对位
        assertEquals(
            listOf(
                SourceEntry(name = "音乐", isDirectory = true, path = "/音乐/"),
                SourceEntry(name = "晴天.mp3", isDirectory = false, path = "/晴天.mp3"),
            ),
            entries,
        )
    }

    @Test
    fun browse_subdirectory_drills_down() = runTest {
        val dirUrl = "${BASE_URL}/%E9%9F%B3%E4%B9%90/"
        transport.script("PROPFIND", dirUrl, 207, SUBDIR_MULTISTATUS)

        val entries = source.browse("/音乐/")

        assertEquals(1, transport.requests.size)
        assertEquals(dirUrl, transport.requests.single().url)
        assertEquals(
            listOf(SourceEntry(name = "晴天.mp3", isDirectory = false, path = "/音乐/晴天.mp3")),
            entries,
        )
    }

    @Test
    fun browse_directory_without_trailing_slash_detected_by_collection_flag() = runTest {
        transport.script("PROPFIND", "${BASE_URL}/", 207, COLLECTION_ONLY_MULTISTATUS)

        val entries = source.browse("/")

        // href 不带尾「/」,仅凭 <collection> 标记判目录,且 path 补回尾「/」
        assertEquals(
            listOf(SourceEntry(name = "相册", isDirectory = true, path = "/相册/")),
            entries,
        )
    }

    @Test
    fun buildFileUrl_encodes_each_segment() {
        assertEquals(
            "${BASE_URL}/%E9%9F%B3%E4%B9%90%20%E6%96%87%E4%BB%B6/a%20b.mp3",
            source.buildFileUrl("/音乐 文件/a b.mp3"),
        )
    }

    @Test
    fun buildFileUrl_root_and_trailing_slash() {
        assertEquals("${BASE_URL}/", source.buildFileUrl("/"))
        assertEquals("${BASE_URL}/", source.buildFileUrl(""))
        assertEquals(
            "${BASE_URL}/%E9%9F%B3%E4%B9%90/",
            source.buildFileUrl("/音乐/"),
        )
    }

    @Test
    fun browse_sends_basic_auth_header_when_credentials_present() = runTest {
        store.webDavUser = "alice"
        store.webDavPassword = "secret"
        transport.script("PROPFIND", "${BASE_URL}/", 207, ROOT_MULTISTATUS)

        source.browse("")

        val headers = transport.requests.single().headers
        val expected = "Basic " +
            Base64.getEncoder().encodeToString("alice:secret".toByteArray(Charsets.UTF_8))
        assertEquals(expected, headers["Authorization"])
        assertEquals("1", headers["Depth"])
    }

    @Test
    fun browse_omits_auth_header_without_credentials() = runTest {
        transport.script("PROPFIND", "${BASE_URL}/", 207, ROOT_MULTISTATUS)

        source.browse("")

        val headers = transport.requests.single().headers
        assertFalse(headers.containsKey("Authorization"))
        assertEquals("1", headers["Depth"])
    }

    @Test
    fun browse_non_207_throws_connection_failed() = runTest {
        transport.script("PROPFIND", "${BASE_URL}/", 401, "unauthorized")

        try {
            source.browse("")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("连接失败(HTTP 401)", e.message)
        }
    }

    @Test
    fun browse_multistatus_without_response_throws_parse_failed() = runTest {
        transport.script("PROPFIND", "${BASE_URL}/", 207, EMPTY_MULTISTATUS)

        try {
            source.browse("")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("解析失败", e.message)
        }
    }

    @Test
    fun browse_non_xml_body_throws_parse_failed_with_cause() = runTest {
        transport.script("PROPFIND", "${BASE_URL}/", 207, "<123>不是合法 XML")

        try {
            source.browse("")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("解析失败", e.message)
            assertTrue(e.cause is XmlPullParserException)
        }
    }

    @Test
    fun browse_network_error_wraps_as_source_exception() = runTest {
        transport.failWith = IOException("断网")

        try {
            source.browse("")
            fail("应抛 SourceException")
        } catch (e: SourceException) {
            assertEquals("网络错误", e.message)
            assertEquals("断网", e.cause?.message)
        }
    }

    @Test
    fun browse_gbk_encoded_body_decodes_chinese_names() = runTest {
        // 评审修复(建议 10)回归:GBK 编码服务器返回 href 含**未转义**原生 GBK 中文字节,
        // 硬编码 UTF-8 解码会碎成 U+FFFD;应经 GBK 降级正确还原
        val gbkXml = """
            <?xml version="1.0" encoding="GB2312"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/music/华语/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()
        transport.scriptBytes(
            "PROPFIND",
            "${BASE_URL}/",
            207,
            gbkXml.toByteArray(java.nio.charset.Charset.forName("GBK")),
        )

        val entries = source.browse("")

        assertEquals(listOf(SourceEntry(name = "华语", isDirectory = true, path = "/华语/")), entries)
    }

    @Test
    fun not_configured_throws_before_any_request() = runTest {
        store.webDavUrl = ""
        assertFalse(source.isConfigured)

        for (action in listOf<(suspend () -> Unit)>(
            { source.browse("/") },
            { source.resolvePlayUrl("${BASE_URL}/a.mp3") },
            { source.fetchLyrics("${BASE_URL}/a.mp3") },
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
    fun resolvePlayUrl_returns_track_id_and_validates_scheme() = runTest {
        val trackId = "${BASE_URL}/%E6%99%B4%E5%A4%A9.mp3"
        assertEquals(trackId, source.resolvePlayUrl(trackId))
        assertEquals(trackId, source.resolveDownloadUrl(trackId))
        // 原样返回,不触网
        assertTrue(transport.requests.isEmpty())

        for (bad in listOf("ftp://dav.example.com/a.mp3", "mplayer-src://webdav/x", "", "/music/a.mp3")) {
            try {
                source.resolvePlayUrl(bad)
                fail("应抛 SourceException")
            } catch (e: SourceException) {
                assertEquals("无效的文件地址", e.message)
            }
        }
    }

    @Test
    fun fetchLyrics_returns_lrc_text_on_2xx() = runTest {
        val trackId = source.buildFileUrl("/晴天.mp3")
        assertEquals("${BASE_URL}/%E6%99%B4%E5%A4%A9.mp3", trackId)
        val lrcUrl = "${BASE_URL}/%E6%99%B4%E5%A4%A9.lrc"
        transport.script("GET", lrcUrl, 200, "[00:01.00]晴天歌词")

        assertEquals("[00:01.00]晴天歌词", source.fetchLyrics(trackId))
        assertEquals(1, transport.requests.size)
        assertEquals("GET", transport.requests.single().method)
        assertEquals(lrcUrl, transport.requests.single().url)
    }

    @Test
    fun fetchLyrics_404_returns_null() = runTest {
        val trackId = source.buildFileUrl("/晴天.mp3")
        transport.script("GET", "${BASE_URL}/%E6%99%B4%E5%A4%A9.lrc", 404, "not found")

        assertNull(source.fetchLyrics(trackId))
    }

    @Test
    fun fetchLyrics_network_failure_returns_null() = runTest {
        transport.failWith = IOException("断网")

        assertNull(source.fetchLyrics(source.buildFileUrl("/晴天.mp3")))
    }

    @Test
    fun fetchLyrics_appends_lrc_when_no_extension() = runTest {
        val trackId = source.buildFileUrl("/无扩展名")
        val lrcUrl = "${BASE_URL}/%E6%97%A0%E6%89%A9%E5%B1%95%E5%90%8D.lrc"
        transport.script("GET", lrcUrl, 200, "lyric")

        assertEquals("lyric", source.fetchLyrics(trackId))
    }

    @Test
    fun fetchLyrics_gbk_bytes_decode_correctly() = runTest {
        // 评审修复 S2 回归:GBK 编码 .lrc 必须在源内完成降级,
        // decodeToString()(UTF-8 宽松)会把整段中文毁成 U+FFFD 且不可逆
        val trackId = source.buildFileUrl("/晴天.mp3")
        val gbkText = "[00:01.00]晴天歌词".toByteArray(charset("GBK"))
        transport.scriptBytes("GET", "${BASE_URL}/%E6%99%B4%E5%A4%A9.lrc", 200, gbkText)

        assertEquals("[00:01.00]晴天歌词", source.fetchLyrics(trackId))
    }

    @Test
    fun source_flags() {
        assertEquals("webdav", source.id)
        assertEquals("WebDAV", source.displayName)
        assertTrue(source.canDownload)
        assertTrue(source.isConfigured)
    }

    private companion object {
        const val BASE_URL = "https://dav.example.com/music"

        /**
         * 根目录 PROPFIND:三种命名空间写法混合(D: / 无前缀)+ 中文 href +
         * 目录/文件条目 + 自身条目(应被排除)。
         */
        val ROOT_MULTISTATUS = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/music/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/music/%E9%9F%B3%E4%B9%90/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <response>
                <href>/music/%E6%99%B4%E5%A4%A9.mp3</href>
                <propstat><prop><resourcetype/></prop></propstat>
              </response>
            </D:multistatus>
        """.trimIndent()

        /** /音乐/ 下钻:自身 + 目录内文件。 */
        val SUBDIR_MULTISTATUS = """
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/music/%E9%9F%B3%E4%B9%90/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/music/%E9%9F%B3%E4%B9%90/%E6%99%B4%E5%A4%A9.mp3</D:href>
                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        /** 目录仅凭 <collection> 判定:href 不带尾斜杠。 */
        val COLLECTION_ONLY_MULTISTATUS = """
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/music/%E7%9B%B8%E5%86%8C</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        /** 207 但没有任何 <response> 元素:错误形态。 */
        val EMPTY_MULTISTATUS = """<D:multistatus xmlns:D="DAV:"/>"""
    }
}
