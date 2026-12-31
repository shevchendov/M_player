# 歌单详情「加歌」入口 + 选歌器 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 歌单详情页补「加歌」正向入口——列表尾行 `[+ 添加歌曲]` 弹出选歌器（搜索+多选+已在置灰），确认后跳过已存在追加尾部。

**Architecture:** 新组件 `TrackPickerSheet`（哑组件，ui/playlist/，ModalBottomSheet 自持窗口）+ 详情页本地托管（豁免单点托管范式，理由 A2）+ VM 仅 +1 个全库列表包装方法。MainActivity/播放层/DAO 零改动。

**Tech Stack:** Kotlin + Jetpack Compose（ModalBottomSheet/LazyColumn/remember），验证 = 编译 + 全量单测 + 真机（无 UI 测试基建）。

**Spec:** `docs/superpowers/specs/2026-12-08-playlist-add-songs-design.md`（R1-R8 + A1-A3 + 验收 10 条；执行者两份都读）

## Global Constraints

- 配色铁律：黑白灰直角（paper 底 / ink 字 / inkDim 灰 / RectangleShape，禁 Material 圆角彩色）；ModalBottomSheet 需 containerColor=paper + shape=RectangleShape（先例 AddToPlaylistSheet.kt，**实现前先读该文件**）
- 哑组件边界：TrackPickerSheet 禁止 import ViewModel/ServiceLocator——数据与写入全部经参数注入（R2/A1）
- 勾选跨搜索累计：selectedIds 与 query 独立 remember（R3，与乐库 D5 相反，勿照搬 resetKey 语义）
- Kotlin 推断陷阱（历史 Ruling）：条件渲染用 if/else 稳定分支；if-else 内联 lambda 提具名局部值；双参函数类型默认值 `{ _, _ -> }`
- 验证命令：`.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`（Select-String 抓 `BUILD|e: |FAILED`，以 EXIT=$LASTEXITCODE 为准；OnlineViewModelTest/TrackDownloaderTest 偶发失败复跑即绿）
- 每 Task commit 前列文件清单等用户确认；分支 `feat/playlist-add-songs`（自 music_only 切）

## Review Focus

1. **勾选跨搜索累计**（R3）：selectedIds 不得随 query 重置 → 钉验收 5（Task 1）
2. **已在置灰禁勾**（R4）：existingIds 命中行 enabled=false + 「已在」标签，且**计入搜索过滤但不计入勾选** → 钉验收 6（Task 1）
3. **footer 索引零偏移**：尾行 item 必须在 `itemsIndexed(rows)` **之后**，定位 scrollToItem(i) 不受影响（I4） → 钉验收 9（Task 2）
4. **哑组件边界**：sheet 文件 grep 无 ViewModel/ServiceLocator → 范式一致（Task 1）
5. **尾行两处复用**：非空=LazyColumn footer、空歌单=居中文案下方，同一 Composable；选区态两处都隐藏（R1） → 钉验收 2/3（Task 2）

---

### Task 1: VM 包装方法 + TrackPickerSheet 新组件

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsViewModel.kt`
- Create: `app/src/main/java/com/mplayer/local/ui/playlist/TrackPickerSheet.kt`

**Interfaces:**
- Consumes: `tracksProvider: suspend () -> List<TrackEntity>`（VM 既有 ctor 参数，private）
- Produces: `libraryTracksAsync(onLoaded: (List<TrackEntity>) -> Unit)`；`TrackPickerSheet(tracks, existingIds, onConfirm(List<Long>), onDismiss)`

- [ ] **Step 1: VM 加包装方法**（对齐 createEmptyAsync 范式，放在 addTracksAsync 附近）

```kotlin
/** UI 用异步包装:拉全库曲目(选歌器数据源,加歌 2026-12-08);C1 裁决:suspend 不得 UI 直调。 */
fun libraryTracksAsync(onLoaded: (List<TrackEntity>) -> Unit = {}) {
    viewModelScope.launch { onLoaded(tracksProvider()) }
}
```

- [ ] **Step 2: TrackPickerSheet.kt**（先读 `AddToPlaylistSheet.kt` 抄覆盖层范式：ModalBottomSheet + paper + RectangleShape + onDismissRequest）

```kotlin
@Composable
fun TrackPickerSheet(
    tracks: List<TrackEntity>,
    existingIds: Set<Long>,
    onConfirm: (List<Long>) -> Unit,
    onDismiss: () -> Unit,
)
```

内部结构：
- `var query by remember { mutableStateOf("") }`；`var selectedIds by remember { mutableStateOf(emptySet<Long>()) }`（**不随 query 重置**，Review Focus 1）
- visible = tracks 按 query 过滤（title/artist contains ignoreCase，artist null 安全）
- Column：搜索输入框（样式抄 AddToPlaylistSheet 的输入行，直角 paper）→ LazyColumn(weight(1f)) 行列表 → 确认栏
- 行：20dp 直角勾选框（视觉规格对齐 TrackRow.SelectBox，第二份实现 A3）+ 标题/艺术家 + 「已在」标签；`pickable = id !in existingIds`；不可勾行置灰（inkDim）且点击 no-op（enabled=false 语义）；可勾行点击 toggle
- 确认栏：`[加入 N 首]`，enabled = selectedIds.isNotEmpty()，onClick = onConfirm(selectedIds.toList())
- 库空显示「曲库为空」、搜索无结果显示「无匹配」（R6）
- 高度：内容 Column `heightIn(max = ...)` 撑高至约 90% 屏高（对齐 R2；实现时按 AddToPlaylistSheet 先例取可行写法）
- KDoc 注明：哑组件 + A2 托管豁免引用 spec

- [ ] **Step 3: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿（偶发失败复跑即绿）

- [ ] **Step 4: Commit**（列清单等确认）：`feat: 选歌器弹层组件+VM全库列表包装(歌单加歌 1/2)`

### Task 2: 详情页接入（尾行两处复用 + 本地托管）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistDetailScreen.kt`

