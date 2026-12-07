# 列表当前播放歌曲高亮 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 曲库（乐库平铺/分组二级页/搜索）与歌单详情页的歌曲列表中，当前播放（含暂停）行的序号位换成 ▶/‖ 指示符并加粗标题。

**Architecture:** `PlaybackUiState.currentUri` 与行 `TrackEntity.sourceUri` 同源（`playTracks` 以 sourceUri 建 MediaItem，`syncState` 回读 toString），字符串精确相等即匹配。匹配逻辑抽为 `PlaybackUiState` 扩展纯函数（可单测）；渲染集中在 `TrackRowContent`（曲库三入口 + 歌单详情四处调用共用此一个组件）；播放状态经 MainActivity 既有 `playback` 变量以参数下传（与 `NowPlayingScreen(state=playback)` 既有模式一致）。

**Tech Stack:** Kotlin + Jetpack Compose（Material3 语义色）、JUnit 纯 JVM 单测（项目无 Compose UI 测试基建，UI 靠编译 + 真机验收）。

**Spec:** `docs/superpowers/specs/2026-12-07-now-playing-highlight-design.md`

## Global Constraints

- 配色铁律：仅黑白灰（`ui/theme/Color.kt`「禁用一切彩色」），高亮只用 `c.ink`/`c.inkDim` + `FontWeight.Bold`，不新增颜色、不引 Material 默认色。
- 字体体系不动：等宽 `MplayerType`，不新增字号/字体；加粗用 `FontWeight.Bold`（系统等宽无原生 bold，Compose 合成加粗达成视觉对比，`trackTitle` 原 Normal 对比明显）。
- 暂停语义：暂停行仍高亮（指示符 `‖`），「当前曲目」而非「正在出声」。
- 现有调用点零破坏：`TrackRow` 新参数全部带默认值；`OnlineScreen` 用独立 `OnlineTrackRow`，不在本次范围。
- commit 前按全局规则向用户列文件清单确认后执行。

## Review Focus

1. **在线曲播放中浏览曲库**：`currentUri` 为 `mplayer-src:` 伪 uri，任何本地行都不得高亮 → Task 1 用例 6 钉住。
2. **无播放/空态**：`currentUri=null`（刚启动、清队列后）不得有任何行匹配（`null==null` 陷阱）→ Task 1 用例 3 钉住。
3. **暂停恢复（快照续播/进程重建）**：`currentUri` 重新同步后高亮应恢复，暂停态显示 `‖` → Task 4 真机清单。
4. **长按删除展开态与高亮共存**：同一行既展开删除按钮又是当前曲 → 视觉不冲突 → Task 4 真机清单。
5. **搜索页结果即播放列表**：搜索命中当前曲时必须高亮（同 sourceUri）→ Task 4 真机清单。

---

### Task 0: 功能分支与文档入库

**Files:**
- 已存在: `docs/superpowers/specs/2026-12-07-now-playing-highlight-design.md`、`docs/superpowers/plans/2026-12-07-now-playing-highlight.md`

- [ ] **Step 1: 确认已在功能分支**

Run: `git branch --show-current`
Expected: `feat/now-playing-highlight`（已从 music_only 切出，无需创建；本步骤为幂等确认）。

- [ ] **Step 2: 提交设计与计划文档**（先向用户列清单确认）

```bash
git add docs/superpowers/specs/2026-12-07-now-playing-highlight-design.md docs/superpowers/plans/2026-12-07-now-playing-highlight.md
git commit -m "docs: now-playing 高亮设计与实施计划"
```

### Task 1: 匹配纯函数 isCurrentTrack（TDD）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/playback/PlaybackController.kt`（纯函数区，`queueDisplayTitle` 之后）
- Create: `app/src/test/java/com/mplayer/local/playback/NowPlayingMatchTest.kt`

**Interfaces:**
- Produces: `fun PlaybackUiState.isCurrentTrack(sourceUri: String?): Boolean` —— Task 3 的 Screen 层用它判定行高亮。

- [ ] **Step 1: 写失败测试**（仿同目录 `QueueDisplayTitleTest` 风格，JUnit4）

