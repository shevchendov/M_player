package com.mplayer.local.data.source.jamendo

import com.mplayer.local.common.TextCharsets
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SearchableSource
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceTrack
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Jamendo 在线音源(Task 2;M3-3 修复:混合回退搜索 + 免签直链合成):
 * - 搜索走官方 v3.0 REST API,凭 [SourceConfigStore.jamendoClientId]。平台 /tracks 的服务端过滤
 *   (search/namesearch/id 等)多年失效恒返回空,故采用「官方优先 + 回退兜底」混合策略:[search]
 *   第 0 页先试官方全文搜索,非空直接采用(将来平台修复即自动回到全量全文结果);为空则回退为
 *   namesearch 找艺人/歌单、再逐集合展开内嵌曲目(艺人在前、歌单在后,按 trackId 去重)。
 *   探测下频(性能轮):探测曾为空后,本会话第 0 页搜索跳过探测直接回退(见
 *   [officialSearchKnownEmpty],只单向置位)。
 * - 翻页一致性:[lastSearchQuery]/[lastSearchFallback] 记忆第 0 页判定的搜索模式,同一查询翻页时
 *   跳过官方探测(免发一次必空请求);用实例字段即可,ViewModel 对同一音源的搜索在 IO 上串行。
 * - 解析结果(含直链与下载许可)进内存缓存 [cache];播放直链缓存未命中时不再按 id 单查(平台
 *   tracks?id 过滤同样失效),直接合成免签直链 prod-1.storage.jamendo.com/?trackid=<id>(实测免
 *   token 返回 mp3 可播);下载直链缓存未命中返回 null(许可标记不可知,按「平台不允许」语义)。
 * - 平台无歌词源,[fetchLyrics] 固定返回 null(UI 落「暂无歌词」)。
 */
