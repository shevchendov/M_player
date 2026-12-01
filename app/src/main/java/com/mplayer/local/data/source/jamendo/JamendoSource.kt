package com.mplayer.local.data.source.jamendo

import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SearchableSource
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceException
import com.mplayer.local.data.source.SourceTrack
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
 * Jamendo 在线音源(Task 2):
 * - 搜索与曲目详情走官方 v3.0 REST API,凭 [SourceConfigStore.jamendoClientId];
 * - 解析结果(含播放/下载直链)进内存缓存 [cache],search 与按 id 单查共同填充;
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

    override suspend fun search(query: String, page: Int): List<SourceTrack> {
        requireConfigured()
        val url = "$API_BASE/tracks/?client_id=${enc(store.jamendoClientId)}" +
            "&format=json&limit=$PAGE_SIZE&offset=${page * PAGE_SIZE}&search=${enc(query)}"
        val tracks = parseRoot(fetchJson(url, "搜索失败"))
        tracks.forEach { cache[it.trackId] = it }
        return tracks.map { it.toSourceTrack() }
    }

    override suspend fun resolvePlayUrl(trackId: String): String {
        requireConfigured()
        val track = cache[trackId] ?: fetchTrackById(trackId)
        if (track.audio.isBlank()) throw SourceException("播放地址缺失")
        return track.audio
    }

    override suspend fun resolveDownloadUrl(trackId: String): String? {
        requireConfigured()
        val track = cache[trackId] ?: fetchTrackById(trackId)
        // 平台不允许下载,或 allowed=true 但 audiodownload 为空 → null
        if (!track.audioDownloadAllowed) return null
        return track.audioDownload.ifBlank { null }
    }

    override suspend fun fetchLyrics(trackId: String): String? {
        // Jamendo 平台不提供歌词数据,固定返回 null,UI 落「暂无歌词」
        return null
    }

    /** 按 id 单查曲目并写入缓存;results 为空抛「曲目不存在」。 */
    private fun fetchTrackById(trackId: String): CachedJamendoTrack {
        val url = "$API_BASE/tracks/?client_id=${enc(store.jamendoClientId)}&id=${enc(trackId)}"
        val first = parseRoot(fetchJson(url, "获取曲目失败")).firstOrNull()
            ?: throw SourceException("曲目不存在")
        cache[trackId] = first
        return first
    }

    /**
     * 解析响应根:取 results[] 为曲目列表(字段缺失或空数组 → 空列表)。
     * 响应体非法 JSON(代理劫持页、网关半截响应等)→ SourceException("解析失败"),
     * 避免解析异常绕过统一中文错误映射逃逸到上层。
     */
    private fun parseRoot(body: String): List<CachedJamendoTrack> =
        try {
            Json.parseToJsonElement(body)
                .jsonObject["results"]?.jsonArray
                ?.map { parseTrack(it.jsonObject) }
                ?: emptyList()
        } catch (e: SerializationException) {
            throw SourceException("解析失败", e)
        } catch (e: IllegalArgumentException) {
            // jsonPrimitive/jsonArray 对非预期 JSON 类型抛 IllegalArgumentException
            throw SourceException("解析失败", e)
        }

    /** 动态取字段解析单首曲目;duration 为秒(缺失按 0),null 值按空串。 */
    private fun parseTrack(obj: JsonObject): CachedJamendoTrack {
        fun str(key: String): String = obj[key]?.jsonPrimitive?.contentOrNull ?: ""
        return CachedJamendoTrack(
            trackId = str("id"),
            title = str("name"),
            artist = str("artist_name").ifBlank { null },
            album = str("album_name").ifBlank { null },
            durationMs = str("duration").toLongOrNull()?.times(1000L) ?: 0L,
            audio = str("audio"),
            audioDownload = str("audiodownload"),
            audioDownloadAllowed = str("audiodownload_allowed").toBooleanStrictOrNull() ?: false,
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
        return response.body.decodeToString()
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
        const val PAGE_SIZE = 20
    }
}
