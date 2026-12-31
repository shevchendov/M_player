# 乐库歌单筛选 + 歌单 Tab 改版 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 乐库 Tab 按歌单筛选曲目（键 + 弹层范式）；「列表」Tab 改名「歌单」并在行内显示歌曲数。

**Architecture:** 筛选状态入 `LibraryUiNav`（VM 持久，R3）；过滤在 UI 层（`tracks ∩ 歌单曲目集` Flow），Mode 状态机零改动；筛选弹层为乐库 Tab 内部托管（不上抛 MainActivity，与批量不同——筛选无跨 Screen 消费者）；歌曲数走新 DAO 查询（LEFT JOIN GROUP BY 单流，防 N+1）。

**Tech Stack:** Kotlin + Jetpack Compose、Room Flow、Robolectric 内存库单测。

**Spec:** `docs/superpowers/specs/2026-12-07-library-playlist-filter-design.md`（评审修订版 v2，R1-R12 规则表 + 验收 17 条；执行者两份都读）

## Global Constraints

- 配色铁律：仅黑白灰、直角、paper 底 + ink 边框；**禁** Material 圆角/彩色。
- 文字按钮走 `TapText`（命名参数调用），字号走 `MplayerType`；弹层容器对齐 `AddToPlaylistSheet` 先例（`ModalBottomSheet(shape = RectangleShape, containerColor = paper, dragHandle = null)` + `Column.border(1.dp, ink)` + `fillMaxHeight(0.9f)`）。
- LibrarySongList 头行**固定于 LazyColumn 之外**（技术评审 I4 铁律，禁止作 item[0]）。
- BackHandler 注册顺序契约：MainActivity:74 注释钉死，勿动。
- 验证方式：DAO/VM 逻辑用 `PlaylistDaoTest`（Robolectric 内存库）测；UI 验证 = `.\gradlew.bat :app:compileDebugKotlin` 编译绿 + 全量单测绿 + 真机验收（PowerShell；中文乱码是显示问题，以 BUILD SUCCESSFUL 为准）。
- 每 Task 结束：commit 前列文件清单等用户确认；commit 后自审 diff。
- 注释风格：中文 KDoc，记录决策依据与评审编号（R1-R12 / C1 / C2 / D1-D5）。

## Review Focus

（spec 隐含但单测覆盖不到、最易咬人的五类；按可能性排序）

1. **resetKey 语义扩展的回归**（Task 4 把 `LaunchedEffect(resetKey)` 从「非 null 才退」改为「变化即退」——搜索页首组合时选区必然为空故 no-op 等价，但需真机回归搜索词变更/筛选变更两路）→ 钉验收 5/11。
2. **筛选流首帧闪烁**（`trackIdsIn` collectAsState `initialValue = emptySet()`，Room 首发射若跨帧会闪「歌单为空」一瞬）→ 钉验收 3（观察；若闪，改 initialValue=null + 过滤条件 `ids == null → 不过滤` 兜底）。
3. **D5 竞态**（歌单删除 Flow 与筛选清除 LaunchedEffect 的时序——判定须在 playlists 流更新后）→ 钉验收 7。
4. **头行槽位长名溢出**（筛选键 `[长歌单名 ×]` 无收缩约束会推挤右侧 [选择] 溢出屏）→ 键体 `Modifier.weight(1f, fill = false)` + `maxLines=1 + Ellipsis`（R12），钉验收（长歌单名目测）。
5. **R1 播放队列语义**（onPlayTrack 传的必须是过滤后列表——Flat 调用点传 `displayTracks`，不传原始 tracks）→ 钉验收 4。

---

### Task 1: DAO 计数/曲目集查询 + VM 暴露 + 单测

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/data/db/Daos.kt`（PlaylistDao + PlaylistEntryDao + 新数据类）
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsViewModel.kt`（两流暴露）
- Test: `app/src/test/java/com/mplayer/local/data/db/PlaylistDaoTest.kt`（「PlaylistsViewModel」区段前追加）

**Interfaces:**
- Consumes: 既有 `PlaylistDao.all()`、`PlaylistEntryDao.delete()`（Daos.kt:102,129）。
- Produces（Task 2/3/4 依赖，签名逐字）:
  - `data class PlaylistWithCount(@Embedded val playlist: PlaylistEntity, val trackCount: Int)`（Daos.kt，PlaylistEntryWithTrack 旁同款风格）
  - `PlaylistDao.allWithCount(): Flow<List<PlaylistWithCount>>`（createdAt 序，空歌单 trackCount=0）
  - `PlaylistEntryDao.trackIdsIn(playlistId: Long): Flow<List<Long>>`（position 序）
  - `PlaylistsViewModel.playlistsWithCount: Flow<List<PlaylistWithCount>>`
  - `PlaylistsViewModel.trackIdsIn(playlistId: Long): Flow<Set<Long>>`（map 成 Set）

