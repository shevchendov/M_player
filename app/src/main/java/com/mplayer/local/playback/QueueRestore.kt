package com.mplayer.local.playback

import com.mplayer.local.data.queue.QueueSnapshot

/** uri 可读性探测(注入,便于测试;实现侧用 ContentResolver)。 */
fun interface UriReadable {
    fun canRead(uri: String): Boolean
}

/** 恢复后的队列(暂停态,设计 F2)。 */
data class RestoredQueue(
    val trackUris: List<String>,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleOn: Boolean,
)

/**
 * 队列恢复(设计 F2/F5):
 * - 坏条目(文件被删/直链过期)**静默剔除**;
 * - currentIndex 钳制到有效范围;全坏或无快照 → null(按无快照处理)。
 */
object QueueRestore {

    fun restore(snapshot: QueueSnapshot?, readable: UriReadable): RestoredQueue? {
        snapshot ?: return null
        val goodUris = snapshot.trackUris.filter { readable.canRead(it) }
        if (goodUris.isEmpty()) return null
        return RestoredQueue(
            trackUris = goodUris,
            currentIndex = snapshot.currentIndex.coerceIn(0, goodUris.lastIndex),
            positionMs = snapshot.positionMs.coerceAtLeast(0),
            repeatMode = snapshot.repeatMode,
            shuffleOn = snapshot.shuffleOn,
        )
    }
}
