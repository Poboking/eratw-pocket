package com.eratw.port.android.ui.design

import androidx.compose.animation.core.Easing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val TOUHOU_HEX_VOID = 0xFF0E1413
private const val TOUHOU_HEX_FIELD = 0xFF141C1A
private const val TOUHOU_HEX_PANEL = 0xFF1C2724
private const val TOUHOU_HEX_PANEL2 = 0xFF25322E
private const val TOUHOU_HEX_PANEL3 = 0xFF2E3B37
private const val TOUHOU_HEX_PAPER = 0xFFEDEFE8
private const val TOUHOU_HEX_INK2 = 0xFFB4C2BC
private const val TOUHOU_HEX_INK3 = 0xFF82958E
private const val TOUHOU_HEX_INK4 = 0xFF5C6E68
private const val TOUHOU_HEX_WIRE = 0xFFEDEFE8
private const val TOUHOU_HEX_VERMILION = 0xFFD4442E
private const val TOUHOU_HEX_VERMILION_HI = 0xFFE9694F
private const val TOUHOU_HEX_VITAL = 0xFF8FBF9F
private const val TOUHOU_HEX_AMBER = 0xFFC9A86E
private const val TOUHOU_HEX_SPIRIT = 0xFF7FA6B8
private const val TOUHOU_HEX_ARCANA = 0xFF9A8BB4
private const val TOUHOU_HEX_BLUSH = 0xFFC9909B
private const val TOUHOU_HEX_RUST = 0xFFC06A5C
private const val TOUHOU_HEX_SAGE = 0xFF9FB09A

/**
 * TOUHOU（幻想郷）主题的参考色板（design/ui-touhou.md §4.1，19 个不透明参考色）。
 *
 * 组件不直接写裸色值：换主题仍只经 [ShellTokenSet]，本对象只是 [touhouShellTokenSet]
 * 的具名来源，以及对比度/装饰用途的引用单源。其中 void、panel3、ink4、arcana、blush、sage
 * 六项没有对应的 ShellColorSet 槽位（doc：最小新增字段只加 raised/accentText/info/success），
 * 仅在需要装饰或扩展语义时取用；ink4 仅装饰、禁止当文本色（doc §4.9）。
 *
 * [vermilionWash] 是 §4.1 的派生按压洗色（朱色 × 0.13），与
 * [touhouShellTokenSet] 的 pressAlpha 一致，不是独立的不透明参考色。
 */
object TouhouPalette {

    /** 启动底 / 最底层。 */
    val void: Color = Color(TOUHOU_HEX_VOID)

    /** 页面底 → ShellColorSet.surface。 */
    val field: Color = Color(TOUHOU_HEX_FIELD)

    /** 面板底 → ShellColorSet.surfaceAlt。 */
    val panel: Color = Color(TOUHOU_HEX_PANEL)

    /** 抬升面 / 按钮底 → ShellColorSet.raised。 */
    val panel2: Color = Color(TOUHOU_HEX_PANEL2)

    /** 对话框 / 浮层（doc 建议可复用 raised + wash，无独立槽位）。 */
    val panel3: Color = Color(TOUHOU_HEX_PANEL3)

    /** 主文本 → ShellColorSet.text。 */
    val paper: Color = Color(TOUHOU_HEX_PAPER)

    /** 次文本 → ShellColorSet.textDim。 */
    val ink2: Color = Color(TOUHOU_HEX_INK2)

    /** 三级文本 / 弱标签 → ShellColorSet.textMuted。 */
    val ink3: Color = Color(TOUHOU_HEX_INK3)

    /** 仅装饰（水印、占位），不入文本 token。 */
    val ink4: Color = Color(TOUHOU_HEX_INK4)

    /** 细线源色（border 带 alpha）→ ShellColorSet.border 的色源。 */
    val wire: Color = Color(TOUHOU_HEX_WIRE)

    /** 朱：填充 / 图形（朱印、进度填充、选中条）→ ShellColorSet.accent。 */
    val vermilion: Color = Color(TOUHOU_HEX_VERMILION)

    /** 朱亮：文字焦点 / 链接 / 强调正文 → ShellColorSet.accentText。 */
    val vermilionHi: Color = Color(TOUHOU_HEX_VERMILION_HI)

    /** 按压/选中 wash：朱色 @0.13（与 pressAlpha 同步）。 */
    val vermilionWash: Color = vermilion.copy(alpha = TOUHOU_PRESS_ALPHA)

    /** 生命/成功 → ShellColorSet.success。 */
    val vital: Color = Color(TOUHOU_HEX_VITAL)

