# M3 在线音源 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为 M_player 接入在线播放:三个可插拔音源(Jamendo / 自建 WebDAV / 自定义 API 含网易云兼容 profile),与本地曲同一队列混排,平台 API 支持即可下载。

**Architecture:** 音源层 `data/source/`(接口 + 注册表 + 三个实现,HttpTransport 注入可测);播放层用 Media3 `ResolvingDataSource` 把在线伪 uri(`mplayer-src://sourceId/trackId`)**在播放时**懒解析为真直链(快照恢复无需 re-resolve,直链时效天然免疫);下载用系统 `DownloadManager`(零新依赖)落应用专属 Music 目录 + MediaScanner 扫描入库。

**Tech Stack:** 既有栈零新增依赖 —— HttpURLConnection(网络)、kotlinx-serialization-json(JSON 动态解析)、XmlPullParser(WebDAV XML)、android.app.DownloadManager(下载)、Media3 ResolvingDataSource(懒解析)。

**Spec:** 本文件 §设计基线(经用户 2026-12-01 确认)+ M1 spec 的 MusicSource 可插拔约束;相对原 spec 的两处修订见下。

## Global Constraints

- **零新增 gradle 依赖**(§Tech Stack 所列均为既有/内置能力);minSdk 26,target/compileSdk 36 不动
- UI 黑白线条、零位图、等宽字体;可点元素一律 `TapText`(48dp 热区);**界面文案全中文**(暂无曲目/未配置音源/播放失败 等既定译法)
- 在线曲身份编码:mediaId = `src:<sourceId>:<trackId>`,播放伪 uri = `mplayer-src://<sourceId>/<trackId(URL编码)>`(仅 `OnlineTrackId` 一处定义)
- 直链**播放时现取**(不预解析、不缓存到磁盘;内存缓存 TTL 10 分钟仅供 seek/重连复用)
- **禁播放流缓存**(CacheDataSource 不引入);下载是显式动作,与「禁缓存」不冲突
- 分支 `feature/m3-online-sources`,禁直接改 master;每任务:测试全绿 → lint → assembleDebug → commit(清单先经用户确认)
- 歌词优先级扩展:内嵌 → 同目录 .lrc(本地)→ 音源 fetchLyrics → 暂无歌词

## Spec 修订(用户 2026-12-01 拍板)

1. **下载策略**:原「Jamendo 仅流播禁下载」→「**只要平台 API 支持即可下载**」。落法:`resolveDownloadUrl(trackId): String?` 返回 null 即平台不允许该曲(Jamendo 按 `audiodownload_allowed` 字段逐曲判定;WebDAV/自定义源 = 播放直链可 GET 即可下)。
2. **Jamendo client_id**:原「App 内置申请好的 client_id」→「**设置页填写**」(申请需开发者账号无法代办);未填时 `isConfigured=false`,在线 Tab 对 Jamendo 显示「未配置音源」空态。

## Review Focus(未被任务测试覆盖面之外、最易咬人的五类输入)

1. **网易云 VIP/已下架歌**:`song/url` 返回空 url → 播放时解析失败,预期:错误条「播放失败」+ 不自动跳曲。测试:T5 OnlineUriResolverTest(解析失败抛错)。
2. **v1 旧快照兼容**:升级后恢复旧队列不丢不崩。测试:T5 QueueSnapshotCodecTest(v1 payload 解码)+ QueueRestoreTest(无 mediaIds 全按本地)。
3. **WebDAV 中文/空格/特殊字符路径**:目录下钻与下载 URL 必须逐段编码。测试:T4 WebDavSourceTest(buildFileUrl/browse 解析)。
4. **断网/超时**:搜索与播放解析均不许挂 UI、不许崩溃,预期:中文错误提示 / 播放错误条。测试:T2/T3 fake transport 抛 IO 异常 → SourceException;T5 resolver 失败路径。
5. **Jamendo `audiodownload_allowed=false`**:下载入口仍可见但点击提示「该曲目不支持下载」,不静默失败。测试:T2 resolveDownloadUrl 返回 null 用例 + T6 TrackDownloader.NotAllowed。

---

### Task 0: 分支与计划文档

