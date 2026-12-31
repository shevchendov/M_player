# 歌单创建重构（单键+弹层）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 歌单 Tab 头部收敛为一颗 `[新建歌单]` 键 → 弹层输名字创建空歌单跳详情；`[全部加入]` 全链移除。

**Architecture:** 第 3 个弹层组件 `CreatePlaylistSheet`（哑组件，本地托管 A2 豁免第 3 次）；创建链路复用 `createEmptyAsync(onCreated)`；删 VM 零引用死包装 `createWithAllTracksAsync`（suspend 函数因 PlaylistDaoTest 引用保留）。

**Tech Stack:** Kotlin + Jetpack Compose（ModalBottomSheet/FocusRequester），验证 = 编译 + 全量单测 + 真机（无 UI 测试基建）。

**Spec:** `docs/superpowers/specs/2026-12-08-playlist-create-sheet-design.md`（R1-R6 + A1-A3 + 验收 8 条；执行者两份都读）

## Global Constraints

- 配色铁律：黑白灰直角；弹层规格照抄先例（RectangleShape/paper/dragHandle=null/skipPartiallyExpanded=true）
- 哑组件边界：CreatePlaylistSheet 禁 import ViewModel/ServiceLocator，创建与跳转经参数注入（A1）
- 弹层「每次出现即新建」（remember 无 key）→ 输入残留关层清零（R5）
- Kotlin/Compose 陷阱（历史 Ruling）：防抖 confirming；具名局部值；条件渲染稳定分支
- 验证命令：`.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`（Select-String 抓 `BUILD|e: |FAILED`，以 EXIT=$LASTEXITCODE 为准；OnlineViewModelTest/TrackDownloaderTest 偶发失败复跑即绿）
- 每 Task commit 前列文件清单等用户确认；分支 `feat/playlist-create-sheet`（自 music_only @ acab306 切）

## Review Focus

1. **防抖**：`[创建]` confirming 状态封死同帧双击 → 钉验收 6（Task 1）
2. **状态清零**：重开弹层输入框为空（remember 无 key 依赖弹层重建） → 钉验收 5（Task 1）
3. **死代码清理干净**：`createWithAllTracksAsync` 删除后 grep 零残留；`createWithAllTracks` suspend + PlaylistDaoTest 原样 → 钉验收 7（Task 1）
4. **跳转时序**：确认 = 先关层再 createEmptyAsync 回调跳详情（回调前不重复关层） → 钉验收 4（Task 1）
5. **头部收敛**：原输入框/两键/`newName` 状态全撤，MplayerTextField import 保留（改名行还在用） → 钉验收 1（Task 1）

---

### Task 1: CreatePlaylistSheet 新组件 + Tab 接入 + VM 死代码清理

**Files:**
- Create: `app/src/main/java/com/mplayer/local/ui/playlist/CreatePlaylistSheet.kt`
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsScreen.kt`
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistsViewModel.kt`（删 createWithAllTracksAsync）

**Interfaces:**
- Consumes: 既有 `createEmptyAsync(name, onCreated: (Long) -> Unit)`、`MplayerTextField(placeholder, modifier)`、`TapText(enabled)`、弹层先例规格
- Produces: `CreatePlaylistSheet(onCreate: (String) -> Unit, onDismiss: () -> Unit)`（name 已 trim，非空由组件保证）

- [ ] **Step 1: CreatePlaylistSheet.kt**（哑组件：标题「新建歌单」+ MplayerTextField（FocusRequester 自动聚焦）+ `[创建]`（enabled = isNotBlank && !confirming，确认防抖）+ 边框 Column wrap 高度；KDoc 注明哑组件 + A2 豁免 + R2-R6）

- [ ] **Step 2: PlaylistsScreen 接入**（删 `newName` 状态与头部输入框/两键两行 → 一行 `[新建歌单]` TapText；+`sheetOpen` 状态本地托管；onCreate = 关层 → `createEmptyAsync(name) { onOpenPlaylist(it) }`；`createWithAllTracksAsync` 调用点删除）

- [ ] **Step 3: PlaylistsViewModel 删 `createWithAllTracksAsync`**（L60-62；grep 验证零残留 + `createWithAllTracks`/PlaylistDaoTest 原样）

- [ ] **Step 4: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿（偶发失败复跑即绿）

- [ ] **Step 5: 自审 + Commit**（列清单等确认）：`feat: 歌单创建收敛为单键+弹层(创建重构)`

### Task 2: 装机 + 真机验收（8 条，spec §8 权威）+ 终审 + 合回

**Files:** 无代码改动；验证任务。

- [ ] **Step 1: assembleDebug + adb 安装 + 启动**
- [ ] **Step 2: 真机逐条验收**（spec §8：单键头部/弹层聚焦/空名禁用/创建跳详情/取消清空/防抖/全 app 无 [全部加入] 残留/风格回归）
- [ ] **Step 3: 全过后 fresh 终审（subagent 全新上下文）→ 用户确认合回 music_only + master 双推 → 删分支**
