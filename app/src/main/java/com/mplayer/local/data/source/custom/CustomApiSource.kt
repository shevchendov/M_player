package com.mplayer.local.data.source.custom

import com.mplayer.local.common.TextCharsets
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SearchableSource
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceTrack
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URLEncoder

/** 自定义 API 协议档位:GENERIC = 通用自建协议;NETEASE = 网易云兼容接口。 */
enum class CustomApiProfile { GENERIC, NETEASE }

/**
 * 自定义在线音源(Task 3):
 * - base URL 与协议档位每次调用从 [SourceConfigStore] 现读,设置页切换档位即时生效;
 * - 不做结果缓存:自建/兼容服务的直链可能带时效签名,统一在播放/下载时现解析保证可用;
 * - 所有解析异常与错误形态的合法 JSON 均映射为中文 [SourceException],不向上层逃逸。
 */
class CustomApiSource(
    private val store: SourceConfigStore,
    private val transport: HttpTransport,
) : SearchableSource {

    override val id: String = "custom"
    override val displayName: String = "自定义"
    override val canDownload: Boolean = true
    override val isConfigured: Boolean
        get() = store.customApiUrl.isNotBlank()

    /** 当前协议档位:每次现读 store,未知取值回落 GENERIC。 */
    private val profile: CustomApiProfile
        get() = runCatching { CustomApiProfile.valueOf(store.customApiProfile) }
            .getOrDefault(CustomApiProfile.GENERIC)

    override suspend fun search(query: String, page: Int): List<SourceTrack> {
        requireConfigured()
        // URL 与解析用同一份档位快照,避免中途切换导致错配
        val p = profile
        val url = when (p) {
            CustomApiProfile.GENERIC ->
                "${base()}/search?q=${enc(query)}&page=$page"
            CustomApiProfile.NETEASE ->
                "${base()}/search?keywords=${enc(query)}" +
                    "&limit=$NETEASE_PAGE_SIZE&offset=${page * NETEASE_PAGE_SIZE}"
        }
        val body = fetchJson(url, "搜索失败")
        return when (p) {
            CustomApiProfile.GENERIC -> parseGenericSearch(body)
            CustomApiProfile.NETEASE -> parseNeteaseSearch(body)
        }
    }

    override suspend fun resolvePlayUrl(trackId: String): String {
        requireConfigured()
        val p = profile
        val url = when (p) {
            CustomApiProfile.GENERIC ->
                parseGenericPlayUrl(fetchJson("${base()}/url?id=${enc(trackId)}", "获取播放地址失败"))
            CustomApiProfile.NETEASE ->
                parseNeteasePlayUrl(fetchJson("${base()}/song/url?id=${enc(trackId)}", "获取播放地址失败"))
        }
        // 拿不到直链(空 data / 空 url 字段)→ 明确报错,不返回空串
        if (url.isBlank()) throw SourceException("该曲目不可播放")
        return url
    }

    /** 直链为普通 GET URL 可直接下载:与播放同值(不缓存,现解析保证时效)。 */
    override suspend fun resolveDownloadUrl(trackId: String): String? = resolvePlayUrl(trackId)

    override suspend fun fetchLyrics(trackId: String): String? {
        requireConfigured()
        val p = profile
        val body = fetchJson("${base()}/lyric?id=${enc(trackId)}", "获取歌词失败")
        val lyric = when (p) {
            CustomApiProfile.GENERIC -> parseGenericLyric(body)
            CustomApiProfile.NETEASE -> parseNeteaseLyric(body)
        }
        // 歌词原文(纯文本或带时间轴)原样返回,解析归 LyricsResolver 侧;缺失/空 → null
        return lyric?.takeIf { it.isNotBlank() }
    }

    /**
     * GENERIC 搜索解析:顶层必须是数组,否则为错误形态 → SourceException("解析失败"),
     * 不静默返回空列表。
     */
    private fun parseGenericSearch(body: String): List<SourceTrack> =
        try {
            // 评审修复(建议 11):过滤空 trackId 的脏条目 —— 服务端脏数据会让
            // /url?id= 空参请求,用户点播恒报「该曲目不可播放」且无从排查
            Json.parseToJsonElement(body).jsonArray
                .map { parseGenericTrack(it.jsonObject) }
                .filter { it.trackId.isNotBlank() }
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            // 顶层非数组 / 元素非对象 / 字段非预期 JSON 类型
            throw SourceException("解析失败", e)
        }

    /** GENERIC 单曲目:id/title/artist/album/durationMs(原值,缺失按 0)。 */
    private fun parseGenericTrack(obj: JsonObject): SourceTrack {
        fun str(key: String): String = obj[key]?.jsonPrimitive?.contentOrNull ?: ""
        return SourceTrack(
            sourceId = id,
            trackId = str("id"),
            title = str("title"),
            artist = str("artist").ifBlank { null },
            album = str("album").ifBlank { null },
            durationMs = str("durationMs").toLongOrNull() ?: 0L,
        )
    }

    /**
     * NETEASE 搜索解析:顶层 code 非 200 或 result.songs 缺失均为错误形态 →
     * SourceException("搜索失败");songs 为显式空数组才是真实空结果。
     */
    private fun parseNeteaseSearch(body: String): List<SourceTrack> =
        try {
            val root = Json.parseToJsonElement(body).jsonObject
            val code = root["code"]?.jsonPrimitive?.content?.toIntOrNull()
            if (code != null && code != NETEASE_OK_CODE) throw SourceException("搜索失败")
            val songs = root["result"]?.jsonObject?.get("songs")?.jsonArray
                ?: throw SourceException("搜索失败")
            // 评审修复(建议 11):过滤空 trackId 的脏条目(同 GENERIC)
            songs.map { parseNeteaseSong(it.jsonObject) }.filter { it.trackId.isNotBlank() }
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            throw SourceException("解析失败", e)
        }

    /** NETEASE 单曲目:id/name/artists[首个非空名]/album.name/duration(已是毫秒,直接用)。 */
    private fun parseNeteaseSong(obj: JsonObject): SourceTrack {
        fun str(key: String): String = obj[key]?.jsonPrimitive?.contentOrNull ?: ""
        val artist = (obj["artists"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
            ?.firstOrNull { it.isNotBlank() }
        val album = (obj["album"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
        return SourceTrack(
            sourceId = id,
            trackId = str("id"),
            title = str("name"),
            artist = artist,
            album = album?.ifBlank { null },
            durationMs = str("duration").toLongOrNull() ?: 0L,
        )
    }

    /** GENERIC 直链:{"url":"..."};缺失/非字符串按空串,由调用方统一报「该曲目不可播放」。 */
    private fun parseGenericPlayUrl(body: String): String =
        try {
            Json.parseToJsonElement(body).jsonObject["url"]?.jsonPrimitive?.contentOrNull ?: ""
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            throw SourceException("解析失败", e)
        }

    /** NETEASE 直链:data[0].url;data 缺失/为空按空串,由调用方统一报「该曲目不可播放」。 */
    private fun parseNeteasePlayUrl(body: String): String =
        try {
            (Json.parseToJsonElement(body).jsonObject["data"] as? JsonArray)
                ?.firstOrNull()
                ?.let { (it as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
                ?: ""
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            throw SourceException("解析失败", e)
        }

    /** GENERIC 歌词:{"lyric":"..."};缺失 → null。 */
    private fun parseGenericLyric(body: String): String? =
        try {
            Json.parseToJsonElement(body).jsonObject["lyric"]?.jsonPrimitive?.contentOrNull
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            throw SourceException("解析失败", e)
        }

    /** NETEASE 歌词:lrc.lyric;缺失 → null。 */
    private fun parseNeteaseLyric(body: String): String? =
        try {
            (Json.parseToJsonElement(body).jsonObject["lrc"] as? JsonObject)
                ?.get("lyric")?.jsonPrimitive?.contentOrNull
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            throw SourceException("解析失败", e)
        }

    /** 执行 GET 并返回响应体文本;IO 异常包成「网络错误」,非 2xx 抛 [failureMessage]。 */
    private fun fetchJson(url: String, failureMessage: String): String {
        val response = try {
            transport.execute(HttpTransport.Request(method = "GET", url = url))
        } catch (e: IOException) {
            throw SourceException("网络错误", e)
        }
        if (response.code !in 200..299) throw SourceException("$failureMessage(HTTP ${response.code})")
        return TextCharsets.decodeUtf8OrGbk(response.body)
    }

    private fun requireConfigured() {
        if (!isConfigured) throw SourceException("音源未配置")
    }

    /** base URL 归一:去掉结尾的「/」,避免拼接出双斜杠。 */
    private fun base(): String = store.customApiUrl.trimEnd('/')

    private fun enc(raw: String): String = URLEncoder.encode(raw, "UTF-8")

    private companion object {
        const val NETEASE_PAGE_SIZE = 30
        const val NETEASE_OK_CODE = 200
    }
}
