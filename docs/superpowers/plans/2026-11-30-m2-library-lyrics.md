# M2 曲库与歌词 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 M1 骨架上补齐曲库三视图(歌手/专辑/文件夹)、全局搜索、播放列表管理、播放页与歌词(逐行高亮滚动)、队列编辑。

**Architecture:** 单 module 延续手动 DI;新增轻量状态路由(sealed class + BackHandler,不引 Navigation 依赖);数据层一次性升级 Room v2(tracks 增 `dataPath` 列,带迁移测试);歌词 = LRC 解析器(纯函数,TDD)+ 来源管道(同目录 .lrc → 内嵌元数据帧)+ 播放页渲染。

**Tech Stack:** 既有栈(AGP 9.5.3 内置 Kotlin / Compose BOM 2025.12.01 / Media3 1.11.1 / Room 2.8.5 / KSP);M2 **不新增任何依赖**(迁移测试用已引入的 room-testing;GBK 解码用 JDK 内置 Charset)。

**Spec:** `docs/superpowers/specs/2026-11-30-mplayer-design.md`(F1 三视图与搜索、F2 播放列表与队列、F3 歌词、§6 UI、§8 测试要求)。M2 范围 = 里程碑 2「三视图、搜索、播放列表管理、歌词渲染」;播放页频谱可视化明确**不**在本期(留 M5 打磨)。

## Global Constraints

- minSdk 26,compileSdk 36,targetSdk 36;新增依赖必须兼容 compileSdk 36(M1 台账裁决)
- 色彩仅黑白灰(MplayerColors 三色),**禁用任何彩色**;零位图;等宽字体(MplayerType);空态占位 `NO TRACKS`/`EMPTY QUEUE`/`NO LYRICS`
- 布局语言:1px 细线(HorizontalRule)、下划线式 Tab 选中态、方括号装饰(如 `[正在播放]`)
- ExoPlayer/MediaController 仅主线程访问(M1 台账裁决);阻塞 I/O 一律 Dispatchers.IO
- 迭代在 `feature/m2-library-lyrics` 分支进行,禁止直接改 master;commit 前需用户确认(M1 的一次性授权不自动延续)
- 评审范围:性能/功能正确性/稳定性/兼容性;安全类不列检查项

## Review Focus

1. **非 UTF-8 .lrc(GBK/GB18030 常见)按字节误读成乱码** → 用户看到歌词全是「锟斤拷」。行为:UTF-8 校验失败即 GBK 解码。→ Task 2 步骤 1 用 GBK 字节固定用例钉住。
2. **变体 LRC(一行多时间轴、无时间轴纯文本、标签行、空行)** → 宽松解析:多时间轴展开多行、无时间轴整段降级单行、标签行忽略。→ Task 2 步骤 1。
3. **Room v1→v2 迁移丢用户数据** → 存量安装升级必须保留 tracks 数据。→ Task 3 步骤 1 用 MigrationTestHelper 断言迁移后行数与列值不变。
4. **seek 后歌词高亮行错位/不滚动** → 高亮 = 最后一条 timeMs ≤ position 的行;seek 立即生效。→ Task 8 步骤 1 纯函数 `activeLineIndex(lines, positionMs)` 用例钉住。
5. **文件夹视图路径大小写/末尾斜杠差异导致同目录裂成两组** → 以 DB 中 folderPath 原文分组,不做路径规整(与 MediaStore 写入值一致),但断言 `/Music` 与 `/Music/` 视为同组由 scanner 归一时处理。→ Task 3 步骤 1 DAO 查询测试 + Task 4 分组投影测试。

---

