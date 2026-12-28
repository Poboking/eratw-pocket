package com.eratw.port.android.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.style.TextOverflow

/**
 * 试点屏整屏重制的**卡面套件**（SKIN-1 L3 缺口 ⑤ + 整屏版式，2026-12-02）。
 *
 * ## 与 [ShellSurfaceCard] 的分工
 * [ShellSurfaceCard] 是**常量档**：它硬写 ShellShape / ShellSpace / EratwInk 那批单例，只服务「整个
 * 壳层同拍」的屏（设置页、商店、Mod 卡）。试点屏要的是**同一套版式在两种主题下都成立**，所以这里
 * 每个件都从 [currentShellTokens] 自读：经典档下读到的就是那批单例值（像素与 [ShellSurfaceCard]
 * 阶梯一致），现代档下读到抬高的卡面与大一号的字阶，调用点一行不用改。
 *
 * ## 缺口 ⑤：跨 Composable 令牌
 * 这里的件**一律不收 tokens 参数**（对比 [ShellTag] / [ShellProgress] 那种留了缺省参数的写法）。
 * 理由：试点片段是固定的一棵子树，多一个形参就多一种「传错一套值」的写法，而树的形状不会变；
 * 令牌只经组合链下发一次，深层件自己读，调用点不必逐层透传。唯一被允许传进来的是**语义色**
 * （accent / tone，比如仪表用警示橙），那是「这一格表达什么」而不是「这套皮肤是什么值」。
 *
 * ## 零新色值
 * 本文件不出现任何字面色值，也不直读 EratwInk：颜色只从令牌集来，令牌集的现代档又只重组既有墨色
 * （见 [ModernShellTheme]）。验收用例对这一点有源码形状断言。
 */
@Composable
fun ShellPilotPanel(
    modifier: Modifier = Modifier,
    accent: Color = currentShellTokens().colors.accent,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = currentShellTokens()
    Box(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(tokens.shape.card)
                .background(tokens.colors.surfaceAlt)
                .border(
                    border = BorderStroke(tokens.space.hairline, tokens.colors.border),
                    shape = tokens.shape.card,
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.wash(accent))
                    .padding(
                        start = tokens.space.cardStart,
                        end = tokens.space.cardEnd,
                        top = tokens.space.cardVertical,
                        bottom = tokens.space.cardVertical,
                    ),
                verticalArrangement = Arrangement.spacedBy(tokens.space.cardGap),
                content = content,
            )
        }
        // 左侧分区色带：与 ShellSurfaceCard 同一画法（贴上圆角、整卡高），不额外占行宽。
        Canvas(modifier = Modifier.matchParentSize()) {
            val radius = tokens.shape.cardRadius.toPx()
            val path = Path().apply {
                addRoundRect(
                    RoundRect(0f, 0f, tokens.space.accentBar.toPx(), size.height, radius, radius),
                )
            }
            drawPath(path, accent.copy(alpha = PILOT_STRIPE_ALPHA))
        }
    }
}

/**
 * 卡内小节标题：分区色竖条 + 标题（字阶走 [ShellTokenSet.type] 的 section 档）。
 *
 * @param title 标题文本（由调用方从原版屏内文本取，本件不内联任何玩家可见文案）
 * @param modifier 外层修饰
 * @param accent 分区色，缺省取令牌集的强调色
 */
@Composable
fun ShellPilotSection(
    title: String,
    modifier: Modifier = Modifier,
    accent: Color = currentShellTokens().colors.accent,
) {
    val tokens = currentShellTokens()
    // 色带按标题实际高度自绘，不用 `height(IntrinsicSize.Min)`：小节标题同样会出现在
    // verticalScroll 的 Column 里，内在高度在 minWidth=0 下按每字一行量，可能顶穿 Compose
    // 约束上限（与 ca3cc3bd 同型；MarketPublishUi 结果面板同批收口）。
    val barWidth = tokens.space.accentBar
    val barRadius = tokens.shape.barRadius
    Text(
        text = title,
        color = accent,
        style = tokens.type.section,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                drawRoundRect(
                    color = accent,
                    size = Size(barWidth.toPx(), size.height),
                    cornerRadius = CornerRadius(barRadius.toPx(), barRadius.toPx()),
                )
            }
            .padding(start = barWidth + tokens.space.cardGap),
    )
}

