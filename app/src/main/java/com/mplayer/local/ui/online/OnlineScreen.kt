package com.mplayer.local.ui.online

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.data.source.SourceEntry
import com.mplayer.local.data.source.SourceTrack
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.CheckIcon
import com.mplayer.local.ui.components.DownloadIcon
import com.mplayer.local.ui.components.MinTouchSize
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlinx.coroutines.delay

/** toast 单次提示的展示时长(到期自动消费,与设置页「已保存」同款自选实现)。 */
private const val TOAST_DISPLAY_MS = 2000L

/**
 * 在线 Tab 内容区(M3 Task 8):
 * - 顶栏 = 三源选择条(选中方括号实心,未选中置灰,风格同设置页档位切换);
 * - 选中源未配置 → 空态「未配置音源 [去设置]」;
 * - 搜索模式(Jamendo/自定义):搜索框(样式对齐 LibraryScreen)+ 结果列表
 *   (TrackRow 风格纯文字行,canLoadMore 时列表尾「加载更多」);
 * - 行尾三态(仅 canDownload 源,优先级 下载中 > 已下载 > 默认):
 *   ⬇ 未下载(可点下载)→ 百分比 下载中(可点,双击确认取消下载)→
 *   ✓ 已下载(可点,双击确认删除文件;弱化灰,持久登记表);
 * - 浏览模式(WebDAV):当前路径标题 +「↑」上级 + 条目列表(目录行尾「/」,文件点按播放);
 * - 进度轮询:在线页前台每秒经 [OnlineViewModel.refreshProgress] 拉一次系统下载器快照,
 *   离开本组合即自动取消(VM 与下载器仍持有真相,重新进入自动接管);
 * - toast 非空时显示一行提示,出现 2 秒后自动调 [OnlineViewModel.consumeToast] 清除
 *   (LaunchedEffect + delay,单次提示不常驻)。
 */
