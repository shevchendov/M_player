# 设计：歌单批量操作（选区模式）

日期：2026-12-07 ｜ 状态：已批准（产品评审 6 缺陷 + 技术评审 13 条发现全部内化）｜ 规模：中等偏大（选区模式跨 4 处列表 + 新底栏组件 + TrackRow 选区变体 + VM 批量方法 + MainActivity 批量弹层托管）
前置：单曲「添加到歌单」已合入 music_only @ a369c13（弹层/收起契约/滑出双按钮可复用）

## 意图

补全歌单整理的批量链路（产品评审一期预留的二期项）：①乐库/搜索/二级页**批量加入歌单**（灌歌场景，单曲链路 20 首要 120+ 次交互）②歌单详情页**批量移出**（大扫除场景）③歌单详情页**批量加入其他歌单**（搬运场景，范围 B 用户拍板 2026-12-07）。

## 决策记录

- **范围 B 一次到位**（用户拍板）：详情页选区栏双动作「[加入其他歌单]」「[移出]」；预拍板规则——**加入其他歌单后不退出选区、清空勾选**（可无缝续接移出，评审者警示的状态机冲突以此规则化解）。
- **进多选用 `[选择]` 文字键**（长按已被滑出删除占用，不可动摇）；退出用 [取消]/返回键。
- **A vs B 评审者推荐 A**，用户选 B——本设计按 B 落地并内化其语义复杂度。
- **技术评审（2026-12-07）13 条全采纳**：C1 详情页行尾 [移出] 选区态隐藏；C2 批量弹层上抛 MainActivity 托管；I1 底栏不加 navigationBarsPadding（防双重内缩）；I2 选区态 contentPadding 增高；I3 幽灵勾选 id 自动修剪；I4 [选择] 头行固定于 LazyColumn 之外；M1-M7 内化进下文对应小节。

## 方案

### 选区模式（通用交互，三处列表共用）

- 入口：列表头部**固定行**（I4：置于 LazyColumn **之外**，Box→Column 结构——作 item[0] 会使 `scrollToItem`/`currentTrackIndexIn` 按 tracks 下标的定位整体 +1 错位，禁止）右缘 `[选择]` TapText，与 Tab 行物理隔离。平铺/二级页/搜索三处由 `LibrarySongList` 内部自动获得；歌单详情页放头部 `[加入队列]` 旁，歌单名 Text 补 `maxLines(1)+ellipsis` 防四元素窄屏溢出（M4）。
- **空列表不出现 [选择]**（LibrarySongList 空态本就不组合该列表，天然满足；详情页 `rows.isEmpty()` 分支需显式隐藏，M4）。
- 选区态：头部 `[选择]` → `[全选]`（评审 D6 必进 MVP；全部已选时再点=清空全部）；行首出现**自绘勾选框**（20dp 直角方框、1dp ink 边框、选中 ink 实心填充——拒绝 Material 圆角对勾）；点行=勾/取消；▶/‖ 播放指示保留原列位（勾选框固定宽，三态列对齐，评审 S2）。
- **选区模式下长按滑出整体禁用**（评审 D2：onLongClick 传 null 走 plain 分支即天然禁用）；进入选区先收起已展开行（`revealedKey = null`，并入收起契约）。
- **详情页选区模式隐藏行尾 [移出]**（C1：与底栏 [移出] 双删除入口并存、行内移出后勾选/计数同步语义无定义；`trailing = if (selectMode) null else …`，移出仅走底栏）。
- **幽灵勾选修剪**（I3）：`LaunchedEffect(tracks) { selection.retainAll(tracks.map { it.id }.toSet()) }`——曲目被外部删除/重扫后选区自动收缩，n/m 恒真实、无悬空写入。
- **选区重置契约**（评审 D5）：搜索词变更（SearchPane 传 `resetKey = query`，`LaunchedEffect(resetKey)` 清空勾选**并退出选区模式**，两者缺一不可）/ 切 Tab（组合销毁天然——选区状态必须 `remember`、**不可 rememberSaveable**，否则切 Tab 回来选区复活，违反 D5）/ 离开页面（天然）。
- **返回键**（评审 D4）：BackHandler 拦截，返回=退选区不退页面。**优先级链注释钉死**：Compose BackHandler 按**注册顺序（=组合顺序）**派发、后注册者优先，链为 MainActivity:74 navigator（最先注册=最低优先）→ LibraryScreen:190 subLevel → 选区（最深层=最高优先）；**MainActivity navigator BackHandler 不得重排到 `when(route)` 之后**（隐式契约，重排即优先级反转且编译期无感知）。搜索页 IME 展开时返回次序：收键盘 → 退选区 → 退搜索页（验收 9）。
- 已选计数：底栏显示 `已选 n/m`（评审 S6）；旋转丢选区（remember 非 saveable，与 revealedKey/located 同款取舍，KDoc 记一句，M5）。

