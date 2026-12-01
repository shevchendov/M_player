package com.mplayer.local.playback

import com.mplayer.local.data.queue.QueueSnapshot
import com.mplayer.local.data.source.OnlineTrackId

/** uri 可读性探测(注入,便于测试;实现侧用 ContentResolver)。 */
fun interface UriReadable {
    fun canRead(uri: String): Boolean
}

/** 恢复后的队列(暂停态,设计 F2);titles/artists/mediaIds 与 trackUris 等长对齐。 */
data class RestoredQueue(
    val trackUris: List<String>,
    val titles: List<String?>,
    val artists: List<String?>,
    // 在线条目 = "src:..." 伪标识;本地条目 = null(M3 Task 5)
    val mediaIds: List<String?>,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleOn: Boolean,
)

/**
 * 队列恢复(设计 F2/F5,M3 Task 5 扩展):
 * - 本地坏条目(文件被删)静默剔除;**在线条目(快照 mediaId 以 `src:` 开头)跳过可读性探测**——
 *   伪 uri 本就不可读,直链是否有效留到播放期由 [OnlineUriResolver] 解析;
 * - currentIndex 按其之前被剔除的数量前移(否则会恢复到错误的曲目,评审 I3);
 * - 全坏或无快照 → null(按无快照处理);
 * - v1 旧快照(空 mediaIds)全部按本地处理,语义与现状完全一致。
 */
object QueueRestore {

    fun restore(snapshot: QueueSnapshot?, readable: UriReadable): RestoredQueue? {
        snapshot ?: return null
        val uris = snapshot.trackUris
        if (uris.isEmpty()) return null

        val origIndex = snapshot.currentIndex.coerceIn(0, uris.size)

        // 单次遍历:过滤坏条目,同时统计原索引之前保留的条数、对齐元数据
        val goodUris = ArrayList<String>(uris.size)
        val goodTitles = ArrayList<String?>(uris.size)
        val goodArtists = ArrayList<String?>(uris.size)
        val goodMediaIds = ArrayList<String?>(uris.size)
        var keptBefore = 0
        for ((i, uri) in uris.withIndex()) {
            // 仅保留 src: 形态的 mediaId(在线曲);其余(null/UUID)一律按本地归一
            val mediaId = snapshot.mediaIds.getOrNull(i)
                ?.takeIf { it.startsWith(OnlineTrackId.MEDIA_PREFIX) }
            // 在线曲跳过 readable 探测:伪 uri 本就不可读
            if (mediaId == null && !readable.canRead(uri)) continue
            goodUris += uri
            goodTitles += snapshot.titles.getOrNull(i)
            goodArtists += snapshot.artists.getOrNull(i)
            goodMediaIds += mediaId
            if (i < origIndex) keptBefore++
        }
        if (goodUris.isEmpty()) return null

        return RestoredQueue(
            trackUris = goodUris,
            titles = goodTitles,
            artists = goodArtists,
            mediaIds = goodMediaIds,
            currentIndex = keptBefore.coerceIn(0, goodUris.lastIndex),
            positionMs = snapshot.positionMs.coerceAtLeast(0),
            repeatMode = snapshot.repeatMode,
            shuffleOn = snapshot.shuffleOn,
        )
    }
}
