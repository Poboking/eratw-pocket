package com.eratw.port.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ui.EratwInk

/**
 * 单选行的**内容与分区色**：说明句可选，分区色缺省取全局强调色。
 *
 * 收成一个对象与 [ShellRadioRow] 互补，是为了让调用侧只填「这一行说明什么」，
 * 不再各自拼字号/行高/内距 —— 单选行的外观归设计系统，调用点不许自带一份。
 */
data class ShellRadioRowStyle(
    val supportingText: String? = null,
    val accent: Color = EratwInk.accent(),
)

/**
 * 壳层的**单选列表行**：一组互斥选项共用一副行骨架，整行可点，radio 只负责表达状态。
 *
 * 与 [ShellListRow] 的分工：列表行是「一条可比较的记录」，带描边与独立面板；单选行属于
 * 同一组选择，把每一项再包成一张卡只会让九个字体族在页面上长出九块面板。这里默认透明，
 * 选中只压一层极淡的分区洗色（带补间，切换不硬切），「已选」同时由 radio 的形状状态表达，
 * 不只靠颜色。
 *
 * 交互与可访问性收在一处，调用点不用再记：48dp 最小热区（[ShellSpace.TouchMin]）、
 * [ShellPress] 按压叠色（关涟漪）、键盘焦点描边、`Role.RadioButton`；读屏的分组语义由调用方
 * 的 `selectableGroup()` 提供。主副文案都不钉行数，长译文与系统大字自然折行，不裁切也不省略。
 *
 * 为什么说明句压在标签**下面**而不是右对齐一行：字体覆盖读数这类说明动辄两到三行，
 * 右对齐会把标签挤成单行省略号，玩家读不全「这一族到底缺什么」。
 */
@Composable
fun ShellRadioRow(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ShellRadioRowStyle = ShellRadioRowStyle(),
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val wash by animateColorAsState(
        targetValue = if (selected) ShellTint.wash(style.accent) else Color.Transparent,
        label = "shell-radio-wash",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ShellSpace.TouchMin)
            .clip(ShellShape.Inset)
            .background(wash)
            .background(ShellPress.tint(interactionSource, style.accent))
            .then(
                if (focused) {
                    Modifier.border(BorderStroke(ShellSpace.Hairline, style.accent), ShellShape.Inset)
                } else {
                    Modifier
                },
            )
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = style.accent,
                unselectedColor = EratwInk.textMuted(),
            ),
        )
        Column(modifier = Modifier.weight(1f).padding(start = 8.dp, end = 4.dp)) {
            Text(text = label, color = EratwInk.text(), style = ShellType.Body)
            if (style.supportingText != null) {
                Text(
                    text = style.supportingText,
                    color = EratwInk.textDim(),
                    style = ShellType.Caption,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
