package com.mplayer.local.data.scanner

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore

/**
 * MediaStore 扫描(设计 F1):仅音频、时长 ≥ 30s;
 * folderPath 在 API 29+ 用 RELATIVE_PATH,26~28 用 DATA 前缀。
 */
object MediaStoreScanner {

    private const val MIN_DURATION_MS = 30_000L

    fun scan(context: Context): List<ScanItem> {
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.RELATIVE_PATH,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        val selectionArgs = arrayOf(MIN_DURATION_MS.toString())

        val items = mutableListOf<ScanItem>()
        context.contentResolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val relativePathCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val folderPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getString(relativePathCol)
                } else {
                    cursor.getString(dataCol)?.substringBeforeLast('/')
                }
                items += ScanItem(
                    mediaStoreId = id,
                    uri = uri,
                    title = cursor.getString(titleCol) ?: "UNKNOWN",
                    artist = cursor.getString(artistCol),
                    album = cursor.getString(albumCol),
                    durationMs = cursor.getLong(durationCol),
                    folderPath = folderPath,
                )
            }
        }
        return items
    }
}
