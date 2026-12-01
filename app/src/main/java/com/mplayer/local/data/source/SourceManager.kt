package com.mplayer.local.data.source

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
         * 生产默认音源表。
         *
         * TODO(Task 2~4):各真实实现落地后在此注册,保持固定顺序:
         * ```
         * listOf(
         *     JamendoSource(store, transport),
         *     WebDavSource(store, transport),
         *     CustomApiSource(store, transport),
         * )
         * ```
         * 当前为空表占位:Task 1 仅有抽象骨架,生产侧在 Task 6 接入前无调用方,
         * Task 2~4 均先于 Task 6 完成。
         */
        @Suppress("UNUSED_PARAMETER")
        private fun defaultSources(store: SourceConfigStore, transport: HttpTransport): List<MusicSource> = emptyList()
    }
}