/**
 * 大读数：一排数字单独占一行（字阶走 figure 档，与 ShellType 的读数语义同源）。
 *
 * @param value 读数文本
 * @param modifier 外层修饰
 */
@Composable
fun ShellPilotFigure(value: String, modifier: Modifier = Modifier) {
    val tokens = currentShellTokens()
    Text(
        text = value,
        color = tokens.colors.text,
        style = tokens.type.figure,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * 标签 + 读数的同一行（左次文小字、右大读数）：仪表格与步进器读数都吃这一副。
 *
 * @param label 左侧标签
 * @param value 右侧读数
 * @param modifier 外层修饰
 */
@Composable
fun ShellPilotReadout(label: String, value: String, modifier: Modifier = Modifier) {
    val tokens = currentShellTokens()
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = tokens.colors.textDim,
            style = tokens.type.overline,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(tokens.space.cardGap))
        Text(
            text = value,
            color = tokens.colors.text,
            style = tokens.type.figure,
            maxLines = 1,
        )
    }
}

/**
 * 比例条：轨道也取令牌集（[ShellProgress] 的缺省轨道是常量档，这里换成主题档，换皮时条与卡同拍）。
 *
 * @param progress 进度 0..1，null = 未知总量（匀速扫描带）
 * @param modifier 外层修饰
 * @param tone 条色，缺省取令牌集的强调色（仪表格传警示橙）
 */
@Composable
fun ShellPilotMeter(
    progress: Float?,
    modifier: Modifier = Modifier,
    tone: Color = currentShellTokens().colors.accent,
) {
    val tokens = currentShellTokens()
    ShellProgress(
        accent = tone,
        modifier = modifier,
        progress = progress,
        track = tokens.colors.surfaceAlt,
    )
}

/**
 * 一格仪表（标签 + 当前/上限 + 细条）：多仪表并排时由调用方给 weight 等分。
 *
 * @param label 仪表名
 * @param readout 读数文本（当前/上限）
 * @param progress 进度 0..1，null = 未知
 * @param modifier 外层修饰
 */
@Composable
fun ShellPilotGauge(
    label: String,
    readout: String,
    progress: Float?,
    modifier: Modifier = Modifier,
) {
    val tokens = currentShellTokens()
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(tokens.space.hairline)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                color = tokens.colors.textDim,
                style = tokens.type.overline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = readout,
                color = tokens.colors.textMuted,
                style = tokens.type.label,
                maxLines = 1,
            )
        }
        ShellPilotMeter(progress = progress, tone = tokens.colors.warn)
    }
}

/**
 * 行动芯片：实心 = 主行动、描边 = 次行动；圆角与最小高度都取令牌集。
 *
 * 配色仍归 [ShellButton]（那边直读墨色表，不在本路可写面）：这里只换形状与热区，
 * 于是同一颗按钮在两种主题下都有正确配色，只是圆角/高度跟着皮肤走。
 *
 * @param text 按钮文本（原版按钮真值由调用方决定，本件不产生任何游戏逻辑）
 * @param primary true = 主行动（实心）
 * @param onClick 点击回调（重排层只做显示与转发）
 * @param modifier 外层修饰
 */
@Composable
fun ShellPilotChip(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = currentShellTokens()
    if (primary) {
        Button(
            onClick = onClick,
            colors = ShellButton.filled(),
            shape = tokens.shape.chip,
            contentPadding = ShellButton.CompactPadding,
            modifier = modifier.heightIn(min = tokens.space.rowMinHeight),
        ) {
            Text(text = text, style = tokens.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            colors = ShellButton.outlined(),
            border = ShellButton.border(tone = tokens.colors.border),
            shape = tokens.shape.chip,
            contentPadding = ShellButton.CompactPadding,
            modifier = modifier.heightIn(min = tokens.space.rowMinHeight),
        ) {
            Text(text = text, style = tokens.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * 卡片内的次文行：小字、弱墨色、单行省略（长译文与系统大字的兜底交给裁切）。
 *
 * @param text 行文本
 * @param modifier 外层修饰
 */
@Composable
fun ShellPilotNote(text: String, modifier: Modifier = Modifier) {
    val tokens = currentShellTokens()
    Text(
        text = text,
        color = tokens.colors.textMuted,
        style = tokens.type.label,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** 卡左侧分区色带的实体不透明度：与 ShellSurfaceCard 的旧口径同为 75%（那边是私有常量，改那边须同步）。 */
private const val PILOT_STRIPE_ALPHA = 0.75f
