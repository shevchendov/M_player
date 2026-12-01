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

/** [HttpTransport] 默认实现:java.net.HttpURLConnection,连接/读取超时各 10s。 */
class HttpUrlTransport : HttpTransport {

    override fun execute(request: HttpTransport.Request): HttpTransport.Response {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        try {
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
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 10_000
        const val USER_AGENT = "M_PLAYER/0.1"
    }
}