### 底部操作栏（新组件 `ui/components/SelectionBar.kt`）

- 结构：`[已选 n/m] [动作键…] [取消]`，paper 底 + 顶缘 1dp ink 分隔线（直角线条风）。
- **双底栏规则（评审 D1 + I1）**：操作栏叠于迷你条**上方**；**不加 navigationBarsPadding**（根 Box 已 `safeDrawingPadding()` 吃掉导航栏 inset，再加=双重内缩）；仅 `padding(bottom = if (miniBarVisible) MiniPlayerBarHeight + 8.dp else 0.dp)`——8dp 吃迷你条 `shadow(8.dp)`；`miniBarVisible` 由 **MainActivity 算好单点下发**（M7，防 `title != null || queueSize > 0` 三处判定漂移）。
- **列表 contentPadding 联动（I2）**：选区激活时 LazyColumn 底部 contentPadding 增高 `MiniPlayerBarHeight + 8.dp + SelectionBarHeight + 16.dp`，防末行被操作栏遮挡（[全选] 想选的末行必须可点）。
- **写入态（评审 S3 + M1）**：批量写入协程在途 → **仅动作键**禁用 + 文案变 `[写入中…]`（终端风文字态，不转圈）；`[取消]` 与返回键**恒可用**（VM 写入 fire-and-forget 自然完成，无取消态残留）。
- 动作槽位（加分建议 3）：动作键区开放组合槽，乐库页插 `[加入歌单]`、详情页插 `[加入其他歌单]` `[移出]`——同一组件范式，二期扩展不破型。

### 弹层宿主（C2）

- **批量弹层上抛 MainActivity 统一托管**（自家范式：MainActivity:89「单点托管，勿各 Screen 自持」注释；弹层所需 playlists Flow / playlistsModel / toast context 全在 MainActivity 现成；若下沉 LibrarySongList，playlists 要穿三层透传且完成逻辑两处重复）：
  - 新增并行状态 `addSheetTracks: BatchAddRequest?`，`BatchAddRequest(trackIds: List<Long>, onDone: (Int, Int) -> Unit)`——与单曲 `addSheetTrack` **并行、天然互斥**（选区禁滑出 → addSheetTrack 不可能同时置位）；**单曲链路代码零改动**。
  - **B 规则的两种续接语义 = 调用点各自传的 onDone 闭包**：乐库页 onDone={ 退选区 }；详情页 [加入其他歌单] onDone={ 清空勾选、停留选区 }——状态机零特判，这是本设计唯一的状态机跨界点。
- 复用 `AddToPlaylistSheet`（列表点选/新建并加入全兼容）；toast 三分支见下。
- **弹层打开时按返回 = 只关弹层、选区与勾选保留**（ModalBottomSheet 自持窗口消费返回键，选区 BackHandler 不触发；M2，验收 15）。

### 动作语义

| 动作 | 页面 | 行为 | 完成后 |
|---|---|---|---|
| `[加入歌单]` | 乐库/搜索/二级页 | 弹层选歌单 → 批量写入 | 退选区 |
| `[加入其他歌单]` | 歌单详情页 | 同上（含当前歌单自身=全 no-op，语义无害） | **不退选区、清空勾选**（预拍板规则，经 onDone 闭包表达） |
| `[移出]` | 歌单详情页 | 批量删条目（曲留在乐库） | 退选区（S4 停留选区记二期） |

- **toast 文案表（评审 D3 三分支，硬性契约）**：全部新增「已加入 N 首到〈歌单名〉」；部分重复「已加入 X 首，Y 首已存在」；全部已存在「〈歌单名〉已包含所选 N 首」。移出：「已移出 N 首」。
- 详情页选区模式隐藏头部 `[加入队列]`（产品评审 S1，防四元素窄屏挤压）；`[选择]` 键在 rows 非空时才显示（M4）。

### VM 批量方法（数据层零新建表）

