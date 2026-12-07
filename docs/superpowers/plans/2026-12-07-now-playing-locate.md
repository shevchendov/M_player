# 返回列表自动定位到正在播放的歌 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 乐库平铺列表与分组二级页在（重新）进入组合时，若列表内有正在播放的行，`scrollToItem` 瞬间定位到该行；搜索页不定位。

**Architecture:** `LibrarySongList` 加 `locatePlaying: Boolean = false` 参数（默认关），进入组合时用 `LaunchedEffect(Unit)` 查当前播放曲在 `tracks` 中的下标并瞬跳。下标查找抽为纯函数（TDD），复用上一功能的 `PlaybackUiState.isCurrentTrack` 匹配。UI 渲染/滚动行为无单测基建（项目惯例），编译 + 真机验收。

**Tech Stack:** Kotlin + Jetpack Compose；JUnit 纯 JVM 单测。

**Spec:** `docs/superpowers/specs/2026-12-07-now-playing-locate-design.md`

## Global Constraints

- 仅进入组合时定位一次；播放中手动滚走后切歌**不跟随**（「打开详情再返回」语义）。
- 搜索页默认关（不传 `locatePlaying`），输入场景零干扰。
- 无播放/在线曲/列表不含当前曲 → 不滚动，无异常跳动。
- commit 前按全局规则向用户列清单确认。

## Review Focus

1. **快照恢复冷启动**：`playback.currentUri` 经 connect+快照恢复异步链就绪，**可能晚于**乐库 Ready（`LibraryUiState` Loading→Ready）——`LaunchedEffect` 的 key 必须含 `playback.currentUri` 且配 `located` 一次性守卫，否则冷启动定位静默失效（首跑 -1 后永不重跑；Task 2 验收 6 钉）。
2. **分组二级页子集下标**：`tracks` 是过滤子集，`scrollToItem(index)` 的 index 必须相对同一列表（`currentTrackIndexIn(tracks, …)` 与 `itemsIndexed(tracks)` 同源，天然一致；Task 2 验收 2 钉）。
3. **返回后手动滚走 + 切歌**：`LaunchedEffect(Unit)` 仅进入组合跑一次，`playback` 后续变化不重触发——验收 5 钉。
4. **scrollToItem 时序**：LaunchedEffect 在组合提交后执行，LazyColumn 对未完成的挂起滚动排队处理，无竞态（Compose 契约，编译+真机验证）。

---

### Task 0: 功能分支与文档入库

**Files:**
- 已存在: `docs/superpowers/specs/2026-12-07-now-playing-locate-design.md`、`docs/superpowers/plans/2026-12-07-now-playing-locate.md`

- [ ] **Step 1: 确认基线并建分支**

Run: `git branch --show-current; git rev-parse --short HEAD`（应为 `music_only` + `b9d3250`）→ `git checkout -b feat/now-playing-locate`

- [ ] **Step 2: 提交设计与计划文档**（先向用户确认清单）

```bash
git add docs/superpowers/specs/2026-12-07-now-playing-locate-design.md docs/superpowers/plans/2026-12-07-now-playing-locate.md
git commit -m "docs: 返回列表定位正在播放歌曲的设计与计划"
```

### Task 1: 定位下标纯函数（TDD）+ 列表接线

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/playback/PlaybackController.kt`（`isCurrentTrack` 旁）
- Create: `app/src/test/java/com/mplayer/local/playback/NowPlayingLocateTest.kt`
- Modify: `app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt`（`LibrarySongList` 签名/内部/两处调用点）

**Interfaces:**
- Consumes: `PlaybackUiState.isCurrentTrack(sourceUri: String?)`（已有）。
- Produces: `fun currentTrackIndexIn(tracks: List<TrackEntity>, state: PlaybackUiState): Int` —— 不在列表返回 -1。

- [ ] **Step 1: 写失败测试**（TDD RED；TrackEntity 构造照抄 LibraryViewModelTest.track 先例）

```kotlin
package com.mplayer.local.playback

