# 歌单「播放全部」改版 + 返回定位 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 歌单详情页「加入队列」改版为网易云式「播放全部」行（替换队列从第一首播），并补齐从播放页返回时的定位机制。

**Architecture:** 单文件改版（PlaylistDetailScreen.kt）：头行瘦身为两元素 + 新增播放全部行（复用既有 `onPlayTrack(tracks, 0)` 零播放层新代码）+ 照搬乐库 locatePlaying 先例但修正时序 key（`(currentUri, tracks)`）。MainActivity/播放层/VM 零改动。

**Tech Stack:** Kotlin + Jetpack Compose（LazyListState/LaunchedEffect），无 UI 测试基建 → 验证 = 编译 + 全量单测 + 真机验收。

**Spec:** `docs/superpowers/specs/2026-12-08-playlist-play-all-design.md`（R1-R10 规则 + 验收 10 条；执行者两份都读）

## Global Constraints

- 配色铁律：黑白灰直角；播放键用 TapText 文本 `[▶]` 样式（黑白灰，禁彩色圆键）
- I4 铁律：播放全部行放 LazyColumn **之外**（scrollToItem 索引 = 行索引无偏移）
- 中文 KDoc，记录规则编号（R1-R10）
- Kotlin 推断陷阱：if-else 内联 lambda 提具名局部值；条件空渲染规避 Composable lambda 推断缺陷（详情页 [移出] trailing 先例 L169-181）
- 验证命令：`.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`（Select-String 抓 `BUILD|e: `，以 EXIT=$LASTEXITCODE 为准；OnlineViewModelTest 偶发失败复跑即绿）
- 每 Task commit 前列文件清单等用户确认；`PlaylistsViewModel.enqueue()` 保留不删（方法本体无引用后仍可能被测试引用，删除另议——本计划只删 UI 入口）

## Review Focus

1. **定位时序（P0）**：返回时 currentUri 早已就绪、entries Flow 首发稍晚——Effect key 必含 `tracks`，否则首跑空列表不定位且不再重触发 → 钉验收 6/9（Task 2）
2. **替换语义**：正播其它歌时点播放全部，队列被**替换**（非追加）→ 钉验收 3（Task 1）
3. **随机模式**：第一首固定为歌单第一首、后续随机 → 钉验收 2（Task 3）
4. **选区态布局**：播放全部段隐藏后该行只剩右侧 [全选]，左侧空白 → 钉验收 5（Task 1）
5. **嵌套热区**：播放全部行左段 clickable 与 [选择] 独立热区互不劫持 → 钉验收 1/5（Task 1）

---

### Task 1: 播放全部行改版（头行重构 + [选择] 迁移）

**Files:**
- Modify: `app/src/main/java/com/mplayer/local/ui/playlist/PlaylistDetailScreen.kt`

**Interfaces:**
- Consumes: 既有 `onPlayTrack(tracks, 0)`（MainActivity:233 已接 `controller.playTracks`）；`rows`/`tracks` 既有派生（L66-67）
- Produces: 无下游（页面内改版，签名零变化）

- [ ] **Step 1: 标题行瘦身**（L102-110 区域）

删除 `if (!selectMode) { TapText("[加入队列]"...) }` 整段（L111-121），标题行只剩 `←` + 歌单名（M4 注释更新：两元素头部）。KDoc L44-46 同步：「整表加入队列」→「播放全部(R1:替换队列从第一首播,跟随播放模式)」。

- [ ] **Step 2: 新增播放全部行**（HorizontalRule L140 之后、`if (rows.isEmpty())` 之前插入）

```kotlin
// 播放全部行(R1/R3/R9/R10):整行左段可点=替换队列从第一首播;选区态隐藏播放段仅留 [全选](R2,S1 同款)
if (rows.isNotEmpty()) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clip(CircleShape /*不用——直角铁律,见下*/).clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onPlayTrack(tracks, 0) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "▶", style = MplayerType.screenTitle, color = c.ink)
            Text(
                text = " 播放全部",
                style = MplayerType.trackTitle,
                color = c.ink,
                maxLines = 1,
            )
            Text(
                text = " · ${tracks.size} 首", // R10:可播曲目数
                style = MplayerType.sectionTab,
                color = c.inkDim,
            )
        }
        TapText(
            text = if (selectMode) "[全选]" else "[选择]",
            style = MplayerType.sectionTab,
            color = c.ink,
            onClick = {
                if (!selectMode) {
                    selectMode = true
                } else if (selectedIds.size == tracks.size) {
                    selectedIds = emptySet() // D6:全选再点=清空
                } else {
                    selectedIds = tracks.map { it.id }.toSet()
                }
            },
        )
    }
    HorizontalRule()
}
```

