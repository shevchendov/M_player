package com.mplayer.local.playback

import com.mplayer.local.data.queue.QueueSnapshot

/** uri 可读性探测(注入,便于测试;实现侧用 ContentResolver)。 */
fun interface UriReadable {
    fun canRead(uri: String): Boolean
}

/** 恢复后的队列(暂停态,设计 F2);titles/artists 与 trackUris 等长对齐。 */
data class RestoredQueue(
    val trackUris: List<String>,
    val titles: List<String?>,
    val artists: List<String?>,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleOn: Boolean,
)

/**
 * 队列恢复(设计 F2/F5):
 * - 坏条目(文件被删/直链过期)**静默剔除**;
 * - currentIndex 按其之前被剔除的数量前移(否则会恢复到错误的曲目,评审 I3);
 * - 全坏或无快照 → null(按无快照处理)。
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
        var keptBefore = 0
        for ((i, uri) in uris.withIndex()) {
            if (!readable.canRead(uri)) continue
            goodUris += uri
            goodTitles += snapshot.titles.getOrNull(i)
            goodArtists += snapshot.artists.getOrNull(i)
            if (i < origIndex) keptBefore++
        }
        if (goodUris.isEmpty()) return null

        return RestoredQueue(
            trackUris = goodUris,
            titles = goodTitles,
            artists = goodArtists,
            currentIndex = keptBefore.coerceIn(0, goodUris.lastIndex),
            positionMs = snapshot.positionMs.coerceAtLeast(0),
            repeatMode = snapshot.repeatMode,
            shuffleOn = snapshot.shuffleOn,
        )
    }
}
