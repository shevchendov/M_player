# 歌单页/详情页长按滑出操作 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 歌单 Tab 行与歌单详情行改长按滑出操作（对齐乐库范式），常驻按钮全撤；RevealableRow 参数化为 actions 列表。

**Architecture:** RevealableRow `onDelete/onAddToPlaylist` 双可选参数 → `actions: List<RevealAction>`（label+onClick 有序列表，破坏类按钮恒居尾=最右缘）；3 个既有调用点语义等价适配；两页新增 pane 级 revealedKey + 乐库同款收起契约；VM 仅 +1 `removeEntryAsync` 包装。

**Tech Stack:** Kotlin + Jetpack Compose（combinedClickable/AnimatedVisibility/LaunchedEffect），验证 = 编译 + 全量单测 + 真机（无 UI 测试基建）。

**Spec:** `docs/superpowers/specs/2026-12-08-playlist-reveal-actions-design.md`（R1-R8 + A1-A3 + 验收 9 条；执行者两份都读）

## Global Constraints

- 配色铁律：黑白灰直角；RevealButton 视觉零新造（64dp/ink 边框/paper 底/ink 文字，R7）
- 乐库行为零变化（N2）：调用点适配语义等价；删除按钮恒居最右缘；默认 label「删除」不写死变更
- 旧裁决反转记录（A2）：TrackRow KDoc「歌单详情不启用长按」段落更新为反转后事实
- Kotlin/Compose 陷阱（历史 Ruling）：条件渲染稳定分支；具名局部值替代内联推断；双参函数类型默认值 `{ _, _ -> }`
- 验证命令：`.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`（Select-String 抓 `BUILD|e: |FAILED`，以 EXIT=$LASTEXITCODE 为准；OnlineViewModelTest/TrackDownloaderTest 偶发失败复跑即绿）
- 每 Task commit 前列文件清单等用户确认；分支 `feat/playlist-reveal-actions`（自 music_only @ 87b436e 切）

## Review Focus

1. **乐库零回归**（N2/验收8）：actions 映射后乐库行滑出 `[+歌单][删除]` 顺序、位置、label 不变 → 钉验收 8（Task 1）
2. **展开态点行仅收起**：详情页点展开行不得触发试播、歌单 Tab 不得进详情 → 钉验收 2/5（Task 2/3）
3. **选区互斥**（D2）：详情页选区态长按禁用（TrackRow 内置）+ 进选区瞬间收起已展开行 → 钉验收 7（Task 2）
4. **确认删除平移不丢**：歌单删除两段确认在滑出按钮内完整保留 → 钉验收 4（Task 3）
5. **收起契约完整**：单行展开/滚动收起/背景点按收起两页都生效（歌单 Tab 需新提 rememberLazyListState） → 钉验收 2（Task 2/3）

---

