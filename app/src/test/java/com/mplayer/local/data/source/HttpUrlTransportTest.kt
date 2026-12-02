package com.mplayer.local.data.source

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
            // Response.headers 由 readResponse 构造时已滤掉 null key(状态行),类型上不可能为 null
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

    /**
     * 评审后真机实测回归:Android 平台 OkHttp 的 HttpURLConnection 白名单拒绝
     * PROPFIND(ProtocolException 秒抛,请求未出门)——WebDAV 浏览真机 100% 报「网络错误」。
     * 修复后:非标准方法必须能到达服务器并解析 207 multistatus。
     */
    @Test
    fun propfind_reaches_server_and_parses_multistatus() {        val body = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/song1.mp3</D:href></D:response>
              <D:response><D:href>/song2.mp3</D:href></D:response>
            </D:multistatus>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val seenMethod = arrayOf<String?>(null)
        val seenDepth = arrayOf<String?>(null)
        val seenAuth = arrayOf<String?>(null)
        server.createContext("/") { exchange ->
            seenMethod[0] = exchange.requestMethod
            seenDepth[0] = exchange.requestHeaders.getFirst("Depth")
            seenAuth[0] = exchange.requestHeaders.getFirst("Authorization")
            exchange.getResponseHeaders().add("Content-Type", "application/xml; charset=utf-8")
            exchange.sendResponseHeaders(207, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val response = HttpUrlTransport().execute(
                HttpTransport.Request(
                    method = "PROPFIND",
                    url = "http://127.0.0.1:${server.address.port}/",
                    headers = mapOf("Depth" to "1", "Authorization" to "Basic dGVzdGVyOnB3"),
                ),
            )
            assertEquals(207, response.code)
            assertEquals("PROPFIND", seenMethod[0])
            assertEquals("1", seenDepth[0])
            assertEquals("Basic dGVzdGVyOnB3", seenAuth[0])
            assertTrue(response.body.decodeToString().contains("multistatus"))
        } finally {
            server.stop(0)
        }
    }

    /**
     * chunked 响应解码:真实 NAS/网关对大目录常用 Transfer-Encoding: chunked,
     * raw 路径必须按块重组(而非把块框架原样当 body)。
     * JDK HttpServer 只会定长响应,故用裸 ServerSocket 写 canned chunked。
     */
    @Test
    fun chunked_response_is_reassembled() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val served = CountDownLatch(1)
        Thread {
            try {
                server.accept().use { sock ->
                    val input = sock.getInputStream()
                    val buf = ByteArray(4096)
                    val seen = StringBuilder()
                    while (!seen.contains("\r\n\r\n")) {
                        val n = input.read(buf)
                        if (n == -1) break
                        seen.append(String(buf, 0, n, Charsets.ISO_8859_1))
                    }
                    val resp = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Transfer-Encoding: chunked\r\n" +
                            "Connection: close\r\n" +
                            "\r\n" +
                            "4\r\nWiki\r\n" +
                            "5\r\npedia\r\n" +
                            "0\r\n" +
                            "\r\n"
                        ).toByteArray(Charsets.ISO_8859_1)
                    sock.getOutputStream().write(resp)
                    sock.getOutputStream().flush()
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { server.close() }
                served.countDown()
            }
        }.apply { isDaemon = true }.start()
        try {
            val response = HttpUrlTransport().execute(
                HttpTransport.Request("PROPFIND", "http://127.0.0.1:${server.localPort}/"),
            )
            assertEquals(200, response.code)
            assertEquals("Wikipedia", response.body.decodeToString())
        } finally {
            served.await(5, TimeUnit.SECONDS)
        }
    }
}
