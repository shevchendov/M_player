package com.mplayer.local.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mplayer.local.data.subsonic.SubsonicDefaults
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 设置/关于页(v0.5.0,黑白线条):
 * 旧多源音源配置随零设置改造删除(设计 §八)——服务器 URL/账号/密码为构建期内置常量,
 * 装上即用,无配置项;页面保留为信息展示(版本 + 内置服务器),避免设置入口指向空页。
 * 密码永不展示;所有安装者共用同一服务器同一账号(设计 §八 知情项)。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
) {
    val c = MplayerTheme.colors
    // context 必须在组合上下文先解析(remember 的计算 lambda 非 @Composable,禁调 LocalContext)
    val context = LocalContext.current
    val versionName = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "—"
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // 顶栏:← 设置
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TapText(
                text = "←",
                style = MplayerType.screenTitle,
                color = c.ink,
                onClick = onBack,
            )
            Text(text = "设置", style = MplayerType.screenTitle, color = c.ink)
        }
        HorizontalRule()

        SectionHeader("关于")
        InfoRow("版本", versionName)
        // 服务器地址(host)可展示(URL 本公开);账密为构建期注入,永不展示
        InfoRow("音乐服务器", if (SubsonicDefaults.isConfigured) SubsonicDefaults.BASE_URL else "未配置")
        InfoRow("配置方式", "内置(装上即用,无需配置)")

        SectionHeader("说明")
        Text(
            text = "在线音乐来自库主自建服务器;所有安装者共用同一账号,仅听歌,无个人数据。" +
                "服务器不可达时,在线内容暂不可用,本地功能不受影响。",
            style = MplayerType.sectionTab,
            color = c.inkDim,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )

        // 底部留白,避免迷你播放条遮挡(对齐曲库/歌单/在线列表)
        Spacer(Modifier.height(BottomListPadding))
    }
}

/** 信息行:左标签右值(单行,超长省略)。 */
@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MplayerType.sectionTab,
            color = MplayerTheme.colors.inkDim,
            modifier = Modifier.padding(end = 16.dp),
        )
        Text(
            text = value,
            style = MplayerType.sectionTab,
            color = MplayerTheme.colors.ink,
            maxLines = 1,
        )
    }
}

/** 分组标题。 */
@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MplayerType.sectionTab,
        color = MplayerTheme.colors.ink,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
