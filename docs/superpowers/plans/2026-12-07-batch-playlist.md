# 歌单批量操作（选区模式）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 乐库/搜索/二级页批量加入歌单 + 歌单详情页批量移出/加入其他歌单（范围 B），选区模式交互。

**Architecture:** 选区状态在各列表持有方（`remember`，切 Tab 天然销毁）；批量弹层上抛 MainActivity 统一托管（`BatchAddRequest(trackIds, onFinished)`，与单曲 `addSheetTrack` 并行互斥）；动作完成语义（退选区 / 清勾不退）由调用点各自传入的 `onFinished` 闭包表达。新增 SelectionBar 底部操作栏组件与 TrackRow 选区变体，数据层零新建表（VM 批量方法循环复用既有 DAO）。

**Tech Stack:** Kotlin + Jetpack Compose（Material3 仅 ModalBottomSheet）、Room、Robolectric 内存库单测。

**Spec:** `docs/superpowers/specs/2026-12-07-batch-playlist-design.md`（评审修订版，含产品评审 D1-D6 + 技术评审 C1/C2/I1-I4/M1-M7 全部内化；本计划从 spec 论证，执行者两份都读）

## Global Constraints

- 配色铁律：仅黑白灰、直角、paper 底 + ink 边框；**禁** Material 圆角/彩色/灰色把柄条。
- 勾选框自绘：20dp 方框、1dp ink 边框、选中 ink 实心填充；**禁** Material Checkbox。
- 文字按钮走 `TapText`（命名参数调用），字号走 `MplayerType` 体系。
- I1 铁律：SelectionBar **禁加 `navigationBarsPadding`**（根 Box `safeDrawingPadding()` 已吃掉导航栏 inset，再加=双重内缩）；避让公式 `padding(bottom = if (miniBarVisible) MiniPlayerBarHeight + 8.dp else 0.dp)`（8dp 吃迷你条 `shadow(8.dp)`）。
- 迷你条常量（复用，勿新造）：`MiniPlayerBarHeight = 64.dp`、`BottomListPadding = 80.dp`（`ui/components/MiniPlayerBar.kt:23-26`）。
- BackHandler 注册顺序契约：MainActivity:74 navigator BackHandler **必须保持在 `when(route)` 之前组合**（最先注册=最低优先）；各处选区 BackHandler 依赖「后注册者优先」压过它。在该行补注释钉死。
- 验证方式：无 UI 测试基建 → VM 逻辑用 `PlaylistDaoTest`（Robolectric 内存库）测；UI 验证 = `.\gradlew.bat :app:compileDebugKotlin` 编译绿 + 全量单测绿 + 真机验收（PowerShell；中文乱码是显示问题，以 BUILD SUCCESSFUL 为准）。
- 每 Task 结束：commit 前列文件清单等用户确认；commit 后自审 diff（重读改动、查命名遮蔽/边界/异步）。
- 注释风格：中文 KDoc，记录决策依据与评审编号（先例：LibrarySongList 收起契约、MainActivity 托管区块）。

## Review Focus

（spec 隐含但单测覆盖不到、最易咬人的五类输入；按可能性排序）

1. **addTracks 计数口径**（部分重复场景 toast 说谎）→ Task 1 单测断言 `Pair(2, 1)` 与追加顺序。
2. **幽灵选区**（勾选后曲目被外部删除/重扫 → n/m 失真、悬空写入）→ 无 UI 测试基建，钉真机验收 13。
3. **BackHandler 优先级链**（搜索页 IME → 退选区 → 退搜索页 次序）→ 钉真机验收 9 + Global Constraints 注释契约。
4. **双底栏几何**（选区态末行被操作栏遮挡 / 迷你条避让双重内缩）→ 钉真机验收 11/12，公式已在 Global Constraints 写死。
5. **B 规则 onDone 语义**（加入其他歌单后必须清勾**不退**选区，可续接移出）→ 钉真机验收 8。

---

### Task 0: 设计补丁 + 计划文档入库

**Files:**
- Modify: `docs/superpowers/specs/2026-12-07-batch-playlist-design.md`（1 行：S1 采纳落漏补录——选区模式隐藏详情页 `[加入队列]`）
- Commit: 本计划文件