**Files:**
- Create: `docs/superpowers/plans/2026-12-01-m3-online-sources.md`(本文件)

- [ ] 从 master(`5e71e63`)切出 `feature/m3-online-sources`
- [ ] 提交计划文档 `docs: m3 online sources implementation plan`(commit 清单先经用户确认)

### Task 1: 音源抽象骨架

**Files:**
- Create: `app/src/main/java/com/mplayer/local/data/source/MusicSource.kt`
- Create: `app/src/main/java/com/mplayer/local/data/source/HttpTransport.kt`
- Create: `app/src/main/java/com/mplayer/local/data/source/SourceConfigStore.kt`
- Create: `app/src/main/java/com/mplayer/local/data/source/SourceManager.kt`
- Modify: `app/src/main/AndroidManifest.xml`(加 `<uses-permission android:name="android.permission.INTERNET"/>`)
- Test: `app/src/test/java/com/mplayer/local/data/source/OnlineTrackIdTest.kt`、`SourceManagerTest.kt`、`SourceConfigStoreTest.kt`(Robolectric)

**Interfaces(后续任务依赖,签名逐字):**

```kotlin
package com.mplayer.local.data.source

data class SourceTrack(
    val sourceId: String, val trackId: String, val title: String,
    val artist: String? = null, val album: String? = null, val durationMs: Long = 0L,
)
data class SourceEntry(val name: String, val isDirectory: Boolean, val path: String)
class SourceException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface MusicSource {
    val id: String; val displayName: String
    val canDownload: Boolean
    val isConfigured: Boolean
    suspend fun resolvePlayUrl(trackId: String): String          // 失败抛 SourceException
    suspend fun resolveDownloadUrl(trackId: String): String?     // null = 平台不允许该曲
    suspend fun fetchLyrics(trackId: String): String?            // 无则 null
}
interface SearchableSource : MusicSource { suspend fun search(query: String, page: Int): List<SourceTrack> } // page 从 0 起
interface BrowsableSource : MusicSource { suspend fun browse(path: String): List<SourceEntry> }              // path 空 = 根

object OnlineTrackId {
    const val MEDIA_PREFIX = "src:"; const val URI_SCHEME = "mplayer-src"
    fun mediaId(sourceId: String, trackId: String): String
    fun fromMediaId(mediaId: String): Pair<String, String>?      // 非在线 → null
    fun pseudoUri(sourceId: String, trackId: String): String     // trackId URLEncoder 编码
    fun parseUri(uri: String): Pair<String, String>?             // scheme/host 校验,URLDecoder 解码
}

interface HttpTransport {
    class Request(val method: String, val url: String, val headers: Map<String, String> = emptyMap())
    class Response(val code: Int, val body: ByteArray, val headers: Map<String, List<String>> = emptyMap())
    fun execute(request: Request): Response                      // 非 2xx 由调用方按 code 判;超时/IO 抛原生异常
}
class HttpUrlTransport : HttpTransport                            // HttpURLConnection;connect/read 超时各 10s

class SourceConfigStore(context: Context) {                      // SharedPreferences("source_config")
    var jamendoClientId: String; var webDavUrl: String
    var webDavUser: String; var webDavPassword: String
    var customApiUrl: String; var customApiProfile: String       // "GENERIC" / "NETEASE"
}

class SourceManager(store: SourceConfigStore, transport: HttpTransport) {
    val all: List<MusicSource>                                    // [jamendo, webdav, custom] 固定顺序
    fun byId(id: String): MusicSource?
    suspend fun resolvePlayUrlFor(sourceId: String, trackId: String): String
    suspend fun resolveDownloadUrlFor(sourceId: String, trackId: String): String?   // T6 下载用
    suspend fun fetchLyricsFor(sourceId: String, trackId: String): String?
}
```