```kotlin
class NowPlayingMatchTest {
    private val LOCAL = "content://media/external/audio/media/9"

    @Test fun `同 uri 匹配`() =
        assertTrue(PlaybackUiState(currentUri = LOCAL).isCurrentTrack(LOCAL))

    @Test fun `不同 uri 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = LOCAL).isCurrentTrack("content://media/external/audio/media/10"))

    @Test fun `currentUri 为 null 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = null).isCurrentTrack(LOCAL))

    @Test fun `currentUri 为空串 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = "").isCurrentTrack(LOCAL))

    @Test fun `行 sourceUri 为 null 不匹配`() =
        assertFalse(PlaybackUiState(currentUri = LOCAL).isCurrentTrack(null))

    @Test fun `在线伪 uri 不误匹配本地行`() =
        assertFalse(PlaybackUiState(currentUri = "mplayer-src://jamendo/42").isCurrentTrack(LOCAL))

    @Test fun `暂停时仍视为当前曲`() =
        assertTrue(PlaybackUiState(isPlaying = false, currentUri = LOCAL).isCurrentTrack(LOCAL))
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.playback.NowPlayingMatchTest"`
Expected: FAIL（`isCurrentTrack` 未定义，编译错误）。

- [ ] **Step 3: 实现扩展函数**（`PlaybackController.kt` 纯函数区）

```kotlin
/** 曲库/歌单行是否当前播放曲:currentUri 与行 sourceUri 同源精确相等;在线伪 uri 恒不匹配。 */
fun PlaybackUiState.isCurrentTrack(sourceUri: String?): Boolean =
    !currentUri.isNullOrBlank() && currentUri == sourceUri
```

- [ ] **Step 4: 跑测试确认通过**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.playback.NowPlayingMatchTest"`
Expected: PASS（7 用例全绿）。

- [ ] **Step 5: Commit**（先向用户确认清单）

```bash
git add app/src/main/java/com/mplayer/local/playback/PlaybackController.kt app/src/test/java/com/mplayer/local/playback/NowPlayingMatchTest.kt
git commit -m "feat: 当前曲匹配纯函数 isCurrentTrack + 单测"
```

### Task 2: TrackRow 高亮渲染

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/components/TrackRow.kt:112-168`（`TrackRow` 签名 + `TrackRowContent`）

**Interfaces:**
- Produces: `TrackRow(..., isCurrent: Boolean = false, currentPaused: Boolean = false)` —— Task 3 的两处调用点依赖此签名；默认值保证其他调用点零破坏（现仅 LibraryScreen L472、PlaylistDetailScreen L91 两处调用）。

- [ ] **Step 1: `TrackRow` 与 `TrackRowContent` 签名各加两参**

```kotlin
isCurrent: Boolean = false,      // 当前播放曲:序号位换指示符 + 标题加粗
currentPaused: Boolean = false,  // isCurrent 时 true=暂停(‖) false=播放中(▶)
```
`TrackRowContent` 私有，两参原样透传（普通/长按两形态都走它，自动同享）。

- [ ] **Step 2: 序号位与标题按 isCurrent 分支**（`TrackRowContent` L156-163）

序号 Text：`text = if (isCurrent) (if (currentPaused) "‖" else "▶\uFE0E") else "%02d".format(index + 1)`，`color = if (isCurrent) c.ink else c.inkDim`，**补 `maxLines = 1`**（现状无；指示符走字体 fallback 字宽不可控，防折行撑高行）。`▶` 是 emoji 参考字符，追加 `\uFE0E` 强制文本样式——项目先例见 LibraryScreen L215-217（齿轮同坑）；`‖`（U+2016）非 emoji 参考字符，裸用。
标题 Text：`style = if (isCurrent) MplayerType.trackTitle.copy(fontWeight = FontWeight.Bold) else MplayerType.trackTitle`（需 `import androidx.compose.ui.text.font.FontWeight`）。
真机兜底（Task 4 若字形不佳）：纯 ASCII `">"`/`"||"` 等宽覆盖 100%，替换指示符即可。

- [ ] **Step 3: 编译验证**

Run: `.\gradlew.bat :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL（项目无 Compose UI 测试基建，渲染正确性由 Task 4 真机验收）。

- [ ] **Step 4: Commit**（先向用户确认清单）

