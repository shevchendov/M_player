# 实施计划：添加到歌单（双入口）

日期：2026-12-07 ｜ 设计：`docs/superpowers/specs/2026-12-07-add-to-playlist-design.md`（权威，含产品评审 + 计划评审修正）
执行方式：Native（executing-plans）｜ 每个 commit 节点停下来等用户确认
计划评审：已过（2C+4I 全部处置——C1 补 Async 包装、C2 改道 currentUri 反查、I1/I2/I3/M1/M3 已内化进任务条目）

## 已核实的关键事实（写码依据；计划评审逐条复核过）

1. **数据层零新建**：`PlaylistEntryDao` / `addTrack(playlistId, trackId)` 已实现——但它是 **suspend**（PlaylistsViewModel.kt:67），UI 调用必须走 `*Async` 包装（评审 C1）；`createEmptyAsync` 的 `onCreated: (Long) -> Unit` 非 suspend 回调（:46）。
2. **Toast 先例**：`LibraryScreen.kt:416-418` `toast(message)` 封装（`Toast.LENGTH_SHORT`）——复用。
3. **track 反查走 currentUri（评审 C2 改道，用户拍板方案 b）**：`trackDao.findByUri(uri)`（Daos.kt:84，sourceUri 唯一索引）+ `MainActivity:114 lookupTrackInfo` 先例；快照/恢复链路**零改动**（原 mediaId 方案在 `QueuePersistence:95` / `QueueRestore:49-52` 双重 `src:` 过滤下恢复场景会失效——已废弃）。在线伪 uri 前缀判定先例：`NowPlayingScreen:74` `uri.startsWith(OnlineTrackId.URI_SCHEME + ":")`。
4. **MediaItem 构建点仅两处**（`playTracks` L258 / `enqueueAll` L372）——本计划**都不改**（currentUri 方案无需动播放链路）。
5. **滑出机制**：`REVEAL_BUTTON_WIDTH = 64dp`（TrackRow.kt:48）；`RevealableRow`（:64-99）AnimatedVisibility 对 128dp 双按钮同样适用；`checkNotNull(onDelete)` 仍必传，加可选参数无冲突。
6. **VM 托管**：`playlistsModel` Activity 级单例（MainActivity:70-79）；`onAddToPlaylist` 穿 3 层：LibraryScreen（:121-128）→ SearchPane/GroupTrackListPane → LibrarySongList（:384-390）→ TrackRow。
7. **播放页顶栏**：NowPlayingScreen:99-117 Row+SpaceBetween 双键 → 改 Box 三层（评审 M1：直接 Box，不绕 SpaceBetween 等宽假设）。
8. **测试影响**：PlaybackUiState 无字段变更（currentUri 已存在）；现有 9 处构造全命名参数，零破坏（评审 M5）。

## Task 0：分支 + 文档

- `git checkout -b feat/add-to-playlist`（自 music_only 切出）
- commit 设计+计划文档：`docs: 添加到歌单双入口设计与计划`

## Task 1：滑出区双按钮（RevealableRow/TrackRow）

- `RevealableRow` 加可选 `onAddToPlaylist: (() -> Unit)? = null`：非空时按钮区渲染两个 64dp 并排（「+歌单」「删除」），null 时维持现状（零破坏）。
- `TrackRow` 加 `onAddToPlaylist: (() -> Unit)? = null` 透传。
- 按钮样式沿用现有删除按钮（ink 边框 + paper 底 + ink 文字）。
- 验证：编译过；现有调用点（歌单详情/在线页）不传参=行为不变。
- commit：`feat: 滑出区支持可选加歌单按钮(与删除并列)`

## Task 2：AddToPlaylistSheet 新组件

- 新文件 `ui/playlist/AddToPlaylistSheet.kt`：纯 UI 哑组件（逻辑在调用方）。
- Material3 `ModalBottomSheet`，三处钉死（评审 I2）：
  - `shape = RectangleShape`、`containerColor = c.paper`、ink 边框（直角线条风）；
  - **`dragHandle = null`**（默认灰色把柄条违反黑白灰铁律；拖拽手势挂 sheet 内容上，下滑关闭不受影响，逃逸无损）；
  - **`rememberModalBottomSheetState(skipPartiallyExpanded = true)`**（默认 false 会先停半屏挡位，~90% 高度验收第一眼不符）。