- [ ] **Step 1: 写失败测试**（PlaylistDaoTest，「---- PlaylistsViewModel」注释行之前插入）

```kotlin
@Test
fun all_with_count_reports_zero_for_empty_and_counts_entries_in_createdAt_order() = runTest {
    val tracks = insertTracks(2)
    val emptyId = db.playlistDao().insert(PlaylistEntity(name = "empty", createdAt = 1L))
    val fullId = db.playlistDao().insert(PlaylistEntity(name = "full", createdAt = 2L))
    db.playlistEntryDao().insertAll(
        listOf(PlaylistEntryEntity(fullId, tracks[0].id, 0), PlaylistEntryEntity(fullId, tracks[1].id, 1)),
    )
    val rows = db.playlistDao().allWithCount().first()
    assertEquals(listOf("empty", "full"), rows.map { it.playlist.name }) // createdAt 序
    assertEquals(listOf(0, 2), rows.map { it.trackCount })               // LEFT JOIN 空歌单 0 首(R7)
}

@Test
fun track_ids_in_streams_entry_ids_and_tracks_deletes() = runTest {
    val tracks = insertTracks(3)
    val pid = playlistWithEntries(tracks.map { it.id })
    assertEquals(tracks.map { it.id }, db.playlistEntryDao().trackIdsIn(pid).first())
    db.playlistEntryDao().delete(pid, tracks[1].id)
    assertEquals(listOf(tracks[0].id, tracks[2].id), db.playlistEntryDao().trackIdsIn(pid).first())
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.data.db.PlaylistDaoTest"`
Expected: FAIL（`allWithCount`/`trackIdsIn` Unresolved，编译错误即 RED）

- [ ] **Step 3: 实现**（Daos.kt + PlaylistsViewModel.kt）

Daos.kt——`PlaylistEntryWithTrack` 之后加数据类；PlaylistDao 内加查询；PlaylistEntryDao 内加查询：

```kotlin
/** 歌单行带条目计数(歌单 Tab R7;LEFT JOIN 保空歌单 0 首)。 */
data class PlaylistWithCount(
    @Embedded val playlist: PlaylistEntity,
    val trackCount: Int,
)

// PlaylistDao 内:
@Query(
    "SELECT playlists.*, COUNT(playlist_entries.trackId) AS trackCount " +
        "FROM playlists LEFT JOIN playlist_entries ON playlists.id = playlist_entries.playlistId " +
        "GROUP BY playlists.id ORDER BY playlists.createdAt",
)
fun allWithCount(): Flow<List<PlaylistWithCount>>

// PlaylistEntryDao 内:
@Query("SELECT trackId FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position")
fun trackIdsIn(playlistId: Long): Flow<List<Long>>
```

PlaylistsViewModel.kt——`val playlists` 旁追加（import `kotlinx.coroutines.flow.map`、`com.mplayer.local.data.db.PlaylistWithCount`）：

```kotlin
/** 歌单行带条目数(歌单 Tab R7);既有 [playlists] 流不动(AddToPlaylistSheet/MainActivity 零影响)。 */
val playlistsWithCount: Flow<List<PlaylistWithCount>> = dao.allWithCount()

/** 歌单内曲目 id 集(乐库筛选 R2/技术要点);Room flow 自动跟随条目增删。 */
fun trackIdsIn(playlistId: Long): Flow<Set<Long>> = entryDao.trackIdsIn(playlistId).map { it.toSet() }
```

- [ ] **Step 4: 跑测试确认通过**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.data.db.PlaylistDaoTest"`
Expected: PASS

- [ ] **Step 5: 全量单测 + Commit**

Run: `.\gradlew.bat :app:testDebugUnitTest`（Expected: 全绿）
Commit（列清单等确认）：`feat: 歌单计数/曲目集DAO查询+VM暴露(LEFT JOIN空歌单0首)`