```bash
git add app/src/main/java/com/mplayer/local/ui/components/TrackRow.kt
git commit -m "feat: TrackRow 当前播放行高亮(▶/‖ 指示符+标题加粗)"
```

### Task 3: 播放状态接线（MainActivity → 两 Screen → TrackRow）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/MainActivity.kt:123-130,152-160`
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt:118-124,226-235,290-298,333-337,376-380,470-481,490-496,516,522-528,560`
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistDetailScreen.kt:33-39,91-104`

**Interfaces:**
- Consumes: Task 1 `PlaybackUiState.isCurrentTrack(sourceUri)`；Task 2 `TrackRow(isCurrent, currentPaused)`。
- 模式：MainActivity 既有 `val playback by controller.state.collectAsStateWithLifecycle()`（L55）作参数下传，与 `NowPlayingScreen(state = playback)` 一致；`LibraryViewModel` 不引入播放依赖。

- [ ] **Step 1: 两 Screen 签名加参**

`LibraryScreen(..., playback: PlaybackUiState = PlaybackUiState())`（默认值保持独立调用/预览安全；需 import `com.mplayer.local.playback.PlaybackUiState`）。
`PlaylistDetailScreen(..., playback: PlaybackUiState = PlaybackUiState())` 同。

- [ ] **Step 2: LibraryScreen 内部四层中转**

`LibrarySongList`/`GroupTrackListPane`/`SearchPane`（均 private）签名各加 `playback: PlaybackUiState`（无默认值，private 强制显式传），三处调用点（L333 乐库、L290→L516 分组二级、L226→L560 搜索）透传。

- [ ] **Step 3: TrackRow 两处调用接高亮**

`LibrarySongList` L472 与 `PlaylistDetailScreen` L91 的 `TrackRow(...)` 追加：

```kotlin
isCurrent = playback.isCurrentTrack(track.sourceUri),
currentPaused = !playback.isPlaying,
```

两文件需 `import com.mplayer.local.playback.isCurrentTrack`（顶层扩展函数的 import）。

- [ ] **Step 4: MainActivity 两处路由传 playback**

L123 `LibraryScreen(...)` 与 L152 `PlaylistDetailScreen(...)` 各加 `playback = playback`。

- [ ] **Step 5: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL，全部单测通过（含 Task 1 的 7 个新用例）。

- [ ] **Step 6: Commit**（先向用户确认清单）

```bash
git add app/src/main/java/com/mplayer/local/MainActivity.kt app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt app/src/main/java/com/mplayer/local/ui/playlist/PlaylistDetailScreen.kt
git commit -m "feat: 曲库/歌单列表接线当前播放高亮"
```

### Task 4: 真机验收

**Files:** 无代码改动（构建 + 安装 + 验收）。

- [ ] **Step 1: 构建 debug 包**

Run: `.\gradlew.bat :app:assembleDebug`
Expected: BUILD SUCCESSFUL。

- [ ] **Step 2: 安装到手机**

Run: `adb -s adb-aa1486b-bSgkbH._adb-tls-connect._tcp install -r app/build/outputs/apk/debug/app-debug.apk`（覆盖安装，数据保留）。

- [ ] **Step 3: 验收清单**（用户手机操作，逐条确认）

1. 曲库点任一行 → 该行序号变 ▶、标题加粗；点别行 → 高亮随动。
2. 暂停（迷你条或通知栏）→ 该行指示符变 ‖，仍高亮。
3. 歌手/专辑/文件夹进二级页播放 → 高亮生效。
4. 搜索命中当前曲 → 高亮生效。
5. 歌单详情页点行播放 → 高亮生效（含 [移出] trailing 共存）。
6. 「在线」Tab 播放在线曲后回乐库 → 无任何行被误高亮。
7. 长按当前曲行展开删除按钮 → 高亮与展开态共存、无错位。
8. 暗色主题下同样可辨（paper/ink 反转）。
9. 指示符渲染为黑白文本字形，**不得**出现彩色 emoji 形态（`\uFE0E` 防护是否生效；真机若字形不佳，启用 Task 2 的 ASCII 兜底 `>`/`||`）。

- [ ] **Step 4: 验收通过后分支收尾**（合并回 music_only 或保留分支，听用户指示；合回 master 另需确认）
