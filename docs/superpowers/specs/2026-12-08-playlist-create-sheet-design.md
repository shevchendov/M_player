# 歌单创建重构：单键 + 弹层 设计文档

> 2026-12-08 · 状态：待用户批准
> 流程：三轮评审已走完——产品经理 ✅ / 技术经理 ✅ / 架构师 ✅（记录见 §7）
> 风格约束：黑白灰直角铁律不变；弹层范式对齐 AddToPlaylistSheet/TrackPickerSheet 先例

## 1. 意图与动机

「新建歌单」本该是一个动作，现状却是三步：顶部常驻输入框输名字 → 在 `[+空歌单]`/`[全部加入]` 二选一 → 建完跳详情。用户裁决：`[全部加入]`「不知道是什么功能」——语义不明的按钮即零心智噪音；常驻输入框把不建单的日子也变成两行占地。重构为「一颗键 → 弹层输名字 → 创建」。

## 2. 目标 / 非目标

**目标**
- G1 歌单 Tab 头部收敛为一颗 `[新建歌单]` 键（原两行占地 → 一行）
- G2 新建 `CreatePlaylistSheet` 弹层：名字输入 + `[创建]` → 建空歌单 → 关层 → 跳详情
- G3 `[全部加入]` UI 移除（场景已被详情页选歌器取代）

**非目标**
- N1 不做建单时选初始曲目（弹层将来可扩，本次不扩）
- N2 不动建完跳详情的现状行为
- N3 不动数据层（DAO/Entity 零变更）

## 3. 规则表

| # | 规则 |
|---|---|
| R1 | 入口 = 歌单 Tab 顶部 `[新建歌单]` 单键（TapText 直角样式，常驻一行，空歌单时同样可见） |
| R2 | 创建弹层 = `CreatePlaylistSheet`（ModalBottomSheet 自持窗口，wrap 内容高度）：标题「新建歌单」+ 名字输入框（placeholder「输入歌单名」，自动聚焦）+ `[创建]` 键；确认 = `createEmptyAsync` → 关层 → `onOpenPlaylist(id)` 跳详情 |
| R3 | `[全部加入]` UI 移除；VM `createWithAllTracksAsync` 包装删除（grep 零引用）；suspend `createWithAllTracks` **保留**（PlaylistDaoTest 两用例引用，与 enqueue 死代码保留判定一致） |
| R4 | 输入约束：空名（isBlank）`[创建]` 禁用；确认防抖（confirming 状态，同帧双击一票否决）；返回键/点外部 = 取消不创建 |
| R5 | 弹层「每次出现即新建」（remember 无 key），输入残留关层即清零 |
| R6 | 黑白灰直角：containerColor=paper、shape=RectangleShape、dragHandle=null、ink 文字，视觉规格照抄两弹层先例 |

## 4. 架构裁决（终审）

- **A1 归属**：`CreatePlaylistSheet` 放 `ui/playlist/`（仅歌单 Tab 消费）；哑组件签名 `(onCreate: (String) -> Unit, onDismiss: () -> Unit)`，创建与跳转由调用方注入，不耦合 ViewModel
- **A2 本地托管豁免（第 3 次）**：弹层仅歌单 Tab 一个入口 + ModalBottomSheet 自持窗口层级无虞 → 详情页内本地托管不违反「单点托管」范式精神（防多入口双实例），豁免显式记录
- **A3 死代码判定统一**：测试引用的留（createWithAllTracks、enqueue 同款），零引用的删（createWithAllTracksAsync）——判定逻辑与既有 Ruling 一致

## 5. 技术要点

- **创建链路零新逻辑**：`createEmptyAsync(name) { onOpenPlaylist(it) }` 现成
- **弹层先例照抄**：sheetState（skipPartiallyExpanded=true）+ RectangleShape + paper + dragHandle=null + confirming 防抖 + 具名局部值规避智能转换
- **输入框自动聚焦**：FocusRequester 挂 modifier（MplayerTextField 透传 modifier ✓）+ LaunchedEffect 请求焦点；IME 顶起已被 TrackPickerSheet 搜索框真机验证
- **高度**：内容两行自适应 wrap，**不抄** 0.9 屏高（那是列表弹层的需求）
- **Kotlin/Compose 陷阱规避**（历史 Ruling）：条件渲染稳定分支；具名局部值；双参默认值 `{ _, _ -> }`

## 6. 影响面

| 文件 | 改动 |
|---|---|
| `ui/playlist/CreatePlaylistSheet.kt` | **新建**（哑组件弹层：输入+创建） |
| `ui/playlist/PlaylistsScreen.kt` | 头部两行 → `[新建歌单]` 单键 + 弹层本地托管 + `createWithAllTracksAsync` 调用点删除 |
| `ui/playlist/PlaylistsViewModel.kt` | 删 `createWithAllTracksAsync`（零引用死代码） |
| MainActivity / DAO / Entity / 详情页 / 测试 | **零改动**（createWithAllTracks suspend + PlaylistDaoTest 原样） |

## 7. 三轮评审记录（规范 2026-12-08）

| 轮次 | 结论 | 要点 |
|---|---|---|
| 产品经理 | 通过 | 痛点 = 三步拆解+语义不明按钮；A 方案；R3 `[全部加入]` 移除裁决 |
| 技术经理 | 通过 | 链路零新逻辑；第 3 弹层先例全；createWithAllTracks suspend 测试引用必留 / Async 包装删 |
| 架构师 | 通过 | A1 归属 / A2 托管豁免第 3 次 / A3 死代码判定统一 |

## 8. 验收清单（真机）

1. 歌单 Tab 头部只有 `[新建歌单]` 一颗键（原输入框/两键消失）
2. 点键弹层：标题+输入框（自动聚焦弹键盘）+`[创建]`
3. 空名 `[创建]` 禁用；输名后亮起
4. `[创建]` → 弹层关 + 跳进新歌单详情（空歌单态）
5. 返回/点外部关闭 → 不创建，重开弹层输入框是空的
6. 弹层内快速双击 `[创建]` 只建一个歌单（防抖）
7. `[全部加入]` 全 app 无入口；乐库/详情页加歌回归无影响
8. 黑白灰直角；迷你条/长按滑出/选区回归无影响
