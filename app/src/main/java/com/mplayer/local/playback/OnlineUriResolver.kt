package com.mplayer.local.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.mplayer.local.data.source.OnlineTrackId
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 在线曲伪 uri 播放期解析器(Task 5,核心设计「懒解析」):
 * - 非 `mplayer-src` 协议 → DataSpec 原样返回(本地曲零开销);
 * - 在线曲 → [runBlocking] 桥接 [resolve] 拿真直链(**loader 线程调用,允许阻塞**)
 *   → 换掉 DataSpec.uri;
 * - 成功结果按原伪 uri 缓存,TTL [TTL_MS](同一首 10 分钟内重播/重试不重复请求音源);
 * - 解析失败 → [IOException](Media3 数据层约定)→ `onPlayerError` → 错误条,不自动跳曲。
 *
 * 注:media3 1.11.1 的 Resolver 接口为 `resolveDataSpec(DataSpec)`(旧 ExoPlayer 2.x 才是
 * `resolveUri(Uri)`),此处按现行 API 实现,语义与任务简报一致。
 *
 * 缓存判定:**age(= now - fetchedAt)≥ [TTL_MS] 即过期**(恰好 10 分钟整算过期,重新解析)。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class OnlineUriResolver(
    private val resolve: suspend (sourceId: String, trackId: String) -> String,
    private val now: () -> Long = System::currentTimeMillis,
) : ResolvingDataSource.Resolver {

    private class CacheEntry(val url: String, val fetchedAtMs: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        if (uri.scheme != OnlineTrackId.URI_SCHEME) return dataSpec
        val key = uri.toString()
        val (sourceId, trackId) = OnlineTrackId.parseUri(key)
            ?: throw IOException("在线曲标识无法解析:$key")

        val cached = cache[key]
        if (cached != null && now() - cached.fetchedAtMs < TTL_MS) {
            return dataSpec.buildUpon().setUri(Uri.parse(cached.url)).build()
        }

        return try {
            val url = runBlocking { resolve(sourceId, trackId) }
            cache[key] = CacheEntry(url, now())
            dataSpec.buildUpon().setUri(Uri.parse(url)).build()
        } catch (e: Exception) {
            throw IOException("在线直链解析失败:${e.message}", e)
        }
    }

    /** 音源设置变更后调用(T7):失效全部直链缓存。 */
    fun clearCache() {
        cache.clear()
    }

    companion object {
        /** 直链缓存有效期 10 分钟;age ≥ TTL 即过期(恰 10 分钟整算过期)。 */
        const val TTL_MS = 10L * 60 * 1000
    }
}
