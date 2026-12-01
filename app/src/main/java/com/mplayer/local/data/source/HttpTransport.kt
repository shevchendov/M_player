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
        // 评审修复 A3:两类场景需手动跟随重定向 ——
        // ① 请求带 Authorization:JDK 自动跟随会原样保留凭证头,302 指向哪账密发到哪;
        // ② 非 GET/HEAD(如 PROPFIND):HttpURLConnection 自动跟随本就不生效,原样报 3xx。
        // 手动循环跨主机**剥离 Authorization**(凭证只发同源);无凭证 GET 保持系统自动跟随。
        val hasAuth = request.headers.keys.any { it.equals("Authorization", ignoreCase = true) }
        val manualRedirects = if (hasAuth || request.method !in AUTO_FOLLOW_METHODS) 3 else 0
        var url = request.url
        var headers = request.headers
        repeat(manualRedirects + 1) { attempt ->
            val conn = open(url, request.method, headers, autoFollow = manualRedirects == 0)
            val code = conn.responseCode
            if (attempt < manualRedirects && code in 300..399) {
                val location = conn.headerFields
                    ?.entries
                    ?.firstOrNull { it.key?.equals("Location", ignoreCase = true) == true }
                    ?.value?.firstOrNull()
                if (location != null) {
                    runCatching { conn.disconnect() } // 确认跟随才丢弃:中间跳不归还池
                    val next = URL(URL(url), location).toString() // 相对 Location 按当前 URL 解析
                    if (!isSameOrigin(next, url)) {
                        headers = headers.filterKeys { !it.equals("Authorization", ignoreCase = true) }
                    }
                    url = next
                    return@repeat
                }
                // 3xx 无 Location(异常服务器):断流读回,按普通响应交调用方判错
            }
            return readResponse(conn)
        }
        error("unreachable") // repeat 次数 = 跳数上限,循环内必 return
    }

    private fun open(
        url: String,
        method: String,
        headers: Map<String, String>,
        autoFollow: Boolean,
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = autoFollow // 无手动循环的请求保持系统自动跟随
        // 调用方未指定 UA 时用默认值
        val callerSetsUa = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
        if (!callerSetsUa) {
            conn.setRequestProperty("User-Agent", USER_AGENT)
        }
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        return conn
    }

    private fun readResponse(conn: HttpURLConnection): HttpTransport.Response {
        val code = conn.responseCode
        val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
        // use {} 读尽响应体(含 errorStream):读不尽连接无法归还池,复用就无从谈起
        val body = stream?.use { it.readBytes() } ?: ByteArray(0)
        // headerFields 首个 key 为 null(状态行,Android/JVM 均如此),过滤后再交给 Response
        val headers = conn.headerFields?.entries
            ?.filter { it.key != null }
            ?.associate { it.key as String to it.value }
            ?: emptyMap()
        return HttpTransport.Response(code = code, body = body, headers = headers)
    }

    /** scheme+host+port 同源判定;解析失败视为不同源(剥凭证,保守)。 */
    private fun isSameOrigin(a: String, b: String): Boolean {
        val ua = runCatching { URL(a) }.getOrNull() ?: return false
        val ub = runCatching { URL(b) }.getOrNull() ?: return false
        if (ua.protocol != ub.protocol) return false
        fun norm(u: URL): String =
            u.host.lowercase().trim('[', ']') + ":" +
                (if (u.port == -1) (if (u.protocol == "https") 443 else 80) else u.port)
        return norm(ua) == norm(ub)
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 10_000
        const val USER_AGENT = "M_PLAYER/0.1"
        val AUTO_FOLLOW_METHODS = setOf("GET", "HEAD")
    }
}