import com.mplayer.local.data.db.TrackEntity
import com.mplayer.local.data.db.SourceTag
import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingLocateTest {
    private val LOCAL = "content://media/external/audio/media/9"
    private val state = PlaybackUiState(currentUri = LOCAL)

    private fun track(uri: String) = TrackEntity(
        mediaStoreId = null, sourceUri = uri, title = "t-$uri", artist = "a", album = "al",
        durationMs = 100_000, folderPath = "/Music", dataPath = null,
        sourceTag = SourceTag.LOCAL, addedAt = 1L,
    )

    @Test fun `命中返回下标`() =
        assertEquals(1, currentTrackIndexIn(listOf(track("content://media/external/audio/media/8"), track(LOCAL)), state))

    @Test fun `不在列表返回-1`() =
        assertEquals(-1, currentTrackIndexIn(listOf(track("content://media/external/audio/media/8")), state))

    @Test fun `空列表返回-1`() =
        assertEquals(-1, currentTrackIndexIn(emptyList(), state))

    @Test fun `在线曲不误匹配`() =
        assertEquals(-1, currentTrackIndexIn(listOf(track(LOCAL)), PlaybackUiState(currentUri = "mplayer-src://jamendo/42")))
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.playback.NowPlayingLocateTest"`
Expected: 编译失败（Unresolved reference 'currentTrackIndexIn'）——编译错误即 RED。

- [ ] **Step 3: 实现纯函数**（PlaybackController.kt，`isCurrentTrack` 之后）

```kotlin
/** 当前播放曲在曲目列表中的下标(返回列表定位用);不在列表返回 -1。 */
fun currentTrackIndexIn(tracks: List<TrackEntity>, state: PlaybackUiState): Int =
    tracks.indexOfFirst { state.isCurrentTrack(it.sourceUri) }
```

- [ ] **Step 4: 跑测试确认通过**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.playback.NowPlayingLocateTest"`
Expected: PASS（4 用例）。

- [ ] **Step 5: LibrarySongList 接线**

签名在 `playback` 之后（末尾）加 `locatePlaying: Boolean = false`——放末尾则位置参数调用点漏改会**静默失效**（默认 false），放中间错位会编译报错（反而安全），故必须同时显式核对两处位置调用；`listState` 定义之后加：

```kotlin
// 返回乐库/二级页时定位到正在播放的行(进入组合后首次命中即定位;切歌不跟随,见 spec)
// key 含 playback.currentUri:冷启动快照恢复的 currentUri 晚于乐库 Ready 到达,靠重触发补定位
var located by remember { mutableStateOf(false) }
LaunchedEffect(locatePlaying, playback.currentUri) {
    if (!locatePlaying || located) return@LaunchedEffect
    val i = currentTrackIndexIn(tracks, playback)
    if (i >= 0) {
        listState.scrollToItem(i)
        located = true
    }
}
```
调用侧：乐库平铺（`LibrarySongList(tracks = tracks, …)`）加 `locatePlaying = true`；`GroupTrackListPane` 内位置调用改为 `LibrarySongList(tracks, onPlayTrack, onSongFileDeleted, playback, locatePlaying = true)`；`SearchPane` 内位置调用**不改**（默认 false）。需 import `currentTrackIndexIn`（`remember`/`mutableStateOf`/`getValue`/`setValue` 已在文件 import 区）。

- [ ] **Step 6: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL（全量含 NowPlayingMatchTest 7 + NowPlayingLocateTest 4）。

- [ ] **Step 7: Commit**（先向用户确认清单）

```bash
git add app/src/main/java/com/mplayer/local/playback/PlaybackController.kt app/src/test/java/com/mplayer/local/playback/NowPlayingLocateTest.kt app/src/main/java/com/mplayer/local/ui/library/LibraryScreen.kt
git commit -m "feat: 返回乐库/分组二级页时定位到正在播放的歌"
```

### Task 2: 真机验收

- [ ] **Step 1: 构建 + 安装**：`.\gradlew.bat :app:assembleDebug` → `adb -s adb-aa1486b-bSgkbH._adb-tls-connect._tcp install -r app/build/outputs/apk/debug/app-debug.apk`
- [ ] **Step 2: 验收清单**（用户手机操作）
  1. 乐库滚到靠后的歌播放 → 进播放详情页 → 返回 → 列表瞬跳到正在播行（高亮可见）；顺带从设置页返回验证同机制
  2. 歌手/专辑/文件夹二级页内播放 → 进播放页 → 返回二级页 → 定位生效
  3. 搜索页滚动位置不受影响，返回不跳动
  4. 播放在线曲（在线 Tab）返回乐库 → 列表不异常跳动
  5. 返回后手动滚走 → 切歌 → 列表不被拉回
  6. **冷启动**：播放中杀掉 app 进程 → 重新打开（快照恢复队列）→ 乐库 Ready 后自动定位到正在播行
- [ ] **Step 3: 通过后分支收尾**（合并回 music_only，听用户指示）
