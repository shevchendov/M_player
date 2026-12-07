# 播放模式四档循环 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 播放页控制行最左加模式键，四档循环（顺序→随机→单曲循环），底层 Media3 开关双写，快照自动记忆（既有链路零改动）。

**Architecture:** `PlayMode` 枚举 + 三个纯函数（`playModeFrom` 全域合成 / `next()` 轮转 / `toPlayerParams()` 双写映射，TDD）→ `PlaybackUiState.playMode` 暴露给 UI → `PlaybackController.cyclePlayMode()` 写回 MediaController → `GlyphIcons` 新增 3 个线条描边矢量 → `NowPlayingScreen` Box 叠层布局（传输三键绝对居中 + 模式键 CenterStart）。

**Tech Stack:** Kotlin + Jetpack Compose + Media3；JUnit 纯 JVM 单测（`Player.REPEAT_MODE_*` 为编译期内联常量，先例 QueueRestoreTest 裸 0/1/2）。

**Spec:** `docs/superpowers/specs/2026-12-07-play-modes-design.md`

## Global Constraints

- 配色仅黑白灰：模式键图标只用 `c.ink` / `c.inkDim`，禁止任何彩色。
- 双写铁律：切档恒写 `repeatMode` 与 `shuffleModeEnabled` 两开关（评审 I2——残留 shuffle 会让单曲循环下 next 跳曲）。
- 布局铁律：传输三键（上一曲/播放/下一曲）保持屏幕绝对居中（评审 I3——直接加第 4 键会右偏 32dp）。
- Controller 方法惯例：`controller ?: return` no-op（next/togglePlayPause 同款，PlaybackController.kt:280-287）。
- 无列表循环 UI 档；外部写入的 REPEAT_MODE_ALL 由 `playModeFrom` 归一化（spec I1）。

## Review Focus

1. **双写语义**：单曲循环档下 shuffle 必须为 false（否则 next 跳曲，静默错误）——Task 1 用例 `写回完整参数对` 钉。
2. **全域映射**：混合态 `(ONE,true)/(ALL,false)/(ALL,true)` 不崩溃且语义明确——Task 1 矩阵用例钉。
3. **居中回归**：模式键加入后播放键不偏移——Task 3 Box 叠层 + Task 4 验收 1。
4. **恢复竞速**：connect/restore 并发，图标允许短暂 SEQUENCE 默认态后跳变（spec M2，不改代码）——Task 4 验收 7 注明。
5. **SIGKILL 2s 缺口**：模式记忆靠防抖+onDestroy 兜底——Task 4 验收 7 用「后台划掉」路径，不测 SIGKILL。

---

### Task 0: 功能分支与文档入库

**Files:**
- 已存在: `docs/superpowers/specs/2026-12-07-play-modes-design.md`、本计划文档

- [ ] **Step 1: 确认基线并建分支**

Run: `git branch --show-current; git rev-parse --short HEAD`（应为 `music_only` + `323fa3c`）→ `git checkout -b feat/play-modes`

- [ ] **Step 2: 提交文档**（先向用户确认清单）

```bash
git add docs/superpowers/specs/2026-12-07-play-modes-design.md docs/superpowers/plans/2026-12-07-play-modes.md
git commit -m "docs: 播放模式四档循环的设计与计划"
```

### Task 1: PlayMode 枚举 + 纯函数三件套（TDD）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/playback/PlaybackController.kt`（`isCurrentTrack`/`currentTrackIndexIn` 纯函数区旁；文件已 import `androidx.media3.common.Player`）
- Create: `app/src/test/java/com/mplayer/local/playback/PlayModeTest.kt`

**Interfaces:**
- Consumes: 无（纯逻辑层）。
- Produces: `enum class PlayMode { SEQUENCE, SHUFFLE, REPEAT_ONE }`（带 `fun next(): PlayMode`）；`fun playModeFrom(repeatMode: Int, shuffleOn: Boolean): PlayMode`；`fun PlayMode.toPlayerParams(): Pair<Int, Boolean>`。Task 2/3 按此签名消费。

