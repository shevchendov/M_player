package com.mplayer.local.data.source

import com.mplayer.local.data.source.custom.CustomApiSource
import com.mplayer.local.data.source.jamendo.JamendoSource

/**
 * 音源注册表与统一路由(Task 6 接入 ServiceLocator,Task 5/6/7 消费)。
 *
 * 生产调用用 `(store, transport)` 构造;测试用 internal 列表构造注入 fake。
 */
class SourceManager internal constructor(
    sources: List<MusicSource>,
) {

    constructor(store: SourceConfigStore, transport: HttpTransport) : this(
        defaultSources(store, transport),
    )

    private val sourceList: List<MusicSource> = sources.toList()

    /** 全部音源,固定顺序 [jamendo, webdav, custom](UI 按此顺序展示)。 */
    val all: List<MusicSource>
        get() = sourceList

    fun byId(id: String): MusicSource? = sourceList.firstOrNull { it.id == id }

    suspend fun resolvePlayUrlFor(sourceId: String, trackId: String): String =
        requireSource(sourceId).resolvePlayUrl(trackId)

    /** Task 6 下载用。 */
    suspend fun resolveDownloadUrlFor(sourceId: String, trackId: String): String? =
        requireSource(sourceId).resolveDownloadUrl(trackId)

    suspend fun fetchLyricsFor(sourceId: String, trackId: String): String? =
        requireSource(sourceId).fetchLyrics(trackId)

    private fun requireSource(sourceId: String): MusicSource =
        byId(sourceId) ?: throw SourceException("未知音源:$sourceId")

    companion object {
        /**
         * 生产默认音源表,固定顺序 [jamendo, webdav, custom](UI 按此顺序展示)。
         *
         * jamendo(Task 2)/ custom(Task 3)已落地注册;
         * webdav 待 Task 4 落地后在占位注释处补齐,占位顺序保持不变。
         */
        private fun defaultSources(store: SourceConfigStore, transport: HttpTransport): List<MusicSource> =
            listOf(
                JamendoSource(store, transport),
                // Task 4:WebDavSource(store, transport),
                CustomApiSource(store, transport),
            )
    }
}