- [ ] **Step 1: 写失败测试** —— `OnlineTrackIdTest`:`mediaId("jamendo","42")=="src:jamendo:42"`;`fromMediaId` 往返一致;非 `src:` 前缀返回 null;`pseudoUri`/`parseUri` 对含中文与空格 trackId 往返一致、非法 scheme 返回 null。`SourceConfigStoreTest`(Robolectric):写后读回。`SourceManagerTest`:三个源顺序与 id;`byId("webdav")` 存在、`byId("nope")` 为 null;`resolvePlayUrlFor` 路由到对应源(fake source 断言收到 trackId)。
- [ ] **Step 2: 跑测试确认失败**(编译错误:类不存在)
- [ ] **Step 3: 实现** 上述接口与类;`HttpUrlTransport` 用 `HttpURLConnection`(`connectTimeout=10_000`、`readTimeout=10_000`,UA 头 `M_PLAYER/0.1`)
- [ ] **Step 4: `gradlew testDebugUnitTest` 全绿**
- [ ] **Step 5: Commit** `feat: music source abstraction skeleton`

### Task 2: JamendoSource

**Files:**
- Create: `app/src/main/java/com/mplayer/local/data/source/jamendo/JamendoSource.kt`
- Test: `app/src/test/java/com/mplayer/local/data/source/jamendo/JamendoSourceTest.kt`

**Interfaces:**

```kotlin
class JamendoSource(store: SourceConfigStore, transport: HttpTransport) : SearchableSource
// id="jamendo", displayName="Jamendo", canDownload=true, isConfigured = clientId 非空
// search: GET https://api.jamendo.com/v3.0/tracks/?client_id=..&format=json&limit=20&offset=page*20&search=<enc>
//   results[] 字段: id, name, artist_name, album_name, duration(秒), audiodownload_allowed
// resolvePlayUrl: 内存缓存命中直接回;否则 GET /tracks/?client_id=..&id=<trackId> 取 results[0].audio
// resolveDownloadUrl: 同上取 audiodownload_allowed=false → null;否则 audiodownload 字段
// fetchLyrics = null(固定)
// 网络异常 → SourceException("网络错误", cause)
```

- [ ] **Step 1: 失败测试**(fake transport + JSON fixture 字符串):search 解析出 `SourceTrack("jamendo","42","曲名","歌手","专辑",duration*1000)`;`audiodownload_allowed=false` 时 `resolveDownloadUrl` 为 null、true 时返回 audiodownload;transport 抛 IOException → `SourceException`。断言请求 URL 含 `client_id`、`offset` 与 URL 编码后的 query。
- [ ] **Step 2: 跑测试确认失败**
- [ ] **Step 3: 实现**(JSON 用 `Json.parseToJsonElement` 动态取字段;搜索结果写内存缓存 `ConcurrentHashMap<String, JamendoTrack>`)
- [ ] **Step 4: 测试全绿**
- [ ] **Step 5: Commit** `feat: jamendo source`

### Task 3: CustomApiSource(通用协议 + 网易云兼容)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/data/source/custom/CustomApiSource.kt`
- Test: `app/src/test/java/com/mplayer/local/data/source/custom/CustomApiSourceTest.kt`

**Interfaces:**

```kotlin
enum class CustomApiProfile { GENERIC, NETEASE }
class CustomApiSource(store: SourceConfigStore, transport: HttpTransport) : SearchableSource
// id="custom", displayName="自定义", canDownload=true, isConfigured = url 非空
// GENERIC: GET {base}/search?q=<enc>&page=<p> → [{"id","title","artist","album","durationMs"}]
//          GET {base}/url?id=<id> → {"url":"..."}(url 空 → SourceException("该曲目不可播放"))
//          GET {base}/lyric?id=<id> → {"lyric":"..."}(缺失/空 → null)
// NETEASE: GET {base}/search?keywords=<enc>&limit=30&offset=<p*30> → result.songs[{id,name,artists[{name}],album{name},duration(ms)}]
//          GET {base}/song/url?id=<id> → data[0].url(空 → SourceException)
//          GET {base}/lyric?id=<id> → lrc.lyric
// resolveDownloadUrl = resolvePlayUrl 同值(GET 可存);fetchLyrics 走 lyric 端点
```

- [ ] **Step 1: 失败测试**:两种 profile 各一组 fixture(搜索字段映射、url/lyric 端点解析);NETEASE duration 已是 ms 不再乘;GENERIC url 为空 → SourceException;profile 由 `store.customApiProfile` 决定(切换后同一实例行为变化)。
- [ ] **Step 2: 确认失败**
- [ ] **Step 3: 实现**
- [ ] **Step 4: 全绿**
- [ ] **Step 5: Commit** `feat: custom api source with netease profile`

