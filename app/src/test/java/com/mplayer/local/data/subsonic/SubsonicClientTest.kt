package com.mplayer.local.data.subsonic

import com.mplayer.local.data.source.SourceException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * [SubsonicClient] 行为(本地回环 JDK HttpServer,不触外网,范式同 HttpUrlTransportTest):
 * 覆盖 token 拼接算法、顶层 status/error 解析、条目字段宽容(id 数字/字符串)、
 * 歌词两形态(结构化 synced / legacy value)与 stream URL 拼接。
 */
class SubsonicClientTest {

    private fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 起本地假 Subsonic:按 endpoint(/rest/ 后段)分发 [responses],未命中回 0/no-stub 错;记录全部请求 URI。 */
    private fun startServer(responses: Map<String, String>): Pair<HttpServer, ConcurrentLinkedQueue<String>> {
        val requests = ConcurrentLinkedQueue<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/rest") { exchange ->
            requests.add(exchange.requestURI.toString())
            val endpoint = exchange.requestURI.path.removePrefix("/rest/")
            val body = (responses[endpoint]
                ?: """{"subsonic-response":{"status":"failed","error":{"code":"0","message":"no stub"}}}""")
                .toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        return server to requests
    }

    private fun baseUrlOf(server: HttpServer): String = "http://127.0.0.1:${server.address.port}"

    private fun queryOf(uri: String): Map<String, String> =
        uri.substringAfter('?', "").split('&')
            .filter { it.contains('=') }
            .associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun clientOf(server: HttpServer) = SubsonicClient(
        baseUrl = baseUrlOf(server),
        user = "mplayer",
        password = "pw123",
        saltGenerator = { "abc123" },
    )

