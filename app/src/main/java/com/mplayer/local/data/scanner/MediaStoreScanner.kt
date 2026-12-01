package com.mplayer.local.data.scanner

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore

/**
 * MediaStore 扫描(设计 F1):仅音频、时长 ≥ 30s;
 * folderPath 在 API 29+ 用 RELATIVE_PATH,26~28 用 DATA 前缀。
 * 注意:RELATIVE_PATH 为 API 29+ 列,projection/列索引必须按 SDK 分支构建,
 * 否则 API 26~28 上 provider 直接抛异常(minSdk 边界必现崩溃)。
 */
object MediaStoreScanner {

    private const val MIN_DURATION_MS = 30_000L

    fun scan(context: Context): List<ScanItem> {
        // 评审修复(提示级):VOLUME_EXTERNAL 常量属 InlinedApi(字段 API 29 起声明,但其
        // final String 值会内联进字节码,26~28 运行时同样有效)—— 改用等值字面量 "external"
        // 消除 lint 告警,运行行为不变
        val collection = MediaStore.Audio.Media.getContentUri("external")
        val relativePathColName = MediaStore.Audio.Media.RELATIVE_PATH
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(relativePathColName)
            }
        }.toTypedArray()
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
            val relativePathCol =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndexOrThrow(relativePathColName)
                } else {
                    -1
                }

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val folderPath =
                    if (relativePathCol >= 0) {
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
                    dataPath = cursor.getString(dataCol),
                )
            }
        }
        return items
    }
}
