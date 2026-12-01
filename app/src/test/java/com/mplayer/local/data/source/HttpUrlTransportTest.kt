package com.mplayer.local.data.source

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** [HttpUrlTransport] 基础行为(本地回环 JDK HttpServer,不触外网);完整矩阵 Task 3/4 补齐。 */
class HttpUrlTransportTest {

    /** 起一个固定响应 200/"pong" 的本地服务,返回实际端口;测试结束统一 [AutoCloseable.close]。 */
    private fun startPongServer(path: String): HttpServer {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext(path) { exchange ->
            val bytes = "pong".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return server
    }

    @Test
    fun get_round_trips_body_and_filters_null_header_key() {
        val server = startPongServer("/ping")
        try {
            val response = HttpUrlTransport().execute(
                HttpTransport.Request("GET", "http://127.0.0.1:${server.address.port}/ping"),
            )
            assertEquals(200, response.code)
            assertEquals("pong", response.body.decodeToString())
            assertTrue(response.headers.isNotEmpty())
            // JDK/Android 的 headerFields 以 null key 存状态行,必须已被过滤
            assertFalse(response.headers.keys.any { it == null })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun post_without_body_still_gets_response() {
        val server = startPongServer("/echo")
        try {
            // 无体 POST:不应因内部 doOutput 设置而出错
            val response = HttpUrlTransport().execute(
                HttpTransport.Request("POST", "http://127.0.0.1:${server.address.port}/echo"),
            )
            assertEquals(200, response.code)
            assertEquals("pong", response.body.decodeToString())
        } finally {
            server.stop(0)
        }
    }
}