### Task 4: WebDavSource

**Files:**
- Create: `app/src/main/java/com/mplayer/local/data/source/webdav/WebDavSource.kt`
- Test: `app/src/test/java/com/mplayer/local/data/source/webdav/WebDavSourceTest.kt`(Robolectric:XmlPullParser)

**Interfaces:**

```kotlin
class WebDavSource(store: SourceConfigStore, transport: HttpTransport) : BrowsableSource
// id="webdav", displayName="WebDAV", canDownload=true, isConfigured = url 非空
// browse(path): PROPFIND {url}<enc(path)> Depth:1 + Basic Auth(若有账密)
//   → 207 multistatus;XmlPullParser 提取每个 <response> 的 <href> 与 <collection> 标记
//   → 排除自身;目录判定:href 以 / 结尾 或 含 <collection>;非 207 → SourceException("连接失败")
// buildFileUrl(path): 逐段 URL 编码后拼 base(path 以 / 开头,返回完整可 GET 的 URL)
// resolvePlayUrl(trackId): trackId 即 buildFileUrl 产物,原样返回
// resolveDownloadUrl = 同值;fetchLyrics(trackId): 同名 .lrc(换扩展名)GET,2xx → UTF-8 文本,否则 null
```

- [ ] **Step 1: 失败测试**:207 fixture(含中文 href、目录/文件混合)→ browse 出正确 `SourceEntry(name,isDirectory,path)`;`buildFileUrl("/音乐 文件/a b.mp3")` 逐段编码;Basic Auth 头 base64 正确;非 207 → SourceException;`.lrc` 404 → fetchLyrics null。
- [ ] **Step 2: 确认失败**
- [ ] **Step 3: 实现**(`HttpURLConnection.setRequestMethod("PROPFIND")`;Base64 用 `android.util.Base64.NO_WRAP`)
- [ ] **Step 4: 全绿**
- [ ] **Step 5: Commit** `feat: webdav source`

### Task 5: 播放管线整合(最重)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/playback/OnlineUriResolver.kt`
- Modify: `app/src/main/java/com/mplayer/local/data/queue/QueueSnapshotCodec.kt`(QueueSnapshot 加 `mediaIds: List<String?> = emptyList()`)
- Modify: `app/src/main/java/com/mplayer/local/playback/QueueRestore.kt`(mediaId 感知)
- Modify: `app/src/main/java/com/mplayer/local/playback/QueuePersistence.kt`(capture mediaIds)
- Modify: `app/src/main/java/com/mplayer/local/playback/PlaybackService.kt`(ResolvingDataSource + 恢复带 mediaId)
- Modify: `app/src/main/java/com/mplayer/local/playback/PlaybackController.kt`(playSourceTracks + 错误态)
- Modify: `app/src/main/java/com/mplayer/local/ui/nowplaying/NowPlayingScreen.kt` + `MainActivity.kt`(在线歌词分支)
- Test: `app/src/test/java/com/mplayer/local/playback/OnlineUriResolverTest.kt`;改 `QueueSnapshotCodecTest.kt`、`QueueRestoreTest.kt`、`QueueOpTest.kt`(如有编译影响)

**Interfaces:**

