package com.mplayer.local.ui.library

import com.mplayer.local.data.db.GroupBy
import com.mplayer.local.data.db.TrackEntity

/** 三视图分组投影(纯函数):组名升序,`(unknown)` 恒最后(spec F1)。 */
object LibraryGroups {

    const val UNKNOWN = "(unknown)"

    fun group(tracks: List<TrackEntity>, groupBy: GroupBy): List<Pair<String, List<TrackEntity>>> {
        val keyed = tracks.map { track ->
            val key = when (groupBy) {
                GroupBy.ARTIST -> track.artist
                GroupBy.ALBUM -> track.album
                GroupBy.FOLDER -> track.folderPath
            }
            key to track
        }
        return keyed
            .groupBy({ it.first ?: UNKNOWN }, { it.second })
            .map { (name, items) ->
                name to items.sortedBy { it.title }
            }
            .sortedWith(
                compareBy<Pair<String, *>> { if (it.first == UNKNOWN) 1 else 0 }
                    .thenBy { it.first },
            )
    }

    /** 单曲的分组键(与 group() 同规则;二级页过滤用)。 */
    fun groupKey(track: TrackEntity, groupBy: GroupBy): String = when (groupBy) {
        GroupBy.ARTIST -> track.artist ?: UNKNOWN
        GroupBy.ALBUM -> track.album ?: UNKNOWN
        GroupBy.FOLDER -> track.folderPath ?: UNKNOWN
    }
}