    /** 警告/高亮/金钱 → ShellColorSet.warn。 */
    val amber: Color = Color(TOUHOU_HEX_AMBER)

    /** 信息/链接/魔力 → ShellColorSet.info。 */
    val spirit: Color = Color(TOUHOU_HEX_SPIRIT)

    /** 特殊（符卡/特殊状态）参考色，无 ShellColorSet 槽位。 */
    val arcana: Color = Color(TOUHOU_HEX_ARCANA)

    /** 次要强调（工坊/人物标签）参考色，无 ShellColorSet 槽位。 */
    val blush: Color = Color(TOUHOU_HEX_BLUSH)

    /** 危险大图形（危险按钮填充）→ ShellColorSet.danger。 */
    val rust: Color = Color(TOUHOU_HEX_RUST)

    /** 中性辅助标签参考色，无 ShellColorSet 槽位。 */
    val sage: Color = Color(TOUHOU_HEX_SAGE)
}

/**
 * TOUHOU 动效曲线：沿用 ShellMotion 的两条既有曲线（doc §4.6「缓动不变」），
 * 不新建曲线、不改控制点。时长见 [touhouShellTokenSet] 与 [ShellMotionSet]。
 *
 * reduced motion（doc §4.6）：消费方在系统要求减弱动效时直接把过渡时长归零、取终态，
 * 本对象与 [ShellMotion] 都不提供第二套动画实现。
 */
object TouhouMotion {

    /** 进入类缓动：cubic-bezier(.05, .7, .1, 1)，与 [ShellMotion.Emphasized] 同一实例。 */
    val Emphasized: Easing get() = ShellMotion.Emphasized

    /** 标准缓动：FastOutSlowIn，与 [ShellMotion.Standard] 同一实例。 */
    val Standard: Easing get() = ShellMotion.Standard
}

/** TOUHOU 洗色强度（doc §4.1：经典 0.045 / 现代 0.06 / TOUHOU 0.08）。 */
private const val TOUHOU_WASH_ALPHA = 0.08f

/** TOUHOU 分区描边强度（doc §4.1：经典 0.35 / 现代 0.45 / TOUHOU 0.34）。 */
private const val TOUHOU_HAIRLINE_ALPHA = 0.34f

/** TOUHOU 按压强度（doc §4.1：经典 0.12 / 现代 0.14 / TOUHOU 0.13）。 */
private const val TOUHOU_PRESS_ALPHA = 0.13f

/** TOUHOU 卡角：4dp（doc §4.4）。 */
private val TOUHOU_CARD_RADIUS = 4.dp

/** TOUHOU 嵌块角：2dp。 */
private val TOUHOU_INSET_RADIUS = 2.dp

/** TOUHOU 芯片 / 行内小按钮角：2dp。 */
private val TOUHOU_CHIP_RADIUS = 2.dp

/** TOUHOU 细条角：1dp。 */
private val TOUHOU_BAR_RADIUS = 1.dp

/** TOUHOU 小签角：2dp。 */
private val TOUHOU_TAG_RADIUS = 2.dp

/** TOUHOU 弹层角：8dp。 */
private val TOUHOU_SHEET_RADIUS = 8.dp

/**
 * TOUHOU 主题的完整令牌集（design/ui-touhou.md §4 / §9.1）。
 *
 * - 颜色：19 个参考色映射到 [ShellColorSet] 的 13 个语义槽（含新增
 *   raised/accentText/info/success）；border = wire @ 0.34（doc「border（带 alpha）」）；
 * - 间距：沿用 [DefaultShellTokenSet.space]，其中 8 枚新字段来自 [ShellSpace] 新常量；
 * - 字阶：按 doc §5.5 的 8 档（标题 30/38、H1 24/32、H2 18/26、Body、Caption、Label、
 *   Overline、Figure 34/38）映射到既有 8 个槽位；
 * - 形状：4/2/2/1/2/8dp（命中区仍是 [ShellSpace.TouchMin] 48dp）；
 * - 动效：doc §4.6 的 13 个时长；未定义的 5 档显式回落 [ShellMotion] 经典值。
 *
 * TODO(verify) doc §5.5 只给了 标题 / H1 / H2 三个角色名，没有指定既有 8 槽的逐项对应；
 * 本实现按层级顺序取 title=标题 30/38、section=H1 24/32、tab=H2 18/26，figure=§4.2
 * 大数字 34/38。§4.2 的「西文/数字 24/30」、§6.4 的「Figure 18/24」与 §5.3 骨架里的
 * 16/22、15/21 未在本集编码（属屏幕级/组件级覆盖）；[ShellTypeSet] 也不携带 fontFamily，
 * 字体族（Eratw WenKai Mono / Maple Mono CN / Saitamaar）留 P3 与 G2 拍板。待设计/组长确认。
 *
 * TODO(verify) doc §4.6 的动效表只列 13 项，未定义 rowExpand / chevron / segment / zone /
 * turn 五档的 TOUHOU 值；本实现显式回落到 [ShellMotion] 的经典值，不自行缩放。
 * 待拍板。
 */
