package com.eratw.port.android.hybrid

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ui.design.ShellButton
import com.eratw.port.android.ui.design.ShellPilotChip
import com.eratw.port.android.ui.design.ShellPilotFigure
import com.eratw.port.android.ui.design.ShellPilotGauge
import com.eratw.port.android.ui.design.ShellPilotMeter
import com.eratw.port.android.ui.design.ShellPilotNote
import com.eratw.port.android.ui.design.ShellPilotPanel
import com.eratw.port.android.ui.design.ShellPilotReadout
import com.eratw.port.android.ui.design.ShellPilotSection
import com.eratw.port.android.ui.design.ShellProgress
import com.eratw.port.android.ui.design.ShellStepper
import com.eratw.port.android.ui.design.ShellTag
import com.eratw.port.android.ui.design.ShellTokenSet
import com.eratw.port.android.ui.design.currentShellTokens
import com.eratw.port.android.ui.design.pilotSkinActive

/** 试点片段统一内边距：贴着格线但不压字。 */
private val PILOT_PADDING = 8.dp

/** 片段内主行距（标签 / 读数 / 条之间）。 */
private val PILOT_GAP = 4.dp

/** 片段内紧凑行距（多仪表条之间、信息卡逐行之间）。 */
private val PILOT_GAP_TIGHT = 2.dp

/** 按钮之间的横向间距。 */
private val PILOT_BUTTON_GAP = 8.dp

/** 徽标与其明细之间的横向间距。 */
private val PILOT_BADGE_GAP = 8.dp

/**
 * 试点片段读令牌的唯一口径（SKIN-1 L1）。
 *
 * 五个片段原来各自直读 EratwInk / ShellType 常量，换皮等于全改一遍；现在统一经
 * [currentShellTokens] 取：没人提供主题时它就是 [com.eratw.port.android.ui.design.DefaultShellTokenSet]
 * （与常量逐项相等，像素不变），[com.eratw.port.android.hybrid.HybridOverlaySlot] 提供了主题时
 * 五个片段一起换过去，片段自己不需要任何新参数。
 *
 * 留一个函数而不是五处各写一行，是为了让「缺省回落」只有一份 —— 两处回落写法迟早会漂。
 *
 * @return 本片段生效的令牌集。
 */
@Composable
private fun pilotTokens(): ShellTokenSet = currentShellTokens()

/**
 * 状态栏试点：属性名 + 数值 + 主比例条，尾随 [HybridFragmentPayload.StatusBar.extraItems]。
 *
 * 主条之后的多仪表（体力 / 气力 / 酒气 / 精神）按等分列紧凑排一行：每列是「标签 + 读数」一行
 * 加一条细比例条。等分列用 Row 的 weight 而不是 FlowRow —— 状态带的高度通常只有一两格，
 * 必须保证各仪表横排在同一行，不能折行把主条挤出可见区（溢出会被 slot 裁掉）。
 *
 * 颜色与字阶全部来自令牌集（墨色仍只由 [com.eratw.port.android.ui.EratwInk] 提供，本文件不写字面色值）。
 *
 * ## SKIN-1 L3：整屏重排版式
 * 本片段只做分流：试点屏 + 现代档走 [PilotStatusBarCard] 的卡面版式，其余一律回落到
 * [ClassicStatusBar] 的旧版式。两条路互斥且**旧版式一行未改** —— 经典档（以及宿主还没带
 * 屏指纹时）出的仍是改造前的像素。
 */
@Composable
fun HybridStatusBarFragment(payload: HybridFragmentPayload.StatusBar) {
    if (pilotSkinActive()) {
        PilotStatusBarCard(payload = payload)
        return
    }
    ClassicStatusBar(payload = payload)
}

