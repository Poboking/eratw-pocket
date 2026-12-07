package com.eratw.port.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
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
 * 壳层的**列表行套件**（2026-11-26 第二轮）：市场包行、已装行、导入读数块共用一副「行」骨架。
 *
 * 为什么不复用 `ShellSurfaceCard`：分节卡表达「一组同类设置」，带分区色带与洗色，是**页面章节**；
 * 列表行表达「一条可比较的记录」，同屏十几条、要能扫读、要能整行点开。两者的圆角、内距、描边与
 * 按压反馈都不同，硬套会让市场页变成长满色带的几百 dp 章节卡。
 *
 * 与 Material 3 的对齐点：行容器取 `surfaceContainer` 级面板底 + `outlineVariant` 发丝边、不投影；
 * 整行可点（`onClick` 非空时），按压走 [ShellPress] 的整块叠色而不是系统涟漪 —— 涟漪是圆形水波，
 * 在这种描边方块行上会溢出一圈，像把边框咬掉一块；叠色只在行内压一档，整行范围不变。
 */
@Composable
fun ShellListRow(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pressSource = remember { MutableInteractionSource() }
    val clickModifier = if (onClick != null) {
        Modifier
            .background(ShellPress.tint(pressSource, EratwInk.text()))
            .clickable(interactionSource = pressSource, indication = null, onClick = onClick)
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ShellShape.Inset)
            .background(EratwInk.panel())
            .border(BorderStroke(1.dp, EratwInk.border()), ShellShape.Inset)
            .then(clickModifier)
            .padding(ShellSpace.RowPadding),
        content = content,
    )
}

/**
 * 行内小徽章（kind / gameId / 版本这类**静态标签**）：只有文字与一圈发丝边，不当按钮用。
 *
 * 与 [ShellTag] 的分工：`ShellTag` 是「状态提醒」（实验性、待处理），会着色抢眼；
 * 本件是「分类读数」，永远中性，同屏出现多枚也不吵。
 */
@Composable
fun ShellListBadge(
    text: String,
    modifier: Modifier = Modifier,
    tone: Color = EratwInk.textMuted(),
) {
    Box(
        modifier = modifier
            .clip(ShellShape.Tag)
            .border(BorderStroke(1.dp, EratwInk.border()), ShellShape.Tag)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = text, color = tone, style = ShellType.Overline)
    }
}

/**
 * 覆盖层 / 对话框里的**小节标签**（替代各处手写的 subhead）：一行小字 + 一条同色细分隔线。
 *
 * 与 [ShellGroupHeader] 的分工：分组头是页面级的（分区色竖条 + 说明句），本件是紧凑面
 * （市场覆盖层、导入弹窗）里「这一段是什么」的最小标记，只占一行。
 */
@Composable
fun ShellRuleLabel(
    text: String,
    modifier: Modifier = Modifier,
    tone: Color = EratwInk.textDim(),
) {
    Column(modifier = modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp)) {
        Text(text = text, color = tone, style = ShellType.Label)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 3.dp)
                .height(1.dp)
                .background(tone.copy(alpha = RULE_ALPHA)),
        )
    }
}

/**
 * 过滤 chip（市场「全部 / 收藏 / 四 kind」这类**筛选项**）：选中态亮底 + 同色描边，未选中发丝边。
 *
 * 选中不只靠底色：描边同色、文字转正文色，读屏靠 `selected` 语义；chip 只表达「筛选/选择」，
 * 不表达「执行」（Material 3 组件语义）。
 *
 * **视觉 32dp / 热区 48dp**：原来片体自身就撑到 `RowMinHeight`，一排四五个方片连起来像一堵砖
 * 墙——片是「一串可扫的档位」，该比按钮矮一档。现在外层仍是 48dp 的可点区（`selectable` 在
 * 外层，`RowMinHeight` 兜底），里面那层视觉片收到 [CHIP_VISUAL_HEIGHT]；按压叠色按外层给的
 * interaction source 画在内层，反馈仍落在片体上而不是整条空地。
 *
 * 选中态用一条时间轴过渡三件事（底、边、字），不让描边先亮而底色硬切——那是「两个控件各动
 * 一半」的观感。语义走 `selectable`：读屏能念出「已选中 / 未选中」，颜色只是第二信号。
 *
 * 2026-12-04 去流光波：选中态原先还叠一层中央径向光晕，现已去掉 —— 光晕在深底上读成
 * 一团脏雾而非「被点亮」。选中改由三层静态信号承担：**淡底 + 半透明同色边 + 正文色字**，
 * 与设置页顶部分区条、卡内档位滑块同口径。
 */
@Composable
fun ShellFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 可选前导字形（收藏=星、已下载=下载）：只在「动作本身有公认图形」的档上挂，不给每枚 chip 配装饰。 */
    glyph: ShellGlyph? = null,
) {
    val borderColor by animateColorAsState(
        // 选中描边压成半透明同色（2026-12-04 去流光波）：满饱和 accent 描一圈边在深底上读成
        // 霓虹灯管，与顶部分区条、卡内滑块两处分段控件不同档，像两套控件。
        targetValue = if (selected) EratwInk.accent().copy(alpha = CHIP_SELECTED_BORDER_ALPHA) else EratwInk.border(),
        animationSpec = ShellMotion.content(),
        label = "shell-chip-border",
    )
    val fillColor by animateColorAsState(
        // 选中底改成极淡 accent 平涂（原先是中性 panelAlt，看着与未选中只差一档灰）。
        targetValue = if (selected) EratwInk.accent().copy(alpha = CHIP_SELECTED_FILL_ALPHA) else EratwInk.panel(),
        animationSpec = ShellMotion.content(),
        label = "shell-chip-fill",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) EratwInk.text() else EratwInk.textMuted(),
        animationSpec = ShellMotion.content(),
        label = "shell-chip-label",
    )
    val pressSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .heightIn(min = ShellSpace.RowMinHeight)
            .selectable(
                selected = selected,
                interactionSource = pressSource,
                indication = null,
                role = Role.Checkbox,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = CHIP_VISUAL_HEIGHT)
                .clip(ShellShape.Chip)
                .background(fillColor)
                .border(BorderStroke(1.dp, borderColor), ShellShape.Chip)
                .background(ShellPress.tint(pressSource, EratwInk.text())),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (glyph != null) {
                    ShellIcon(glyph = glyph, tint = labelColor, size = 14.dp)
                }
                Text(
                    text = text,
                    color = labelColor,
                    style = ShellType.Label,
                )
            }
        }
    }
}

/**
 * 选中 chip 的底与描边透明度（2026-12-04 去流光波）。
 *
 * 与设置页两处分段控件同档（顶部分区条 / 卡内滑块）：底 12% / 边 32%。原先是
 * 「中性灰底 + 满饱和 accent 描边 + 中央径向光晕」三件套，光晕在深底上就是一团脏雾。
 */
private const val CHIP_SELECTED_FILL_ALPHA = 0.12f
private const val CHIP_SELECTED_BORDER_ALPHA = 0.32f

/** 行内缩进分隔线（列表里两条记录之间，比整块描边弱一档）。 */
@Composable
fun ShellRowHairline(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(vertical = 6.dp),
        thickness = 1.dp,
        color = EratwInk.border(),
    )
}

// 小节标签分隔线的实体不透明度：只交代「这一段从哪开始」，不做装饰。
private const val RULE_ALPHA = 0.45f

/** 筛选片的片体高度（视觉层）；外层可点区仍取 [ShellSpace.RowMinHeight]。 */
private val CHIP_VISUAL_HEIGHT = 32.dp
