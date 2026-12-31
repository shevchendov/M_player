# 歌单页/详情页长按滑出操作 设计文档

> 2026-12-08 · 状态：待用户批准
> 流程：三轮评审已走完——产品经理 ✅ / 技术经理 ✅ / 架构师 ✅（记录见 §7）
> 风格约束：黑白灰直角铁律不变；交互对齐乐库长按滑出范式（Round B 先例）

## 1. 意图与动机

全局手势统一：乐库已确立「长按行 → 右缘滑出操作按钮」范式，歌单 Tab（常驻 `[改名]` `[删除]`）与歌单详情页（常驻 `[移出]`）是两套并存范式的割裂——常驻破坏性按钮是永久视觉噪音 + 误触面。统一后平时零占位、破坏性操作收纳进手势、单删/批量分工更清晰（单删 = 长按，批量 = 选区，与乐库同款）。

## 2. 目标 / 非目标

**目标**
- G1 歌单 Tab 行：长按滑出 `[改名]` `[删除]`，常驻按钮移除
- G2 详情页曲目行：长按滑出 `[移出]`，常驻 trailing 移除
- G3 收起契约对齐乐库（单行展开/点行收起/滚动收起/背景点按收起 + 本轮 2 个增项）
- G4 详情页单首移出补 toast「已移出」（乐库删除有 toast，现行内移出是当时省略）

**非目标**
- N1 不做详情页行级 `[+歌单]`（乙方案否决：与选区能力重复、语义低频；未来需要时 actions 模型天然支持）
- N2 乐库行为零变化（调用点适配语义等价，不趁机加戏）
- N3 不做拖拽排序等新交互

## 3. 规则表

| # | 规则 |
|---|---|
| R1 | 歌单 Tab 行：长按滑出 `[改名]` `[删除]`（64dp 双按钮，删除恒居最右缘）；点行进详情语义不变；**展开态点行仅收起**不触发跳转（乐库同款） |
| R2 | 详情页曲目行：长按滑出 `[移出]`（单按钮）；点行试播语义不变；**选区态长按禁用**（D2 裁决，TrackRow 内置零新代码） |
| R3 | 歌单删除两段确认保留：滑出点 `[删除]` → 变 `[确认删除?]` → 再点执行 + 收起；confirmDeleteId 保持 pane 级（行收起后确认态残留无害——再展开仍是确认态，继续点即执行） |
| R4 | 收起契约（乐库四件套 + 2 增项）：①pane 级 revealedKey 单行展开，长按别行切换 ②点展开行仅收起 ③滚动收起 `LaunchedEffect(isScrollInProgress)` ④背景点按收起；增项：⑤详情页进选区自动收起 ⑥歌单 Tab 改名行（editingId）激活时收起滑出 |
| R5 | 改名流程不变：滑出点 `[改名]` → 行切换 rename row（editingId 机制平移）→ `[确定]` 提交 |
| R6 | 详情页单首移出：**无前置确认** + toast「已移出」（移出可重加，破坏面远小于删歌单；乐库单删亦无 app 级前置确认） |
| R7 | 黑白灰直角：复用 RevealButton 视觉规格（64dp、ink 边框、paper 底、ink 文字），零新视觉 |
| R8 | RevealableRow 参数化为 `actions` 列表（rule of three 达标，见 A3），乐库调用点适配**语义等价** |

## 4. 架构裁决（终审）

- **A1 归属**：RevealableRow 参数化留在 `ui/components/`（本位重构，非新建）；actions 模型 = `(label, onClick)` 有序列表，删除类按钮恒居列表尾（保持「最右缘 = 最破坏」的空间语义）；PlaylistRow 单处使用不组件化
- **A2 旧裁决反转显式记录**：TrackRow KDoc「歌单详情不启用长按（歌单记录 ≠ 歌曲文件，Round B）」→ **2026-12-08 用户拍板反转**，理由 = 全局手势统一。记入 KDoc + 本文档，防未来评审困惑
- **A3 rule of three 判定**：与加歌 A3「勾选框不抽」不矛盾——勾选框是视觉规格复制（无行为、第三消费方未至，继续忍）；RevealableRow 是行为组件且第三消费方**已至**（歌单 Tab + 详情页），该抽。一个该忍一个该抽，判定逻辑一致