internal fun touhouShellTokenSet(): ShellTokenSet = ShellTokenSet(
    colors = touhouColors(),
    space = DefaultShellTokenSet.space,
    type = touhouType(),
    shape = touhouShape(),
    motion = touhouMotion(),
)

private fun touhouColors(): ShellColorSet = ShellColorSet(
    surface = TouhouPalette.field,
    surfaceAlt = TouhouPalette.panel,
    border = TouhouPalette.wire.copy(alpha = TOUHOU_HAIRLINE_ALPHA),
    text = TouhouPalette.paper,
    textDim = TouhouPalette.ink2,
    textMuted = TouhouPalette.ink3,
    accent = TouhouPalette.vermilion,
    warn = TouhouPalette.amber,
    danger = TouhouPalette.rust,
    washAlpha = TOUHOU_WASH_ALPHA,
    hairlineAlpha = TOUHOU_HAIRLINE_ALPHA,
    pressAlpha = TOUHOU_PRESS_ALPHA,
    raised = TouhouPalette.panel2,
    accentText = TouhouPalette.vermilionHi,
    info = TouhouPalette.spirit,
    success = TouhouPalette.vital,
)

private fun touhouType(): ShellTypeSet = ShellTypeSet(
    title = ShellType.Title.copy(
        fontSize = 30.sp,
        lineHeight = 38.sp,
        letterSpacing = 0.5.sp,
    ),
    section = ShellType.Section.copy(fontSize = 24.sp, lineHeight = 32.sp),
    body = ShellType.Body.copy(fontSize = 14.sp, lineHeight = 20.sp),
    caption = ShellType.Caption.copy(fontSize = 12.sp, lineHeight = 18.sp),
    label = ShellType.Label.copy(fontSize = 11.sp, lineHeight = 16.sp),
    tab = ShellType.Tab.copy(fontSize = 18.sp, lineHeight = 26.sp),
    overline = ShellType.Overline.copy(fontSize = 10.sp, lineHeight = 14.sp),
    figure = ShellType.Figure.copy(fontSize = 34.sp, lineHeight = 38.sp),
)

private fun touhouShape(): ShellShapeSet = ShellShapeSet(
    cardRadius = TOUHOU_CARD_RADIUS,
    insetRadius = TOUHOU_INSET_RADIUS,
    chipRadius = TOUHOU_CHIP_RADIUS,
    barRadius = TOUHOU_BAR_RADIUS,
    tagRadius = TOUHOU_TAG_RADIUS,
    sheetRadius = TOUHOU_SHEET_RADIUS,
    card = RoundedCornerShape(TOUHOU_CARD_RADIUS),
    inset = RoundedCornerShape(TOUHOU_INSET_RADIUS),
    chip = RoundedCornerShape(TOUHOU_CHIP_RADIUS),
    bar = RoundedCornerShape(TOUHOU_BAR_RADIUS),
    tag = RoundedCornerShape(TOUHOU_TAG_RADIUS),
    sheet = RoundedCornerShape(TOUHOU_SHEET_RADIUS),
)

private fun touhouMotion(): ShellMotionSet = ShellMotionSet(
    quickMillis = 110,
    quickOutMillis = 90,
    contentMillis = 180,
    disclosureMillis = 220,
    rowExpandMillis = ShellMotion.ROW_EXPAND_MILLIS,
    chevronMillis = ShellMotion.CHEVRON_MILLIS,
    segmentMillis = ShellMotion.SEGMENT_MILLIS,
    zoneMillis = ShellMotion.ZONE_MILLIS,
    pageInMillis = 200,
    pageOutMillis = 130,
    panelInMillis = 130,
    panelOutMillis = 110,
    turnMillis = ShellMotion.TURN_MILLIS,
    sweepMillis = 1400,
    pulseMillis = 700,
    staggerStepMillis = 40,
    staggerEnterMillis = 240,
    glowBreathMillis = 2600,
)