- [ ] **Step 1: 写失败测试**（TDD RED；全域矩阵 + 两条不变式）

```kotlin
package com.mplayer.local.playback

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/** 播放模式纯函数:全域映射/轮转/双写参数对(spec 评审 I1/I2)。 */
class PlayModeTest {
    // from 全域矩阵:外部控制器(蓝牙 AVRCP)可设出任意混合态
    @Test fun `OFF无shuffle返回SEQUENCE`() = assertEquals(PlayMode.SEQUENCE, playModeFrom(Player.REPEAT_MODE_OFF, false))
    @Test fun `OFF有shuffle返回SHUFFLE`() = assertEquals(PlayMode.SHUFFLE, playModeFrom(Player.REPEAT_MODE_OFF, true))
    @Test fun `ONE无视shuffle返回REPEAT_ONE`() {
        assertEquals(PlayMode.REPEAT_ONE, playModeFrom(Player.REPEAT_MODE_ONE, false))
        assertEquals(PlayMode.REPEAT_ONE, playModeFrom(Player.REPEAT_MODE_ONE, true))
    }
    @Test fun `ALL按shuffle归一化`() {
        assertEquals(PlayMode.SEQUENCE, playModeFrom(Player.REPEAT_MODE_ALL, false))
        assertEquals(PlayMode.SHUFFLE, playModeFrom(Player.REPEAT_MODE_ALL, true))
    }

    @Test fun `轮转顺序`() {
        assertEquals(PlayMode.SHUFFLE, PlayMode.SEQUENCE.next())
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.SHUFFLE.next())
        assertEquals(PlayMode.SEQUENCE, PlayMode.REPEAT_ONE.next())
    }
    @Test fun `轮转闭合_任意档next三回原档`() =
        PlayMode.entries.forEach { m -> assertEquals(m, m.next().next().next()) }

    // 双写语义:参数对必须完整,防残留(spec I2)
    @Test fun `写回完整参数对`() {
        assertEquals(Player.REPEAT_MODE_OFF to false, PlayMode.SEQUENCE.toPlayerParams())
        assertEquals(Player.REPEAT_MODE_OFF to true, PlayMode.SHUFFLE.toPlayerParams())
        assertEquals(Player.REPEAT_MODE_ONE to false, PlayMode.REPEAT_ONE.toPlayerParams())
    }
    @Test fun `恒等_from反演toPlayerParams`() =
        PlayMode.entries.forEach { m ->
            val (rm, sh) = m.toPlayerParams()
            assertEquals(m, playModeFrom(rm, sh))
        }
}
```

- [ ] **Step 2: 跑测试确认 RED**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.playback.PlayModeTest"`
Expected: 编译失败（Unresolved reference 'PlayMode'）——编译错误即 RED。

- [ ] **Step 3: 实现枚举与三函数**（PlaybackController.kt，`currentTrackIndexIn` 之后）

```kotlin
/** 播放模式四档中的三档(UI 消费);与 Media3 两正交开关的映射见 playModeFrom/toPlayerParams。 */
enum class PlayMode {
    SEQUENCE, SHUFFLE, REPEAT_ONE;

    /** 下一档:顺序→随机→单曲循环→顺序。 */
    fun next(): PlayMode = when (this) {
        SEQUENCE -> SHUFFLE
        SHUFFLE -> REPEAT_ONE
        REPEAT_ONE -> SEQUENCE
    }
}

/** 由 player 两开关合成 UI 档位(全函数):ONE 无视 shuffle;shuffle 开 → SHUFFLE(含 ALL+shuffle);余 → SEQUENCE。 */
fun playModeFrom(repeatMode: Int, shuffleOn: Boolean): PlayMode = when {
    repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
    shuffleOn -> PlayMode.SHUFFLE
    else -> PlayMode.SEQUENCE
}

/** 档位写回 player 的完整参数对(repeatMode to shuffleOn):切档时两开关恒双写,防残留。 */
fun PlayMode.toPlayerParams(): Pair<Int, Boolean> = when (this) {
    PlayMode.SEQUENCE -> Player.REPEAT_MODE_OFF to false
    PlayMode.SHUFFLE -> Player.REPEAT_MODE_OFF to true
    PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE to false
}
```

