package com.mplayer.local.ui.components

import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

/**
 * 全 App 统一输入框(Round:IME 补发修复):Material3 [TextField] 壳层,视觉与各站点
 * 原样式逐字相同(paper 底 / ink 焦点线 / inkDim 未焦点线 / ink 光标,trackTitle 文本)。
 *
 * **修复的竞态(用户真机取证)**:点击输入框偶发弹不出输入法 —— 光标已出现(焦点已授予)
 * 但 IME 不显示。根因是系统级「show 请求被吞」:焦点变化触发的自动 showSoftInput 恰逢
 * IME 收起动画窗口(刚收键盘 / 刚提交搜索 / 刚切页面)时被静默丢弃,系统不重试;
 * 第三方输入法(如微信输入法)放大体感。
 *
 * **修复方式**:组件自持 [MutableInteractionSource] 传给 TextField,收集焦点交互 ——
 * 收到 [FocusInteraction.Focus](获得焦点)即经 [LocalSoftwareKeyboardController.show]()
 * **主动补发一次键盘弹出**:
 * - 键盘已弹出 → 系统侧 no-op(幂等,无副作用);
 * - 自动 show 被吞 → 这次补发把键盘救回来。
 * 每次获得焦点都补发(而非只补发一次),覆盖「收起动画窗口期内反复点击」场景。
 *
 * @param password true 时打点遮蔽(密码型);其余场景透传 None。
 * @param singleLine 默认单行(App 内全部输入框均为单行)。
 */
@Composable
fun MplayerTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: (@Composable () -> Unit)? = null,
    label: (@Composable () -> Unit)? = null,
    password: Boolean = false,
    singleLine: Boolean = true,
) {
    val c = MplayerTheme.colors
    val keyboard = LocalSoftwareKeyboardController.current
    // 自持交互源:TextField 把焦点变化以 FocusInteraction 发进来,上方收集器据此补发 show
    val interactions = remember { MutableInteractionSource() }
    LaunchedEffect(interactions) {
        interactions.interactions.collect { interaction ->
            if (interaction is FocusInteraction.Focus) keyboard?.show()
        }
    }
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = singleLine,
        textStyle = MplayerType.trackTitle.copy(color = c.ink),
        placeholder = placeholder,
        label = label,
        visualTransformation =
            if (password) PasswordVisualTransformation() else VisualTransformation.None,
        // 评审修复 A10:密码型关闭联想/学习并声明 Password 键盘语义 —— 遮蔽视觉
        // 之外防第三方输入法把密码当普通文本参与云联想
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) KeyboardType.Password else KeyboardType.Text,
            // 新构造参数 autoCorrectEnabled:Boolean?(null = 平台默认);密码显式关
            autoCorrectEnabled = if (password) false else null,
        ),
        interactionSource = interactions,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = c.paper,
            unfocusedContainerColor = c.paper,
            focusedIndicatorColor = c.ink,
            unfocusedIndicatorColor = c.inkDim,
            cursorColor = c.ink,
        ),
    )
}
