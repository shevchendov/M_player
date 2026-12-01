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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mplayer.local.data.source.custom.CustomApiProfile
import com.mplayer.local.ui.components.BottomListPadding
import com.mplayer.local.ui.components.MplayerTextField
import com.mplayer.local.ui.components.TapText
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType
import kotlinx.coroutines.delay

/** 测试连接探测用的源 id(与各 Source 的 id 一致)。 */
private const val SOURCE_JAMENDO = "jamendo"
private const val SOURCE_WEBDAV = "webdav"
private const val SOURCE_CUSTOM = "custom"

/**
 * 设置页(设计草图⑥,黑白线条):三组音源配置(横线分隔)+ 各自测试连接 + 底部保存。
 * 文案全中文;所有可点元素 TapText(48dp 热区);输入框样式对齐 LibraryScreen 搜索框。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    model: SettingsViewModel,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val c = MplayerTheme.colors

    // 「已保存」反馈:点击保存后短暂显示 2 秒(自选短暂,避免常驻挤占测试结果行)
    var savedVisible by remember { mutableStateOf(false) }
    LaunchedEffect(savedVisible) {
        if (savedVisible) {
            delay(2000)
            savedVisible = false
        }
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

        // 分组一:Jamendo(client_id + 测试连接)
        SectionHeader("Jamendo")
        LabeledField(
            label = "Client ID",
            value = state.jamendoClientId,
            onValueChange = model::updateJamendoClientId,
        )
        TestButton(testing = state.testing, onClick = { model.test(SOURCE_JAMENDO) })
        HorizontalRule()

        // 分组二:WebDAV(地址 / 用户名 / 密码 + 测试连接)
        SectionHeader("WebDAV")
        LabeledField(
            label = "服务器地址",
            value = state.webDavUrl,
            onValueChange = model::updateWebDavUrl,
        )
        LabeledField(
            label = "用户名",
            value = state.webDavUser,
            onValueChange = model::updateWebDavUser,
        )
        LabeledField(
            label = "密码",
            value = state.webDavPassword,
            onValueChange = model::updateWebDavPassword,
            password = true,
        )
        TestButton(testing = state.testing, onClick = { model.test(SOURCE_WEBDAV) })
        HorizontalRule()

        // 分组三:自定义音源(地址 + 档位单选 + 测试连接)
        SectionHeader("自定义音源")
        LabeledField(
            label = "接口地址",
            value = state.customApiUrl,
            onValueChange = model::updateCustomApiUrl,
        )
        Row(Modifier.padding(start = 16.dp)) {
            ProfileOption(
                label = "通用",
                selected = state.customApiProfile == CustomApiProfile.GENERIC,
                onClick = { model.updateCustomApiProfile(CustomApiProfile.GENERIC) },
            )
            ProfileOption(
                label = "网易云",
                selected = state.customApiProfile == CustomApiProfile.NETEASE,
                onClick = { model.updateCustomApiProfile(CustomApiProfile.NETEASE) },
            )
        }
        TestButton(testing = state.testing, onClick = { model.test(SOURCE_CUSTOM) })
        HorizontalRule()

        // 状态行:测试结果(一行文本,中文;null 不占位)
        val result = state.testResult
        if (result != null) {
            Text(
                text = result,
                style = MplayerType.sectionTab,
                color = c.ink,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        // 评审修复 A4:http:// 明文传输风险一次性提示
        val hint = state.cleartextHint
        if (hint != null) {
            Text(
                text = hint,
                style = MplayerType.sectionTab,
                color = c.inkDim,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        // 底部:保存 + 已保存反馈
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TapText(
                text = "[保存]",
                style = MplayerType.screenTitle,
                color = c.ink,
                onClick = {
                    model.save()
                    savedVisible = true
                },
            )
            if (savedVisible) {
                Text(
                    text = "已保存",
                    style = MplayerType.sectionTab,
                    color = c.ink,
                    modifier = Modifier.padding(start = 16.dp),
                )
            }
        }

        // 评审修复 S3:底部留白,避免迷你播放条遮挡「保存」(对齐曲库/歌单/在线列表页)
        Spacer(Modifier.height(BottomListPadding))
    }
}

/** 分组标题(「Jamendo」/「WebDAV」/「自定义音源」)。 */
@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MplayerType.sectionTab,
        color = MplayerTheme.colors.ink,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** 输入框:样式对齐 LibraryScreen 搜索框(纸底 + 墨线,monospace);密码型打点遮蔽。
 * 壳层已换共享 [MplayerTextField](焦点获取主动补发 IME 弹出,修复偶发弹不出键盘)。 */
@Composable
private fun LabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    password: Boolean = false,
) {
    MplayerTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(text = label, style = MplayerType.trackMeta, color = MplayerTheme.colors.inkDim) },
        password = password,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    )
}

/** 测试连接按钮:测试中禁用(文案变化 + 置灰),与 VM 的并发守卫双保险。 */
@Composable
private fun TestButton(testing: Boolean, onClick: () -> Unit) {
    TapText(
        text = if (testing) "[测试中…]" else "[测试连接]",
        style = MplayerType.sectionTab,
        color = MplayerTheme.colors.ink,
        enabled = !testing,
        onClick = onClick,
        modifier = Modifier.padding(start = 16.dp),
    )
}

/** 档位单选项:选中加方括号(与顶栏 Tab 选中风格一致),未选中置灰。 */
@Composable
private fun ProfileOption(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = MplayerTheme.colors
    TapText(
        text = if (selected) "[$label]" else label,
        style = MplayerType.sectionTab,
        color = if (selected) c.ink else c.inkDim,
        onClick = onClick,
    )
}
