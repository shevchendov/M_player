package com.mplayer.local.data.source

import java.net.URLDecoder
import java.net.URLEncoder

/** 在线曲源条目(搜索结果统一模型:Task 2/3 产生,Task 5/8 消费)。 */
data class SourceTrack(
    val sourceId: String,
    val trackId: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long = 0L,
)

/** 目录条目(Task 4 WebDav 浏览用)。 */
data class SourceEntry(
    val name: String,
    val isDirectory: Boolean,
    val path: String,
)

/** 音源操作统一异常(message 面向用户,中文)。 */
class SourceException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 音源抽象骨架(M3 Task 1):Jamendo / 自定义 API / WebDav 各自实现。 */
interface MusicSource {
    val id: String
    val displayName: String

    /** 平台是否允许下载(下载入口显隐用)。 */
    val canDownload: Boolean

    /** 配置是否完整(未配置的源 UI 置灰)。 */
    val isConfigured: Boolean

    /** 拿可播放直链;失败抛 [SourceException]。 */
    suspend fun resolvePlayUrl(trackId: String): String

    /** 拿下载直链;null = 平台不允许该曲。 */
    suspend fun resolveDownloadUrl(trackId: String): String?

    /** 歌词原文;无则 null。 */
    suspend fun fetchLyrics(trackId: String): String?
}

/** 可搜索源(page 从 0 起)。 */
interface SearchableSource : MusicSource {
    suspend fun search(query: String, page: Int): List<SourceTrack>
}

/** 可浏览源(path 空 = 根)。 */
interface BrowsableSource : MusicSource {
    suspend fun browse(path: String): List<SourceEntry>
}

/**
 * 在线曲目统一标识:
 * - mediaId:`src:<sourceId>:<trackId>`,挂 MediaItem.mediaId,队列快照断点恢复用;
 * - pseudoUri:`mplayer-src://<sourceId>/<URL编码后的 trackId>`,挂 MediaItem.uri,
 *   ExoPlayer 侧由 Task 5 的 OnlineUriResolver 拦截解析。
 */
object OnlineTrackId {
    const val MEDIA_PREFIX = "src:"
    const val URI_SCHEME = "mplayer-src"

    fun mediaId(sourceId: String, trackId: String): String = "$MEDIA_PREFIX$sourceId:$trackId"

    /** 非在线(无 [MEDIA_PREFIX] 前缀,或缺 sourceId)→ null。 */
    fun fromMediaId(mediaId: String): Pair<String, String>? {
        if (!mediaId.startsWith(MEDIA_PREFIX)) return null
        val rest = mediaId.substring(MEDIA_PREFIX.length)
        // 按首个 ':' 切分:sourceId 后的完整剩余部分(含 ':')都算 trackId
        val sep = rest.indexOf(':')
        if (sep <= 0) return null
        return rest.substring(0, sep) to rest.substring(sep + 1)
    }

    fun pseudoUri(sourceId: String, trackId: String): String {
        val encoded = URLEncoder.encode(trackId, "UTF-8")
        return "$URI_SCHEME://$sourceId/$encoded"
    }

    /** scheme/host/path 校验失败,或 trackId 解码失败 → null。 */
    fun parseUri(uri: String): Pair<String, String>? {
        val prefix = "$URI_SCHEME://"
        if (!uri.startsWith(prefix)) return null
        val rest = uri.substring(prefix.length)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null // host 为空或缺 path
        val sourceId = rest.substring(0, slash)
        val encoded = rest.substring(slash + 1)
        // 合法 pseudoUri 的 path 由 URLEncoder 产生,不会含原始 '/'
        if (encoded.contains('/')) return null
        return runCatching { sourceId to URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
    }
}
