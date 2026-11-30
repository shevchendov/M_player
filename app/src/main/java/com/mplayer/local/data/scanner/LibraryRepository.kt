package com.mplayer.local.data.scanner

import android.content.Context
import com.mplayer.local.data.db.TrackDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 曲库仓库:扫描 → 对账 → 落库(设计 F1)。 */
class LibraryRepository(
    private val trackDao: TrackDao,
    private val scanner: (Context) -> List<ScanItem> = MediaStoreScanner::scan,
) {
    suspend fun refreshLibrary(context: Context) {
        // MediaStore 游标查询为阻塞 I/O,切 IO 线程(评审 I7)
        val scanned = withContext(Dispatchers.IO) { scanner(context) }
        val existing = trackDao.listAll()
        val plan = LibraryReconciler.reconcile(existing, scanned, nowMs = System.currentTimeMillis())
        if (plan.toUpsert.isNotEmpty()) trackDao.upsertAll(plan.toUpsert)
        if (plan.toDeleteIds.isNotEmpty()) trackDao.reconcileDelete(plan.toDeleteIds)
    }
}
