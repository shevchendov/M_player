package com.mplayer.local.data.source.webdav

import android.util.Base64
import com.mplayer.local.common.TextCharsets
import com.mplayer.local.data.source.BrowsableSource
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceEntry
import com.mplayer.local.data.source.SourceException
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * WebDAV 在线音源(Task 4):
 * - 浏览:对目录发 PROPFIND(Depth: 1),解析 207 multistatus,按本地名提取每个
 *   <response> 的 <href> 与 <collection>(容忍 D: / d: / 无前缀三种命名空间写法);
 * - 直链:[buildFileUrl] 把目录相对路径逐段 URL 编码拼成完整可 GET 的 URL,
 *   产物即对外 trackId(播放/下载原样使用;歌词取同名 .lrc);
 * - 错误形态统一收敛为中文 [SourceException]:非 207 →「连接失败」,XML 解析异常
 *   或无 response 元素 →「解析失败」,网络异常 →「网络错误」,不向上层逃逸。
 */
class WebDavSource(
    private val store: SourceConfigStore,
    private val transport: HttpTransport,
) : BrowsableSource {

    override val id: String = "webdav"
    override val displayName: String = "WebDAV"
    override val canDownload: Boolean = true
    override val isConfigured: Boolean
        get() = store.webDavUrl.isNotBlank()

    override suspend fun browse(path: String): List<SourceEntry> {
        requireConfigured()
        // 目录统一按「/ 开头 + / 结尾」归一(尾 / 避免无斜杠 PROPFIND 被 302 重定向)
        val dirPath = normalizeDirPath(path)
        val url = buildFileUrl(dirPath)
        val response = try {
            transport.execute(
                HttpTransport.Request(
                    method = "PROPFIND",
                    url = url,
                    headers = buildHeaders() + mapOf("Depth" to "1"),
                ),
            )
        } catch (e: IOException) {
            throw SourceException("网络错误", e)
        }
        if (response.code != HTTP_MULTI_STATUS) {
            throw SourceException("连接失败(HTTP ${response.code})")
        }
        // 评审修复(建议 10):multistatus XML 不能硬编码 UTF-8 解码 —— GBK 编码的
        // WebDAV 服务器(老 NAS 固件)中文文件名会不可逆碎成 U+FFFD;与 S2 歌词同源问题
        val entries = parseMultistatus(TextCharsets.decodeUtf8OrGbk(response.body))
        // 207 但没有任何 <response>(网关劫持页、空 multistatus 等)属于错误形态
        if (entries.isEmpty()) throw SourceException("解析失败")
        return toSourceEntries(entries, dirPath, url)
    }

    /**
     * 目录相对路径 → 完整可 GET 的文件/目录 URL:
     * base 去尾「/」后按「/」分段,每段独立 [enc] 编码(空格还原为 %20,避免 +
     * 被服务端按字面加号对待),再以「/」连接;目录保留尾「/」,根目录 = base + "/"。
     */
    fun buildFileUrl(path: String): String {
        val base = store.webDavUrl.trimEnd('/')
        if (path.isBlank() || path == "/") return "$base/"
        val trailing = if (path.endsWith("/")) "/" else ""
        val segments = path.trimEnd('/').split('/').filter { it.isNotEmpty() }
        return base + "/" + segments.joinToString("/") { enc(it) } + trailing
    }

    /** trackId 即 [buildFileUrl] 产物,校验 scheme 后原样返回。 */
    override suspend fun resolvePlayUrl(trackId: String): String {
        requireConfigured()
        if (!trackId.startsWith("http://") && !trackId.startsWith("https://")) {
            throw SourceException("无效的文件地址")
        }
        return trackId
    }

    /** 直链为普通 GET URL 可直接下载:与播放同值。 */
    override suspend fun resolveDownloadUrl(trackId: String): String? = resolvePlayUrl(trackId)

    /** 同名 .lrc 文本;404/其他非 2xx/网络失败均静默返回 null(歌词缺失不是错误)。 */
    override suspend fun fetchLyrics(trackId: String): String? {
        requireConfigured()
        val lrcUrl = toLrcUrl(trackId)
        val response = try {
            transport.execute(
                HttpTransport.Request(
                    method = "GET",
                    url = lrcUrl,
                    // 评审修复 A2:凭证只发给与配置主机同源的地址(防恶意 trackId 外带账密)
                    headers = headersFor(lrcUrl),
                ),
            )
        } catch (_: IOException) {
            return null
        }
        if (response.code !in 200..299) return null
        // 评审修复 S2:必须在源内完成 GBK 降级,decodeToString() 会把 GBK 歌词不可逆毁成 U+FFFD
        return TextCharsets.decodeUtf8OrGbk(response.body)
    }

    // ---------- multistatus 解析 ----------

    /** 单个 <response> 的提取结果:href 取首个,collection 标记在 response 内任意位置出现即算。 */
    private class ParsedEntry {
        var href: String? = null
        var isCollection: Boolean = false
    }

    /**
     * 解析 207 multistatus:<response> 逐个收集,标签按本地名识别(容忍命名空间前缀),
     * href 文本遇实体引用可能拆成多个 TEXT 事件,累积到 </href> 为止。
     * 任何解析异常包成 [SourceException]("解析失败") 不逃逸。
     */
    private fun parseMultistatus(body: String): List<ParsedEntry> {
        try {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(StringReader(body))
            val entries = mutableListOf<ParsedEntry>()
            var current: ParsedEntry? = null
            var hrefText: StringBuilder? = null
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.name.substringAfter(':')) {
                        "response" -> {
                            current = ParsedEntry()
                            hrefText = null
                        }
                        "collection" -> current?.isCollection = true
                        "href" -> if (current != null) hrefText = StringBuilder()
                    }
                    XmlPullParser.TEXT -> hrefText?.append(parser.text)
                    XmlPullParser.END_TAG -> when (parser.name.substringAfter(':')) {
                        "response" -> {
                            current?.let(entries::add)
                            current = null
                            hrefText = null
                        }
                        "href" -> {
                            val entry = current
                            if (entry != null && entry.href == null && hrefText != null) {
                                entry.href = hrefText.toString().trim()
                            }
                            hrefText = null
                        }
                    }
                }
                parser.next()
            }
            return entries
        } catch (e: XmlPullParserException) {
            throw SourceException("解析失败", e)
        } catch (e: IOException) {
            throw SourceException("解析失败", e)
        }
    }

    /**
     * 条目映射:排除自身(解码后与当前目录一致,含/不含 base 前缀,或与请求 URL 等价),
     * 目录 = href 尾「/」或含 <collection>;path 为解码后去掉 base 前缀的相对路径,
     * 目录保留尾「/」;name 取末段。
     */
    private fun toSourceEntries(
        entries: List<ParsedEntry>,
        dirPath: String,
        requestUrl: String,
    ): List<SourceEntry> {
        val basePath = decodeHref(hrefToPath(store.webDavUrl.trimEnd('/'))).trimEnd('/')
        // 自身可能的解码形态:带/不带 base path 前缀(dirPath 已按尾 / 归一)
        val selfCandidates = setOf(basePath + dirPath, dirPath)
        val selfEncoded = hrefToPath(requestUrl)
        val result = mutableListOf<SourceEntry>()
        for (entry in entries) {
            val href = entry.href?.trim().orEmpty()
            if (href.isEmpty()) continue
            var rawPath = hrefToPath(href)
            if (!rawPath.startsWith("/")) rawPath = dirPath + rawPath // 相对 href 按当前目录拼全
            val decodedPath = decodeHref(rawPath)
            // 排除自身:解码后与当前目录一致,或原始 href 与请求 URL 等价(忽略大小写)
            if (withTrailingSlash(decodedPath) in selfCandidates) continue
            if (rawPath.lowercase() == selfEncoded.lowercase()) continue
            val isDirectory = href.endsWith("/") || entry.isCollection
            var relPath = stripBase(decodedPath, basePath)
            if (!relPath.startsWith("/")) relPath = "/$relPath"
            if (isDirectory && !relPath.endsWith("/")) relPath += "/"
            result += SourceEntry(
                name = relPath.trimEnd('/').substringAfterLast('/'),
                isDirectory = isDirectory,
                path = relPath,
            )
        }
        return result
    }

    // ---------- 私有工具 ----------

    /** Basic Auth 头:user/pass 均空则不带;NO_WRAP 避免换行混入头值。 */
    private fun buildHeaders(): Map<String, String> {
        val user = store.webDavUser
        val pass = store.webDavPassword
        if (user.isBlank() && pass.isBlank()) return emptyMap()
        val token = Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return mapOf("Authorization" to "Basic $token")
    }

    /**
     * 同源鉴权头(评审修复 A2):目标 [url] 与配置的 WebDAV 主机不同源时不带
     * Authorization —— 歌词地址派生自 trackId(可能来自本地队列快照),不能盲发凭证。
     * 同源口径与 ServiceLocator 一致:scheme+host+port 全等,默认端口归一,IPv6 去括号。
     */
    private fun headersFor(url: String): Map<String, String> {
        if (!isSameOrigin(url, store.webDavUrl)) return emptyMap()
        return buildHeaders()
    }

    /** scheme+host+port 同源判定;URL 解析失败(脏数据)一律视为不同源。 */
    private fun isSameOrigin(a: String, b: String): Boolean {
        val ua = runCatching { java.net.URL(a) }.getOrNull() ?: return false
        val ub = runCatching { java.net.URL(b) }.getOrNull() ?: return false
        if (ua.protocol != ub.protocol) return false
        fun norm(u: java.net.URL): String =
            u.host.lowercase().trim('[', ']') + ":" +
                (if (u.port == -1) (if (u.protocol == "https") 443 else 80) else u.port)
        return norm(ua) == norm(ub)
    }

    /** trackId(URL)最后一段换/加 .lrc 扩展名,其余部分原样保留(不做二次编码)。 */
    private fun toLrcUrl(trackId: String): String {
        val slash = trackId.lastIndexOf('/')
        val dir = if (slash >= 0) trackId.substring(0, slash + 1) else ""
        val name = if (slash >= 0) trackId.substring(slash + 1) else trackId
        val dot = name.lastIndexOf('.')
        val lrcName = if (dot > 0) name.substring(0, dot) + ".lrc" else "$name.lrc"
        return dir + lrcName
    }

    /** path 归一为目录形态:空 = 根,确保 / 开头、/ 结尾。 */
    private fun normalizeDirPath(path: String): String {
        var p = path.ifBlank { "/" }
        if (!p.startsWith("/")) p = "/$p"
        if (!p.endsWith("/")) p = "$p/"
        return p
    }

    /** 单段路径编码:URLEncoder 后把表单空格「+」还原为路径语义的 %20。 */
    private fun enc(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    /** href → 服务器 path 部分:绝对 URL 去掉 scheme://host,其余形态原样返回。 */
    private fun hrefToPath(href: String): String {
        val schemeEnd = href.indexOf("://")
        if (schemeEnd < 0) return href
        val rest = href.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        return if (slash >= 0) rest.substring(slash) else "/"
    }

    /**
     * href path 解码:先把「+」视作字面加号(标准 href 空格应为 %20),
     * 非法转义序列按原文返回,不因脏数据中断浏览。
     */
    private fun decodeHref(path: String): String =
        try {
            URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            path
        }

    private fun withTrailingSlash(path: String): String =
        if (path.endsWith("/")) path else "$path/"

    /** 去掉 base 的 path 前缀(如 /music);边界不毗邻(如 /musician)不剥离。 */
    private fun stripBase(path: String, basePath: String): String {
        if (basePath.isEmpty() || !path.startsWith(basePath)) return path
        val rest = path.substring(basePath.length)
        return when {
            rest.isEmpty() -> "/"
            rest.startsWith("/") -> rest
            else -> path
        }
    }

    private fun requireConfigured() {
        if (!isConfigured) throw SourceException("音源未配置")
    }

    private companion object {
        const val HTTP_MULTI_STATUS = 207
    }
}