- [ ] **Step 1: 设计文档动作语义表下补一行**：`- 详情页选区模式隐藏头部 [加入队列]（产品评审 S1，防四元素窄屏挤压）；[选择] 键在 rows 非空时才显示（M4）。`
- [ ] **Step 2: Commit**（列清单等确认）：`docs: 歌单批量操作实施计划(选区模式,7 Task)`

### Task 1: VM 批量方法 + 单测

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsViewModel.kt`（removeEntry 之后追加）
- Test: `app/src/test/java/com/mplayer/local/data/db/PlaylistDaoTest.kt`（「PlaylistsViewModel」区段追加）

**Interfaces:**
- Consumes: `entryDao.entriesFor(playlistId)`、`entryDao.insertAll(list)`、`entryDao.delete(playlistId, trackId)`（既有 DAO）。
- Produces（Task 4/5/6 依赖，签名逐字）:
  - `suspend fun addTracks(playlistId: Long, trackIds: List<Long>): Pair<Int, Int>` — 返回 **(新增数, 已存在数)**
  - `suspend fun removeTracks(playlistId: Long, trackIds: List<Long>)`
  - `fun addTracksAsync(playlistId: Long, trackIds: List<Long>, onDone: (Int, Int) -> Unit = {})`
  - `fun removeTracksAsync(playlistId: Long, trackIds: List<Long>, onDone: () -> Unit = {})`
  - `fun createEmptyAndAddTracksAsync(name: String, trackIds: List<Long>, onDone: (Int, Int) -> Unit = {})`

- [ ] **Step 1: 写失败测试**（PlaylistDaoTest，`vm()` 助手已存在）

```kotlin
@Test
fun add_tracks_reports_counts_and_appends_new_only_in_order() = runTest {
    val tracks = insertTracks(3)
    val pid = playlistWithEntries(listOf(tracks[0].id))
    val (added, existed) = vm().addTracks(pid, listOf(tracks[0].id, tracks[1].id, tracks[2].id))
    assertEquals(2, added)   // t1 t2 新增
    assertEquals(1, existed) // t0 已存在
    val rows = db.playlistEntryDao().entriesFor(pid)
    assertEquals(listOf(tracks[0].id, tracks[1].id, tracks[2].id), rows.map { it.trackId })
    assertEquals(listOf(0, 1, 2), rows.map { it.position }) // 连续追加,不动既有
}

