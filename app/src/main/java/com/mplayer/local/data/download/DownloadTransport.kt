package com.mplayer.local.data.download

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 下载连接抽象(测试缝):一次 HTTP 请求的最小面 —— 响应码、内容长度、内容类型、
 * 字节流、关闭。真实实现见 [HttpUrlDownloadTransport];单测注入假体回放响应,
 * 不触真实 socket(零新增依赖,传输注入点沿用旧版评审决定)。
 */
interface DownloadConnection {

    /** HTTP 响应码:本引擎只收 200(S1 无断点,不发 Range;其他一律失败)。 */
    fun responseCode(): Int

    /** 本次响应体字节长度(Content-Length;未知 = -1 → UI 守卫百分比)。 */
    fun contentLength(): Long

    /** 响应 Content-Type(S2 原音质:据此推导扩展名;缺失 = null → mp3 终底)。 */
    fun contentType(): String?

    /** 响应体字节流(由调用方负责读完或中断后 [close])。 */
    fun stream(): InputStream

    /**
     * 关闭连接(幂等):取消从外部强断**阻塞中的 read**,让下载协程毫秒级退出
     * (A2:只置标志不断流,慢网下一轮 read 可能阻塞 30 秒)。
     */
    fun close()
}

/** 下载传输缝:按 URL 打开连接。单测注入假体(按脚本回放响应码/字节流)。 */
fun interface DownloadTransport {

    fun open(url: String): DownloadConnection
}

/**
 * 生产实现:HttpURLConnection。超时(连接 10s / 读 30s)为旧版评审强制要求 —
 * 无超则慢网/半开连接会让下载协程无限期滞留,取消意图也无法经 close() 收敛。
 * 跨协议重定向允许(CF 边缘 https→https 换域,与播放 UA 传输同口径)。
 */
class HttpUrlDownloadTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000,
) : DownloadTransport {

    override fun open(url: String): DownloadConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "M_PLAYER/0.1")
        conn.connect()
        return HttpUrlDownloadConnection(conn)
    }
}

/** [HttpUrlDownloadTransport] 的连接包装:懒取流,close 幂等(流 + 连接双断)。 */
private class HttpUrlDownloadConnection(
    private val conn: HttpURLConnection,
) : DownloadConnection {

    private var stream: InputStream? = null

    override fun responseCode(): Int = conn.responseCode

    override fun contentLength(): Long = conn.contentLengthLong

    override fun contentType(): String? = conn.contentType

    override fun stream(): InputStream = stream ?: conn.inputStream.also { stream = it }

    override fun close() {
        runCatching { stream?.close() }
        runCatching { conn.disconnect() }
    }
}