### Task 1: 状态路由骨架与播放页空壳

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/nav/Navigator.kt`
- Modify: `app/src/main/java/com/mplayer/local/MainActivity.kt`、`app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt`(迷你条点击 → 打开播放页)
- Test: `app/src/test/java/com/mplayer/local/ui/nav/NavigatorTest.kt`

**Interfaces:**
- Consumes: 现有 `PlaybackUiState`(M1)
- Produces:
  - `sealed interface Route { data object Library; data object NowPlaying; data class QueueEditor } `(`data object` 按需补)
  - `class Navigator(initial: Route = Route.Library)`:`val current: StateFlow<Route>`;`fun open(r: Route)`;`fun back(): Boolean`(栈空返回 false);同值重复 open 不压栈
- Task 6/8/9 消费 Navigator 与 Route.NowPlaying

- [ ] **Step 1: 写失败测试** — `open` 推栈;`back` 弹栈至空返回 false;重复 open 同 Route 不产生重复栈帧。
- [ ] **Step 2: 运行确认失败** — Run: `.\gradlew.bat testDebugUnitTest --tests "*NavigatorTest*" --console=plain` Expected: FAIL(Unresolved Navigator)
- [ ] **Step 3: 实现 Navigator**(kotlinx.coroutines MutableStateFlow + ArrayDeque 栈)
- [ ] **Step 4: 运行确认通过** — Expected: PASS
- [ ] **Step 5: 接线 UI** — MainActivity 按 `current` 渲染 Library/播放页空壳(仅标题 `NOW PLAYING` + 返回,占位);LibraryScreen 迷你条整条可点击 → `open(Route.NowPlaying)`;BackHandler:栈可弹则弹,否则默认返回
- [ ] **Step 6: 全量验证** — Run: `.\gradlew.bat testDebugUnitTest assembleDebug --console=plain` Expected: BUILD SUCCESSFUL
- [ ] **Step 7: Commit** — `feat: state-based navigation shell`

### Task 2: LRC 解析器(纯函数,TDD)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/lyrics/LrcParser.kt`
- Test: `app/src/test/java/com/mplayer/local/lyrics/LrcParserTest.kt`

**Interfaces:**
- Produces:
  - `data class LrcLine(val timeMs: Long, val text: String)`
  - `object LrcParser`:
    - `fun parse(raw: ByteArray): List<LrcLine>` — 字节层解码:UTF-8 严格校验失败 → GBK 解码(spec F3)
    - `fun parse(text: String): List<LrcLine>` — 时间轴 `[mm:ss]`/`[mm:ss.xx]`/`[mm:ss.xxx]`;一行多时间轴展开为多行;`[ti:][ar:][al:][by:][offset:]` 标签行忽略(`offset:` 毫秒偏移应用到最后时间轴);无任何时间轴 → 整段降级为单行 `(0, 原文去标签)`;结果按 timeMs 升序;空文本行保留(用于空行占位)但首尾全空行剔除

