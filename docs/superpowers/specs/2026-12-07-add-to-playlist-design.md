# 设计：添加到歌单（双入口）

日期：2026-12-07 ｜ 状态：已批准（产品评审 3 缺陷修正 + 计划评审 C2 改道 currentUri 反查，均已回写） ｜ 规模：中等（新弹层组件 + 三层接线 + 播放页 currentUri 反查）

## 意图与现状

歌单数据层**完备但无 UI 入口**：`PlaylistEntryEntity(playlistId, trackId, position)` 关联表、`PlaylistEntryDao`、`PlaylistsViewModel.addTrack()`（追加末尾/已存在 no-op）均已实现；但全 app 没有任何界面能调用 addTrack——歌单只能建、不能加歌。本设计补全「浏览列表时收歌」核心链路。

## 决策（用户已拍板）

**双入口**：滑出区「+歌单」按钮 + 播放页「加入歌单」入口。

## 方案

### 入口一：滑出区双按钮（乐库平铺/分组二级页/搜索页）

- `RevealableRow` 滑出区由单「删除」按钮扩为可选双按钮：新增可选参数 `onAddToPlaylist: (() -> Unit)? = null`（null=仅删除，零破坏），双按钮各 `REVEAL_BUTTON_WIDTH`(64dp) 并排（「+歌单」「删除」）。
- `TrackRow` 加 `onAddToPlaylist: (() -> Unit)? = null` 透传。
- 调用点：`LibrarySongList` 传（乐库平铺/二级页/搜索三入口自动获得）；歌单详情页**不传**（已有移出，语义重复）；在线页不传（在线曲无 TrackEntity）。
- 点击「+歌单」→ 收起滑出 → 弹选歌单层。

### 入口二：播放页「加入歌单」（对当前播放曲）

- **位置（评审缺陷 2 钉死）**：顶栏三键位 `[←]  [+ 歌单]  [≡]`——Box 三层对齐（左右键贴边、中键 `Alignment.Center`，避免 SpaceBetween 三键的等宽假设）。
- 仅本地曲显示（在线曲无 TrackEntity 不可加入）。
- **track 反查链路（计划评审 C2 改道，2026-12-07 用户拍板）**：**不引入 mediaId**——播放/快照/恢复链路零改动。`playback.currentUri` → `trackDao.findByUri`（唯一索引，Daos.kt:84）反查 `TrackEntity`：本地曲 currentUri=sourceUri 精确命中（歌词链路 `MainActivity:114` 已生产验证同款匹配）；在线曲 `mplayer-src:` 伪 uri 查不到 → null 天然排除；杀进程恢复后 currentUri 来自快照 uri → 天然命中。入口显隐用「currentUri 非 `mplayer-src:` 前缀」同步判定（`NowPlayingScreen:74` 同款先例），避免异步加载闪烁。

### 选歌单弹层（新组件 `ui/playlist/AddToPlaylistSheet.kt`）

- Material3 `ModalBottomSheet` 定制为线条美学：`shape = RectangleShape`（直角）、`containerColor = paper`、ink 边框——贴合黑白灰铁律与直角硬边风格。**高度 ~90%**（评审瑕疵 3：50+ 歌单滚动与空态同时受益）。**保留全部逃逸路径**：点遮罩/下滑/返回键均可关闭。
- 结构：标题「添加到歌单」+ 歌单列表（点选即 `addTrack` 后关闭）+ 底部行内新建（`MplayerTextField` 输入名 + `[+新建并加入]`，复用 `createEmptyAsync` 后 `addTrack`）。
- **成功反馈（评审缺陷 1）**：点选/新建并加入成功后，复用既有 Toast 先例提示「已加入〈歌单名〉」，随后关弹层——关层动作有文字确认兜底。
- **新建后去向（评审缺陷 3 钉死）**：`[+新建并加入]` 成功后**关弹层、留在原地、toast 确认**——不跳歌单详情页（收歌流不被跳转打断；与歌单页「新建即跳」是两个场景两种行为）。
- **空态（评审瑕疵 6）**：无歌单时列表区显示一行 inkDim 引导「暂无歌单，在下方输入名字新建」。
- 状态持有（修订）：**MainActivity 统一托管弹层**——`playlistsModel` 本就是 Activity 级单例（MainActivity:70），在 MainActivity 持 `addSheetTrack: TrackEntity?` 状态并渲染唯一弹层实例；乐库行回调与播放页顶栏回调都只 set 该状态。单一弹层 + 单一接线点，避免三处 Screen 各自持状态。
- 已知限制：歌单已含该曲时 `addTrack` 静默 no-op（数据层既有语义），不弹「已存在」提示——MVP 接受（评审认可：终态=期望态，危害趋零；上 toast 后降级为瑕疵，「已加入」标记推二期）。

## Non-goals

- 歌单详情页的滑出加歌入口（二期打包：详情页入口 + 已加入标记）
- 在线曲加歌单（无 TrackEntity）
- 「已加入」标记（需新增 Dao 反查；二期，评审确认与 toast 解耦——toast 解决确认、标记解决状态可见）
- 多选批量加歌（含队列页收歌，二期）

## 验收（真机）

1. 乐库长按行 → 滑出显示「+歌单」「删除」两按钮；点删除行为如旧
2. 点「+歌单」→ 底部弹层列歌单 → 点选 → toast「已加入〈歌单名〉」+ 弹层关闭；开歌单详情页验证该曲在末尾
3. 搜索页、分组二级页同机制生效
4. 播放页顶栏 `[+ 歌单]` 居中显示（仅本地曲）→ 弹层 → 点选 → 加入成功 + toast；在线曲播放时入口不显示
5. 弹层内新建歌单并加入成功：toast 确认、弹层关闭、**不跳转**（留原地）
6. 重复加入同一歌单：无报错无重复条目（no-op）
7. 歌单详情页行滑出仍只有「删除」；在线页行滑出不变
8. 弹层白底黑字直角线条风，无彩色；高度约 90% 屏高
9. **逃逸路径（评审加分建议 3）**：返回键/点遮罩/下滑均可关弹层；关闭后原滑出行已收起
10. 无歌单时弹层显示引导文案「暂无歌单，在下方输入名字新建」，新建并加入可用
11. **恢复场景（C2 方案 b 收益钉住）**：播放本地曲 → 后台划掉 app → 重开恢复队列 → 播放页 `[+ 歌单]` 仍显示且可加入
