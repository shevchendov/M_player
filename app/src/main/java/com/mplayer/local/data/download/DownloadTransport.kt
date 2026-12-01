package com.mplayer.local.data.download

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 下载连接抽象(测试缝):一次 HTTP 请求的最小面 —— 响应码、内容长度、字节流、关闭。
 * 真实实现见 [HttpUrlDownloadTransport](HttpURLConnection);单测注入假体回放响应,
 * 不触真实 socket(零新增依赖,评审指定的传输注入点)。
 */
interface DownloadConnection {

    /** HTTP 响应码:206 = 续传命中(从断点追加),200 = 服务器忽略 Range(全量重下)。 */
    fun responseCode(): Int

    /** 本次响应体字节长度(Content-Length;未知 = -1)。206 时为**剩余**长度,非全文件大小。 */
    fun contentLength(): Long

    /** 响应体字节流(由调用方负责读完或中断后 [close])。 */
    fun stream(): InputStream

    /**
     * 关闭连接(幂等):暂停/取消从外部强断**阻塞中的 read**,让下载协程毫秒级退出
     * (评审风险 A2 的强制要求 —— 只置标志不断流,慢网下一轮 read 可能阻塞 30 秒)。
     */
    fun close()
}

/**
 * 下载传输缝:按 URL + 请求头 + 起始字节打开连接。生产由 ServiceLocator 默认注入
 * [HttpUrlDownloadTransport];单测注入假体(按脚本回放响应码/字节流)。
 */
fun interface DownloadTransport {

    /**
     * 打开下载连接。[headers] 为应用层请求头(如 WebDAV 的 Authorization);
     * [rangeFrom] > 0 表示断点续传(实现方应携带 `Range: bytes=<rangeFrom>-` 请求头)。
     */
    fun open(url: String, headers: Map<String, String>, rangeFrom: Long): DownloadConnection
}

/**
 * 生产实现:HttpURLConnection。超时(连接 10s / 读 30s)为评审强制要求 —— 无超时则
 * 慢网/半开连接会让下载协程无限期滞留,暂停意图也无法经 close() 收敛。
 */
class HttpUrlDownloadTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000,
) : DownloadTransport {

    override fun open(url: String, headers: Map<String, String>, rangeFrom: Long): DownloadConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = true
        for ((name, value) in headers) conn.setRequestProperty(name, value)
        if (rangeFrom > 0) conn.setRequestProperty(RANGE_HEADER, "bytes=$rangeFrom-")
        conn.connect()
        return HttpUrlDownloadConnection(conn)
    }

    private companion object {
        const val RANGE_HEADER = "Range"
    }
}

/** [HttpUrlDownloadTransport] 的连接包装:懒取流,close 幂等(流 + 连接双断)。 */
private class HttpUrlDownloadConnection(
    private val conn: HttpURLConnection,
) : DownloadConnection {

    private var stream: InputStream? = null

    override fun responseCode(): Int = conn.responseCode

    override fun contentLength(): Long = conn.contentLengthLong

    override fun stream(): InputStream = stream ?: conn.inputStream.also { stream = it }

    override fun close() {
        runCatching { stream?.close() }
        runCatching { conn.disconnect() }
    }
}
