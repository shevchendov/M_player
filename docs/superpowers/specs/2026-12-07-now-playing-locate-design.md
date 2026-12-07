# 设计：返回列表自动定位到正在播放的歌（now-playing locate）

日期：2026-12-07 ｜ 状态：已确认（范围：乐库平铺+分组二级页；方式：瞬间定位）

## 意图

上一步做了播放行高亮，但 322 行列表中正在播的行常在屏幕外；且路由是手写 `when(route)` 切换（无 NavHost/SaveableStateHolder），乐库列表离开组合后滚动位置丢失——从播放详情页返回乐库直接弹回顶部。本设计：列表重新进入组合时，若列表内有正在播放的行，自动瞬间滚动定位，与高亮形成完整闭环。

## 行为定义

- 触发：`LibrarySongList` 进入组合时执行一次（`LaunchedEffect(Unit)`；**实现经预评审修正：key 为 `LaunchedEffect(locatePlaying, playback.currentUri)` + `located` 一次性守卫**——冷启动快照恢复的 currentUri 异步晚于乐库 Ready 到达，靠 key 重触发补定位，见计划 Review Focus 1）。覆盖场景：从播放页/设置页返回乐库、切 Tab 回乐库、播放中冷启动（快照恢复队列后乐库自动定位）。
- 定位：`listState.scrollToItem(index)` 瞬跳到该行（无动画，主流播放器惯例；300+ 行距离平滑滚动近似闪屏）。
- 不触发：无播放、在线曲（伪 uri 不匹配）、列表不含当前曲；播放中用户手动滚走后切歌**不跟随**（仅进入组合时定位一次——「打开详情再返回」语义，避免打断浏览）。

## 范围（用户确认）

- 启用：乐库平铺列表、歌手/专辑/文件夹二级页（`GroupTrackListPane`）。
- 不启用：搜索页（找歌输入场景，自动滚动会干扰）——不传参数即默认关闭。

## 决策

- `LibrarySongList` 加参数 `locatePlaying: Boolean = false`（默认关，调用侧按入口开启），内部用已有 `playback` 与 `listState`，匹配复用 Task 1 的 `playback.isCurrentTrack(track.sourceUri)`。
- index 相对传入的 `tracks` 子集，分组二级页的过滤列表同样正确。

## 验收

1. 乐库点第 N 首播放 → 进播放详情页 → 返回 → 列表瞬跳到第 N 行（高亮可见）。
2. 歌手/专辑/文件夹二级页内同样生效。
3. 搜索页返回不发生滚动。
4. 无播放/播在线曲时返回乐库，列表位置不异常跳动。
5. 返回后手动滚走，切歌不把列表拉回来。