**Interfaces:**
- Consumes: `model.libraryTracksAsync`、`model.addTracksAsync(playlistId, ids) { added, existed -> }`（均既有）、既有派生 `tracks`
- Produces: 无下游（页面内闭环）

- [ ] **Step 1: 状态 + 弹层托管**（详情页内部，选区状态区附近）

```kotlin
// 加歌弹层(R7 本地托管,A2 豁免):pickerTracks=null 不渲染;每次点入口重拉全库
var pickerOpen by remember { mutableStateOf(false) }
var pickerTracks by remember { mutableStateOf<List<TrackEntity>?>(null) }
```

弹层渲染（Box 尾部、SelectionBar 之后）：`if (pickerOpen && pickerTracks != null)` → TrackPickerSheet(
  tracks = pickerTracks!!, existingIds = remember(tracks) { tracks.map { it.id }.toSet() },
  onConfirm = { ids → pickerOpen = false; model.addTracksAsync(playlistId, ids) { added, existed → Toast「已加 added 首」(+「，existed 首已在歌单」 when existed>0) } },
  onDismiss = { pickerOpen = false },
)

- [ ] **Step 2: 入口 Composable + 两处渲染**

```kotlin
@Composable
private fun AddSongsEntry(onClick: () -> Unit)
// 直角行样式:[+ 添加歌曲] TapText,ink,居左 padding 16dp;黑白灰铁律
```

- 非空分支：LazyColumn 内 `itemsIndexed(rows) {...}` 之后 `if (!selectMode) item { AddSongsEntry { pickerOpen = true; model.libraryTracksAsync { pickerTracks = it } } }`（Review Focus 3：必须在其后）
- 空歌单分支：居中「歌单为空」文案下方渲染同一 Composable（空态无选区态，无需 if）
- KDoc L44-46 补「加歌入口(R1:列表尾行,选歌器 R2-R8)」

- [ ] **Step 3: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 4: 自审 + Commit**（列清单等确认）：`feat: 歌单详情加歌入口接入选歌器(歌单加歌 2/2)`

### Task 3: 装机 + 真机验收（10 条，spec §8 权威）+ 终审 + 合回

**Files:** 无代码改动；验证任务。

- [ ] **Step 1: 构建 + 安装 + 启动**（adb `D:\workplace\Software\scrcpy-win64-v5.0.1\scrcpy-win64-v5.0.1\adb.exe`，序列 `adb-aa1486b-bSgkbH._adb-tls-connect._tcp`；截图用 `cmd /c` 二进制重定向）

```
.\gradlew.bat :app:assembleDebug
adb -s <序列> install -r app\build\outputs\apk\debug\app-debug.apk
```

- [ ] **Step 2: 真机逐条验收**（spec §8 验收 10 条为准；用户手工或 adb 辅助均可）

1. 非空歌单尾部显示 [+ 添加歌曲]，点击弹选歌器
2. 空歌单（如「高达」）：文案下有入口，点击弹选歌器
3. 选区态入口隐藏；退选区恢复
4. 搜索 title/artist 忽略大小写；无结果显示「无匹配」
5. **勾选跨搜索累计**：搜 A 勾 1 → 搜 B 勾 2 → 确认栏计 3 → 加入 3 首全进
6. 已在歌单行置灰+「已在」禁勾；0 勾选确认键禁用
7. 确认：关层 + toast「已加 N 首（M 首已在）」+ 列表尾部出现新歌 + 播放全部 N 首同步
8. 返回键/点外部关闭：勾选清零，重开全新
9. 定位回归：footer 不偏移行索引，返回定位仍准确
10. 黑白灰直角；迷你条/选区/移出/加入其他歌单回归无影响

- [ ] **Step 3: 全过后 fresh 终审（subagent 全新上下文评审分支 diff）→ 用户确认合回 music_only + 双分支推送**