- 高度 ~90%：内容 `Modifier.fillMaxHeight(0.9f)`（真机观感微调）；内容底部真机若贴手势条补 `navigationBarsPadding`。
- 结构：标题「添加到歌单」+ LazyColumn 歌单列表（行：歌单名，`onPick(playlist)`）+ 空态一行 inkDim「暂无歌单，在下方输入名字新建」+ 底部新建行（`MplayerTextField` + `[+新建并加入]` TapText，`enabled = 名非空`，`onCreateAndAdd(name)`）。
- 验证：编译过。
- commit：`feat: 添加到歌单底部弹层组件(直角线条风)`

## Task 3：MainActivity 统一接线

- `PlaylistsViewModel` 补两个 Async 包装（评审 C1，沿用 `*Async` 命名）：
  - `fun addToPlaylistAsync(playlistId: Long, trackId: Long, onDone: () -> Unit)`（`viewModelScope.launch { addTrack(...); onDone() }`）
  - `fun createEmptyAndAddAsync(name: String, trackId: Long, onDone: () -> Unit)`（新建+加入+回调一次完成，保证「加完才 toast/关层」时序）
- MainActivity：
  - `var addSheetTrack by remember { mutableStateOf<TrackEntity?>(null) }`（评审 M2 备注：旋转会关弹层，自用可接受）+ 渲染唯一 `AddToPlaylistSheet`。
  - `onPick`：`addToPlaylistAsync(playlist.id, track.id)` → Toast「已加入〈${playlist.name}〉」→ `addSheetTrack = null`。
  - `onCreateAndAdd`：`createEmptyAndAddAsync(name.trim(), track.id)` → **Toast 用输入框的 name**（评审 I3：`onCreated` 只回 pid，Flow 异步发射拿不到名字）→ 关弹层、**不跳详情页**（评审缺陷 3：留原地）。
  - 乐库回调：`LibraryScreen` 3 层穿透加 `onAddToPlaylist: (TrackEntity) -> Unit`；**`LibrarySongList` 内 lambda 首行 `revealedKey = null` 收起滑出再上抛**（评审 I1；先例：删除按钮 LibraryScreen:459）。
  - 播放页：`LaunchedEffect(playback.currentUri)` + `lookupTrack`（复用 `findByUri`）反查 `currentTrack: TrackEntity?`；`NowPlayingScreen` 加 `onAddToPlaylist: (() -> Unit)?`（currentTrack == null → null=不显示键）；顶栏改 **Box 三层**：`←` 贴左、`[+ 歌单]` `Alignment.Center`、`≡` 贴右（评审 M1）。入口显隐同步判定：currentUri 非 `mplayer-src:` 前缀才显示（评审 C2 方案 b，避免异步闪烁）。
- 验证：编译过 + 全量单测绿。
- commit：`feat: 添加到歌单双入口接线(滑出+播放页,MainActivity托管弹层)`

## Task 4：真机验收 + 终审

assembleDebug → adb 装机（`D:\workplace\Software\scrcpy-win64-v5.0.1\...\adb.exe`，序列 `adb-aa1486b-bSgkbH._adb-tls-connect._tcp`）→ 用户逐条验收（10 条见设计文档；验收 6 具体步骤——评审 M3：重复加入 2 次后开歌单详情页目视该曲仅 1 条）→ 全过后 task-done + review-package 终审（**BASE 动态取 `git rev-parse`，勿手写 hash**）→ 合回 music_only（听用户指示）。

**验收 10 条中特别关注**：④ 播放页入口（本地曲显示/在线曲隐藏）⑨ 逃逸路径 + 滑出行已收起（I1 落点）；补一条隐含场景：**杀进程恢复后播放页入口仍显示**（C2 方案 b 的核心收益，快照恢复链路天然支持）。
