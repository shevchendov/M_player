package com.mplayer.local.playback

import android.net.Uri
import androidx.media3.datasource.DataSpec
import com.mplayer.local.data.source.OnlineTrackId
import com.mplayer.local.data.source.SourceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/**
 * OnlineUriResolver:伪 uri 播放期换直链 + TTL 缓存(fake 时钟注入;Robolectric 提供 android.net.Uri)。
 * 注:media3 的 Resolver 接口为 resolveDataSpec(DataSpec),断言落在 DataSpec.uri 上;
 * 构造统一用具名 resolve =,避免尾 lambda 误绑到 now 参数。
 */
@RunWith(RobolectricTestRunner::class)
class OnlineUriResolverTest {

    /** 可手拨的假时钟。 */
    private class FakeClock : () -> Long {
        var current = 0L
        override fun invoke(): Long = current
    }

    private fun spec(uri: String): DataSpec = DataSpec.Builder().setUri(Uri.parse(uri)).build()

    @Test
    fun local_uri_returned_unchanged_without_resolving() {
        var calls = 0
        val resolver = OnlineUriResolver(resolve = { _, _ -> calls++; "http://real" })
        val local = spec("content://media/external/audio/1")
        assertSame(local, resolver.resolveDataSpec(local))
        assertEquals(0, calls)
    }

    @Test
    fun online_uri_resolves_to_parsed_url() {
        var resolved: Pair<String, String>? = null
        val resolver = OnlineUriResolver(resolve = { s, t -> resolved = s to t; "http://real/42.mp3" })
        val out = resolver.resolveDataSpec(spec(OnlineTrackId.pseudoUri("jamendo", "42")))
        assertEquals(Uri.parse("http://real/42.mp3"), out.uri)
        assertEquals("jamendo" to "42", resolved)
    }

    @Test
    fun second_call_same_uri_served_from_cache() {
        var calls = 0
        val resolver = OnlineUriResolver(resolve = { _, _ -> calls++; "http://real/42.mp3" })
        val pseudo = spec(OnlineTrackId.pseudoUri("jamendo", "42"))
        resolver.resolveDataSpec(pseudo)
        resolver.resolveDataSpec(pseudo)
        assertEquals(1, calls)
    }

    @Test
    fun cache_expires_after_ttl_boundary() {
        val clock = FakeClock()
        var calls = 0
        val resolver = OnlineUriResolver(resolve = { _, _ -> calls++; "http://real/42.mp3" }, now = clock)
        val pseudo = spec(OnlineTrackId.pseudoUri("jamendo", "42"))

        resolver.resolveDataSpec(pseudo) // t=0 首次解析
        clock.current = OnlineUriResolver.TTL_MS - 1
        resolver.resolveDataSpec(pseudo) // 未满 TTL:命中缓存
        assertEquals(1, calls)

        // 恰好达到 TTL(age == TTL_MS)即过期:重新解析
        clock.current = OnlineUriResolver.TTL_MS
        resolver.resolveDataSpec(pseudo)
        assertEquals(2, calls)
    }

    @Test
    fun clear_cache_forces_re_resolution() {
        var calls = 0
        val resolver = OnlineUriResolver(resolve = { _, _ -> calls++; "http://real/42.mp3" })
        val pseudo = spec(OnlineTrackId.pseudoUri("jamendo", "42"))
        resolver.resolveDataSpec(pseudo)
        resolver.clearCache()
        resolver.resolveDataSpec(pseudo)
        assertEquals(2, calls)
    }

    @Test
    fun resolve_failure_wrapped_in_ioexception() {
        val resolver = OnlineUriResolver(resolve = { _, _ -> throw SourceException("获取播放地址失败") })
        val pseudo = spec(OnlineTrackId.pseudoUri("jamendo", "42"))
        try {
            resolver.resolveDataSpec(pseudo)
            fail("应抛 IOException")
        } catch (e: IOException) {
            assertTrue(e.cause is SourceException)
        }
    }

    @Test
    fun http_request_headers_attached_on_fresh_and_cached_paths() {
        // 评审修复(播放 401)回归:直链 DataSpec 附 per-request 头;缓存命中路径同样附带
        val headersFor = { _: String, url: String ->
            if (url.startsWith("https://nas")) mapOf("Authorization" to "Basic abc") else emptyMap()
        }
        val resolver = OnlineUriResolver(
            resolve = { _, _ -> "https://nas.example.com/dav/42.mp3" },
            httpRequestHeadersFor = headersFor,
        )
        val pseudo = spec(OnlineTrackId.pseudoUri("webdav", "42"))

        val first = resolver.resolveDataSpec(pseudo)
        assertEquals("Basic abc", first.httpRequestHeaders["Authorization"])

        val cached = resolver.resolveDataSpec(pseudo) // 第二次走缓存
        assertEquals("Basic abc", cached.httpRequestHeaders["Authorization"])
    }

    @Test
    fun no_headers_for_non_same_origin_url_and_local_uri_untouched() {
        val resolver = OnlineUriResolver(
            resolve = { _, _ -> "https://jamendo.example.com/42.mp3" },
            httpRequestHeadersFor = { _, _ -> emptyMap() }, // 模拟非同源:实现方拒发凭证
        )
        val out = resolver.resolveDataSpec(spec(OnlineTrackId.pseudoUri("webdav", "42")))
        assertTrue(out.httpRequestHeaders.isEmpty())
    }
}