### Task 1: RevealableRow actions 化 + 既有调用点适配

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/components/TrackRow.kt`（RevealableRow/RevealButton/TrackRow 三处）
- Modify: `app/src/main/java/com/mplayer/local/ui/online/OnlineScreen.kt:479,533`（2 处调用点适配）

**Interfaces:**
- Consumes: 既有 `RevealButton(label, onClick)`（内部私有，签名不动）
- Produces: `data class RevealAction(val label: String, val onClick: () -> Unit)`（TrackRow.kt 顶层）；`RevealableRow(revealed: Boolean, actions: List<RevealAction>, modifier: Modifier, content: @Composable RowScope.() -> Unit)`；`TrackRow` 新参 `deleteLabel: String = "删除"`（public 签名只增不改）

- [ ] **Step 1: RevealableRow 签名改 actions 列表**

```kotlin
data class RevealAction(val label: String, val onClick: () -> Unit)
```

- RevealableRow 删除 `onDelete/onAddToPlaylist` 参数，改 `actions: List<RevealAction>`；AnimatedVisibility 内 `actions.forEach { RevealButton(label = it.label, onClick = it.onClick) }`（顺序即排列，调用方保证破坏类居尾）
- KDoc 更新：actions 契约 + **A2 反转记录**（「歌单详情不启用长按」→ 2026-12-08 用户拍板反转，理由=手势统一）

- [ ] **Step 2: TrackRow 内部适配 + deleteLabel 参数**

- TrackRow 的 `onDelete/onAddToPlaylist` public 参数**保留不动**（乐库/在线调用方零改动），内部构造 actions：

```kotlin
val actions = buildList {
    if (onAddToPlaylist != null) add(RevealAction("+歌单", onAddToPlaylist))
    if (onDelete != null) add(RevealAction(deleteLabel, onDelete))
}
```

- 新参 `deleteLabel: String = "删除"`（详情页传「移出」）；`checkNotNull(onDelete)` 约束不变；非长按分支/选区分支零变化

- [ ] **Step 3: OnlineScreen 2 处调用点适配**

- L479/L533：`RevealableRow(revealed, onDelete = onDelete)` → `RevealableRow(revealed, actions = listOf(RevealAction("删除", onDelete)))`（语义等价）

- [ ] **Step 4: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿（偶发失败复跑即绿）

- [ ] **Step 5: Commit**（列清单等确认）：`refactor: RevealableRow actions 化+调用点适配(长按统一 1/3)`

### Task 2: VM 包装 + 详情页行移出改长按滑出

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsViewModel.kt`（removeEntry 附近）
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistDetailScreen.kt`

**Interfaces:**
- Consumes: Task 1 的 `TrackRow.deleteLabel`；既有 `removeEntry(playlistId, trackId)`
- Produces: `removeEntryAsync(playlistId: Long, trackId: Long, onDone: () -> Unit = {})`（对齐 async 包装范式）

- [ ] **Step 1: VM 加 removeEntryAsync**

```kotlin
/** UI 用异步包装:移出单条(长按滑出 2026-12-08),完成后回调(移出 toast 时序)。 */
fun removeEntryAsync(playlistId: Long, trackId: Long, onDone: () -> Unit = {}) {
    viewModelScope.launch {
        entryDao.delete(playlistId, trackId)
        onDone()
    }
}
```

- [ ] **Step 2: 详情页 revealedKey + 收起契约**（state 区，selectMode 附近）

- `var revealedKey by remember { mutableStateOf<Long?>(null) }`（键 = entry.trackId）
- 进选区收起：`[选择]` onClick 置 `selectMode = true` 处补 `revealedKey = null`（乐库 enterSelection 同款）
- 滚动收起：`LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) revealedKey = null }`
- 背景点按收起：根 Box 补 `.clickable(interactionSource, indication = null) { revealedKey = null }`（乐库 L664 同款；注意子行先行消费，仅空白落 here——加歌弹层/SelectionBar 按钮自消费不受影响）

- [ ] **Step 3: TrackRow 调用点长按化 + 删 trailing**

- 传参：`onLongClick = if (selectMode) null else revealRow`、`revealed = revealedKey == entry.entry.trackId`、`deleteLabel = "移出"`、`onDelete = { revealedKey = null; model.removeEntryAsync(playlistId, entry.entry.trackId) { Toast...("已移出") } }`
- `revealRow = { revealedKey = entry.entry.trackId }`（提具名局部值）
- `onClick = { if (revealedKey == entry.entry.trackId) revealedKey = null else onPlayTrack(tracks, i) }`（展开态点行仅收起，Review Focus 2）
- **删除** trailing `[移出]` 块（L242-254 条件空渲染整段）——trailing 不再传

- [ ] **Step 4: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 5: 自审 + Commit**（列清单等确认）：`feat: 歌单详情行移出改长按滑出(长按统一 2/3)`

### Task 3: 歌单 Tab 行改名/删除改长按滑出

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsScreen.kt`

**Interfaces:**
- Consumes: Task 1 的 `RevealAction`/`RevealableRow`（actions 版）
- Produces: 无下游（页面内闭环）

- [ ] **Step 1: state + 契约**

- `val listState = rememberLazyListState()` 提上并传给 LazyColumn（现无显式 state）
- `var revealedKey by remember { mutableStateOf<Long?>(null) }`（键 = playlist.id）
- 滚动收起 + 背景点按收起（根 Column 补 `.clickable(...)`，乐库同款；输入框/按钮自消费不受影响）
- editingId 激活收起：onRename 回调置 `editingId` 时同置 `revealedKey = null`

- [ ] **Step 2: PlaylistRow 长按化**

- `@OptIn(ExperimentalFoundationApi::class)`；包 `RevealableRow(revealed = revealedKey == playlist.id, actions = listOf(RevealAction("改名", onRename), RevealAction(if (confirmDelete) "确认删除?" else "删除", onDelete)))`（删除恒居尾）
- 行内容 Row 改挂 `combinedClickable(onClick = { if (revealedKey == playlist.id) revealedKey = null else onOpen() }, onLongClick = { revealedKey = playlist.id })`（Review Focus 2/4：确认删除两段逻辑平移进按钮 onDelete，执行后 `confirmDeleteId = null; revealedKey = null`）
- 行内常驻 `[改名]` `[删除]` TapText 删除；行尾「N 首」保留

- [ ] **Step 3: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 4: 自审 + Commit**（列清单等确认）：`feat: 歌单 Tab 行改名删除改长按滑出(长按统一 3/3)`

### Task 4: 装机 + 真机验收（9 条，spec §8 权威）+ 终审 + 合回

**Files:** 无代码改动；验证任务。

- [ ] **Step 1: 构建 + 安装 + 启动**（adb 序列 `adb-aa1486b-bSgkbH._adb-tls-connect._tcp`，掉线时走配对码流程；截图用 `cmd /c` 二进制重定向）

- [ ] **Step 2: 真机逐条验收**（spec §8 为准）：Tab 滑出改名/删除、两段确认、详情页滑出移出+toast、收起契约、选区互斥、**乐库回归**、黑白灰直角

- [ ] **Step 3: 全过后 fresh 终审（subagent 全新上下文评审分支 diff）→ 用户确认合回 music_only + master 双推**