class JamendoSource(
    private val store: SourceConfigStore,
    private val transport: HttpTransport,
) : SearchableSource {

    override val id: String = "jamendo"
    override val displayName: String = "Jamendo"
    override val canDownload: Boolean = true
    override val isConfigured: Boolean
        get() = store.jamendoClientId.isNotBlank()

    /** 内存缓存:trackId → 已解析曲目(含直链与下载许可)。 */
    private val cache = ConcurrentHashMap<String, CachedJamendoTrack>()

    /** 上次搜索的查询词与模式(回退=true):第 0 页判定并记忆,同查询翻页消费,换查询后由第 0 页重置。 */
    private var lastSearchQuery: String? = null
    private var lastSearchFallback: Boolean = false

    /**
     * 探测下频标志(性能轮,PIN 2 只单向置位):官方探测曾返回空(平台 /tracks 服务端过滤
     * 失效)→ 置位,本会话后续第 0 页搜索**跳过探测**直接回退(每搜索省一次 1.2-1.5s RTT
     * 的必空请求)。探测非空则**不置位**(平台修复后保持逐搜索探测,自动回到全量全文结果);
     * 已置位后平台中途修复的感知推迟到下次应用启动 —— 用「修复感知延迟」换「常态省一次往返」。
     * VM 对同一音源的搜索在 IO 上串行(OnlineViewModel),普通字段即可,无需加锁。
     */
    @Volatile
    private var officialSearchKnownEmpty = false

    /**
     * 混合搜索:
     * - 第 0 页:探测下频([officialSearchKnownEmpty] 已置位 → 跳过官方探测直接回退);
     *   否则先官方全文搜索(/tracks/?search=),非空 → 记忆「官方模式」并返回(标志不置位,
     *   下次第 0 页仍探测);为空 → 置位标志 + 记忆「回退模式」并走 [searchViaFallback]。
     * - 翻页(page > 0):同一查询且记忆为回退 → 直接回退路径(namesearch offset=3*page);
     *   其余情况(官方模式,或正常流程不会出现的「换查询直接翻页」)一律按官方路径翻页
     *   (offset=20*page),不改写记忆,交由下一次第 0 页搜索重新判定。
     */
    override suspend fun search(query: String, page: Int): List<SourceTrack> {
        requireConfigured()
        val tracks: List<CachedJamendoTrack> = if (page == 0) {
            if (officialSearchKnownEmpty) {
                // 探测下频:标志已置位 → 官方探测必空,跳过直接回退(省一次完整 RTT)
                memoizeSearchMode(query, fallback = true)
                searchViaFallback(query, page)
            } else {
                // 第 0 页:先试官方全文搜索,按结果是否为空判定并记忆本次搜索模式
                val official = fetchOfficialTracks(query, page)
                if (official.isNotEmpty()) {
                    memoizeSearchMode(query, fallback = false)
                    official
                } else {
                    officialSearchKnownEmpty = true // 只单向置位(PIN 2)
                    memoizeSearchMode(query, fallback = true)
                    searchViaFallback(query, page)
                }
            }
        } else {
            if (lastSearchFallback && lastSearchQuery == query) {
                searchViaFallback(query, page)
            } else {
                fetchOfficialTracks(query, page)
            }
        }
        tracks.forEach { if (it.trackId.isNotBlank()) cache[it.trackId] = it }
        return tracks.map { it.toSourceTrack() }
    }

    /**
     * 播放直链:缓存命中 → 官方带签名 audio(audio 为空仍抛「播放地址缺失」,语义不变);
     * 未命中 → 不再按 id 单查(平台 tracks?id 过滤服务端已失效),直接合成免签直链
     * prod-1.storage.jamendo.com/?trackid=<id>&format=mp31(实测免 token 返回 mp3 可播),不发任何请求。
     */
    override suspend fun resolvePlayUrl(trackId: String): String {
        requireConfigured()
        val track = cache[trackId]
        if (track != null) {
            if (track.audio.isBlank()) throw SourceException("播放地址缺失")
            return track.audio
        }
        return "$STORAGE_BASE/?trackid=${enc(trackId)}&format=mp31"
    }

    /**
     * 下载直链:缓存命中 → allowed=false 或 audiodownload 为空返回 null,否则返回 audiodownload
     * (语义不变);未命中 → 返回 null(按「平台不允许」语义):下载许可标记无法离线得知,
     * 而按 id 查元数据的服务端过滤已失效,用户重新搜索到该曲后即可下载。
     */
    override suspend fun resolveDownloadUrl(trackId: String): String? {
        requireConfigured()
        val track = cache[trackId] ?: return null
        // 平台不允许下载,或 allowed=true 但 audiodownload 为空 → null
        if (!track.audioDownloadAllowed) return null
        return track.audioDownload.ifBlank { null }
    }

    override suspend fun fetchLyrics(trackId: String): String? {
        // Jamendo 平台不提供歌词数据,固定返回 null,UI 落「暂无歌词」
        return null
    }

    /** 记忆本次查询的搜索模式(官方/回退),翻页一致性依赖它;调用在 IO 上串行,无需加锁。 */
    private fun memoizeSearchMode(query: String, fallback: Boolean) {
        lastSearchQuery = query
        lastSearchFallback = fallback
    }

    /** 官方全文搜索:/tracks/?...&search=(官方过滤服务端失效时返回空列表,由调用方决定是否回退)。 */
    private fun fetchOfficialTracks(query: String, page: Int): List<CachedJamendoTrack> {
        val url = "$API_BASE/tracks/?client_id=${enc(store.jamendoClientId)}" +
            "&format=json&limit=$PAGE_SIZE&offset=${page * PAGE_SIZE}&search=${enc(query)}"
        val body = fetchJson(url, "搜索失败")
        return withParsedRoot(body) { root ->
            root["results"]?.jsonArray?.map { parseTrack(it.jsonObject) } ?: emptyList()
        }
    }

    /**
     * 回退搜索(性能轮改并行扇出,合并仍串行 —— PIN 1:只并行「取」,顺序逐字节不变):
     * namesearch 找艺人(artists)与歌单(playlists)各前 [FALLBACK_PAGE_SIZE] 个,
     * 逐集合拉取内嵌曲目(每集合取前 [FALLBACK_TRACKS_PER_COLLECTION] 首,缺 artist_name
     * 用集合名兜底),艺人曲目在前、歌单在后,按 trackId 稳定去重合并。
     * - wave 1:两路 namesearch 集合列表并行拉取;
     * - wave 2:全部集合(有序清单 = 艺人在前 namesearch 序 + 歌单在后)的内嵌曲目**并行**
     *   拉取,Deferred 按发起顺序排布,awaitAll 收齐(索引对位,完成顺序无关);
     * - 合并:按原树序逐集合串行走 seen 首见去重 —— 最终顺序与旧串行版完全一致。
     * 失败语义不变:任一请求失败经结构化并发(coroutineScope)整体失败,无逐集合静默降级。
     * 调度:不指定 dispatcher,继承调用方上下文(VM 侧 Dispatchers.IO 多线程池,真并行)。
     */
    private suspend fun searchViaFallback(query: String, page: Int): List<CachedJamendoTrack> = coroutineScope {
        // wave 1:两路 namesearch 并行取集合列表
        val artistsDeferred = async { fetchCollections("artists", query, page) }
        val playlistsDeferred = async { fetchCollections("playlists", query, page) }
        val collections = artistsDeferred.await().map { Triple("artists", it.first, it.second) } +
            playlistsDeferred.await().map { Triple("playlists", it.first, it.second) }

        // wave 2:全部集合展开并行;Deferred 按**发起顺序**排布,awaitAll 收齐即索引对位
        // (完成顺序无关;单线程调度下也正确 —— 先收齐再合并,绝不读未完成的槽)
        val tracksByCollection = collections.mapIndexed { index, (kind, collectionId, collectionName) ->
            async { fetchCollectionTracks(kind, collectionId, collectionName) }
        }.awaitAll()

        // 串行合并:按原树序走,seen 首见去重(艺人曲目在前、歌单在后)
        val merged = mutableListOf<CachedJamendoTrack>()
        val seen = mutableSetOf<String>()
        for (tracks in tracksByCollection) {
            tracks.forEach { track ->
                if (track.trackId.isNotBlank() && seen.add(track.trackId)) merged += track
            }
        }
        merged
    }

    /**
     * namesearch 集合列表(艺人/歌单通用):offset = [FALLBACK_PAGE_SIZE]*page;
     * 返回 (集合id, 集合名) 对,集合名用作其内嵌曲目缺失 artist_name 时的歌手兜底。
     */
    private fun fetchCollections(kind: String, query: String, page: Int): List<Pair<String, String>> {
        val url = "$API_BASE/$kind?client_id=${enc(store.jamendoClientId)}" +
            "&format=json&limit=$FALLBACK_PAGE_SIZE&offset=${page * FALLBACK_PAGE_SIZE}" +
            "&namesearch=${enc(query)}"
        val body = fetchJson(url, "搜索失败")
        return withParsedRoot(body) { root ->
            root["results"]?.jsonArray
                ?.mapNotNull { el ->
                    val obj = el.jsonObject
                    val collectionId = obj.str("id")
                    if (collectionId.isBlank()) null else collectionId to obj.str("name")
                }
                ?: emptyList()
        }
    }

    /** 拉取单个集合(艺人/歌单)的内嵌曲目,每集合最多 [FALLBACK_TRACKS_PER_COLLECTION] 首。 */
    private fun fetchCollectionTracks(
        kind: String,
        collectionId: String,
        collectionName: String,
    ): List<CachedJamendoTrack> {
        val url = "$API_BASE/$kind/tracks?client_id=${enc(store.jamendoClientId)}" +
            "&format=json&id=${enc(collectionId)}"
        val body = fetchJson(url, "搜索失败")
        return withParsedRoot(body) { root ->
            root["results"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("tracks")?.jsonArray
                ?.take(FALLBACK_TRACKS_PER_COLLECTION)
                ?.map { parseTrack(it.jsonObject, fallbackArtist = collectionName) }
                ?: emptyList()
        }
    }

    /**
     * 解析响应体为根 JSON 对象并交给 [block] 提取结果;
     * 响应体非法 JSON(代理劫持页、网关半截响应等)或字段类型不符 → SourceException("解析失败"),
     * 避免解析异常绕过统一中文错误映射逃逸到上层。
     */
    private inline fun <T> withParsedRoot(body: String, block: (JsonObject) -> T): T =
        try {
            block(Json.parseToJsonElement(body).jsonObject)
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            // jsonPrimitive/jsonArray 对非预期 JSON 类型抛 IllegalArgumentException
            throw SourceException("解析失败", e)
        }

    /** 动态取字符串字段;缺失或 null 按空串(非字符串类型由 [withParsedRoot] 统一兜「解析失败」)。 */
    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull ?: ""

    /**
     * 动态取字段解析单首曲目;duration 为秒(缺失按 0),null 值按空串;
     * [fallbackArtist] 为嵌套曲目(艺人/歌单内)缺 artist_name 时的歌手兜底。
     */
    private fun parseTrack(obj: JsonObject, fallbackArtist: String? = null): CachedJamendoTrack {
        return CachedJamendoTrack(
            trackId = obj.str("id"),
            title = obj.str("name"),
            artist = obj.str("artist_name").ifBlank { null } ?: fallbackArtist?.ifBlank { null },
            album = obj.str("album_name").ifBlank { null },
            durationMs = obj.str("duration").toLongOrNull()?.times(1000L) ?: 0L,
            audio = obj.str("audio"),
            audioDownload = obj.str("audiodownload"),
            audioDownloadAllowed = obj.str("audiodownload_allowed").toBooleanStrictOrNull() ?: false,
        )
    }

    private fun CachedJamendoTrack.toSourceTrack() = SourceTrack(
        sourceId = id,
        trackId = trackId,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
    )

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

    private fun enc(raw: String): String = URLEncoder.encode(raw, "UTF-8")

    /** Jamendo 曲目解析结果(含直链与下载许可),仅作内存缓存。 */
    private data class CachedJamendoTrack(
        val trackId: String,
        val title: String,
        val artist: String?,
        val album: String?,
        val durationMs: Long,
        val audio: String,
        val audioDownload: String,
        val audioDownloadAllowed: Boolean,
    )

    private companion object {
        const val API_BASE = "https://api.jamendo.com/v3.0"

        /** 免签音频直链域(实测 ?trackid=<id>&format=mp31 无需 token 即可播)。 */
        const val STORAGE_BASE = "https://prod-1.storage.jamendo.com"
        const val PAGE_SIZE = 20

        /** 回退搜索每页拉取的集合数(艺人/歌单各取这么多,namesearch offset = 该值*page)。 */
        const val FALLBACK_PAGE_SIZE = 3

        /** 回退搜索每个集合(艺人/歌单)最多展开的曲目数。 */
        const val FALLBACK_TRACKS_PER_COLLECTION = 10
    }
}
