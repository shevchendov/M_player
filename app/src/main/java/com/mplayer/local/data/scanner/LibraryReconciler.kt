package com.mplayer.local.data.scanner

import com.mplayer.local.data.db.SourceTag
import com.mplayer.local.data.db.TrackEntity

/** MediaStore 单条扫描结果。 */
data class ScanItem(
    val mediaStoreId: Long,
    val uri: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val folderPath: String?,
    val dataPath: String?,
)

/** 曲库对账计划:哪些行要写,哪些行要删。 */
data class ReconcilePlan(
    val toUpsert: List<TrackEntity>,
    val toDeleteIds: List<Long>,
)

/**
 * 曲库对账(设计 F1:增量为准,全量对账兜底):
 * - 以 sourceUri 为对账键;变化的行保留原 id(REPLACE 更新)与 addedAt;
 * - 消失的 LOCAL 行删除;DOWNLOADED 行永远不动(设计 §5)。
 */
object LibraryReconciler {

    fun reconcile(existing: List<TrackEntity>, scanned: List<ScanItem>, nowMs: Long): ReconcilePlan {
        val existingLocalByUri = existing
            .filter { it.sourceTag == SourceTag.LOCAL }
            .associateBy { it.sourceUri }

        val toUpsert = scanned.mapNotNull { item ->
            val old = existingLocalByUri[item.uri]
            // 增量语义:内容完全一致的行不写库(设计 F1 增量为准)
            if (old != null && old.contentMatches(item)) return@mapNotNull null
            TrackEntity(
                id = old?.id ?: 0,
                mediaStoreId = item.mediaStoreId,
                sourceUri = item.uri,
                title = item.title,
                artist = item.artist,
                album = item.album,
                durationMs = item.durationMs,
                folderPath = normalizeFolder(item.folderPath),
                dataPath = item.dataPath,
                sourceTag = SourceTag.LOCAL,
                addedAt = old?.addedAt ?: nowMs,
            )
        }

        val scannedUris = scanned.map { it.uri }.toSet()
        val toDeleteIds = existing
            .filter { it.sourceTag == SourceTag.LOCAL && it.sourceUri !in scannedUris }
            .map { it.id }

        return ReconcilePlan(toUpsert, toDeleteIds)
    }

    /** 目录路径归一:剥末尾斜杠(RELATIVE_PATH 以 / 结尾),避免同目录裂成两组(Review Focus #5)。 */
    private fun normalizeFolder(path: String?): String? =
        path?.trimEnd('/')?.ifEmpty { null }

    private fun TrackEntity.contentMatches(item: ScanItem): Boolean =
        mediaStoreId == item.mediaStoreId &&
            title == item.title &&
            artist == item.artist &&
            album == item.album &&
            durationMs == item.durationMs &&
            folderPath == normalizeFolder(item.folderPath) &&
            dataPath == item.dataPath
}