@Test
fun remove_tracks_deletes_only_given() = runTest {
    val tracks = insertTracks(3)
    val pid = playlistWithEntries(tracks.map { it.id })
    vm().removeTracks(pid, listOf(tracks[0].id, tracks[2].id))
    assertEquals(listOf(tracks[1].id), db.playlistEntryDao().entriesFor(pid).map { it.trackId })
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.data.db.PlaylistDaoTest"`
Expected: FAIL（`addTracks`/`removeTracks` 未定义）

- [ ] **Step 3: 实现五个方法**（PlaylistsViewModel，removeEntry 后）

```kotlin
/**
 * 批量追加:单遍查重+连续追加,返回 (新增数, 已存在数)——批量 toast 三分支的数据来源。
 * 口径(评审 D3/技术评审点9):added = trackIds 中不在现有条目的数量,existed = size - added;
 * 追加 position 从 max+1 连续递增(对齐 addTrack);输入不重复(乐库选区是 id 集合,详情页 PK 保证)。
 * insertAll 单调用 Room 原子写;REPLACE 冲突副作用:预过滤后并发漏网会删旧插新移动 position(自用可接受)。
 */
suspend fun addTracks(playlistId: Long, trackIds: List<Long>): Pair<Int, Int> {
    val entries = entryDao.entriesFor(playlistId)
    val existingIds = entries.map { it.trackId }.toSet()
    val newIds = trackIds.filter { it !in existingIds }
    if (newIds.isNotEmpty()) {
        val start = (entries.maxOfOrNull { it.position } ?: -1) + 1
        entryDao.insertAll(newIds.mapIndexed { i, tid -> PlaylistEntryEntity(playlistId, tid, start + i) })
    }
    return newIds.size to (trackIds.size - newIds.size)
}

/** 批量移出条目(曲留乐库);剩余 position 保留空洞(对齐 removeEntry)。 */
suspend fun removeTracks(playlistId: Long, trackIds: List<Long>) {
    trackIds.forEach { entryDao.delete(playlistId, it) }
}

/** UI 用异步包装:批量追加,完成后回调(added, existed)(评审 M3:对齐 addToPlaylistAsync 先例)。 */
fun addTracksAsync(playlistId: Long, trackIds: List<Long>, onDone: (Int, Int) -> Unit = {}) {
    viewModelScope.launch { onDone(addTracks(playlistId, trackIds)) }
}

/** UI 用异步包装:批量移出,完成后回调。 */
fun removeTracksAsync(playlistId: Long, trackIds: List<Long>, onDone: () -> Unit = {}) {
    viewModelScope.launch { removeTracks(playlistId, trackIds); onDone() }
}

/** UI 用异步包装:新建空歌单并批量加入(弹层「+新建并加入」批量版);单协程保「加完才 toast/关层」时序。 */
fun createEmptyAndAddTracksAsync(name: String, trackIds: List<Long>, onDone: (Int, Int) -> Unit = {}) {
    if (name.isBlank()) return
    viewModelScope.launch {
        val id = createEmpty(name.trim())
        onDone(addTracks(id, trackIds))
    }
}
```

- [ ] **Step 4: 跑测试确认通过**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.data.db.PlaylistDaoTest"`
Expected: PASS（全部用例绿）

- [ ] **Step 5: Commit**（列清单等确认）：`feat: 歌单批量VM方法(addTracks计数/removeTracks+异步包装)`

### Task 2: SelectionBar 底部操作栏组件

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/components/SelectionBar.kt`

**Interfaces:**
- Produces（Task 4/5 依赖，签名逐字）:
  - `val SelectionBarHeight = 48.dp`
  - `@Composable fun SelectionBar(countText: String, miniBarVisible: Boolean, onCancel: () -> Unit, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit)`

- [ ] **Step 1: 实现组件**

结构（纯 UI 哑组件，无 VM 依赖）：`Column { HorizontalRule(); Row(高 48dp) { 计数 | Spacer(weight 1f) | actions() | Spacer(12dp) | [取消] } }`。

```kotlin
/**
 * 选区模式底部操作栏(歌单批量 2026-12-07):app 首个持久底栏范式。
 * - 层级规则(评审 D1):叠于迷你条**上方**——I1 铁律:根 Box safeDrawingPadding 已吃导航栏 inset,
 *   **禁加 navigationBarsPadding**;仅避让迷你条本体+shadow(8dp)。
 * - [actions] = 动作槽位(组合槽,加分建议 3):调用方插 TapText 动作键(乐库 [加入歌单]/
 *   详情页 [加入其他歌单] [移出]);写入态文案与禁用也由调用方控制(状态归调用方所有)。
 * - 视觉:paper 底 + 顶缘 1dp ink 分隔线(直角线条风),高 SelectionBarHeight。
 */
```

Root modifier 顺序（关键，别改动）: `modifier.fillMaxWidth().padding(bottom = if (miniBarVisible) MiniPlayerBarHeight + 8.dp else 0.dp).background(c.paper)`，内部 `Column { HorizontalRule(); Row(Modifier.height(SelectionBarHeight).padding(horizontal = 16.dp), verticalAlignment = CenterVertically) {...} }`。

- [ ] **Step 2: 编译验证**

Run: `.\gradlew.bat :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL（新组件暂无调用点）

- [ ] **Step 3: Commit**（列清单等确认）：`feat: SelectionBar底部操作栏组件(直角线条风,迷你条避让)`

### Task 3: TrackRow 选区变体

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/components/TrackRow.kt`

**Interfaces:**
- Produces（Task 4/5 依赖，签名逐字）— TrackRow 追加三参:
  - `selectMode: Boolean = false, selected: Boolean = false, onToggleSelect: (() -> Unit)? = null`

- [ ] **Step 1: 实现选区变体**

- TrackRow 体内先算有效回调（选区模式点行=勾/取消、**长按强制 null** → 走 plain 分支，评审 D2 两套选择范式不打架）:

```kotlin
// 选区模式(歌单批量 2026-12-07):点行=勾/取消,长按滑出整体禁用(D2)
val rowClick = if (selectMode) onToggleSelect else onClick
val rowLongClick = if (selectMode) null else onLongClick
```

- 两分支改用 `rowClick`/`rowLongClick`（plain 分支 `clickable(onClick = rowClick)`；combined 分支不变语义）。
- plain 分支 `TrackRowContent` **之前**插入勾选框（▶/‖ 在 TrackRowContent 序号列原位不动，S2 三态列对齐）:

```kotlin
if (selectMode) {
    SelectBox(selected = selected)
    Spacer(Modifier.width(8.dp))
}
TrackRowContent(index, track, trailing, isCurrent, currentPaused)
```

- 私有勾选框组件（自绘直角，选中 ink 实心——评审加分方向，禁 Material Checkbox）:

```kotlin
@Composable
private fun SelectBox(selected: Boolean) {
    val c = MplayerTheme.colors
    Box(
        Modifier
            .size(20.dp)
            .background(if (selected) c.ink else c.paper)
            .border(width = 1.dp, color = c.ink),
    )
}
```

（新 import：`androidx.compose.foundation.layout.size`）

- [ ] **Step 2: 编译验证**

Run: `.\gradlew.bat :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL（三参全默认，既有调用点零变化）

- [ ] **Step 3: Commit**（列清单等确认）：`feat: TrackRow选区变体(行首勾选框,选区态禁长按)`

### Task 4: 乐库列表选区模式 + LibraryScreen 穿透

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt`
- Modify: `app/src/main/java/com/mplayer/local/MainActivity.kt`（仅 L74 注释钉死，无逻辑改动）

**Interfaces:**
- Consumes: Task 2 `SelectionBar`/`SelectionBarHeight`、Task 3 TrackRow 三参。
- Produces（Task 6 依赖）— LibraryScreen 追加三参:
  - `miniBarVisible: Boolean = false, batchWriting: Boolean = false`
  - `onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null`

- [ ] **Step 1: MainActivity:74 补契约注释**（一行动机，防未来重排反转优先级）:

```kotlin
// ⚠ 注册顺序契约(批量 2026-12-07):本 BackHandler 必须保持在 when(route) 之前组合(最先注册=最低优先),
// 子级页/选区 BackHandler 依赖「后注册者优先」压过它;重排到 when(route) 之后 = 优先级反转且编译期无感知
```

- [ ] **Step 2: LibrarySongList 扩展**（签名追加 4 参，位于 onAddToPlaylist 之后）:

```kotlin
// ---- 批量选区(歌单批量 2026-12-07) ----
miniBarVisible: Boolean = false,
batchWriting: Boolean = false,
// D5:搜索页传 query,词变更即清空勾选并退选区(其余调用点默认 null)
resetKey: Any? = null,
onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null,
```

体内追加（位于 revealedKey 声明附近）:

```kotlin
// 选区状态:remember 非 saveable——切 Tab/离页组合销毁即归零(D5 幽灵选区契约的一半);
// 旋转丢选区与 revealedKey 同款取舍(M5)
var selectMode by remember { mutableStateOf(false) }
var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
fun enterSelection() { selectMode = true; revealedKey = null } // 进选区先收滑出(D2,并入收起契约)
fun exitSelection() { selectMode = false; selectedIds = emptySet() }
fun toggleSelect(id: Long) {
    selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
}

// D5 幽灵修剪:勾选后曲目被外部删除/重扫 → 选区自动收缩,n/m 恒真实、无悬空写入(技术评审 I3)
LaunchedEffect(tracks) {
    if (selectMode) selectedIds = selectedIds intersect tracks.map { it.id }.toSet()
}
// D5 搜索词变更重置(resetKey=query;其余调用点 null 首跑 no-op)
LaunchedEffect(resetKey) { if (resetKey != null) exitSelection() }

// D4:返回键=退选区不退页面;组合顺序晚于 LibraryScreen:190 与 MainActivity:74 → 优先级最高
BackHandler(enabled = selectMode) { exitSelection() }
```

- [ ] **Step 3: 布局重构**（Box 内 Column 化；bg-clickable/滚动收起/locatePlaying 全部不动——**勿**把选区清空挂进滚动收起契约）:

```
Box(bg-clickable 不变) {
    Column(Modifier.fillMaxSize()) {
        if (onBatchAddToPlaylist != null) {          // 头行固定于 LazyColumn 之外(技术评审 I4:
            Row(fillMaxWidth, padding(h=16, v=4)) {  //  作 item[0] 会使 scrollToItem 定位 +1 错位,禁止)
                Spacer(Modifier.weight(1f))
                TapText(
                    text = if (selectMode) "[全选]" else "[选择]",
                    onClick = {
                        if (!selectMode) enterSelection()
                        else if (selectedIds.size == tracks.size) selectedIds = emptySet()  // D6:全选再点=清空
                        else selectedIds = tracks.map { it.id }.toSet()
                    },
                )
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),          // Column 内必须 weight(原先独占 Box)
            contentPadding = PaddingValues(
                // I2:选区态增高,防末行被操作栏遮挡([全选] 想选的末行必须可点)
                bottom = if (selectMode) BottomListPadding + SelectionBarHeight + 16.dp else BottomListPadding,
            ),
        ) { /* itemsIndexed 内容不变,仅 TrackRow 参数变更(Step 4) */ }
    }
    if (selectMode && onBatchAddToPlaylist != null) {
        SelectionBar(
            countText = "已选 ${selectedIds.size}/${tracks.size}",   // S6 n/m 锚点
            miniBarVisible = miniBarVisible,
            onCancel = { exitSelection() },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            // S3 写入态:仅动作键禁用+文案变[写入中…];[取消]/返回恒可用(M1)
            TapText(
                text = if (batchWriting) "[写入中…]" else "[加入歌单]",
                enabled = !batchWriting && selectedIds.isNotEmpty(),
                style = MplayerType.sectionTab,
                color = c.ink,
                onClick = {
                    // 乐库完成语义:退选区(与详情页「清勾不退」的差异全在 onFinished 闭包,评审 C2)
                    onBatchAddToPlaylist(selectedIds.toList()) { _, _ -> exitSelection() }
                },
            )
        }
    }
}
```

- [ ] **Step 4: TrackRow 调用点变更**（itemsIndexed 内）:

```kotlin
TrackRow(
    index = i,
    track = track,
    // onClick 原样不动:选区模式的点行切换由 TrackRow 变体内部 rowClick 承担(onClick 在选区态不可达)
    onClick = {
        if (revealedKey == rowKey) revealedKey = null else onPlayTrack(tracks, i)
    },
    onLongClick = if (selectMode) null else { revealedKey = rowKey },  // D2
    selectMode = selectMode,
    selected = track.id in selectedIds,
    onToggleSelect = { toggleSelect(track.id) },
    revealed = revealedKey == rowKey,
    onDelete = { deleteTrack(track) },
    onAddToPlaylist = /* 原样不动 */,
    isCurrent = playback.isCurrentTrack(track.sourceUri),
    currentPaused = !playback.isPlaying,
)
```

- [ ] **Step 5: 三层穿透**（新参全部具名透传）:
  - `LibraryScreen` 签名追加 Step 接口块的三参（onAddToPlaylist 之后）；
  - `SearchPane` 调用（L232）+ 签名（L562）: 追加三参，且 LibrarySongList 调用**多传 `resetKey = query`**；
  - `GroupTrackListPane` 调用（L298）+ 签名（L528）: 追加三参；
  - 平铺 `LibrarySongList` 调用（L343）: 追加三参。
  - GroupTrackListPane/SearchPane 内部 `LibrarySongList(...)` 调用同步补新参（locatePlaying 之后的具名参数）。

- [ ] **Step 6: 编译验证**

Run: `.\gradlew.bat :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL（新参全默认，MainActivity 未接线也编译绿）

- [ ] **Step 7: 全量单测**

Run: `.\gradlew.bat :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL（344+ 全绿）

- [ ] **Step 8: Commit**（列清单等确认）：`feat: 乐库列表选区模式(选择/全选/勾选/返回拦截/搜索词重置)`

### Task 5: 歌单详情页选区模式（批量移出 + 加入其他歌单）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistDetailScreen.kt`

**Interfaces:**
- Consumes: Task 1 `removeTracksAsync`、Task 2 `SelectionBar`/`SelectionBarHeight`、Task 3 TrackRow 三参。
- Produces（Task 6 依赖）— 签名追加（playback 之后）:
  - `miniBarVisible: Boolean = false, batchWriting: Boolean = false`
  - `onBatchAddToPlaylist: ((trackIds: List<Long>, onFinished: (Int, Int) -> Unit) -> Unit)? = null`

- [ ] **Step 1: 状态与骨架**

- 签名追加上述三参；新 import：`androidx.activity.compose.BackHandler`、`androidx.compose.runtime.{LaunchedEffect, mutableStateOf, setValue}`、`androidx.compose.foundation.layout.{Spacer, width}`、`androidx.compose.ui.platform.LocalContext`、`androidx.compose.ui.text.style.TextOverflow`、`android.widget.Toast`、`com.mplayer.local.ui.components.{SelectionBar, SelectionBarHeight}`。
- 体内追加（rows/tracks 之后）:

```kotlin
val context = LocalContext.current
// 选区状态(remember 非 saveable:切页销毁归零,旋转丢选区同款取舍 M5)
var selectMode by remember { mutableStateOf(false) }
var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
var removing by remember { mutableStateOf(false) }  // [移出] 写入态(本地;[加入其他歌单] 的写入态是 MainActivity 下发的 batchWriting)
fun exitSelection() { selectMode = false; selectedIds = emptySet() }
fun toggleSelect(id: Long) {
    selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
}

// D4:返回键=退选区(详情页无既有 BackHandler,本处晚于 MainActivity:74 注册 → 选区优先,退完才弹路由栈)
BackHandler(enabled = selectMode) { exitSelection() }

// D5 幽灵修剪:条目被移出/曲目被删后选区自动收缩(技术评审 I3)
LaunchedEffect(rows) {
    if (selectMode) selectedIds = selectedIds intersect rows.map { it.second.id }.toSet()
}
```

- 根布局 Column → `Box(Modifier.fillMaxSize()) { Column(原内容不动); SelectionBar... }`（操作栏 overlay 悬浮，非占位）。

- [ ] **Step 2: 头部变更**（L51-75 Row 内）:
  - 歌单名 Text 补 `maxLines = 1` + `overflow = TextOverflow.Ellipsis`（M4 窄屏四元素挤压）;
  - `[加入队列]` 包进 `if (!selectMode)`（产品评审 S1:选区态隐藏，防四元素）;
  - 追加 `[选择]`/`[全选]` TapText，**仅 `rows.isNotEmpty()` 时显示**（M4 空歌单无选择键）:

```kotlin
if (rows.isNotEmpty()) {
    TapText(
        text = if (selectMode) "[全选]" else "[选择]",
        style = MplayerType.sectionTab,
        color = c.ink,
        onClick = {
            if (!selectMode) { selectMode = true; /* 详情行无滑出,无需收起 */ }
            else if (selectedIds.size == tracks.size) selectedIds = emptySet()
            else selectedIds = tracks.map { it.id }.toSet()
        },
    )
}
```

- [ ] **Step 3: 列表变更**:
  - LazyColumn `contentPadding` 同 Task 4 公式（selectMode 态增高）;
  - TrackRow 调用:

```kotlin
TrackRow(
    i,
    track,
    // onClick 原样不动:选区态点行切换由 TrackRow 变体内部 rowClick 承担
    onClick = { onPlayTrack(tracks, i) },
    isCurrent = playback.isCurrentTrack(track.sourceUri),
    currentPaused = !playback.isPlaying,
    selectMode = selectMode,
    selected = track.id in selectedIds,
    onToggleSelect = { toggleSelect(track.id) },
    // C1:选区模式行尾 [移出] 隐藏(与底栏双删除入口并存会打架,移出仅走底栏)
    trailing = if (selectMode) null else ({
        TapText(
            text = "[移出]",
            style = MplayerType.sectionTab,
            color = c.inkDim,
            onClick = { model.removeEntry(playlistId, entry.entry.trackId) },
            modifier = Modifier.padding(start = 12.dp),
        )
    }),
)
```

- [ ] **Step 4: SelectionBar**（Box 内 align BottomCenter）:

```kotlin
if (selectMode) {
    SelectionBar(
        countText = "已选 ${selectedIds.size}/${tracks.size}",
        miniBarVisible = miniBarVisible,
        onCancel = { exitSelection() },
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        TapText(
            text = if (batchWriting) "[写入中…]" else "[加入其他歌单]",
            enabled = !batchWriting && selectedIds.isNotEmpty(),
            style = MplayerType.sectionTab,
            color = c.ink,
            onClick = {
                // B 规则(用户拍板):加入其他歌单后清空勾选但**不退选区**——可无缝续接移出/再选;
                // 该语义即本调用点的 onFinished 闭包,与乐库「退选区」的差异全在此(评审 C2)
                onBatchAddToPlaylist?.invoke(selectedIds.toList()) { _, _ -> selectedIds = emptySet() }
            },
        )
        Spacer(Modifier.width(12.dp))
        TapText(
            text = if (removing) "[写入中…]" else "[移出]",
            enabled = !removing && selectedIds.isNotEmpty(),
            style = MplayerType.sectionTab,
            color = c.ink,
            onClick = {
                removing = true
                val count = selectedIds.size  // 先捕获:exitSelection 会清空
                model.removeTracksAsync(playlistId, selectedIds.toList()) {
                    removing = false
                    Toast.makeText(context, "已移出 $count 首", Toast.LENGTH_SHORT).show()
                    exitSelection()
                }
            },
        )
    }
}
```

- [ ] **Step 5: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 6: Commit**（列清单等确认）：`feat: 歌单详情选区模式(批量移出+加入其他歌单,B规则清勾不退选区)`

### Task 6: MainActivity 托管接线 + 弹层防抖

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/MainActivity.kt`
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/AddToPlaylistSheet.kt`

**Interfaces:**
- Consumes: Task 1 `addTracksAsync`/`createEmptyAndAddTracksAsync`、Task 4/5 两 Screen 三参。
- Produces: 批量全链路可用（无下游）。

- [ ] **Step 1: AddToPlaylistSheet 防抖**（终审 Minor 1，批量场景重复 toast 放大危害）:

```kotlin
var creating by remember { mutableStateOf(false) }
// ...
TapText(
    // ...
    onClick = {
        // 防抖(终审 Minor 1):同帧双击会走过期点击处理器重复建单,提交态一票否决
        if (!creating) {
            creating = true
            onCreateAndAdd(newName.trim())
            newName = "" // 清输入框;关层由调用方在写入成功回调后执行
        }
    },
)
```

KDoc 追加一行：`按「每次出现即新建」假设编写(remember 无 key,组合销毁即重置),勿改为常驻组合+参数显隐(终审 Minor 3)。`

- [ ] **Step 2: MainActivity 托管**:

- 文件级私有数据类（imports 之后）:

```kotlin
/** 批量加入请求(歌单批量 2026-12-07):trackIds + 完成回调;onFinished(added, existed) 的续接语义
 *  (退选区 / 清勾不退)由调用点闭包表达,MainActivity 零特判(评审 C2)。 */
private data class BatchAddRequest(val trackIds: List<Long>, val onFinished: (Int, Int) -> Unit)
```

- 托管区块（addSheetTrack 状态旁，L93 附近）追加:

```kotlin
// 批量加入弹层托管(歌单批量 2026-12-07):与单曲 addSheetTrack 并行、天然互斥
// (选区禁滑出 → addSheetTrack 不可能同时置位);单曲链路代码零改动
var addSheetTracks by remember { mutableStateOf<BatchAddRequest?>(null) }
var batchWriting by remember { mutableStateOf(false) }  // 批量写入态:下发两 Screen 供动作键禁用(S3)
fun showBatchToast(added: Int, existed: Int, name: String) {
    // toast 三分支(评审 D3 硬性契约):全重复不能说「已加入 0 首」
    val msg = when {
        existed == 0 -> "已加入 $added 首到〈$name〉"
        added == 0 -> "〈$name〉已包含所选 ${added + existed} 首"
        else -> "已加入 $added 首，$existed 首已存在"
    }
    Toast.makeText(toastContext, msg, Toast.LENGTH_SHORT).show()
}
```

- 迷你条可见性**单点判定**（`when (route)` 之前，M7 防三处漂移），并让 MiniPlayerBar 条件（L212-214）复用它:

```kotlin
// 迷你条可见性单点判定(M7):MiniPlayerBar 渲染与选区底栏避让共用,防判定漂移
val miniBarVisible = route != Route.NowPlaying && route != Route.QueueEditor &&
    (playback.title != null || playback.queueSize > 0)
```

- LibraryScreen 调用（L160）追加三参:

```kotlin
miniBarVisible = miniBarVisible,
batchWriting = batchWriting,
onBatchAddToPlaylist = { ids, onFinished -> addSheetTracks = BatchAddRequest(ids, onFinished) },
```

- PlaylistDetailScreen 调用（L198）追加同款三参。

- 批量弹层渲染（单曲 addSheetTrack?.let 块之后，同区注释）:

```kotlin
// 批量「添加到歌单」弹层(歌单批量 2026-12-07):与单曲同一哑组件、同一托管范式;
// 点选即关层开写,SelectionBar 显示[写入中…](S3),完成后 toast+onFinished 续接
addSheetTracks?.let { req ->
    AddToPlaylistSheet(
        playlists = playlists,
        onPick = { playlist ->
            batchWriting = true
            addSheetTracks = null  // 关层即写:操作栏接棒展示写入态
            playlistsModel.addTracksAsync(playlist.id, req.trackIds) { added, existed ->
                batchWriting = false
                showBatchToast(added, existed, playlist.name)
                req.onFinished(added, existed)
            }
        },
        onCreateAndAdd = { name ->
            batchWriting = true
            addSheetTracks = null
            playlistsModel.createEmptyAndAddTracksAsync(name, req.trackIds) { added, existed ->
                batchWriting = false
                showBatchToast(added, existed, name)  // 新建场景 toast 用输入名(对齐单曲 I3)
                req.onFinished(added, existed)
            }
        },
        onDismiss = { addSheetTracks = null },  // 逃逸不退选区:勾选保留,可改主意再点
    )
}
```

- [ ] **Step 3: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 4: 自审 diff**（重读全部改动：命名遮蔽 / onFinished 语义两处闭包 / batchWriting 复位路径 / import 清单）

- [ ] **Step 5: Commit**（列清单等确认）：`feat: 批量弹层MainActivity托管(BatchAddRequest)+toast三分支+新建防抖`

### Task 7: 装机 + 真机验收（19 条，spec 权威）

**Files:** 无代码改动；验证任务。

- [ ] **Step 1: 构建 + 安装 + 启动**（adb 在 `D:\workplace\Software\scrcpy-win64-v5.0.1\scrcpy-win64-v5.0.1\adb.exe`，序列 `adb-aa1486b-bSgkbH._adb-tls-connect._tcp`，掉线时亮屏解锁重发现）

```
.\gradlew.bat :app:assembleDebug
adb -s <序列> install -r app\build\outputs\apk\debug\app-debug.apk
adb -s <序列> shell "am force-stop com.mplayer.local; monkey -p com.mplayer.local -c android.intent.category.LAUNCHER 1"
```

- [ ] **Step 2: 用户逐条真机验收**（spec 19 条为准，摘要）:

1. 乐库 `[选择]` → 行首勾选框、点行勾/取消、▶/‖ 原列位、长按无滑出
2. `[全选]` 全勾 → 再点清空；`已选 n/m` 随动
3. 勾 3 首 → `[加入歌单]` → 弹层点选 → toast「已加入 3 首到〈名〉」+ 退选区；详情页验证 3 首在末尾
4. 部分重复 → 「已加入 X 首，Y 首已存在」；全重复 → 「〈名〉已包含所选 N 首」
5. 弹层新建并加入（批量）→ toast + 留原地；**双击新建键只建一个**
6. 写入在途：动作键禁用 `[写入中…]`、连点无效；[取消]/返回仍可用
7. 详情页勾选 → `[移出]` → toast「已移出 N 首」+ 行消失 + 退选区
8. 详情页 `[加入其他歌单]` → toast + **勾选清空但仍在选区**
9. 返回键 = 退选区不退页；搜索页次序 = 收键盘 → 退选区 → 退搜索
10. 搜索词变更 → 选区清空且退选区；切 Tab 再回 → 选区消失
11. 播放中操作栏在迷你条上方、暂停键可点；无播放时贴安全区底
12. 选区态滚到底：末行不被操作栏遮挡、可点选
13. 勾选后重扫曲库：勾选数自动收缩
14. 详情页选区态行尾 `[移出]` 隐藏、退出恢复
15. 弹层打开按返回 = 只关弹层、选区保留
16. 空歌单/空列表无 `[选择]`
17. 单曲链路回归：长按滑出双按钮、播放页 `[+ 歌单]` 不受影响
18. 全程黑白灰直角，无 Material 圆角/彩色
19. 旋转丢选区（可接受）、重进无残留

- [ ] **Step 3: 全过后 task-done + 评审包 + fresh 终审 → 用户确认合回 music_only**