/** 状态栏的整屏重排版式（只在该屏被判定为试点屏且主题为现代档时生效），令牌自读。 */
@Composable
private fun PilotStatusBarCard(payload: HybridFragmentPayload.StatusBar) {
    val tokens = pilotTokens()
    ShellPilotPanel {
        ShellPilotSection(title = payload.title)
        ShellPilotFigure(value = payload.value)
        ShellPilotMeter(progress = payload.progress)
        if (payload.extraItems.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.space.cardGap),
            ) {
                for (item in payload.extraItems) {
                    ShellPilotGauge(
                        label = item.label,
                        readout = item.current.toString() + "/" + item.max.toString(),
                        progress = item.progress,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** 状态栏的经典版式：SKIN-1 改造前的原样布局，像素基线由它保证。 */
@Composable
private fun ClassicStatusBar(payload: HybridFragmentPayload.StatusBar) {
    val tokens = pilotTokens()
    Column(
        modifier = Modifier.fillMaxWidth().padding(PILOT_PADDING),
        verticalArrangement = Arrangement.spacedBy(PILOT_GAP),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = payload.title,
                color = tokens.colors.textDim,
                style = tokens.type.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = payload.value,
                color = tokens.colors.text,
                style = tokens.type.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ShellProgress(
            accent = tokens.colors.accent,
            progress = payload.progress,
            track = tokens.colors.surfaceAlt,
        )
        if (payload.extraItems.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PILOT_BUTTON_GAP),
            ) {
                for (item in payload.extraItems) {
                    ExtraGauge(item = item, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * 状态带里的一格多仪表（标签 + 当前/上限 + 细条），等分列由调用方给。
 *
 * 令牌**自读**（不再由调用方逐层传入）：这是 L3 缺口 ⑤ 的落地 —— 子 Composable 只从组合链拿
 * 令牌，多一个形参就多一种「传错一套值」的写法。
 */
@Composable
private fun ExtraGauge(item: HybridGaugeSpec, modifier: Modifier = Modifier) {
    val tokens = pilotTokens()
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(PILOT_GAP_TIGHT)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = item.label,
                color = tokens.colors.textDim,
                style = tokens.type.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.current.toString() + "/" + item.max.toString(),
                color = tokens.colors.textMuted,
                style = tokens.type.label,
                maxLines = 1,
            )
        }
        ShellProgress(
            accent = tokens.colors.warn,
            progress = item.progress,
            track = tokens.colors.surfaceAlt,
        )
    }
}

/**
 * 步进器试点：标签 + 当前值 + 减/加双键。
 *
 * 点击不自己改本地状态：两键各自把原版按钮真值交给 [onSubmit]，由原版提交链决定新值，
 * 覆盖层只做显示（单一真值源，避免壳层与引擎各记一份）。步进键的配色/字阶/形状也吃同一套
 * 令牌（[ShellStepper] 经 [currentShellTokens] 自读），所以换皮时键面与读数一起变。
 *
 * ## SKIN-1 L3：整屏重排版式
 * 现代档走 [PilotStepperCard]（标签/读数一行 + 比例条 + 右对齐步进键），经典档走
 * [ClassicStepper] 的旧版式。两档共用同一个 [onStep] 与同一份读数文本 —— 提交语义只写一遍，
 * 重排不会漂出第二套行为。
 */
@Composable
fun HybridStepperFragment(payload: HybridFragmentPayload.Stepper, onSubmit: (String) -> Unit) {
    val valueText = if (payload.max > 0) {
        payload.value.toString() + " / " + payload.max.toString()
    } else {
        payload.value.toString()
    }
    val onStep: (Int) -> Unit = { next ->
        when {
            next < payload.value && payload.decreaseToken.isNotBlank() ->
                onSubmit(payload.decreaseToken)
            next > payload.value && payload.increaseToken.isNotBlank() ->
                onSubmit(payload.increaseToken)
        }
    }
    if (pilotSkinActive()) {
        PilotStepperCard(payload = payload, valueText = valueText, onStep = onStep)
        return
    }
    ClassicStepper(payload = payload, valueText = valueText, onStep = onStep)
}

/** 步进器的整屏重排版式：读数 + 比例条收进卡面，步进键右对齐。令牌自读。 */
@Composable
private fun PilotStepperCard(
    payload: HybridFragmentPayload.Stepper,
    valueText: String,
    onStep: (Int) -> Unit,
) {
    val gauge = if (payload.max > 0) payload.value.toFloat() / payload.max.toFloat() else null
    ShellPilotPanel {
        ShellPilotReadout(label = payload.label, value = valueText)
        if (gauge != null) {
            ShellPilotMeter(progress = gauge)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            ShellStepper(
                value = payload.value,
                min = payload.min,
                max = payload.max,
                onChange = onStep,
            )
        }
    }
}

/** 步进器的经典版式：SKIN-1 改造前的原样布局。 */
@Composable
private fun ClassicStepper(
    payload: HybridFragmentPayload.Stepper,
    valueText: String,
    onStep: (Int) -> Unit,
) {
    val tokens = pilotTokens()
    Column(
        modifier = Modifier.fillMaxWidth().padding(PILOT_PADDING),
        verticalArrangement = Arrangement.spacedBy(PILOT_GAP),
    ) {
        Text(
            text = payload.label,
            color = tokens.colors.textDim,
            style = tokens.type.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (payload.max > 0) {
            ShellProgress(
                accent = tokens.colors.accent,
                progress = payload.value.toFloat() / payload.max.toFloat(),
                track = tokens.colors.surfaceAlt,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = valueText,
                color = tokens.colors.text,
                style = tokens.type.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ShellStepper(
                value = payload.value,
                min = payload.min,
                max = payload.max,
                onChange = onStep,
            )
        }
    }
}
/**
 * 按钮组试点：可选分组标题 + 多行流式排布；主行动实心、次行动描边。
 *
 * 用 [FlowRow] 而不是单个 Row：原版 SHOW_SHOP / SHOW_USERCOM 一屏常有 8–20 颗按钮，
 * 单行放不下会被 slot 直接裁掉（等于丢功能），折行至少让玩家看见并点到。
 * 点击仍然只提交原版按钮真值，覆盖层不执行任何游戏逻辑。
 *
 * 热区与描边色取自令牌集；按钮**配色**（实心/描边两档的内容色）仍归
 * [ShellButton]（那边直读墨色表，本波不动它，见契约 §5 的「需组长接线」）。
 *
 * ## SKIN-1 L3：整屏重排版式
 * 公开片段只做分流：现代档把整组按钮收进 [PilotButtonGroupCard] 的卡面（标题走小节件、
 * 按钮走 [ShellPilotChip]），经典档保持 [ClassicButtonGroup] 的流式直排。提交回调两档同源：
 * 都只是把原版按钮真值交给 [onSubmit]。
 */
@Composable
fun HybridButtonGroupFragment(
    payload: HybridFragmentPayload.ButtonGroup,
    onSubmit: (String) -> Unit,
) {
    if (pilotSkinActive()) {
        PilotButtonGroupCard(payload = payload, onSubmit = onSubmit)
        return
    }
    ClassicButtonGroup(payload = payload, onSubmit = onSubmit)
}

/** 按钮组的整屏重排版式：标题 + 卡面内流式按钮。令牌自读。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PilotButtonGroupCard(
    payload: HybridFragmentPayload.ButtonGroup,
    onSubmit: (String) -> Unit,
) {
    val tokens = pilotTokens()
    ShellPilotPanel {
        if (payload.heading.isNotBlank()) {
            ShellPilotSection(title = payload.heading)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(tokens.space.cardGap),
        ) {
            for (button in payload.buttons) {
                ShellPilotChip(
                    text = button.label,
                    primary = button.primary,
                    onClick = { onSubmit(button.token) },
                )
            }
        }
    }
}

/** 按钮组的经典版式：SKIN-1 改造前的原样流式排布。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClassicButtonGroup(
    payload: HybridFragmentPayload.ButtonGroup,
    onSubmit: (String) -> Unit,
) {
    val tokens = pilotTokens()
    Column(
        modifier = Modifier.fillMaxWidth().padding(PILOT_PADDING),
        verticalArrangement = Arrangement.spacedBy(PILOT_GAP),
    ) {
        if (payload.heading.isNotBlank()) {
            Text(
                text = payload.heading,
                color = tokens.colors.textDim,
                style = tokens.type.section,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(PILOT_BUTTON_GAP),
        ) {
            for (button in payload.buttons) {
                if (button.primary) {
                    Button(
                        onClick = { onSubmit(button.token) },
                        colors = ShellButton.filled(),
                        modifier = Modifier.heightIn(min = tokens.space.rowMinHeight),
                    ) {
                        Text(text = button.label, style = tokens.type.label, maxLines = 1)
                    }
                } else {
                    OutlinedButton(
                        onClick = { onSubmit(button.token) },
                        colors = ShellButton.outlined(),
                        border = ShellButton.border(tone = tokens.colors.border),
                        modifier = Modifier.heightIn(min = tokens.space.rowMinHeight),
                    ) {
                        Text(text = button.label, style = tokens.type.label, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * 信息卡试点：只读文本块（不接点击，也不抢焦点）。
 *
 * 现代档把标题提成小节（分区色 + 竖条），逐行文本降为 [ShellPilotNote] 次文行；经典档行序
 * 与字阶原样不动。
 */
@Composable
fun HybridInfoCardFragment(payload: HybridFragmentPayload.InfoCard) {
    if (pilotSkinActive()) {
        PilotInfoCard(payload = payload)
        return
    }
    ClassicInfoCard(payload = payload)
}

/** 信息卡的整屏重排版式：标题提成小节 + 逐行次文。令牌自读。 */
@Composable
private fun PilotInfoCard(payload: HybridFragmentPayload.InfoCard) {
    ShellPilotPanel {
        ShellPilotSection(title = payload.title)
        for (line in payload.lines) {
            ShellPilotNote(text = line)
        }
    }
}

/** 信息卡的经典版式：SKIN-1 改造前的原样行序与字阶。 */
@Composable
private fun ClassicInfoCard(payload: HybridFragmentPayload.InfoCard) {
    val tokens = pilotTokens()
    Column(
        modifier = Modifier.fillMaxWidth().padding(PILOT_PADDING),
        verticalArrangement = Arrangement.spacedBy(PILOT_GAP_TIGHT),
    ) {
        Text(text = payload.title, color = tokens.colors.text, style = tokens.type.body, maxLines = 1)
        for (line in payload.lines) {
            Text(
                text = line,
                color = tokens.colors.textDim,
                style = tokens.type.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 装饰徽标试点：透明层上的一枚小签（DECOR + FORWARD）。
 *
 * 刻意**不用** ShellSurfaceCard：卡片会铺自己的底色，而 DECOR 层必须让下面的原版像素透上来
 * （它只是给现有行加个视觉锚点，不是一块独立面板）。因此这里只有 ShellTag 加可选明细文本，
 * 整块零 clickable、零 pointerInput，点下去照旧落到原版按钮层。
 *
 * 同一理由，SKIN-1 L3 的整屏重排**不覆盖 DECOR 层**：卡面只铺在 PANEL 槽（重排版式的前提是
 * 「这块地方归壳层」），装饰层永远贴着原版像素 —— 所以这个片段不参与 [pilotSkinActive] 分流。
 *
 * 文本全部取自原版屏内文本（由片段载荷带入），不在这里内联任何新玩家可见文案。
 */
@Composable
fun HybridDecorBadgeFragment(payload: HybridFragmentPayload.DecorBadge) {
    val tokens = pilotTokens()
    Row(
        modifier = Modifier.fillMaxWidth().padding(PILOT_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PILOT_BADGE_GAP),
    ) {
        ShellTag(text = payload.label, tone = tokens.colors.warn, tokens = tokens)
        if (payload.detail.isNotBlank()) {
            Text(
                text = payload.detail,
                color = tokens.colors.textMuted,
                style = tokens.type.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