- `addTracks(playlistId, trackIds): Pair<Int, Int>`（suspend，M6；**终审 I-2 落地口径**：未显式 @Transaction——insertAll 为单次 DAO 调用，Room 对批量 @Insert 自动包事务无半写；查重-插入窗口的并发漏网由复合主键（playlistId+trackId）+ REPLACE 兜底为「删旧插新」而非重复行，KDoc 注明自用可接受）：单遍查重+追加，返回 (新增数, 已存在数)——toast 三分支的数据来源。**existed 口径（钉进 KDoc）**：`entriesFor(playlistId)` 取已有 trackId 集 → `added = trackIds.count { it !in existing }`、`existed = trackIds.size - added`；追加 position 从 max+1 连续递增（对齐 addTrack）；输入无重复（乐库选区是 id 集合；详情页 PK 保证同曲单歌单内至多一条）；KDoc 注明 insertAll 为 OnConflictStrategy.REPLACE，预过滤后并发漏网会删旧插新移动 position（自用可接受）。
- `removeTracks(playlistId, trackIds)`（suspend）。
- UI 异步包装（对齐单曲 addToPlaylistAsync 先例，M3）：`addTracksAsync(..., onDone: (Int, Int) -> Unit)`、`removeTracksAsync(..., onDone: () -> Unit)`、`createEmptyAndAddTracksAsync(name, trackIds, onDone: (Int, Int) -> Unit)`（isBlank 前置卫对齐单曲先例）。

### 顺手修（终审 Minor 1/3）

- 弹层「[+新建并加入]」加提交态防抖（`creating` 状态 + onClick 首行 guard，防同帧双击重复建单——批量场景重复 toast 放大该问题）。
- 组件 KDoc 补「按每次出现即新建的假设编写，勿改为常驻组合」。

### Non-goals（记二期）

- 反选、长按区间勾选（评审加分 1：选区模式长按空闲，区间勾选零冲突——二期最值得做）
- 撤销（S5）、移出后停留选区（S4）、勾选行整行反色（加分 2）、队列页批量收歌
- 「已加入」标记（沿用单曲设计 Non-goals，与 toast 解耦二期）

## 验收（真机，19 条）

1. 乐库 `[选择]` → 选区模式：行首勾选框、点行勾/取消、▶/‖ 保留原列位、**长按无滑出**
2. `[全选]` 全勾 → 再点清空；`已选 n/m` 计数随动
3. 勾 3 首 → `[加入歌单]` → 弹层点选 → toast「已加入 3 首到〈名〉」+ 退选区；歌单详情验证 3 首在末尾
4. 部分重复 → toast「已加入 X 首，Y 首已存在」；全重复 → 「〈名〉已包含所选 N 首」
5. 弹层内新建并加入（批量）→ toast + 留原地 + 不跳转；**快速双击新建键只建一个**（防抖）
6. 写入在途：动作键禁用显示 `[写入中…]`，连点无效；**[取消] 与返回键仍可用**
7. 歌单详情 `[选择]` → 勾选 → `[移出]` → toast「已移出 N 首」+ 行消失 + 退选区
8. 歌单详情 `[加入其他歌单]` → 选歌单 → toast + **勾选清空但仍在选区模式**（可续接移出/再选）
9. 返回键 = 退出选区（不退出页面），`[取消]` 同效；搜索页内次序 = 收键盘 → 退选区 → 退搜索页
10. 搜索页勾选后改搜索词 → 选区清空**并退出选区模式**；切 Tab 再回来 → 选区消失
11. 播放中进选区：操作栏在迷你条**上方**，迷你条暂停键仍可点；**无播放时操作栏贴安全区底**
12. **选区态列表滚到底**：末行不被操作栏遮挡、可点选
13. **勾选后曲目被外部删除/重扫**（重扫曲库）：勾选数自动收缩、n/m 恒真实、无幽灵写入
14. **详情页选区模式行尾 [移出] 隐藏**，退出选区恢复
15. **弹层打开时按返回 = 只关弹层**，选区与勾选保留
16. **空歌单/空列表不出现 [选择]**
17. 单曲链路回归：长按滑出双按钮、播放页 `[+ 歌单]` 均不受影响
18. 全程黑白灰：勾选框/操作栏无彩色无 Material 圆角
19. 旋转屏幕：选区丢失（可接受）；重新进入不残留旧选区

## 实施风险 Top3（技术评审点名，计划阶段写死）

1. **双底栏几何**（I1+I2）：safeDrawingPadding 全局 inset、shadow 8dp 余量、选区态 contentPadding 增高——公式按上文写死再上真机
2. **弹层宿主与完成回调链**（C2）：BatchAddRequest.onDone 穿透回选区持有方是唯一状态机跨界点
3. **BackHandler 注册顺序隐式契约**：MainActivity:74 位置注释钉死 + 验收 9 兜底