```kotlin
// playback/OnlineUriResolver.kt —— ResolvingDataSource.Resolver
class OnlineUriResolver(
    private val resolve: suspend (sourceId: String, trackId: String) -> String,  // = SourceManager.resolvePlayUrlFor
) : ResolvingDataSource.Resolver {
    override fun resolveUri(uri: Uri): Uri
    // 非 mplayer-src 协议 → 原样返回(本地曲零开销)
    // 在线曲 → runBlocking 桥(loader 线程,允许阻塞)→ 缓存(key=uri, TTL 10min)→ Uri.parse(url)
    // 失败 → 抛 java.io.IOException(→ onPlayerError → 错误条,不自动跳曲)
    fun clearCache()   // 设置音源变更后调用
}

// PlaybackController:
fun playSourceTracks(tracks: List<SourceTrack>, startIndex: Int)
// MediaItem: uri=OnlineTrackId.pseudoUri, mediaId=OnlineTrackId.mediaId, title/artist/album;
// setMediaItems + prepare + play;空列表 no-op;startIndex 越界钳制
// PlaybackUiState 增加: val playbackError: String? = null
// Player.Listener 加 onPlayerError → playbackError="播放失败";onMediaItemTransition/STATE_READY → 清空
fun retryCurrent()   // seekTo(currentIndex, 0) + prepare + play(错误条「重试」)

// lyrics/OnlineLyrics.kt —— 歌词优先级扩展的最后一级(本地 .lrc 之后)
class OnlineLyrics(private val fetch: suspend (sourceId: String, trackId: String) -> String?) {
    suspend fun resolve(uri: String?): Lyrics?
    // uri 非空且以 mplayer-src: 开头 → parseUri → fetch → LrcParser.parse(空→Plain,带轴→Synced)
    // 其余(本地 uri/null)→ null,由 NowPlayingScreen 走现有 LyricsResolver 路径
}
// ServiceLocator 增加 fun onlineUriResolver(context): OnlineUriResolver(单例;PlaybackService 取用,T7 清缓存用)
```

- [ ] **Step 1: 失败测试**:
  - `QueueSnapshotCodecTest`:v1 旧 payload(无 mediaIds)解码成功且 mediaIds 为空;v2 往返含 nullable mediaIds。
  - `QueueRestoreTest`:mediaIds[i] 以 `src:` 开头 → 跳过 readable 检查保留;本地条目仍走 readable;剔除后 currentIndex 前移语义不变;v1(空 mediaIds)行为与现状完全一致。
  - `OnlineUriResolverTest`:本地 uri 原样;在线 uri 调 resolve 并返回 Uri.parse(url);同 uri 二次调用不再调 resolve(缓存);超过 TTL 重新调(fake 时钟注入);resolve 抛异常 → resolveUri 抛 IOException。
  - `OnlineLyricsTest`:mplayer-src uri → fetch 返回 lrc 文本 → Synced/Plain;fetch 返回 null → resolve null;本地 uri → null(不调 fetch)。
- [ ] **Step 2: 确认失败**
- [ ] **Step 3: 实现**:PlaybackService onCreate 的 `ExoPlayer.Builder` 加 `.setMediaSourceFactory(DefaultMediaSourceFactory(ResolvingDataSource(DefaultDataSource(this), OnlineUriResolver { s, t -> ServiceLocator.sourceManager(this).resolvePlayUrlFor(s, t) })))`(`@OptIn(UnstableApi::class)`);restoreQueue 构建 MediaItem 时 `setMediaId(restored.mediaIds[i])` 非空才设;QueuePersistence.captureSnapshot 收集 `item.mediaId.takeIf { it.startsWith("src:") }`。Controller 的 playSourceTracks 同步构建(零网络,UI 线程安全)。
- [ ] **Step 4: 全绿** + **Step 5: Commit** `feat: online playback pipeline with lazy url resolution`

### Task 6: 下载(系统 DownloadManager)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/data/download/TrackDownloader.kt`
- Modify: `app/src/main/java/com/mplayer/local/ServiceLocator.kt`(`fun sourceManager(context)`、`fun trackDownloader(context)` 单例)
- Test: `app/src/test/java/com/mplayer/local/data/download/TrackDownloaderTest.kt`(Robolectric ShadowDownloadManager)

**Interfaces:**

```kotlin
class TrackDownloader(context: Context, manager: SourceManager) {
    enum class Result { STARTED, NOT_ALLOWED, FAILED }
    suspend fun download(track: SourceTrack): Result
    // 1) resolveDownloadUrl → null → NOT_ALLOWED;异常 → FAILED
    // 2) DownloadManager.enqueue:URL + WebDAV Basic Auth 头(addRequestHeader)
    //    目标 setDestinationUri(getExternalFilesDir(DIRECTORY_MUSIC)/M_PLAYER/<文件名>)
    //    通知可见(DownloadManager 内建),标题=track.title,artist 写 description
    // 3) 注册一次 ACTION_DOWNLOAD_COMPLETE 接收器(ContextCompat.RECEIVER_NOT_EXPORTED):
    //    查本地路径 → MediaScannerConnection.scanFile(下歌入库靠 MediaStore,复用现有曲库刷新)
}
object DownloadFileName { fun from(url: String, trackId: String): String  // URL 末段 URLDecoder,空则 "mplayer_<trackId>.mp3" }
```