- [ ] **Step 4: 跑测试确认 GREEN**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mplayer.local.playback.PlayModeTest"`
Expected: PASS（8 用例函数 / 18 断言：矩阵 6 + 轮转 3 + 闭合 3 + 参数对 3 + 恒等 3）。

- [ ] **Step 5: Commit**（先向用户确认清单）

```bash
git add app/src/main/java/com/mplayer/local/playback/PlaybackController.kt app/src/test/java/com/mplayer/local/playback/PlayModeTest.kt
git commit -m "feat: PlayMode 档位纯函数(全域映射/轮转/双写参数)+单测"
```

### Task 2: Controller 接线（UiState 暴露 + cyclePlayMode）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/playback/PlaybackController.kt`（PlaybackUiState L26-38 加字段；syncState 约 L355-368 合成；`next()`/`togglePlayPause` 约 L280-287 旁加 `cyclePlayMode`）

**Interfaces:**
- Consumes: Task 1 的 `PlayMode.next()` / `playModeFrom` / `toPlayerParams`。
- Produces: `PlaybackUiState.playMode: PlayMode = PlayMode.SEQUENCE`（UI 只读）；`PlaybackController.cyclePlayMode()`（Task 3 播放页按钮 onClick 调用）。

- [ ] **Step 1: PlaybackUiState 加字段**

`playbackError` 字段后加：

```kotlin
/** 播放模式档位(syncState 由 repeatMode+shuffle 合成;UI 只读,切换走 cyclePlayMode)。 */
val playMode: PlayMode = PlayMode.SEQUENCE,
```

- [ ] **Step 2: syncState 合成 playMode**

在 `syncState()` 的 `copy(...)` 中加一行：`playMode = playModeFrom(controller.repeatMode, controller.shuffleModeEnabled),`（`controller` 引用方式与函数内既有字段读取一致）。syncState 在 onEvents 全量触发（L131 无条件），模式变化必然回传刷新——事件 filter（L132-138 只门控 rebuildQueue）**不需要**动。

- [ ] **Step 3: 实现 cyclePlayMode**（`next()` 旁，同款 no-op 惯例）

```kotlin
/** 切换播放模式(四档轮转);两开关恒双写,防残留(spec 评审 I2)。 */
fun cyclePlayMode() {
    val c = controller ?: return
    val (rm, sh) = state.value.playMode.next().toPlayerParams()
    c.repeatMode = rm
    c.shuffleModeEnabled = sh
}
```

注：若 Kotlin 对 `MediaController` 的 setter 属性语法报「返回值非 Unit」类编译错（MediaController 部分命令方法签名带 Future 返回），改为显式调用 `c.setRepeatMode(rm)` / `c.setShuffleModeEnabled(sh)` 并忽略返回值（fire-and-forget，勿 `.get()` 阻塞主线程）。编译器是最终裁判。

- [ ] **Step 4: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL（PlayModeTest 8 通过，全量单测绿）。

- [ ] **Step 5: Commit**（先向用户确认清单）

```bash
git add app/src/main/java/com/mplayer/local/playback/PlaybackController.kt
git commit -m "feat: 播放模式接线 UiState.playMode + cyclePlayMode 双写"
```

### Task 3: UI 接线（GlyphIcons 3 图标 + 播放页模式键）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/components/GlyphIcons.kt`（文件末尾追加 3 图标）
- Modify: `app/src/main/java/com/mplayer/local/ui/nowplaying/NowPlayingScreen.kt`（控制行 L196-217 改 Box 叠层）

**Interfaces:**
- Consumes: Task 2 的 `state.playMode` / `controller.cyclePlayMode()`；既有 `TransportButton`（NowPlayingScreen.kt L223-228，private 同文件）。
- Produces: `SequenceIcon` / `ShuffleIcon` / `RepeatOneIcon`（签名同 `DownloadIcon(modifier, color = ink, size = Unspecified)`，线条描边风格：0.12·min 线宽、StrokeCap.Butt、StrokeJoin.Miter）。

