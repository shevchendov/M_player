package com.mplayer.local.data.subsonic

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue

/** [SubsonicRepository] 归一与编排(本地回环假服务器,不触外网)。 */
class SubsonicRepositoryTest {

    /** 端点分发假服务器(同 SubsonicClientTest 基建,供编排级断言)。 */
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

    private fun repoOf(server: HttpServer): SubsonicRepository =
        SubsonicRepository(
            SubsonicClient(
                baseUrl = "http://127.0.0.1:${server.address.port}",
                user = "mplayer",
                password = "pw123",
                saltGenerator = { "abc123" },
            ),
        )

    @Test
    fun browse_all_songs_maps_to_source_track() = runTest {
        val (server, _) = startServer(
            mapOf(
                "search3" to """{"subsonic-response":{"status":"ok","searchResult3":{"song":[
                    {"id":"s1","title":"T1","artist":"A1","album":"AL1","duration":200},
                    {"id":"s2","title":"T2"}
                ]}}}""",
            ),
        )
        try {
            val tracks = repoOf(server).browseAllSongs(size = 10, offset = 0)
            assertEquals(2, tracks.size)
            assertEquals("subsonic", tracks[0].sourceId)
            assertEquals("s1", tracks[0].trackId)
            assertEquals("T1", tracks[0].title)
            assertEquals("A1", tracks[0].artist)
            assertEquals("AL1", tracks[0].album)
            // 秒 → 毫秒归一
            assertEquals(200_000L, tracks[0].durationMs)
            // 缺席字段置 null
            assertEquals(null, tracks[1].artist)
            assertEquals(0L, tracks[1].durationMs)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun search_uses_page_offset() = runTest {
        val (server, requests) = startServer(
            mapOf(
                "search3" to """{"subsonic-response":{"status":"ok","searchResult3":{"song":[]}}}""",
            ),
        )
        try {
            val tracks = repoOf(server).search("love", page = 2)
            assertTrue(tracks.isEmpty())
            val q = requests.first().substringAfter('?').split('&')
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            assertEquals("love", q["query"])
            assertEquals("50", q["songCount"])
            // page=2 → offset=100
            assertEquals("100", q["songOffset"])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun album_songs_map_to_source_track() = runTest {
        val (server, _) = startServer(
            mapOf(
                "getAlbum" to """{"subsonic-response":{"status":"ok","album":{"id":"al1","name":"Album One","song":[
                    {"id":"s1","title":"T1","artist":"A1","duration":30}
                ]}}}""",
            ),
        )
        try {
            val tracks = repoOf(server).albumSongs("al1")
            assertEquals(1, tracks.size)
            assertEquals("s1", tracks[0].trackId)
            assertEquals(30_000L, tracks[0].durationMs)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun synced_lyrics_render_as_lrc_text() = runTest {
        val (server, _) = startServer(
            mapOf(
                "getLyricsBySongId" to """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[
                    {"synced":true,"line":[{"start":61000,"value":"hello"},{"start":91500,"value":"world"}]}
                ]}}}""",
            ),
        )
        try {
            val text = repoOf(server).fetchLyrics("s1")
            // [mm:ss.xx]:61s → 01:01.00;91.5s → 01:31.50
            assertEquals("[01:01.00]hello\n[01:31.50]world", text)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun plain_lyrics_render_as_is() = runTest {
        val (server, _) = startServer(
            mapOf(
                "getLyricsBySongId" to """{"subsonic-response":{"status":"ok","lyricsList":{}}}""",
                "getSong" to """{"subsonic-response":{"status":"ok","song":{"id":"s1","title":"T","artist":"A"}}}""",
                "getLyrics" to """{"subsonic-response":{"status":"ok","lyrics":{"value":"plain line"}}}""",
            ),
        )
        try {
            assertEquals("plain line", repoOf(server).fetchLyrics("s1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun no_lyrics_returns_null() = runTest {
        val (server, _) = startServer(
            mapOf(
                "getLyricsBySongId" to """{"subsonic-response":{"status":"ok","lyricsList":{}}}""",
                "getSong" to """{"subsonic-response":{"status":"ok","song":{"id":"s1","title":"T","artist":"A"}}}""",
                "getLyrics" to """{"subsonic-response":{"status":"ok","lyrics":{"value":""}}}""",
            ),
        )
        try {
            assertNull(repoOf(server).fetchLyrics("s1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun stream_url_delegates_to_client() {
        val (server, _) = startServer(emptyMap())
        try {
            val url = repoOf(server).streamUrl("s1")
            assertTrue(url.contains("/rest/stream?"))
            assertTrue(url.contains("id=s1"))
        } finally {
            server.stop(0)
        }
    }
}
