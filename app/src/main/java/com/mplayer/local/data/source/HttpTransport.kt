package com.mplayer.local.data.source

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP 抽象(不引第三方网络库):实现方负责建立连接并读回响应体。
 * 非 2xx 不抛,由调用方按 [HttpTransport.Response.code] 判;超时/IO 抛原生异常。
 * 请求体暂不支持:[Request] 尚无 body 字段,落地前仅适用无体请求(GET 等)。
 */
interface HttpTransport {

    class Request(
        val method: String,
        val url: String,
        val headers: Map<String, String> = emptyMap(),
    )

    class Response(
        val code: Int,
        val body: ByteArray,
        val headers: Map<String, List<String>> = emptyMap(),
    )

    fun execute(request: Request): Response
}

/**
 * [HttpTransport] 默认实现:java.net.HttpURLConnection,连接/读取超时各 10s。
 *
 * 连接复用(性能轮):**不调用** disconnect —— 响应体(含错误流路径)已经 `use {}` 读尽,
 * 连接归还 JVM keep-alive 池,后续同主机请求复用既有 TCP+TLS 连接,每请求省一次完整
 * TLS 握手(Jamendo 实测握手 1.2-1.5s,回退搜索 9 连发场景收益显著)。
 * 已知残留:服务器关闭空闲连接时,池中连接可能已死,复用撞上即报网络错误 —— Java 对
 * 幂等 GET 会自动换新连接重试一次兜底,用户重试即可,不另做应用层重试。
 */
class HttpUrlTransport : HttpTransport {

    override fun execute(request: HttpTransport.Request): HttpTransport.Response {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        conn.requestMethod = request.method
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        // 调用方未指定 UA 时用默认值
        val callerSetsUa = request.headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
        if (!callerSetsUa) {
            conn.setRequestProperty("User-Agent", USER_AGENT)
        }
        request.headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        val code = conn.responseCode
        val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
        // use {} 读尽响应体(含 errorStream):读不尽连接无法归还池,复用就无从谈起
        val body = stream?.use { it.readBytes() } ?: ByteArray(0)
        // headerFields 首个 key 为 null(状态行,Android/JVM 均如此),过滤后再交给 Response
        val headers = conn.headerFields?.entries
            ?.filter { it.key != null }
            ?.associate { it.key as String to it.value }
            ?: emptyMap()
        return HttpTransport.Response(
            code = code,
            body = body,
            headers = headers,
        )
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 10_000
        const val USER_AGENT = "M_PLAYER/0.1"
    }
}