### Task 2: PlaylistPickerSheet 筛选弹层组件

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistPickerSheet.kt`

**Interfaces:**
- Consumes: Task 1 `PlaylistWithCount`；`AddToPlaylistSheet` 容器范式（Global Constraints）。
- Produces（Task 4 依赖，签名逐字）:
  - `@Composable fun PlaylistPickerSheet(playlists: List<PlaylistWithCount>, selectedId: Long?, onPick: (PlaylistWithCount) -> Unit, onDismiss: () -> Unit)`

- [ ] **Step 1: 实现组件**

结构对齐 AddToPlaylistSheet：ModalBottomSheet(RectangleShape/paper/null handle) + Column(border ink, fillMaxHeight(0.9f)) + 标题「选择歌单」+ LazyColumn 歌单行。

```kotlin
/**
 * 歌单筛选选择弹层(乐库歌单筛选 2026-12-07):纯选择语义,无新建行——与 AddToPlaylistSheet
 * 「添加」语义分离(设计技术要点);容器范式同款(RectangleShape/paper/ink 边框,配色铁律)。
 * - 行 = [●](当前筛选歌单标记,评审 I2) + 歌单名 + 右侧灰 N 首(Task 1 allWithCount,R7);
 * - [selectedId] 以 id 比对(R4:状态存 id 不存名);
 * - 按「每次出现即新建」假设编写(remember 无 key),勿改常驻组合+参数显隐(终审 Minor 3 同款约束)。
 */
```

行布局：`Row(padding 16dp/vertical 14dp, clickable(onClick = { onPick(pl) }))` 内 `Text("● ", ink, 若选中;否则不渲染)` + `Text(name, trackTitle, ink, maxLines=1, weight(1f))` + `Text("${pl.trackCount} 首", sectionTab, inkDim)`。空态防御行「暂无歌单」（R5 下理论不可达）。

- [ ] **Step 2: 编译验证**

Run: `.\gradlew.bat :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL（暂无调用点）

- [ ] **Step 3: Commit**（列清单等确认）：`feat: 歌单筛选选择弹层(纯选择语义,当前项●标记)`

### Task 3: 歌单 Tab 改版（改名 + 行内歌曲数）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsScreen.kt`

**Interfaces:**
- Consumes: Task 1 `playlistsWithCount`/`PlaylistWithCount`。
- Produces: 无下游（Tab 终点）。

- [ ] **Step 1: 改版**

1. `val playlists by model.playlists...` → `val playlists by model.playlistsWithCount.collectAsStateWithLifecycle(initialValue = emptyList())`；
2. `items(playlists, key = { it.id })` → `key = { it.playlist.id }`；`PlaylistRow(playlist = pl.playlist, trackCount = pl.trackCount, ...)`（confirmDelete/editing 判定同步改 `pl.playlist.id`）；
3. `PlaylistRow` 加参 `trackCount: Int`，名称 Text 之后、[改名] 之前插 `Text(text = " ${trackCount} 首", style = MplayerType.sectionTab, color = c.inkDim)`（R7 灰色小字）；
4. `[+空列表]` → `[+空歌单]`（S4）；KDoc「播放列表页(设计草图「列表」Tab...)」→「歌单页(原「列表」Tab,2026-12-07 改名)」。

- [ ] **Step 2: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 3: Commit**（列清单等确认）：`feat: 歌单Tab改版(Tab改名+行内N首+空歌单文案)`

### Task 4: 乐库筛选接线（LibraryViewModel + LibraryScreen）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryViewModel.kt`
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt`

**Interfaces:**
- Consumes: Task 1 `trackIdsIn`/`playlistsWithCount`、Task 2 `PlaylistPickerSheet`、既有 `resetKey` 机制（LibrarySongList L452 附近 `LaunchedEffect(resetKey)`）。
- Produces: 无下游（Tab 终点）；MainActivity 零改动（筛选不上抛）。

- [ ] **Step 1: LibraryViewModel 筛选状态**

`LibraryUiNav` 加字段（copy() 天然保留 → R3 切 Tab/进出搜索/旋转不丢）：

```kotlin
val filterPlaylistId: Long? = null, // 乐库歌单筛选(2026-12-07,R3:浏览态随 VM 存活,与选区相反)
```

导航方法区（closeGroup 之后）追加：

```kotlin
fun filterByPlaylist(id: Long) {
    _nav.value = _nav.value.copy(filterPlaylistId = id)
}

