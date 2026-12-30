package com.mplayer.local.data.source

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * HTTP 抽象(不引第三方网络库):实现方负责建立连接并读回响应体。
 * 非 2xx 不抛,由调用方按 [HttpTransport.Response.code] 判;超时/IO 抛原生异常。
 * 请求体暂不支持:[Request] 尚无 body 字段,落地前仅适用无体请求(GET 等)。
 *
 * v0.5.0 起本包仅存本抽象与归一模型([SourceModels]):本接口是 Subsonic 层
 * ([com.mplayer.local.data.subsonic.SubsonicClient]) 的传输基座,旧多源体系已拆除
 * (评审裁定:留原位不挪包,免 import 噪声)。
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
        // 非标准方法(PROPFIND/REPORT 等):Android 平台 OkHttp 与 JDK 的
        // HttpURLConnection.setRequestMethod 白名单都拒绝,秒抛 ProtocolException
        // 且请求不出门 —— 必须走 Socket 级手写路径(WebDAV 浏览依赖)
        if (request.method.uppercase(Locale.ROOT) !in STANDARD_METHODS) return rawExecute(request)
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

    /**
     * 非标准 HTTP 方法的 Socket 级直发路径:单请求单连接(Connection: close),
     * 显式 identity 禁压缩(raw 路径不解析 gzip);https 走平台默认 SSLSocketFactory
     * (证书链校验)+ 默认主机名校验器,不弱化。
     */
    private fun rawExecute(request: HttpTransport.Request): HttpTransport.Response =
        rawOnce(request.url, request.method, request.headers)

    /** 发起一次 raw 请求并读完整响应(连接不复用,读尽即关)。 */
    private fun rawOnce(url: String, method: String, headers: Map<String, String>): HttpTransport.Response {
        val parsed = URL(url)
        val secure = parsed.protocol == "https"
        val port = if (parsed.port != -1) parsed.port else if (secure) 443 else 80
        val socket = if (secure) {
            val s = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            try {
                s.connect(InetSocketAddress(parsed.host, port), CONNECT_TIMEOUT_MS)
                s.soTimeout = READ_TIMEOUT_MS
                s.startHandshake()
                // 证书链已由默认工厂校验;主机名再过平台默认校验器(双保险,不弱化)
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(parsed.host, s.session)) {
                    throw IOException("TLS 主机名校验失败: ${parsed.host}")
                }
                s
            } catch (e: Throwable) {
                runCatching { s.close() }
                throw e
            }
        } else {
            Socket().apply {
                connect(InetSocketAddress(parsed.host, port), CONNECT_TIMEOUT_MS)
                soTimeout = READ_TIMEOUT_MS
            }
        }
        try {
            val out = socket.getOutputStream()
            // URL.file = path(+?query),即 HTTP 请求行里的 request-target;空则归一为 "/"
            val path = parsed.file.ifEmpty { "/" }
            val head = StringBuilder()
            head.append(method.uppercase(Locale.ROOT)).append(' ').append(path).append(" HTTP/1.1\r\n")
            head.append("Host: ").append(parsed.host)
            if (port != 80 && port != 443) head.append(':').append(port)
            head.append("\r\n")
            head.append("Connection: close\r\n")
            head.append("Accept-Encoding: identity\r\n")
            val callerSetsUa = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
            if (!callerSetsUa) head.append("User-Agent: ").append(USER_AGENT).append("\r\n")
            headers.forEach { (name, value) -> head.append(name).append(": ").append(value).append("\r\n") }
            head.append("\r\n")
            out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            out.flush()

            val input = BufferedInputStream(socket.getInputStream(), 8192)
            // 头部:逐字节读到 CRLFCRLF(ISO-8859-1 保字节;64KB 上限防异常服务器无限头耗内存)
            val headBytes = ByteArrayOutputStream()
            var window = 0L
            while (true) {
                val b = input.read()
                if (b == -1) throw IOException("HTTP 响应在头部读取中断开")
                headBytes.write(b)
                if (headBytes.size() > 65_536) throw IOException("HTTP 响应头超过 64KB 上限")
                window = ((window shl 8) and 0xFFFFFFFFL) or b.toLong()
                if (window == 0x0D0A0D0AL) break
            }
            val lines = String(headBytes.toByteArray(), Charsets.ISO_8859_1).split("\r\n")
            val code = lines.firstOrNull()
                ?.split(' ', limit = 3)
                ?.getOrNull(1)
                ?.toIntOrNull()
                ?: throw IOException("HTTP 状态行解析失败: ${lines.firstOrNull()}")
            val headerMap = HashMap<String, MutableList<String>>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                headerMap.getOrPut(line.substring(0, idx).trim()) { mutableListOf() }
                    .add(line.substring(idx + 1).trim())
            }
            fun headerValue(name: String): String? =
                headerMap.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

            val chunked = headerValue("Transfer-Encoding")?.contains("chunked", ignoreCase = true) == true
            val contentLength = headerValue("Content-Length")?.toLongOrNull()
            val body = ByteArrayOutputStream()
            when {
                chunked -> readChunked(input, body)
                contentLength != null -> {
                    var remaining = contentLength
                    val buf = ByteArray(8192)
                    while (remaining > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (n == -1) break
                        body.write(buf, 0, n)
                        remaining -= n
                    }
                }
                else -> input.copyTo(body) // 无框架:读到连接关闭
            }
            return HttpTransport.Response(code = code, body = body.toByteArray(), headers = headerMap)
        } finally {
            runCatching { socket.close() }
        }
    }

    /** chunked 解码:16 进制块大小行 → 块数据 → 块尾 CRLF,循环至 0 块;0 块后 trailer 读到空行为止。 */
    private fun readChunked(input: InputStream, out: ByteArrayOutputStream) {
        while (true) {
            val sizeLine = readLine(input) ?: throw IOException("chunked 响应在块大小行中断开")
            val size = sizeLine.trim().substringBefore(';').toIntOrNull(16)
                ?: throw IOException("chunked 块大小非法: $sizeLine")
            if (size == 0) {
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                return
            }
            var remaining = size
            val buf = ByteArray(minOf(size, 8192))
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n == -1) throw IOException("chunked 块体在读取中断开")
                out.write(buf, 0, n)
                remaining -= n
            }
            readLine(input) // 块尾 CRLF
        }
    }

    /** 从流读一行(以 \n 结尾,剥离尾部 \r,ISO-8859-1);流尽且无内容返回 null。 */
    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 10_000
        const val USER_AGENT = "M_PLAYER/0.1"
        val AUTO_FOLLOW_METHODS = setOf("GET", "HEAD")
        /** OkHttp/JDK 白名单内的标准方法;之外的(PROPFIND 等)走 [rawExecute]。 */
        val STANDARD_METHODS = setOf("OPTIONS", "GET", "HEAD", "POST", "PUT", "DELETE", "TRACE", "PATCH")
    }
}
