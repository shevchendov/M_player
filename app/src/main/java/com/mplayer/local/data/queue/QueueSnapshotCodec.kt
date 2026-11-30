package com.mplayer.local.data.queue

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 播放队列快照:断点恢复的完整状态(设计 F2 断点恢复持久化)。 */
@Serializable
data class QueueSnapshot(
    val trackUris: List<String>,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffleOn: Boolean,
)

object QueueSnapshotCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(snapshot: QueueSnapshot): String = json.encodeToString(snapshot)

    /** 坏 JSON / 版本不兼容一律返回 null(调用方按"无快照"处理),绝不抛。 */
    fun decode(payload: String): QueueSnapshot? =
        runCatching { json.decodeFromString<QueueSnapshot>(payload) }.getOrNull()
}
