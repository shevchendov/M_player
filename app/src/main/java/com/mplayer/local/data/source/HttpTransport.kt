package com.mplayer.local.data.source

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP 抽象(不引第三方网络库):实现方负责建立连接并读回响应体。
 * 非 2xx 不抛,由调用方按 [HttpTransport.Response.code] 判;超时/IO 抛原生异常。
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
            if (request.method != "GET" && request.method != "HEAD") {
                conn.doOutput = true
            }
            val code = conn.responseCode
            val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { it.readBytes() } ?: ByteArray(0)
            return HttpTransport.Response(
                code = code,
                body = body,
                headers = conn.headerFields ?: emptyMap(),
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
