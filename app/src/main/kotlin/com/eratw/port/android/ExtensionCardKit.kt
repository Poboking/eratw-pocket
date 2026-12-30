package com.eratw.port.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ui.design.ShellField
import com.eratw.port.android.ui.design.ShellType
import com.kotera.port.core.policy.NativePluginAssembly
import com.kotera.port.core.compat.NativePluginDescriptor

/**
 * 扩展插件配置面的**可复用前端资产**（PLUGIN-SPLIT-1 / EXT-PLUGIN-UI，2026-12-04）。
 *
 * ## 为什么要有这一层
 *
 * 扩展插件（带可执行代码的包）可以有各自的配置卡，但外观与交互必须**统一**：
 * 同一个设置页里出现三种不同风格的表单，玩家会以为是三个不同功能。这里的四件套是
 * 所有扩展卡共用的骨架，插件专属内容只从 [ExtensionSection] 的 content 槽接进来。
 *
 * ## 与设置页骨架的分工
 *
 * - 本文件不认识任何插件名（铁律 11：壳层只做装配转发）；
 * - 插件 → 面板的分派在 [PluginConfigPanels]；
 * - 未登记专属面板的插件由 [GenericExtensionPanel] 兜底：按清单 `configFields` 出只读
 *   说明，并明确告诉玩家「该扩展暂未提供配置界面」，而不是静默什么都不画。
 *
 * ## 新增一个扩展插件的配置面
 *
 * 1. 在清单 `specs/native-plugins.input.yaml` 声明 `configFields`；
 * 2. 需要专属交互（预设、测试连接、二维码…）才写一个 Composable，并用
 *    [ExtensionSection] / [ExtensionField] / [ExtensionStatusLine] 组装；
 * 3. 在 [PluginConfigPanels] 登记这一行。没有专属交互就什么都不用写，通用面板已兜底。
 */

/** 扩展插件的就绪状态：三档语义固定，颜色由本资产统一决定，插件不得自选。 */
internal enum class ExtensionStatus {
    /** 配置完整、可用。 */
    READY,

    /** 尚未配置（玩家还没填必要字段）。 */
    NEEDS_SETUP,

    /** 配置有误或运行时不可用。 */
    ERROR,
}

/** 分区标题 + 可选说明（扩展卡内每一段都用它起头）。 */
@Composable
internal fun ExtensionSection(title: String, hint: String? = null) {
    Text(text = title, color = UiColors.Text, style = ShellType.Title)
    if (hint != null) {
        Text(text = hint, color = UiColors.TextMuted, style = ShellType.Label)
    }
    Spacer(Modifier.height(6.dp))
}

/**
 * 一行配置字段（标签 + 输入框）。
 *
 * [secret] 只影响输入回显（密码点），**不改变存储**：密钥的加密与摘要在插件自己的
 * 端口里（如 `AndroidPluginKeyVault`），本资产不碰明文。
 */
@Composable
internal fun ExtensionField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    secret: Boolean = false,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        enabled = enabled,
        label = { Text(label, style = ShellType.Caption) },
        textStyle = ShellType.Body,
        colors = ShellField.outlined(),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        // 键盘「完成」要真的收键盘：不收的话下一屏按钮被输入法压着，点上去等于点在键盘上。
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}

/** 状态行：就绪 / 待配置 / 错误，三档颜色统一，文案由插件给。 */
@Composable
internal fun ExtensionStatusLine(status: ExtensionStatus, text: String) {
    val color = when (status) {
        ExtensionStatus.READY -> UiColors.Accent
        ExtensionStatus.NEEDS_SETUP -> UiColors.TextMuted
        ExtensionStatus.ERROR -> UiColors.Warn
    }
    Text(text = text, color = color, style = ShellType.Label, modifier = Modifier.padding(top = 4.dp))
}

/** 底部操作排（测试连接、保存…），与字段区留一道气口。 */
@Composable
internal fun ExtensionActionRow(content: @Composable RowScope.() -> Unit) {
    Spacer(Modifier.height(6.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * 未登记专属面板的扩展插件兜底：展示清单声明的字段清单，并明说「暂无配置界面」。
 *
 * 为什么不是空白：玩家装了扩展、卡里却什么都没有，会判成「这个扩展坏了」。
 * 这里至少让他看到「它声明了哪些配置项」以及「当前版本还没有对应界面」。
 */
@Composable
internal fun GenericExtensionPanel(plugin: NativePluginDescriptor, lang: SettingsLanguage) {
    // lang 由设置页骨架单路传入（SettingsActivity.kt:6295 = text.lang），这里只做纯取词，
    // 不自行读 SharedPreferences / 判 Locale（AGENTS.md §6.3）。
    val text = SettingsStrings.of(lang)
    val fields = NativePluginAssembly.configFieldsOf(plugin)
    ExtensionSection(
        title = plugin.id,
        hint = text.extensionGenericHint,
    )
    if (fields.isEmpty()) {
        ExtensionStatusLine(ExtensionStatus.NEEDS_SETUP, text.extensionGenericEmpty)
    } else {
        fields.forEach { field ->
            val secretTag = if (field.secret) text.extensionFieldSecretTag else ""
            ExtensionStatusLine(
                ExtensionStatus.NEEDS_SETUP,
                "· ${field.id}$secretTag",
            )
        }
    }
}
