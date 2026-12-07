# 设计：播放模式四档循环（顺序/随机/单曲循环）

日期：2026-12-07 ｜ 状态：待批准 ｜ 规模：小变更（底层全有，纯接线）

## 意图与现状

播放器无模式切换入口：队列按顺序播一遍即停。**Media3 底层能力与持久化已全就绪**——`player.repeatMode` / `player.shuffleModeEnabled` 已被 `QueuePersistence` 快照（L101-102）与 `PlaybackService` 恢复（L144-145）覆盖，切档后自动记忆（既有防抖+onDestroy 兜底链路；SIGKILL 直杀有 2s 缺口）。缺的仅是：`PlaybackUiState` 未暴露模式、无 UI 入口、无切换逻辑。

## 决策（用户已拍板）

1. **四档循环**：顺序 → 随机 → 单曲循环 → 回顺序。按钮点一下切下一档（3 档状态循环，第 4 次点击回到起点，故称四档——评审 Minor 1 术语说明）。
2. **入口**：播放详情页控制行**最左键**（`⏮ ⏸ ▶ ⏭` 组左侧），复用 TransportButton 48dp 热区。
3. **视觉**（黑白灰铁律）：顺序档图标 `inkDim` 弱化灰；随机/单曲循环档 `ink` 实色提亮——一眼看出非默认模式开启，与项目 inkDim 弱化惯例（CheckIcon）一致。

## 方案取舍

- **四档（选定）**：覆盖需求且补上单曲循环；不设列表循环 UI 档（REPEAT_MODE_ALL 仍可能经蓝牙等外部控制器写入，由 `from()` 全域映射归一化处理，见技术要点 I1）。
- 两档（仅顺序/随机）：最贴原话但缺循环，队列播完即停的尴尬仍在。
- 三档（顺序/列表循环/随机）：缺单曲循环，听歌场景常用度低于单曲循环。

## 技术要点

- **PlayMode 枚举**（playback 层）：`SEQUENCE / SHUFFLE / REPEAT_ONE`，与 Media3 两正交开关映射：
  - SEQUENCE = repeatMode OFF + shuffle off；SHUFFLE = OFF + shuffle on；REPEAT_ONE = REPEAT_MODE_ONE + shuffle off。
- **全域映射（评审 I1）**：`PlaybackService:101` 按默认授予全量 Player 命令，蓝牙 AVRCP 等外部控制器可设出枚举外的混合态——`from(repeatMode, shuffleOn)` 必须是全函数：`ONE → REPEAT_ONE`（无视 shuffle）；`OFF + shuffle → SHUFFLE`；`ALL → shuffle ? SHUFFLE : SEQUENCE`。TDD 补全域矩阵用例（含 `(1,true)`、`(2,false)`、`(2,true)`）。
- **双写（评审 I2）**：`toPlayerParams(): Pair<Int, Boolean>` 返回**完整参数对**；`cyclePlayMode()` 恒执行 `repeatMode = rm; shuffleModeEnabled = sh` 两写（只写变化项会让 SHUFFLE→REPEAT_ONE 残留 shuffle=true，单曲循环下 next 跳曲）。沿用 `controller ?: return` no-op 惯例。
- **纯函数（TDD）**：`from` / `next()` / `toPlayerParams` 三件套纯 JVM 可测（Player.REPEAT_MODE_* 为编译期内联常量，先例 QueueRestoreTest 裸 0/1/2）；追加两条不变式：轮转闭合（任意档 next×3 回原档）、`from(toPlayerParams(m)) == m` 恒等。
- **PlaybackUiState** 加 `playMode: PlayMode = PlayMode.SEQUENCE`；Controller 的 syncState 无条件执行（L131，onEvents 全量触发），在其中合成 playMode 即可——事件 filter（L132-138 只门控 rebuildQueue）**无需**补 EVENT_REPEAT_MODE_CHANGED（评审 M1：无害但多余）。
- **Controller** 加 `cyclePlayMode()`：轮转 + 双写 player。
- **GlyphIcons** 新增 3 个**线条描边**矢量（评审 M5：遵循 DownloadIcon/CheckIcon 约定——0.12·min 线宽、Butt 端帽、Miter 直角，与实心传输键形成主次层级）：顺序（直线箭头）、随机（交叉双箭头）、单曲循环（环形箭头 + 1）。
- **布局（评审 I3）**：控制行现为 `Row(fillMaxWidth, Arrangement.Center)` 三键，直接追加第 4 键会让播放键右偏 32dp——改 **Box 叠层**：传输三键保持绝对居中，模式键 `Modifier.align(Alignment.CenterStart)` 叠放左侧。
- **持久化/恢复**：零代码改动。模式记忆由既有链路保证：QueuePersistence 监听两事件（2s 防抖）+ `onTaskRemoved`/`onDestroy` 兜底落库——SIGKILL 直接杀进程有 2s 缺口（评审 M4，接受）；恢复瞬间因 connect/restore 并发竞速，图标允许短暂 SEQUENCE 默认态后跳变（评审 M2，不改代码）。

## Non-goals

- 通知栏/蓝牙 AVRCP 模式按钮（Media3 默认 layout 不含，后续需求另议）
- 迷你条与队列页入口（播放页为主入口，够用）
- 列表循环档

## 验收（真机）

1. 控制行最左出现模式键，初始为顺序档（弱化灰直线箭头）；**传输三键仍绝对居中**（Box 叠层布局回归断言，评审 I3/M6）
2. 连点三下轮转回顺序（顺序→随机→单曲循环→顺序），第四下再进随机；图标与颜色随档变化（评审 M7 措辞）
3. 随机档下连点下一曲：播放顺序乱序；连续播放中上一曲回到上一首（评审 M3 限定措辞：经队列页跳曲后不保证）
4. 随机档下开队列页：列表仍显原序，`[正在播放]` 高亮行正确（评审 M6）
5. 单曲循环档：一曲播完自动重来，**进度归零、歌词/标题正常刷新**（REPEAT transition 路径，评审 M6）
6. 顺序档：队列播完停止
7. 切到随机/单曲循环 → **后台划掉 app**（评审 M4：不用 SIGKILL 路径）→ 重新打开 → 模式保持；恢复瞬间允许图标短暂默认态后跳变（评审 M2）
8. 图标无彩色 emoji（自绘矢量天然免疫）