## 5. 技术要点

- **TrackRow 长按通道现成**：`onLongClick/revealed/onDelete` 参数乐库在用，详情页行直接传参；`selectMode` 时 `rowLongClick=null` 内置（D2 零新代码）
- **RevealableRow 改法 = 方案 C**：`onDelete/onAddToPlaylist` 双可选参数 → `actions: List<RevealAction>`（label + onClick）；乐库 2 个调用点同步适配（`[+歌单][删除]` 双按钮 / `[删除]` 单按钮，语义等价）；编译器兜底找全调用点；KDoc 一并更新。否决方案 B（加可选参数保旧签名）——两套按钮来源并存心智混乱
- **revealedKey 键控**：歌单 Tab 用 `playlist.id`、详情页用 `entry.trackId`（列表内唯一）
- **PlaylistsScreen 增量**：LazyColumn 提 `rememberLazyListState`（现无显式 state，滚动收起需要）；PlaylistRow 加 `@OptIn(ExperimentalFoundationApi::class)` + `combinedClickable`
- **VM 唯一增量**：`removeEntryAsync(playlistId, trackId, onDone)` 包装（现行 `removeEntry` 无完成回调，toast 时序需要；对齐既有 async 包装范式）
- **Kotlin/Compose 陷阱规避**（历史 Ruling）：条件渲染稳定分支；具名局部值替代内联推断；双参函数类型默认值 `{ _, _ -> }`

## 6. 影响面

| 文件 | 改动 |
|---|---|
| `ui/components/TrackRow.kt` | RevealableRow/RevealButton actions 化 + KDoc（A2 反转记录 + 范式说明更新） |
| `ui/library/LibraryScreen.kt` | 调用点适配（1-2 处，语义等价零行为变化） |
| `ui/playlist/PlaylistsScreen.kt` | PlaylistRow 长按化 + revealedKey + 确认平移 + editingId 互斥 + listState |
| `ui/playlist/PlaylistDetailScreen.kt` | 行传长按参 + 删 trailing `[移出]` + revealedKey + 契约 + toast |
| `ui/playlist/PlaylistsViewModel.kt` | +1 方法 `removeEntryAsync` |
| MainActivity / DAO / Entity / 两个弹层 | **零改动** |

## 7. 三轮评审记录（规范 2026-12-08）

| 轮次 | 结论 | 要点 |
|---|---|---|
| 产品经理 | 通过 | 手势统一 P2 成立；裁决①=甲（只 `[移出]`，乙入非目标）；裁决②=删除两段确认保留（破坏面不对称：乐库删文件有系统确认窗兜底，歌单 CASCADE 无兜底）；toast 补齐 |
| 技术经理 | 通过 | RevealableRow 方案 C 参数化；收起契约四件套照抄乐库 + 2 增项；坑点 4 条（listState/OptIn/键控/回归面）；VM +1 包装 |
| 架构师 | 通过 | 裁决 A1-A3；D2 延续零新代码；乐库回归列入验收 |

## 8. 验收清单（真机）

1. 歌单 Tab：行无常驻按钮；长按滑出 `[改名][删除]`；点行进详情（未展开时）
2. 收起契约：展开态点行仅收起；长按别行切换；滚动收起；空白点按收起
3. 改名：滑出点 `[改名]` → 行变输入框 → `[确定]` 改名生效
4. 删除：滑出点 `[删除]` → `[确认删除?]` → 再点删 + 行消失
5. 详情页：行无常驻 `[移出]`；长按滑出 `[移出]`；点行试播不变
6. 移出：点 `[移出]` → 条目消失 + toast「已移出」
7. 选区：进选区展开行自动收起；选区态长按禁用；退选区长按恢复
8. **乐库回归**：长按滑出 `[+歌单][删除]` 行为不变；删除流程（含系统确认窗）不变
9. 黑白灰直角；迷你条/播放全部/加歌入口/定位回归无影响