    @Test
    fun auth_params_carry_valid_token_salt_algorithm() = runTest {
        val (server, requests) = startServer(mapOf("ping" to PING_OK))
        try {
            clientOf(server).ping()
            val q = queryOf(requests.first())
            assertEquals("mplayer", q["u"])
            // token 算法端到端:t = hex(md5(password + salt)),salt 即随请求的 s
            assertEquals(md5Hex("pw123" + "abc123"), q["t"])
            assertEquals("abc123", q["s"])
            assertEquals("1.16.1", q["v"])
            assertEquals("M_PLAYER", q["c"])
            assertEquals("json", q["f"])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun ping_ok_returns_true() = runTest {
        val (server, _) = startServer(mapOf("ping" to PING_OK))
        try {
            assertTrue(clientOf(server).ping())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun subsonic_error_maps_to_user_message() = runTest {
        val (server, _) = startServer(
            mapOf(
                "ping" to """{"subsonic-response":{"status":"failed","error":{"code":"40","message":"Wrong username or password"}}}""",
            ),
        )
        try {
            val e = runCatching { clientOf(server).ping() }.exceptionOrNull()
            assertTrue(e is SourceException)
            assertEquals("用户名或密码错误", e?.message)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun http_error_maps_to_source_exception() = runTest {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/rest") { exchange ->
            exchange.sendResponseHeaders(500, -1) // 无体 500
            exchange.close()
        }
        server.start()
        try {
            val e = runCatching { clientOf(server).ping() }.exceptionOrNull()
            assertTrue(e is SourceException)
            assertEquals("音乐服务器响应异常(HTTP 500)", e?.message)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun search3_parses_songs_with_lenient_id_and_zeroes_artist_album() = runTest {
        val (server, requests) = startServer(
            mapOf(
                "search3" to """{"subsonic-response":{"status":"ok","searchResult3":{"song":[
                    {"id":"abc","title":"Song A","artist":"Artist A","album":"Album A","albumId":"al1","duration":200},
                    {"id":123,"title":"Num Id","duration":"45"}
                ]}}}""",
            ),
        )
        try {
            val songs = clientOf(server).search3(query = "", songCount = 50, songOffset = 100)
            assertEquals(2, songs.size)
            assertEquals("abc", songs[0].id)
            assertEquals("Song A", songs[0].title)
            assertEquals("Artist A", songs[0].artist)
            assertEquals(200, songs[0].durationSec)
            // id 数字宽容:转字符串收
            assertEquals("123", songs[1].id)
            // duration 字符串宽容
            assertEquals(45, songs[1].durationSec)
            val q = queryOf(requests.first())
            // song 维度检索:artist/album 维度清零省流量
            assertEquals("0", q["artistCount"])
            assertEquals("0", q["albumCount"])
            assertEquals("50", q["songCount"])
            assertEquals("100", q["songOffset"])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun album_endpoints_parse_summary_and_detail() = runTest {
        val (server, _) = startServer(
            mapOf(
                "getAlbumList2" to """{"subsonic-response":{"status":"ok","albumList2":{"album":[
                    {"id":"al1","name":"Album One","artist":"Artist A","songCount":2,"coverArt":"al-1"}
                ]}}}""",
                "getAlbum" to """{"subsonic-response":{"status":"ok","album":{"id":"al1","name":"Album One","songCount":2,"song":[
                    {"id":"s1","title":"T1","duration":10}
                ]}}}""",
            ),
        )
        try {
            val c = clientOf(server)
            val albums = c.getAlbumList2(size = 5, offset = 0)
            assertEquals(1, albums.size)
            assertEquals("Album One", albums[0].name)
            assertEquals(2, albums[0].songCount)

            val detail = c.getAlbum("al1")
            assertEquals("Album One", detail.album.name)
            assertEquals(1, detail.songs.size)
            assertEquals("T1", detail.songs[0].title)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun structured_synced_lyrics_parse_with_timeline() = runTest {
        val (server, _) = startServer(
            mapOf(
                "getLyricsBySongId" to """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[
                    {"synced":true,"displayLanguage":"en","line":[
                        {"start":1000,"value":"hello"},{"start":2000,"value":"world"}
                    ]}
                ]}}}""",
            ),
        )
        try {
            val lyrics = clientOf(server).getLyrics("s1")
            assertTrue(lyrics != null)
            assertTrue(lyrics!!.synced)
            assertEquals(2, lyrics.lines.size)
            assertEquals(1000L, lyrics.lines[0].startMs)
            assertEquals("hello", lyrics.lines[0].text)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun empty_structured_falls_back_to_legacy_lyrics() = runTest {
        val (server, requests) = startServer(
            mapOf(
                // 结构化空(实测 Navidrome 无歌词时返回 lyricsList:{})
                "getLyricsBySongId" to """{"subsonic-response":{"status":"ok","lyricsList":{}}}""",
                // 回退需先 getSong 拿 artist/title
                "getSong" to """{"subsonic-response":{"status":"ok","song":{"id":"s1","title":"My Song","artist":"My Artist"}}}""",
                "getLyrics" to """{"subsonic-response":{"status":"ok","lyrics":{"value":"line1\nline2"}}}""",
            ),
        )
        try {
            val lyrics = clientOf(server).getLyrics("s1")
            assertTrue(lyrics != null)
            assertTrue(!lyrics!!.synced)
            assertEquals(listOf("line1", "line2"), lyrics.lines.map { it.text })
            val endpoints = requests.map { it.substringBefore('?').removePrefix("/rest/") }
            // 请求序列:getLyricsBySongId → getSong → getLyrics
            assertEquals(listOf("getLyricsBySongId", "getSong", "getLyrics"), endpoints)
            val legacyQ = queryOf(requests.last())
            assertEquals("My+Artist", legacyQ["artist"])
            assertEquals("My+Song", legacyQ["title"])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun no_lyrics_anywhere_returns_null() = runTest {
        val (server, _) = startServer(
            mapOf(
                "getLyricsBySongId" to """{"subsonic-response":{"status":"ok","lyricsList":{}}}""",
                "getSong" to """{"subsonic-response":{"status":"ok","song":{"id":"s1","title":"T","artist":"A"}}}""",
                "getLyrics" to """{"subsonic-response":{"status":"ok","lyrics":{"value":""}}}""",
            ),
        )
        try {
            assertEquals(null, clientOf(server).getLyrics("s1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun stream_url_carries_auth_id_and_bitrate() {
        val (server, _) = startServer(emptyMap())
        try {
            val url = clientOf(server).streamUrl("song 1", maxBitRate = 128)
            assertTrue(url.startsWith("${baseUrlOf(server)}/rest/stream?"))
            val q = queryOf(url.substringAfter("/rest/stream"))
            // URLEncoder 空格 → '+'(Go 侧 form-urlencoded 解码还原,服务器收到的仍是空格)
            assertEquals("song+1", q["id"])
            assertEquals("128", q["maxBitRate"])
            // stream salt 确定性派生 md5(songId).take(12),不走注入的随机 saltGenerator
            val salt = md5Hex("song 1").take(12)
            assertEquals(salt, q["s"])
            assertEquals(md5Hex("pw123" + salt), q["t"])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun stream_url_is_deterministic_per_song_for_cache_keying() {
        // 缓存键(t@maxBitRate,PlaybackService cacheKeyFor)稳定命中的前提:
        // 同 songId → URL 逐字节相同;异 songId → salt/t 不同(键不撞歌);
        // salt/t 端到端算法:salt = md5(songId).take(12),t = md5(password + salt)
        val (server, _) = startServer(emptyMap())
        try {
            val c = clientOf(server)
            assertEquals(c.streamUrl("42"), c.streamUrl("42"))
            val qA = queryOf(c.streamUrl("42").substringAfter("/rest/stream"))
            val qB = queryOf(c.streamUrl("43").substringAfter("/rest/stream"))
            assertNotEquals(qA["s"], qB["s"])
            assertNotEquals(qA["t"], qB["t"])
            assertEquals(md5Hex("42").take(12), qA["s"])
            assertEquals(md5Hex("pw123" + md5Hex("42").take(12)), qA["t"])
        } finally {
            server.stop(0)
        }
    }

    private companion object {
        val PING_OK = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