- [ ] **Step 1: 失败测试**:`resolveDownloadUrl` 返回 null → NOT_ALLOWED(不 enqueue);ShadowDownloadManager 断言 enqueue 的 uri/目标文件名/头;`DownloadFileName.from` 中文与空格解码、无段 fallback。
- [ ] **Step 2: 确认失败**
- [ ] **Step 3: 实现**
- [ ] **Step 4: 全绿**
- [ ] **Step 5: Commit** `feat: download via system download manager`

### Task 7: 设置页

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/settings/SettingsViewModel.kt`、`SettingsScreen.kt`
- Modify: `app/src/main/java/com/mplayer/local/ui/nav/Navigator.kt`(`Route.Settings`)
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt`(顶栏 ⚙ TapText 48dp → `onOpenSettings`)
- Modify: `app/src/main/java/com/mplayer/local/MainActivity.kt`(Route.Settings 分支渲染 SettingsScreen)
- Test: `app/src/test/java/com/mplayer/local/ui/settings/SettingsViewModelTest.kt`;`NavigatorTest.kt` 加 Settings 压栈/弹栈断言

**Interfaces:**

```kotlin
data class SettingsUiState(
    val jamendoClientId: String, val webDavUrl: String, val webDavUser: String, val webDavPassword: String,
    val customApiUrl: String, val customApiProfile: CustomApiProfile,
    val testing: Boolean = false, val testResult: String? = null,   // 「连接成功」/「连接失败:…」(中文)
)
class SettingsViewModel(store: SourceConfigStore, manager: SourceManager, transport: HttpTransport, onConfigChanged: () -> Unit) : ViewModel {
    val state: StateFlow<SettingsUiState>
    fun updateJamendoClientId(v: String) / updateWebDavUrl / updateWebDavUser / updateWebDavPassword / updateCustomApiUrl / updateCustomApiProfile
    fun save()          // 写回 store;然后调 onConfigChanged(MainActivity 注入 → ServiceLocator.onlineUriResolver(ctx).clearCache())
    fun test(sourceId: String)   // jamendo: /tracks/?limit=1;webdav: PROPFIND 根;custom: 走 search;q="a" page=0 → 写 testResult
}
```

- [ ] **Step 1: 失败测试**:VM update 不落库、save 落库(Robolectric 读回);test() 成功/失败两路写「连接成功」/「连接失败:网络错误」;Navigator Settings 压栈、back 出栈。
- [ ] **Step 2: 确认失败**
- [ ] **Step 3: 实现**(SettingsScreen 延续黑白线条:分组横线 + TextField + TapText「保存」「测试连接」;文案全中文)
- [ ] **Step 4: 全绿**
- [ ] **Step 5: Commit** `feat: settings screen for source config`