> **实现注（直角铁律修正）**：上例 `clip(CircleShape)` 是占位错误——**删掉 clip**，左段 Row 只用 `Modifier.weight(1f).clickable(...)`（无圆角无背景）。indication = null 对齐详情页既有风格（乐库 [选择] TapText 默认带 indication，此处行级点击用 null 静默即可，二者取一按真机观感，倾向 null）。
> 原 L123-138 标题行内的 [选择] TapText **整段删除**（迁移至播放全部行内，逻辑原样）。M4 注释（空歌单无 [选择]）由 `if (rows.isNotEmpty())` 天然承载。
> import 需补：`androidx.compose.foundation.clickable`、`androidx.compose.foundation.interaction.MutableInteractionSource`、`androidx.compose.runtime.remember`（已有）核对补缺。

- [ ] **Step 3: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿（OnlineViewModelTest 偶发复跑即绿）

- [ ] **Step 4: Commit**（列清单等确认）：`feat: 歌单详情播放全部行(替换队列从第一首播,加入队列入口删除)`

### Task 2: 返回定位（修正时序 key）

**Files:**
- Modify: `app\src\main\java\com\mplayer\local\ui\playlist\PlaylistDetailScreen.kt`

**Interfaces:**
- Consumes: `currentTrackIndexIn(tracks, state)`（PlaybackController.kt:89 顶层函数，import `com.mplayer.local.playback.currentTrackIndexIn`）；乐库先例结构（LibraryScreen.kt:552-564）
- Produces: 无下游

- [ ] **Step 1: listState + 定位 Effect**（L61-67 派生区之后插入）

```kotlin
// 返回定位(R6/R7):从播放详情返回时滚到正播的歌;key 含 tracks——返回时 currentUri 早已就绪而
// entries Flow 首发稍晚,仅 key currentUri 会在空列表首跑(-1 不定位)且不再重触发→定位静默失效(复审 P0)
var located by remember { mutableStateOf(false) }
LaunchedEffect(playback.currentUri, tracks) {
    if (located) return@LaunchedEffect
    val i = currentTrackIndexIn(tracks, playback)
    if (i >= 0) {
        listState.scrollToItem(i)
        located = true
    }
}
```

`val listState = rememberLazyListState()` 与 located 同区声明；LazyColumn（L151）加 `state = listState`。

- [ ] **Step 2: 编译 + 全量单测**

Run: `.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL 全绿

- [ ] **Step 3: 自审 + Commit**（列清单等确认）：`feat: 歌单详情返回定位(播放页返回滚到正播歌曲,时序key修正)`

### Task 3: 装机 + 真机验收（10 条，spec 权威）

**Files:** 无代码改动；验证任务。

- [ ] **Step 1: 构建 + 安装 + 启动**（adb `D:\workplace\Software\scrcpy-win64-v5.0.1\scrcpy-win64-v5.0.1\adb.exe`，序列 `adb-aa1486b-bSgkbH._adb-tls-connect._tcp`，掉线时让用户重开无线调试后 `adb connect`）

```
.\gradlew.bat :app:assembleDebug
adb -s <序列> install -r app\build\outputs\apk\debug\app-debug.apk
adb -s <序列> shell "am force-stop com.mplayer.local; monkey -p com.mplayer.local -c android.intent.category.LAUNCHER 1"
```

- [ ] **Step 2: 真机逐条验收**（spec 验收 10 条为准）:

1. 有歌歌单：播放全部行 [▶] 播放全部 · N 首；点击立即从第一首播、迷你条出现、不跳页（整行热区，[选择] 不误触）
2. 随机模式点击：第一首固定歌单第一首、后续随机（顺序模式：顺序播）
3. 正播其它歌时点击：队列被**替换**为歌单曲目
4. 空歌单：无播放全部行，「歌单为空」正常
5. 选区态：播放段隐藏仅剩 [全选]；退选区恢复
6. 歌单点歌 → 播放详情 → 返回：自动滚到正播的歌
7. 正播的歌不在本歌单：返回不定位不报错
8. 定位后切歌：列表不跟随
9. 旋转：重定位一次
10. 黑白灰直角；[移出]/批量选区/迷你条回归无影响

- [ ] **Step 3: 全过后 task-done + 评审包 + fresh 终审 → 用户确认合回 music_only + 推送**