- [ ] **Step 1: 写失败测试(§8 要求全覆盖)** — ①标准 `[00:12.00]我乘着卫星穿过大气层`→`LrcLine(12000,…)`;②毫秒三位 `[01:02.345]…`→62345;③一行双时间轴 `[00:10][00:20]A`→两行;④GBK 字节 `我乘着` 以 GBK 编码字节传入,断言中文正确(Review Focus #1);⑤无时间轴整段→单行降级;⑥`[offset:500]` 使所有时间 +500ms;⑦标签行不产生行;⑧坏格式 `[abc]def` 行内文本保留为无时间轴行(与⑤合并降级);⑨结果升序。
- [ ] **Step 2: 运行确认失败** — Run: `.\gradlew.bat testDebugUnitTest --tests "*LrcParserTest*" --console=plain` Expected: FAIL
- [ ] **Step 3: 实现 LrcParser**(正则 `^\[(\d+):(\d+)(?:[.:](\d+))?\]` 逐行;`CharsetDecoder` `reporting` 严格模式探测 UTF-8)
- [ ] **Step 4: 运行确认通过** — Expected: PASS
- [ ] **Step 5: 全量回归 + Commit** — `.\gradlew.bat testDebugUnitTest --console=plain` 全绿;`git commit -m "feat: lenient lrc parser with gbk fallback"`

### Task 3: Room v2 迁移与曲库/列表查询扩展

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/data/db/Entities.kt`(`TrackEntity + dataPath: String?`、version = 2)
- Create: `app/src/main/java/com/mplayer/local/data/db/Migrations.kt`
- Modify: `app/src/main/java/com/mplayer/local/data/db/AppDatabase.kt`(注册迁移)、`Daos.kt`(新查询)、`data/scanner/MediaStoreScanner.kt`(ScanItem+dataPath、填充)、`data/scanner/LibraryReconciler.kt`(dataPath 参与内容比对)
- Test: `app/src/test/java/com/mplayer/local/data/db/MigrationTest.kt`、`DaoTest.kt` 增补

**Interfaces:**
- Consumes: 已导出的 `app/schemas/.../1.json`(M1);room-testing 依赖已在
- Produces(Task 4/5/7 依赖):
  - `TrackDao`:
    - `fun byGroup(group: GroupBy): Flow<List<TrackEntity>>`;`enum class GroupBy { ARTIST, ALBUM, FOLDER }` — 排序:`artist`→`album,title`;`album`→`artist,title`;`folder`→`folderPath,title`;NULL 艺术家/专辑归组 `"(unknown)"`
    - `suspend fun search(q: String): List<TrackEntity>` — `title LIKE %q% OR artist LIKE %q% OR album LIKE %q%`(大小写不敏感,SQLite LIKE 对 ASCII 即可)
    - `suspend fun tracksByFolder(path: String): List<TrackEntity>`(按 title 排序)
  - `PlaylistDao + create(name, nowMs): Long`、`rename(id, name)`、`entriesWithTracks(playlistId): Flow<List<PlaylistEntryWithTrack>>`;`data class PlaylistEntryWithTrack(val entry: PlaylistEntryEntity, val track: TrackEntity)`(@Embedded/@Relation)
- 迁移 `MIGRATION_1_2` 两件事:
  1. `ALTER TABLE tracks ADD COLUMN dataPath TEXT`
  2. 重建 `playlist_entries` 带外键 `FOREIGN KEY(playlistId) REFERENCES playlists(id) ON DELETE CASCADE`(v1 无外键;create→insert-select→drop→rename 四步,断言既有 entries 数据保留)

- [ ] **Step 1: 写失败测试** — ①MigrationTest:helper 以 schema 1 建库、插入一行、runMigrations(2) 后断言行数/既有列值不变、dataPath 为 NULL(Review Focus #3);②DaoTest 增补:byGroup(FOLDER) 把 `/Music` 与 `/Music/`(scanner 归一后)同组、NULL artist 落 `(unknown)` 组;search 命中 title/artist;③ReconcilerTest 增补:dataPath 变化触发 upsert。
- [ ] **Step 2: 运行确认失败** — Run: `.\gradlew.bat testDebugUnitTest --tests "*MigrationTest*" --tests "*DaoTest*" --tests "*LibraryReconcilerTest*" --console=plain` Expected: FAIL
- [ ] **Step 3: 实现** — 实体加列 + 迁移 + scanner 的 projection 已含 DATA 列,直接取值;`/Music/` 与 `/Music` 归一规则:scanner 侧 `folderPath?.trimEnd('/')`,空则 null
- [ ] **Step 4: 运行确认通过** — Expected: PASS
- [ ] **Step 5: 验证 schema 2.json 导出 + 全量回归** — Run: `.\gradlew.bat testDebugUnitTest --console=plain`;确认 `app/schemas/.../2.json` 存在并入 git
- [ ] **Step 6: Commit** — `feat: room v2 datapath with migration and group queries`

### Task 4: 三视图(歌手/专辑/文件夹)+ 全局搜索

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/library/LibrarySectionsScreen.kt`(分组列表 + 组内曲目二级页复用)
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt`(顶栏加 `⌕` 搜索入口;Tab「乐库/文件夹」启用,文件夹入口 = 新 Tab 结构)、`ui/library/LibraryViewModel.kt`(分组/搜索状态)
- Test: `app/src/test/java/com/mplayer/local/ui/library/LibraryGroupingTest.kt`

**Interfaces:**
- Consumes: Task 3 `TrackDao.byGroup/search`、Task 1 Navigator
- Produces: `LibraryViewModel` 增:`val mode: StateFlow<Mode>`;`sealed interface Mode { data class Flat; data class Grouped(GroupBy); data class Search(q) }`;`fun setMode(m: Mode)`;`fun search(q: String)`(空串回 Flat)。UI 行为:顶 Tab「乐库 / 歌手 / 专辑 / 文件夹」(M1 的占位 Tab 全部启用;「在线/列表」Tab 留 M2 内「列表」= Task 5);搜索页顶部输入框(等宽、下划线式),实时 search

- [ ] **Step 1: 写失败测试** — Mode 切换后 `state` 先 Loading 后 Ready;search("") 回 Flat;`(unknown)` 组显示在分组列表首行(排序:`(unknown)` 固定最后,其余按组名升序,断言用组名列表)。
- [ ] **Step 2: 运行确认失败** — Run: `.\gradlew.bat testDebugUnitTest --tests "*LibraryGroupingTest*" --console=plain` Expected: FAIL
- [ ] **Step 3: 实现 VM 与 UI** — 分组列表行:`<组名>  <曲目数>`;组内曲目复用 TrackRow;文件夹视图两级 = 目录列表 → 曲目列表(目录树用单层逐级下钻,不一次性渲染整棵树)
- [ ] **Step 4: 运行确认通过** — Expected: PASS
- [ ] **Step 5: 全量回归 + Commit** — `feat: library group views and global search`

### Task 5: 播放列表管理

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsScreen.kt`、`PlaylistDetailScreen.kt`
- Modify: `ui/nav/Route.kt`(增 `data class PlaylistDetail(val id: Long)`)、`ui/library/LibraryScreen.kt`(「列表」Tab 启用)
- Test: `app/src/test/java/com/mplayer/local/data/db/PlaylistDaoTest.kt`

**Interfaces:**
- Consumes: Task 3 `PlaylistDao.create/rename/entriesWithTracks`、既有 `PlaylistEntryDao.insertAll/delete`;Task 1 Navigator
- Produces: `PlaylistsViewModel(tracksProvider: suspend () -> List<TrackEntity>, dao: PlaylistDao, entryDao: PlaylistEntryDao)`:`fun createWithAllTracks(name: String)`(新建歌单并把**当前曲库全部曲目**按序加入——对应「整表加入」的简化入口;亦可空建后手动增,UI 两个按钮 `[+空列表]` `[全部加入]`);`fun rename(id, name)`、`fun delete(id)`、`fun addTrack(playlistId, trackId)`、`fun removeEntry(playlistId, trackId)`、`fun enqueue(playlistId)`(整表加入队列,经 Task 9 的 PlaybackController.enqueueAll——若 Task 9 未完成,先以 `onPlayTrack` 等价签名注入)

- [ ] **Step 1: 写失败测试(DAO 层为主)** — ①MigrationTest(Task 3)已覆盖 entries 重建保留;本任务补:delete playlist 后 entries 级联消失(CASCADE 生效);create→entriesWithTracks 返回按 position 排序;rename 生效;removeEntry 后剩余 position 保持原值(允许空洞)。
- [ ] **Step 2: 运行确认失败** — Run: `.\gradlew.bat testDebugUnitTest --tests "*PlaylistDaoTest*" --console=plain` Expected: FAIL
- [ ] **Step 3: 实现** — DAO/外键/VM/UI;UI 长按曲目弹 `[加入列表]` 选择器(单选歌单 + 新建)
- [ ] **Step 4: 运行确认通过** — Expected: PASS
- [ ] **Step 5: 全量回归 + Commit** — `feat: playlist management with cascade delete`

### Task 6: 播放页(元数据/进度/控制)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/nowplaying/NowPlayingScreen.kt`
- Modify: `playback/PlaybackController.kt`(加 `fun refreshPosition()`、队列操作 `fun moveItem(from: Int, to: Int)`、`fun removeAt(index: Int)`、`fun clear()`、`fun enqueueAll(tracks: List<TrackEntity>)`)、`ui/nav/Route.kt`(QueueEditor 由 Task 9 消费)、MainActivity(NowPlaying 接线 controller)
- Test: `app/src/test/java/com/mplayer/local/playback/PlaybackTimeTest.kt`

**Interfaces:**
- Consumes: M1 `PlaybackUiState/PlaybackController`、Task 1 Navigator
- Produces:
  - `PlaybackController.refreshPosition()` — 主线程读 `currentPosition` 写入 state(播放页轮询用)
  - `PlaybackController.enqueueAll(tracks)` — append 到现有队列尾部,不打断当前播放;空列表 no-op
  - 队列操作映射 Media3:`moveMediaItem(from, to)`/`removeMediaItem(index)`/`clearMediaItems()`
- UI(§6 草图②,**无频谱**):`←` 返回;标题区(大字号标题 + 艺术家/专辑);进度条 = 线条 seek(`Slider` 定制轨道 1px、方角 thumb)或自绘;`⏮ ⏸/▶ ⏭` 纯文字字形按钮;时间 `01:24/04:11`(复用 `formatTime`)
- 轮询:`LaunchedEffect(isPlaying){ while(isPlaying){ delay(500); controller.refreshPosition() } }`

- [ ] **Step 1: 写失败测试** — `formatTime(3_723_000)` = `01:02:03`(新增时级);`PlaybackTimeTest` 断言 progress 比例计算 `positionMs/(durationMs||1)` 闭区间 [0,1],duration=0 时不抛。
- [ ] **Step 2: 运行确认失败** — Expected: FAIL(formatTime 无时级分支)
- [ ] **Step 3: 实现** — formatTime 扩展 + NowPlayingScreen + Controller 新方法
- [ ] **Step 4: 运行确认通过 + 全量回归** — Expected: PASS
- [ ] **Step 5: Commit** — `feat: now playing screen with queue ops`

### Task 7: 歌词来源管道(.lrc 同目录 + 内嵌元数据帧)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/lyrics/LyricsResolver.kt`、`app/src/main/java/com/mplayer/local/lyrics/EmbeddedLyricsReader.kt`
- Modify: `playback/PlaybackController.kt`(listener `onMetadata` 提取内嵌歌词 → `val embeddedLyrics: StateFlow<String?>`)
- Test: `app/src/test/java/com/mplayer/local/lyrics/LyricsResolverTest.kt`

**Interfaces:**
- Consumes: Task 2 `LrcParser`、Task 3 `dataPath`
- Produces:
  - `sealed interface Lyrics { data class Synced(val lines: List<LrcLine>); data class Plain(val text: String) }`
  - `class LyricsResolver(lrcBytes: suspend (dataPath: String) -> ByteArray?)`:
    - `suspend fun resolve(track: TrackEntity, embedded: String?): Lyrics?` — 优先级:**内嵌歌词 > 同目录 .lrc**(spec F3 顺序);内嵌若含 `[mm:ss` 时间轴解析为 Synced,否则 Plain;`.lrc` 读不到返回 null;两路都失败 → null(UI 显 `NO LYRICS`)
  - `object EmbeddedLyricsReader`:`fun extract(metadata: androidx.media3.common.Metadata?): String?` — 命中 ID3 `UsltFrame`(`androidx.media3.extractor.metadata.id3`)或 VorbisComment 键 `LYRICS` 返回文本,否则 null
- 播放页侧(渲染归 Task 8):VM 合并 `controller.embeddedLyrics` 变化触发 re-resolve

- [ ] **Step 1: 写失败测试** — ①embedded 优先于 lrc 文件;②embedded 无时间轴 → Plain;③embedded null 且 lrcBytes 有 GBK 字节 → Synced(与 Task 2 衔接);④两者皆无 → null;⑤metadata 提取:构造 `UsltFrame(…)`/`VorbisCommentFrame("LYRICS", …)` 断言 extract 命中与不命中。
- [ ] **Step 2: 运行确认失败** — Run: `.\gradlew.bat testDebugUnitTest --tests "*LyricsResolverTest*" --console=plain` Expected: FAIL
- [ ] **Step 3: 实现** — `lrcBytes` 生产端注入:MainActivity 组装时传 `{ dataPath -> withContext(IO){ File(dataPath).resolveSibling("${标题去掉扩展名}.lrc").takeIf{it.exists()}?.readBytes() } }`;`.lrc` 命名匹配 `同名.lrc` 与 `同标题.lrc` 两种
- [ ] **Step 4: 运行确认通过 + 全量回归** — Expected: PASS
- [ ] **Step 5: Commit** — `feat: lyrics resolution pipeline`

### Task 8: 播放页歌词渲染(逐行高亮 + 自动滚动)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/nowplaying/LyricsPane.kt`
- Modify: `ui/nowplaying/NowPlayingScreen.kt`(歌词区接入)
- Test: `app/src/test/java/com/mplayer/local/ui/nowplaying/ActiveLineTest.kt`

**Interfaces:**
- Consumes: Task 7 `Lyrics`、Task 6 进度轮询
- Produces: `fun activeLineIndex(lines: List<LrcLine>, positionMs: Long): Int` — 最后一条 `timeMs <= positionMs` 的下标;全部晚于当前 → -1(未开始);空列表 → -1
- UI:LazyColumn 渲染歌词行;当前行 `c.ink` 加粗,其余 `c.inkDim`;行变化时 `animateScrollToItem`(当前行居中偏好);`lines.isEmpty()` → 居中 `NO LYRICS`

- [ ] **Step 1: 写失败测试(Review Focus #4)** — lines=`[(1000,A),(5000,B),(9000,C)]`:pos=0→-1;pos=1000→0;pos=8999→1;pos=9000→2;pos=99999→2;seek 回退 pos=2000→0。
- [ ] **Step 2: 运行确认失败** — Expected: FAIL
- [ ] **Step 3: 实现 activeLineIndex(二分)+ LyricsPane**
- [ ] **Step 4: 运行确认通过 + 全量回归** — Expected: PASS
- [ ] **Step 5: Commit** — `feat: synced lyrics rendering`

### Task 9: 队列编辑页(查看/删除/清空/拖动排序)

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/queue/QueueScreen.kt`
- Modify: `ui/nowplaying/NowPlayingScreen.kt`(右上 `≡` 入口)、`ui/nav/Route.kt`
- Test: `app/src/test/java/com/mplayer/local/ui/queue/QueueOpTest.kt`

**Interfaces:**
- Consumes: Task 6 Controller 队列操作、`PlaybackController.state.queueSize`(M1 已有)
- Produces: `QueueViewModel(controller)` — `val items: StateFlow<List<QueueItemUi>>`;`data class QueueItemUi(val index: Int, val title: String, val artist: String?, val isCurrent: Boolean)`;`fun move(from, to)`、`fun removeAt(index)`、`fun clear()` 直通 controller;`fun jumpTo(index)`(`seekTo(index, 0)` 切曲)
- Timeline 订阅:`MediaController` 不直接给列表流——controller 内部 `Player.Listener.onTimelineChanged + onMediaItemTransition` 时重建 `List<QueueItemUi>`(`currentTimeline` 遍历 `getWindow`,title/artist 取 `getMediaMetadata`)

- [ ] **Step 1: 写失败测试** — 用 fake timeline 数据验证 QueueItemUi 构建(isCurrent 标记、title 缺省 `—`);move/remove 的参数直通与越界钳制(from/to 越界 no-op 不抛)。
- [ ] **Step 2: 运行确认失败** — Expected: FAIL
- [ ] **Step 3: 实现** — UI:列表行 `<当前>` 标记 `[正在播放]` 前缀(spec §6 装饰);顶部 `[清空队列]` 带确认(二次点击生效);拖动排序用 `Modifier.draggable` + 交换动画(或长按上下移按钮,二选一,实现者裁量但必须可触达);`EMPTY QUEUE` 空态
- [ ] **Step 4: 运行确认通过 + 全量回归** — Expected: PASS
- [ ] **Step 5: Commit** — `feat: queue editor screen`

### Task 10: M2 手测验收与收尾

**Files:**
- Create: `docs/superpowers/plans/m2-acceptance.md`
- Modify: `README.md`(验收记录链接)

**Interfaces:**
- Consumes: 模拟器(Android 8.0,已装)+ 可选小米真机;M1 遗留 ⏳ 项一并执行

- [ ] **Step 1: 手测清单写入 m2-acceptance.md(双态:自动化✅/手测⏳→执行后✅)** — ①三视图分组正确(含 unknown 组/单层文件夹下钻);②搜索命中三类字段;③播放列表增删改名/加入队列;④播放页 seek 与进度联动;⑤歌词:GBK .lrc 正常、内嵌优先、`NO LYRICS` 占位、seek 高亮跟随;⑥队列:删除/清空/拖动后断点恢复仍正确(复用 M1 `am kill` 流程);⑦深浅色全屏走查无彩色。
- [ ] **Step 2: 执行手测** — 模拟器逐项执行,真机可选项记录结果
- [ ] **Step 3: Commit** — `chore: m2 acceptance checklist`
- [ ] **Step 4: 全分支终审** — 终审报告 Critical/Important 修复后向用户汇报,合并 master 需用户明确同意