@Composable
fun OnlinePane(
    model: OnlineViewModel,
    onOpenSettings: () -> Unit = {},
) {
    val state by model.state.collectAsStateWithLifecycle()
    val c = MplayerTheme.colors

    // 进度轮询:纯展示用,每秒一次(VM 内已切 IO);离开在线页随组合自动取消,下载不受影响
    LaunchedEffect(Unit) {
        while (true) {
            model.refreshProgress()
            delay(1000)
        }
    }

    // toast 自动清:内容变化重新计时,显示 2 秒后消费置空
    LaunchedEffect(state.toast) {
        if (state.toast != null) {
            delay(TOAST_DISPLAY_MS)
            model.consumeToast()
        }
    }

    Column(Modifier.fillMaxSize()) {
        // 源选择条:横向可滚动防窄屏溢出(与曲库 Tab 行同手法)
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            state.sourceIds.forEachIndexed { i, id ->
                val selected = id == state.selectedSourceId
                TapText(
                    text = if (selected) "[${state.sourceNames[i]}]" else state.sourceNames[i],
                    style = MplayerType.sectionTab,
                    color = if (selected) c.ink else c.inkDim,
                    onClick = { model.selectSource(id) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
        HorizontalRule()

        if (!model.configured) {
            // 空态:未配置音源 [去设置]
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text = "未配置音源", style = MplayerType.sectionTab, color = c.inkDim)
                TapText(
                    text = "[去设置]",
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    onClick = onOpenSettings,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        } else {
            // toast 一行提示(下载结果等单次反馈)
            state.toast?.let { toast ->
                Text(
                    text = toast,
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                HorizontalRule()
            }

            if (state.browsePath != null) {
                BrowsePane(state = state, model = model)
            } else {
                SearchPane(state = state, model = model)
            }
        }
    }
}

/** 搜索模式:搜索框 + 结果列表(错误一行、加载更多入列尾)。 */
@Composable
private fun SearchPane(state: OnlineUiState, model: OnlineViewModel) {
    val c = MplayerTheme.colors
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = state.query,
                onValueChange = model::setQuery,
                singleLine = true,
                placeholder = {
                    Text(text = "搜索在线音乐", style = MplayerType.sectionTab, color = c.inkDim)
                },
                textStyle = MplayerType.trackTitle.copy(color = c.ink),
                visualTransformation = VisualTransformation.None,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = c.paper,
                    unfocusedContainerColor = c.paper,
                    focusedIndicatorColor = c.ink,
                    unfocusedIndicatorColor = c.inkDim,
                    cursorColor = c.ink,
                ),
                modifier = Modifier.weight(1f),
            )
            TapText(
                text = "[搜索]",
                style = MplayerType.sectionTab,
                color = c.ink,
                enabled = !state.searching, // 搜索中置灰(VM 并发守卫的双保险)
                onClick = model::search,
            )
        }
        HorizontalRule()

        // 错误一行(搜索失败等,null 不占位)
        state.errorMessage?.let { error ->
            Text(
                text = error,
                style = MplayerType.sectionTab,
                color = c.ink,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        if (state.results.isEmpty()) {
            PaneMessage(if (state.searching) "[搜索中…]" else "暂无结果")
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = BottomListPadding),
            ) {
                itemsIndexed(state.results) { i, track ->
                    val key = downloadKeyOf(track)
                    OnlineTrackRow(
                        index = i,
                        track = track,
                        canDownload = model.selectedCanDownload,
                        progressPercent = state.downloadProgress[key],
                        downloaded = key in state.downloadedKeys,
                        onClick = { model.playAt(i) },
                        onDownload = { model.downloadAt(i) },
                        onCancelTap = { model.cancelTap(key) },
                        onDownloadedTap = { model.downloadedTap(key) },
                    )
                    HorizontalRule()
                }
                if (state.canLoadMore) {
                    item(key = "load_more") {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            TapText(
                                text = "[加载更多]",
                                style = MplayerType.sectionTab,
                                color = c.ink,
                                enabled = !state.searching,
                                onClick = model::loadMore,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 浏览模式(WebDAV):当前路径 +「↑」上级 + 条目列表(目录尾「/」,文件点按播放)。 */
@Composable
private fun BrowsePane(state: OnlineUiState, model: OnlineViewModel) {
    val c = MplayerTheme.colors
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TapText(
                text = "↑",
                style = MplayerType.screenTitle,
                color = c.ink,
                onClick = model::browseUp,
            )
            Text(
                text = displayPath(state.browsePath),
                style = MplayerType.trackTitle,
                color = c.ink,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        HorizontalRule()

        state.errorMessage?.let { error ->
            Text(
                text = error,
                style = MplayerType.sectionTab,
                color = c.ink,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        if (state.entries.isEmpty()) {
            PaneMessage("目录为空")
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = BottomListPadding),
            ) {
                // 缺省位置 key:畸形服务器可能返回重复 href,自定义 key 会崩溃;行无记忆态,无需稳定 key
                itemsIndexed(state.entries) { i, entry ->
                    OnlineEntryRow(
                        entry = entry,
                        canDownload = model.selectedCanDownload,
                        progressPercent = state.downloadProgress[entry.path],
                        downloaded = entry.path in state.downloadedKeys,
                        onClick = { model.openEntry(entry) },
                        onDownload = { model.downloadAt(i) },
                        onCancelTap = { model.cancelTap(entry.path) },
                        onDownloadedTap = { model.downloadedTap(entry.path) },
                    )
                    HorizontalRule()
                }
            }
        }
    }
}

/**
 * 在线曲目行(TrackRow 风格纯文字):序号 + 标题/艺术家。行尾三态(优先级 下载中 > 已下载 > 默认):
 * - [progressPercent] 非空 = 下载中:48dp 热区为等宽百分比文本,**可点击取消**
 *   (双击确认,见 [OnlineViewModel.cancelTap] —— 第一击武装,3 秒内第二击执行);
 * - 否则 [downloaded] = 已下载:48dp 盒子居中 [CheckIcon](弱化灰,**可点击删除**,
 *   双击确认,见 [OnlineViewModel.downloadedTap];登记表持久);
 * - 否则默认:⬇ 下载键(纯矢量图标)仅 canDownload 源显示。
 * 固定 48dp 盒子保持行高稳定(标题列 weight(1f) 吸收宽度,无位移)。
 */
@Composable
private fun OnlineTrackRow(
    index: Int,
    track: SourceTrack,
    canDownload: Boolean,
    progressPercent: Int?,
    downloaded: Boolean,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onCancelTap: () -> Unit,
    onDownloadedTap: () -> Unit,
) {
    val c = MplayerTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "%02d".format(index + 1),
            style = MplayerType.trackMeta,
            color = c.inkDim,
            modifier = Modifier.width(28.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MplayerType.trackTitle, color = c.ink, maxLines = 1)
            Text(track.artist ?: "—", style = MplayerType.trackMeta, color = c.inkDim, maxLines = 1)
        }
        if (canDownload) {
            when {
                progressPercent != null -> {
                    // 下载中:等宽百分比,可点击取消(双击确认);48dp 盒子尺寸不变,行高/热区稳定
                    Box(
                        modifier = Modifier
                            .size(MinTouchSize)
                            .clickable(onClick = onCancelTap),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$progressPercent%",
                            style = MplayerType.trackMeta,
                            color = c.ink,
                        )
                    }
                }

                downloaded -> {
                    // 已下载:对勾弱化灰,可点击删除(双击确认,防误触)
                    Box(
                        modifier = Modifier
                            .size(MinTouchSize)
                            .clickable(onClick = onDownloadedTap),
                        contentAlignment = Alignment.Center,
                    ) {
                        CheckIcon(color = c.inkDim, size = 16.dp)
                    }
                }

                else -> {
                    // 下载键:纯矢量图标(⬇ 字形有 emoji 劫持风险,见 GlyphIcons.kt)+ 48dp 热区
                    Box(
                        modifier = Modifier
                            .size(MinTouchSize)
                            .clickable(onClick = onDownload),
                        contentAlignment = Alignment.Center,
                    ) {
                        DownloadIcon(color = c.ink, size = 16.dp)
                    }
                }
            }
        }
    }
}

/**
 * 目录/文件条目行:目录行尾「/」整行下钻;文件点按播放。行尾三态语义同 [OnlineTrackRow]:
 * [progressPercent] 非空 = 下载中(百分比、可点击取消),[downloaded] = 已下载(✓ 弱化灰、
 * 可点击删除),否则默认 ⬇ 下载键。
 */
@Composable
private fun OnlineEntryRow(
    entry: SourceEntry,
    canDownload: Boolean,
    progressPercent: Int?,
    downloaded: Boolean,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onCancelTap: () -> Unit,
    onDownloadedTap: () -> Unit,
) {
    val c = MplayerTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (entry.isDirectory) "${entry.name}/" else entry.name,
            style = MplayerType.trackTitle,
            color = c.ink,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (!entry.isDirectory && canDownload) {
            when {
                progressPercent != null -> {
                    // 下载中:等宽百分比,可点击取消(双击确认);48dp 盒子尺寸不变,行高/热区稳定
                    Box(
                        modifier = Modifier
                            .size(MinTouchSize)
                            .clickable(onClick = onCancelTap),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$progressPercent%",
                            style = MplayerType.trackMeta,
                            color = c.ink,
                        )
                    }
                }

                downloaded -> {
                    // 已下载:对勾弱化灰,可点击删除(双击确认,防误触)
                    Box(
                        modifier = Modifier
                            .size(MinTouchSize)
                            .clickable(onClick = onDownloadedTap),
                        contentAlignment = Alignment.Center,
                    ) {
                        CheckIcon(color = c.inkDim, size = 16.dp)
                    }
                }

                else -> {
                    // 下载键:纯矢量图标(⬇ 字形有 emoji 劫持风险,见 GlyphIcons.kt)+ 48dp 热区
                    Box(
                        modifier = Modifier
                            .size(MinTouchSize)
                            .clickable(onClick = onDownload),
                        contentAlignment = Alignment.Center,
                    ) {
                        DownloadIcon(color = c.ink, size = 16.dp)
                    }
                }
            }
        }
    }
}

/** 路径展示:根目录("")显示为「/」,其余原样。 */
private fun displayPath(path: String?): String =
    when {
        path == null -> "/"
        path.isBlank() -> "/"
        else -> path
    }

@Composable
private fun PaneMessage(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = message, style = MplayerType.sectionTab, color = MplayerTheme.colors.inkDim)
    }
}