- [ ] **Step 1: GlyphIcons 加 3 个线条描边矢量**（归一化坐标 (w,h)，风格对齐 CheckIcon L189-201）

- `SequenceIcon`：横杆 `drawLine(0.10w,0.5h → 0.72w,0.5h)` + V 头折线 `moveTo(0.48w,0.24h) lineTo(0.86w,0.5h) lineTo(0.48w,0.76h)`（顺序=直线前进）。
- `ShuffleIcon`：两条对角交叉线 `drawLine(0.08w,0.24h → 0.92w,0.76h)` 与 `drawLine(0.08w,0.76h → 0.92w,0.24h)`，右端各一短箭头头（在 (0.92w,0.76h) 与 (0.92w,0.24h) 处画折线 V 头，指向行进方向）。
- `RepeatOneIcon`：圆弧 `drawArc(startAngle = -90°, sweepAngle = 300°, style = stroke)`（留缺口示循环方向）+ 缺口处箭头头折线 + 中央数字 1（实心细竖条 `drawRect(topLeft = 0.47w,0.32h, size = 0.06w × 0.28h)`，直角硬边风格用矩形示意 1）。

- [ ] **Step 2: NowPlayingScreen 控制行改 Box 叠层**

将控制行 `Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.Center, …)`（L196-217）改为：

```kotlin
Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
    // 模式键:最左,叠层定位(评审 I3:不挤占居中组,传输三键保持绝对居中)
    TransportButton(
        onClick = { controller.cyclePlayMode() },
        modifier = Modifier.align(Alignment.CenterStart),
    ) {
        when (state.playMode) {
            PlayMode.SEQUENCE -> SequenceIcon(color = c.inkDim, size = 24.dp)
            PlayMode.SHUFFLE -> ShuffleIcon(color = c.ink, size = 24.dp)
            PlayMode.REPEAT_ONE -> RepeatOneIcon(color = c.ink, size = 24.dp)
        }
    }
    Row(
        Modifier.align(Alignment.Center),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 既有三键原样搬入(PrevIcon/Play|Pause/NextIcon)
    }
}
```

需 import `PlayMode`（`com.mplayer.local.playback.PlayMode`）；`Alignment`/`Box` 若未 import 则补。图标 24dp（次要键略小于传输键 28dp），颜色按 spec 决策 3（顺序弱化灰、其余实色）。模式键若真机观感贴边，给模式键 modifier 追加 `padding(start = 8.dp)`（评审 Minor 3，验收 1 兜底）。

- [ ] **Step 3: 编译**

Run: `.\gradlew.bat :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL。

- [ ] **Step 4: Commit**（先向用户确认清单）

```bash
git add app/src/main/java/com/mplayer/local/ui/components/GlyphIcons.kt app/src/main/java/com/mplayer/local/ui/nowplaying/NowPlayingScreen.kt
git commit -m "feat: 播放页模式键(四档轮转+Box叠层布局)"
```

### Task 4: 真机验收

- [ ] **Step 1: 构建 + 安装**：`.\gradlew.bat :app:assembleDebug` → `adb -s adb-aa1486b-bSgkbH._adb-tls-connect._tcp install -r app/build/outputs/apk/debug/app-debug.apk`
- [ ] **Step 2: 验收清单**（8 条，见 spec 验收节）：

1. 控制行最左出现模式键，初始顺序档（弱化灰直线箭头）；传输三键仍绝对居中
2. 连点三下回顺序（顺序→随机→单曲循环→顺序），第四下再进随机；图标颜色随档变化
3. 随机档连点下一曲：乱序；连续播放中上一曲回到上一首
4. 随机档开队列页：列表原序，`[正在播放]` 高亮正确
5. 单曲循环档：一曲播完自动重来，进度归零、歌词/标题正常刷新
6. 顺序档：队列播完停止
7. 切到随机/单曲循环 → 后台划掉 app → 重新打开 → 模式保持（允许恢复瞬间图标短暂默认态）
8. 图标无彩色 emoji

- [ ] **Step 3: 通过后分支收尾**（终审 + 合并回 music_only，听用户指示）