### Task 8: 在线 UI(在线 Tab 启用)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/online/OnlineViewModel.kt`、`OnlineScreen.kt`(OnlinePane)
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt`(TABS[5] enabled=true;tab==5 渲染 OnlinePane)
- Modify: `app/src/main/java/com/mplayer/local/ui/queue/QueueScreen.kt` 或 `PlaybackController.kt`(队列标题在线前缀)
- Modify: `app/src/main/java/com/mplayer/local/ui/nowplaying/NowPlayingScreen.kt`(错误条「播放失败 [重试]」)
- Modify: `app/src/main/java/com/mplayer/local/MainActivity.kt`(接线 playSourceTracks/download/Route.Settings)
- Test: `app/src/test/java/com/mplayer/local/ui/online/OnlineViewModelTest.kt`;`QueueDisplayTitleTest.kt`

**Interfaces:**

```kotlin
data class OnlineUiState(
    val sourceIds: List<String>, val sourceNames: List<String>, val selectedSourceId: String,
    val configured: Boolean,             // 选中源 isConfigured;false → 空态「未配置音源 [去设置]」
    val query: String, val searching: Boolean,
    val results: List<SourceTrack>, val canLoadMore: Boolean,
    val browsePath: String?,             // 非 null = WebDAV 浏览模式;browseStack 逐级返回
    val entries: List<SourceEntry>,
    val errorMessage: String?,           // 「搜索失败,请检查网络」/「连接失败」
)
class OnlineViewModel(
    manager: SourceManager,
    private val playSource: (List<SourceTrack>, Int) -> Unit,   // → controller.playSourceTracks
    private val download: (SourceTrack) -> Unit,                // → trackDownloader::download 协程包装;NOT_ALLOWED → 单次提示「该曲目不支持下载」
) : ViewModel {
    fun selectSource(id: String); fun setQuery(q: String); fun search(); fun loadMore()
    fun openEntry(entry: SourceEntry)            // 目录下钻 / 文件播放;WebDAV 文件夹进入 browse 模式
    fun browseUp(); fun playAt(index: Int); fun downloadAt(index: Int)
}
// 队列前缀(PlaybackController 顶层纯函数,QueueScreen 调用):
fun queueDisplayTitle(title: String?, uri: String?): String   // uri 以 mplayer-src: 开头 → "[在线] <title|—>"
```

- [ ] **Step 1: 失败测试**:VM 选中未配置源 → configured=false;search 成功填充 results、fake transport 抛错 → errorMessage 中文;loadMore 追加 page=1;WebDAV openEntry 目录下钻/browseUp 弹栈;`queueDisplayTitle` 三态(本地原样 / 在线加前缀 / null→「[在线] —」)。
- [ ] **Step 2: 确认失败**
- [ ] **Step 3: 实现**(结果行复用 TrackRow 风格纯文字;行尾 `⬇` 仅 canDownload 源显示;播放页错误条:state.playbackError 非空时显示「播放失败 [重试]」)
- [ ] **Step 4: 全绿** + **Step 5: Commit** `feat: online tab ui with search browse and play`

### Task 9: 验收 + 模拟器手测 + 终审评审

**Files:**
- Create: `docs/superpowers/plans/m3-acceptance.md`
- Modify: `.superpowers/sdd/2026-12-01-m3-online-sources/progress.md`(执行台账,随任务滚动)

- [ ] 全量回归:`testDebugUnitTest` + `lintDebug` + `assembleDebug` 三绿;队列/断点恢复/歌词本地路径回归(模拟器)
- [ ] **模拟器端到端**:本地 python 起最小 HTTP 服务(GENERIC 协议 `/search` `/url` `/lyric` + 一个真实 mp3)→ 设置页填 `http://10.0.2.2:<port>` → 在线 Tab 搜索 → 播放 → 队列出现「[在线]」前缀 → 杀进程重启恢复在线队列 → 播放时现取直链;下载该曲 → 重启 app 曲库可见
- [ ] **v1→v2 快照兼容**:升级前播本地队列(可用旧 APK 造快照)→ 新包恢复
- [ ] **终审代码评审**(用户要求「改完再评审一遍」):superpowers:requesting-code-review 跑整分支 fresh review,发现的问题修复后复跑测试;性能/正确性/稳定性/兼容性四项
- [ ] 验收文档:手测记录 + 已知限制(网易云 VIP 不可播、Jamendo 需自备 client_id、公共自建服务稳定性)
- [ ] Commit `docs: m3 acceptance and review findings` → 合并 master 待用户明确同意

## 执行注意(给实施者)

- win32:PowerShell 内联 python -c 多引号必挂(用脚本文件);模拟器命令见 m2-acceptance.md(不能加 `-accel off`)
- Robolectric 测试需 `@RunWith(RobolectricTestRunner::class)`;纯逻辑测试保持 plain JUnit + fake(现有模式)
- 每任务 commit 前列文件清单;用户已授权整段模式时,测试三绿后自动 commit 并在台账记录
- 台账路径:`.superpowers/sdd/2026-12-01-m3-online-sources/progress.md`