fun clearPlaylistFilter() {
    _nav.value = _nav.value.copy(filterPlaylistId = null)
}
```

- [ ] **Step 2: TABS 改名**（LibraryScreen.kt:116）

`LibraryTab("列表", null, true)` → `LibraryTab("歌单", null, true)`；TAB_PLAYLISTS 常量注释「渲染 PlaylistsPane」同步「歌单 Tab」。

- [ ] **Step 3: LibrarySongList 头行槽位 + resetKey 语义扩展**

签名追加（`onBatchAddToPlaylist` 之后）：

```kotlin
// 头行左侧槽位(乐库筛选 2026-12-07):乐库 Flat 传筛选键,搜索态传指示键(C1),分组二级不传(R8)
headerLeft: (@Composable RowScope.() -> Unit)? = null,
```

头行条件与内容改（L540-563）：

```kotlin
if (onBatchAddToPlaylist != null || headerLeft != null) {
    Row(...) {
        headerLeft?.invoke() // 左侧槽位(内容自带 weight(1f,fill=false) 收缩约束,R12)
        Spacer(Modifier.weight(1f))
        if (onBatchAddToPlaylist != null) { /* 原 [选择]/[全选] TapText 原样 */ }
    }
}
```

resetKey 语义扩展（**Review Focus 1**）：`LaunchedEffect(resetKey) { if (resetKey != null) exitSelection() }` → `LaunchedEffect(resetKey) { exitSelection() }`（变化即退选区）。注释注明：搜索页首组合时选区必然为空（组合即销毁重建），无条件退 no-op 等价；乐库 Flat 借此实现「筛选变更（清除/换歌单）连带退选区」（R9）。

- [ ] **Step 4: 乐库 Flat 筛选接线**（LibraryScreen 主 composable）

imports 追加：`com.mplayer.local.ui.playlist.PlaylistPickerSheet`、`com.mplayer.local.data.db.PlaylistWithCount`、`androidx.compose.foundation.layout.RowScope`（如缺）。

主 composable 体内（`playback` state 附近）追加：

```kotlin
val playlists2 by playlistsModel.playlistsWithCount.collectAsStateWithLifecycle(initialValue = emptyList())
// D5:筛选中的歌单被删 → 自动清除(R4;判定在 playlists 流更新后)
LaunchedEffect(playlists2, nav.filterPlaylistId) {
    val fid = nav.filterPlaylistId
    if (fid != null && playlists2.none { it.playlist.id == fid }) model.clearPlaylistFilter()
}
var showFilterSheet by remember { mutableStateOf(false) } // 弹层瞬态,旋转关层对齐单曲先例(M2 备注)
```

Flat 分支（L350-368 `else ->`）重写：

```kotlin
else -> {
    // R2:筛选与乐库流在显示层取交集;R1:播放入队传过滤后 displayTracks(Review Focus 5)
    val filterId = nav.filterPlaylistId
    // if/else 两分支结构稳定(禁 filterId?.let{} 内条件调用 collectAsState——组合规则脆弱写法)
    val filterIds = if (filterId != null) {
        playlistsModel.trackIdsIn(filterId).collectAsStateWithLifecycle(initialValue = emptySet()).value
    } else {
        emptySet()
    }
    val displayTracks = if (filterId != null) tracks.filter { it.id in filterIds } else tracks
    if (displayTracks.isEmpty()) {
        // R6:空态按筛选态分流文案
        PaneMessage(if (filterId != null) "歌单为空" else "暂无曲目")
    } else {
        LibrarySongList(
            tracks = displayTracks,
            onPlayTrack = onPlayTrack,
            onSongFileDeleted = model::onSongFileDeleted,
            playback = playback,
            locatePlaying = true,
            onAddToPlaylist = onAddToPlaylist,
            miniBarVisible = miniBarVisible,
            batchWriting = batchWriting,
            onBatchAddToPlaylist = onBatchAddToPlaylist,
            resetKey = filterId, // R9:筛选变更(清除/换歌单)连带退选区;null 首跑 no-op 语义已废弃(Step 3)
            headerLeft = {
                // R8:乐库 Tab 恒显(无歌单隐藏 R5);选区态隐藏由组件内聚(见下实现注),此处不感知 selectMode
                if (playlists2.isNotEmpty()) { FilterKey(...) }
            },
        )
    }
}
```

> 实现注（R11 落地形态）：`selectMode` 是 LibrarySongList 内部状态，筛选键的选区态隐藏**内聚在组件头行**——头行渲染处写 `if (!selectMode) { headerLeft?.invoke() }`，调用方零感知（与「详情页选区隐藏 [加入队列]」S1 先例同款思路）。Step 4/5 槽位内容因此无需感知 selectMode。头行最终形态（Step 3 的 if 内容）：
>
> ```kotlin
> if (!selectMode) {
>     headerLeft?.invoke()
> }
> Spacer(Modifier.weight(1f))
> if (onBatchAddToPlaylist != null) { /* 原 [选择]/[全选] TapText 原样 */ }
> ```
>
> 筛选键内容（槽位实现，未筛选态）：

```kotlin
TapText(
    text = "[按歌单筛选]",
    style = MplayerType.sectionTab,
    color = c.ink,
    onClick = { showFilterSheet = true },
)
```

筛选态（filterId != null）槽位换为（R12 ellipsis + R4 名字实时取）：

```kotlin
Row(verticalAlignment = CenterVertically, modifier = Modifier.weight(1f, fill = false)) {
    TapText(
        text = "[${playlists2.firstOrNull { it.playlist.id == filterId }?.playlist.name ?: ""}]",
        style = MplayerType.sectionTab, color = c.ink,
        maxLines = 1, overflow = TextOverflow.Ellipsis, // R12
        onClick = { showFilterSheet = true }, // 重开弹层换歌单
    )
    TapText(text = "[×]", style = MplayerType.sectionTab, color = c.inkDim, onClick = { model.clearPlaylistFilter() })
}
```

弹层渲染（主 composable 尾部，SelectionBar 同层）：

```kotlin
if (showFilterSheet) {
    PlaylistPickerSheet(
        playlists = playlists2,
        selectedId = nav.filterPlaylistId,
        onPick = { pl ->
            model.filterByPlaylist(pl.playlist.id)
            showFilterSheet = false
        },
        onDismiss = { showFilterSheet = false },
    )
}
```

- [ ] **Step 5: 搜索态指示**（C1）

`SearchPane` 签名追加 `filterHeader: (@Composable RowScope.() -> Unit)? = null`；其内部 `LibrarySongList(...)` 调用透传 `headerLeft = filterHeader`。LibraryScreen 的 SearchPane 调用（L239-253）追加：

```kotlin
filterHeader = nav.filterPlaylistId?.let { fid ->
    {   // C1:搜索态筛选已挂 → 头行指示键(可清除/重开弹层),防隐形过滤陷阱
        // 复用 Step 4 筛选态键的同一 Row 实现(建议提私有 @Composable FilterActiveKey(filterId) 复用)
    }
},
```

分组二级（GroupTrackListPane 调用与签名）**不加** headerLeft（R8）。

- [ ] **Step 6: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 7: 自审 diff + Commit**（列清单等确认）：`feat: 乐库按歌单筛选(筛选键+弹层+搜索态指示+R9选区联动)`

### Task 5: 装机 + 真机验收（17 条，spec 权威）

**Files:** 无代码改动；验证任务。

- [ ] **Step 1: 构建 + 安装 + 启动**（adb 在 `D:\workplace\Software\scrcpy-win64-v5.0.1\scrcpy-win64-v5.0.1\adb.exe`，序列 `adb-aa1486b-bSgkbH._adb-tls-connect._tcp`）

```
.\gradlew.bat :app:assembleDebug
adb -s <序列> install -r app\build\outputs\apk\debug\app-debug.apk
adb -s <序列> shell "am force-stop com.mplayer.local; monkey -p com.mplayer.local -c android.intent.category.LAUNCHER 1"
```

- [ ] **Step 2: 用户逐条真机验收**（spec 17 条为准，摘要）:

1. 无歌单无筛选键；建歌单后键现（R5）
2. 弹层列歌单（名 + N 首，空 0 首）；点选即筛+关层
3. 筛选列表只显该歌单曲目、序号为筛选内序号；**观察首帧闪烁**（Review Focus 2）
4. 筛选态点歌 → 队列 = 筛选列表，下一首不出歌单（R1）
5. 筛选态搜索 → 结果 = 搜索 ∩ 歌单（R2）
6. 筛选态切 Tab/进出播放页/旋转 → 筛选保留（R3）
7. 删筛选中的歌单 → 自动清筛选（R4/D5）
8. 改名筛选中的歌单 → 键文案跟新名（R4）
9. 筛空歌单 → 「歌单为空」（R6）
10. × 清除回全库；再点键可换歌单
11. 筛选态进选区：n/m 分母 = 筛选列表（R9）；筛选变更/清除连带退选区
12. 筛选态长按滑出/删文件/+歌单正常（D1 乐库行能力）
13. 歌单 Tab：名「歌单」、行 N 首、空歌单 0 首、加删歌数即变（R7）
14. `[+空歌单]`；弹层 ● 标记（R12）；全程黑白灰直角
15. 单曲滑出弹层、批量选区、播放页 [+] 回归无影响
16. 搜索态筛选指示键：显示/可清除/清除后恢复全库（C1）
17. 选区态筛选键隐藏、退选区恢复（C2）

- [ ] **Step 3: 全过后 task-done + 评审包 + fresh 终审 → 用户确认合回 music_only**
