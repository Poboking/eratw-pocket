package com.eratw.port.android.hybrid

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eratw.port.android.ui.design.DefaultShellTokenSet
import com.eratw.port.android.ui.design.LocalShellTokenSet
import com.eratw.port.android.ui.design.ShellTokenSet
import com.eratw.port.render.api.RenderColorTone
import com.eratw.port.render.api.RenderEmphasis
import com.eratw.port.render.api.RenderShapeScale
import com.eratw.port.render.api.RenderSpaceScale
import com.eratw.port.render.api.RenderTokenSet
import com.eratw.port.render.api.RenderTypeScale

/**
 * 语义令牌 → 具体绘制参数（声明式渲染的单一映射点）。
 *
 * 每次重组由 [declarativeSkin] 现算，不缓存：壳层令牌经 CompositionLocal 提供，切换主题
 * （含每包令牌注入）时必须下一帧就生效。
 */
internal data class DeclarativeSkin(
    val shell: ShellTokenSet,
    val text: Color,
    val accent: Color,
    val surface: Color,
    val muted: Color,
    val border: Color,
    val gap: Dp,
    val space: Dp,
    val typeScale: Float,
    val radius: Dp,
)

/** 读出当前壳层令牌并叠加本包语义档（令牌缺省 = 壳层默认集，绝不用裸色兜底）。 */
@Composable
internal fun declarativeSkin(tokens: RenderTokenSet?): DeclarativeSkin {
    val shell = LocalShellTokenSet.current ?: DefaultShellTokenSet
    val t = tokens ?: RenderTokenSet.DEFAULT
    return DeclarativeSkin(
        shell = shell,
        text = toneColor(shell, t.text),
        accent = toneColor(shell, t.accent),
        surface = shell.colors.surfaceAlt,
        muted = shell.colors.textMuted,
        border = shell.colors.border,
        gap = spaceOf(t.gap),
        space = spaceOf(t.space),
        typeScale = when (t.type) {
            RenderTypeScale.COMPACT -> 0.85f
            RenderTypeScale.BASE -> 1f
            RenderTypeScale.EMPHASIZED -> 1.15f
        },
        radius = shapeOf(shell, t.shape),
    )
}

/** 颜色语义 → 壳层令牌色（缺省档不外溢到裸 ARGB）。 */
private fun toneColor(shell: ShellTokenSet, tone: RenderColorTone): Color = when (tone) {
    RenderColorTone.NEUTRAL -> shell.colors.text
    RenderColorTone.ACCENT -> shell.colors.accent
    RenderColorTone.POSITIVE -> shell.colors.accent
    RenderColorTone.WARNING -> shell.colors.warn
    RenderColorTone.NEGATIVE -> shell.colors.danger
    RenderColorTone.MUTED -> shell.colors.textMuted
}

/** 语义间距档的宿主 dp 表（与 RenderSpaceScale 的 0/4/8/12/16/24 口径对齐）。 */
private val SPACE_STEPS: List<Dp> = listOf(0.dp, 4.dp, 8.dp, 12.dp, 16.dp, 24.dp)

/** 间距档 → dp；越界档钳到两端，作者写错不会把布局撑破。 */
private fun spaceOf(scale: RenderSpaceScale): Dp = SPACE_STEPS[scale.step.coerceIn(0, SPACE_STEPS.lastIndex)]

/** 圆角档 → dp（与 RenderShapeScale 的宿主口径 4/9/14/24 对齐，令牌缺失时回宿主常量）。 */
private fun shapeOf(shell: ShellTokenSet, scale: RenderShapeScale): Dp = when (scale) {
    RenderShapeScale.NONE -> shell.shape.tagRadius
    RenderShapeScale.CHIP -> shell.shape.chipRadius
    RenderShapeScale.CARD -> shell.shape.cardRadius
    RenderShapeScale.SHEET -> shell.shape.sheetRadius
}

/** 强调档 → 壳层字体 token，再乘本包排版缩放（COMPACT / BASE / EMPHASIZED）。 */
internal fun typed(skin: DeclarativeSkin, emphasis: RenderEmphasis): TextStyle {
    val base = when (emphasis) {
        RenderEmphasis.NORMAL -> skin.shell.type.body
        RenderEmphasis.STRONG -> skin.shell.type.section
        RenderEmphasis.CAPTION -> skin.shell.type.caption
        RenderEmphasis.LABEL -> skin.shell.type.label
    }
    return base.copy(
        fontSize = (base.fontSize.value * skin.typeScale).sp,
        lineHeight = (base.lineHeight.value * skin.typeScale).sp,
    )
}

/** 细描边与内边距的具名常量（避免绘制分支里散落字面量尺寸）。 */
internal val HairlineWidth: Dp = 1.dp
internal val TextRowPadding: Dp = 1.dp
internal val ButtonVerticalPadding: Dp = 2.dp
internal val BadgeHorizontalPadding: Dp = 5.dp
internal val BadgeVerticalPadding: Dp = 1.dp
internal val GaugeBarHeight: Dp = 3.dp
internal val GaugeRowGap: Dp = 1.dp
