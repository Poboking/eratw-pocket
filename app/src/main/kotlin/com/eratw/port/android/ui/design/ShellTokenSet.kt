package com.eratw.port.android.ui.design

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import com.eratw.port.android.ui.EratwInk

/**
 * 跨 Composable 传递的**壳层令牌集**（SKIN-1 ⑤，2026-11-29）：把 [ShellShape] / [ShellSpace] /
 * [ShellType] / [ShellTint] / [ShellMotion] 这五份文件级单例收成一份不可替换面朝外的不可变值。
 *
 * ## 为什么还要这一层（既有单例不是够用了吗）
 * 五份单例是编译期常量，调用点直接写 `ShellType.Title` / `ShellShape.Card` —— 这足够覆盖
 * 「整个壳层同拍」，却覆盖不了「同一次组合里换一套令牌」。新版声明式渲染由数据驱动（Mod 包送来
 * 一棵节点树，见 [com.kotera.port.render.frame.RenderNode]），节点树上没有「当前主题」这个概念，
 * 只能从组合链上读；而 Kotlin `object` 根本读不到组合链。
 *
 * ## 零视觉回归的落地口径（三层，旧组件一行不改）
 * 1. 新集只**引用**既有常量，值逐项相等（[DefaultShellTokenSet]，由 ShellTokenSetTest 逐项钉住）；
 * 2. [LocalShellTokenSet] 缺省 null，读方一律写
 *    `LocalShellTokenSet.current ?: DefaultShellTokenSet`（null = 没人提供过 = 走默认集）；
 * 3. 既有 [ShellShape] / [ShellSpace] / [ShellType] / [ShellTint] / [ShellMotion] 一行不动 ——
 *    老组件照旧吃常量，新旧两条路在默认集下画出的是同一批像素。
 *
 * 所以本件是**加法**，不是替换：要换皮才需要在树上包一层 `CompositionLocalProvider`，
 * 不换皮时它只是一份可读的常量投影。
 *
 * ## 为什么不是 data class
 * 五组令牌里只有 [colors] / [space] / [type] / [shape] / [motion] 五个字段，构造参数少，
 * 但本类带三枚派生函数（[wash] / [hairline] / [press]）。用普通 class + val 字段表达
 * 「构造后不再变」比 data class 更贴事实，也让派生函数不必塞进某个数据类里。
 *
 * @param colors 墨色与着色强度（值全部来自 [EratwInk]，本件不写字面色值）
 * @param space 间距
 * @param type 字阶
 * @param shape 形状
 * @param motion 动效时长
 */
class ShellTokenSet(
    val colors: ShellColorSet,
    val space: ShellSpaceSet,
    val type: ShellTypeSet,
    val shape: ShellShapeSet,
    val motion: ShellMotionSet,
) {

    /** 卡片底的极淡分区洗色：与 [ShellTint.wash] 在默认集下逐位相同。 */
    fun wash(accent: Color): Color = accent.copy(alpha = colors.washAlpha)

    /** 分区色描边：与 [ShellTint.hairline] 在默认集下逐位相同。 */
    fun hairline(accent: Color): Color = accent.copy(alpha = colors.hairlineAlpha)

    /** 按压态叠色：与 [ShellTint.press] 在默认集下逐位相同。 */
    fun press(accent: Color): Color = accent.copy(alpha = colors.pressAlpha)
}

/**
 * 墨色与着色强度令牌。
 *
 * 前三档是「面」、中间四档是「字」、后三档是「语义色」，末尾三枚是强度（不是颜色）——
 * 强度单独取名字，是因为它必须与 [ShellTint] 的三枚私有 alpha 常量逐位相等，
 * 而三枚常量在 [ShellTint] 里是 private（那边不改，见类注释里的第 3 条）。
 *
 * 末尾四枚（raised / accentText / info / success）是 TOUHOU 主题引入的加法字段，
 * 全部带缺省值，旧主题的构造点（CLASSIC / MODERN）一行不改：
 * - [raised]：抬升面 / 按钮底；未声明独立抬升层的旧主题回落 [surface]；
 * - [accentText]：文字/链接用的强调色（与填充用 [accent] 分开）；旧主题回落 [accent]；
 * - [info]：信息/链接语义；旧主题回落 [accent]；
 * - [success]：成功/生命语义；旧主题回落 [accent]。
 * 缺省值只引用本类前序参数，不读平台状态；既有 12 字段的取值与顺序保持不变。
 */
data class ShellColorSet(
    val surface: Color,
    val surfaceAlt: Color,
    val border: Color,
    val text: Color,
    val textDim: Color,
    val textMuted: Color,
    val accent: Color,
    val warn: Color,
    val danger: Color,
    val washAlpha: Float,
    val hairlineAlpha: Float,
    val pressAlpha: Float,
    val raised: Color = surface,
    val accentText: Color = accent,
    val info: Color = accent,
    val success: Color = accent,
)

/**
 * 间距令牌：旧 16 个字段与 [ShellSpace] 的既有常量逐项相等；末尾 8 个是 TOUHOU 新增的
 * 版式 token（[ShellSpace.ScreenMarginLand] 等），同样带缺省值，旧主题构造点无需改动。
 */
data class ShellSpaceSet(
    val cardStart: Dp,
    val cardEnd: Dp,
    val cardVertical: Dp,
    val accentBar: Dp,
    val cardGap: Dp,
    val groupGap: Dp,
    val rowMinHeight: Dp,
    val touchMin: Dp,
    val hudIconSlot: Dp,
    val rowPadding: Dp,
    val dialogPadding: Dp,
    val dialogTop: Dp,
    val dialogBottom: Dp,
    val dialogRowGap: Dp,
    val dialogButtonPadding: Dp,
    val hairline: Dp,
    val screenMarginLand: Dp = ShellSpace.ScreenMarginLand,
    val screenMarginPort: Dp = ShellSpace.ScreenMarginPort,
    val sectionGap: Dp = ShellSpace.SectionGap,
    val gutter: Dp = ShellSpace.Gutter,
    val sealSize: Dp = ShellSpace.SealSize,
    val ruleWidth: Dp = ShellSpace.RuleWidth,
    val sheenHeight: Dp = ShellSpace.SheenHeight,
    val tabBarHeight: Dp = ShellSpace.TabBarHeight,
)

/** 字阶令牌：与 [ShellType] 的 8 档 [TextStyle] 逐项相等。 */
data class ShellTypeSet(
    val title: TextStyle,
    val section: TextStyle,
    val body: TextStyle,
    val caption: TextStyle,
    val label: TextStyle,
    val tab: TextStyle,
    val overline: TextStyle,
    val figure: TextStyle,
)

/** 形状令牌：半径与 [Shape] 都是 [ShellShape] 的既有值（改一处两边同拍）。 */
data class ShellShapeSet(
    val cardRadius: Dp,
    val insetRadius: Dp,
    val chipRadius: Dp,
    val barRadius: Dp,
    val tagRadius: Dp,
    val sheetRadius: Dp,
    val card: Shape,
    val inset: Shape,
    val chip: Shape,
    val bar: Shape,
    val tag: Shape,
    val sheet: Shape,
)

/**
 * 动效令牌：只收**壳层节点会用到**的那几档时长（毫秒）。
 *
 * 不把整份 [ShellMotion] 搬过来的理由：那份里还有缓动曲线与成对的进出场 \
 * `EnterTransition` 工厂，而声明式节点树只表达「这里切一下」，不需要节点自己拼入场动画；
 * 真要拼也照旧直接读 [ShellMotion]，本集不复制曲线。
 *
 * 末尾三枚（staggerStepMillis / staggerEnterMillis / glowBreathMillis）随 TOUHOU 主题
 * 补入，带缺省值引用 [ShellMotion] 的经典常量，既有构造点与旧主题快照不受影响。
 */
data class ShellMotionSet(
    val quickMillis: Int,
    val quickOutMillis: Int,
    val contentMillis: Int,
    val disclosureMillis: Int,
    val rowExpandMillis: Int,
    val chevronMillis: Int,
    val segmentMillis: Int,
    val zoneMillis: Int,
    val pageInMillis: Int,
    val pageOutMillis: Int,
    val panelInMillis: Int,
    val panelOutMillis: Int,
    val turnMillis: Int,
    val sweepMillis: Int,
    val pulseMillis: Int,
    val staggerStepMillis: Int = ShellMotion.STAGGER_STEP_MILLIS,
    val staggerEnterMillis: Int = ShellMotion.STAGGER_ENTER_MILLIS,
    val glowBreathMillis: Int = ShellMotion.GLOW_BREATH_MILLIS,
)

/**
 * 默认令牌集：**每一项都直接引用既有常量**，不抄数字。
 *
 * 抄数字的风险是「改常量不改令牌」，两条路下一版就画出不同像素；引用则改一处两边同拍。
 * 唯一需要手写的是三枚强度（[ShellTint] 的 alpha 是私有常量，见 [ShellColorSet] 的注释），
 * 由 ShellTokenSetTest 以「同一枚颜色洗一遍结果逐位相等」反向钉住。
 */
val DefaultShellTokenSet: ShellTokenSet = ShellTokenSet(
    colors = ShellColorSet(
        surface = EratwInk.panel(),
        surfaceAlt = EratwInk.panelAlt(),
        border = EratwInk.border(),
        text = EratwInk.text(),
        textDim = EratwInk.textDim(),
        textMuted = EratwInk.textMuted(),
        accent = EratwInk.accent(),
        warn = EratwInk.warn(),
        danger = EratwInk.danger(),
        washAlpha = DEFAULT_WASH_ALPHA,
        hairlineAlpha = DEFAULT_HAIRLINE_ALPHA,
        pressAlpha = DEFAULT_PRESS_ALPHA,
    ),
    space = ShellSpaceSet(
        cardStart = ShellSpace.CardStart,
        cardEnd = ShellSpace.CardEnd,
        cardVertical = ShellSpace.CardVertical,
        accentBar = ShellSpace.AccentBar,
        cardGap = ShellSpace.CardGap,
        groupGap = ShellSpace.GroupGap,
        rowMinHeight = ShellSpace.RowMinHeight,
        touchMin = ShellSpace.TouchMin,
        hudIconSlot = ShellSpace.HudIconSlot,
        rowPadding = ShellSpace.RowPadding,
        dialogPadding = ShellSpace.DialogPadding,
        dialogTop = ShellSpace.DialogTop,
        dialogBottom = ShellSpace.DialogBottom,
        dialogRowGap = ShellSpace.DialogRowGap,
        dialogButtonPadding = ShellSpace.DialogButtonPadding,
        hairline = ShellSpace.Hairline,
    ),
    type = ShellTypeSet(
        title = ShellType.Title,
        section = ShellType.Section,
        body = ShellType.Body,
        caption = ShellType.Caption,
        label = ShellType.Label,
        tab = ShellType.Tab,
        overline = ShellType.Overline,
        figure = ShellType.Figure,
    ),
    shape = ShellShapeSet(
        cardRadius = ShellShape.CardRadius,
        insetRadius = ShellShape.InsetRadius,
        chipRadius = ShellShape.ChipRadius,
        barRadius = ShellShape.BarRadius,
        tagRadius = ShellShape.TagRadius,
        sheetRadius = ShellShape.SheetRadius,
        card = ShellShape.Card,
        inset = ShellShape.Inset,
        chip = ShellShape.Chip,
        bar = ShellShape.Bar,
        tag = ShellShape.Tag,
        sheet = ShellShape.Sheet,
    ),
    motion = ShellMotionSet(
        quickMillis = ShellMotion.QUICK_MILLIS,
        quickOutMillis = ShellMotion.QUICK_OUT_MILLIS,
        contentMillis = ShellMotion.CONTENT_MILLIS,
        disclosureMillis = ShellMotion.DISCLOSURE_MILLIS,
        rowExpandMillis = ShellMotion.ROW_EXPAND_MILLIS,
        chevronMillis = ShellMotion.CHEVRON_MILLIS,
        segmentMillis = ShellMotion.SEGMENT_MILLIS,
        zoneMillis = ShellMotion.ZONE_MILLIS,
        pageInMillis = ShellMotion.PAGE_IN_MILLIS,
        pageOutMillis = ShellMotion.PAGE_OUT_MILLIS,
        panelInMillis = ShellMotion.PANEL_IN_MILLIS,
        panelOutMillis = ShellMotion.PANEL_OUT_MILLIS,
        turnMillis = ShellMotion.TURN_MILLIS,
        sweepMillis = ShellMotion.SWEEP_MILLIS,
        pulseMillis = ShellMotion.PULSE_MILLIS,
    ),
)

/** 与 [ShellTint] 的 `WASH_ALPHA` 同值（那边是 private，改那边必须同步这里）。 */
private const val DEFAULT_WASH_ALPHA = 0.045f

/** 与 [ShellTint] 的 `HAIRLINE_ALPHA` 同值（同上）。 */
private const val DEFAULT_HAIRLINE_ALPHA = 0.35f

/** 与 [ShellTint] 的 `PRESS_ALPHA` 同值（同上）。 */
private const val DEFAULT_PRESS_ALPHA = 0.12f

/**
 * 组合链上的令牌集：null = 没人提供过 ⇒ 读方回落 [DefaultShellTokenSet]（零视觉回归的那条缺省）。
 *
 * 用 [staticCompositionLocalOf] 而不是 `compositionLocalOf`：本值在一次组合里不会变
 * （换皮 = 换一棵子树），静态版本省掉每次读取的订阅开销，与既有 `LocalZoneAccent`
 * 的用法同类。
 */
val LocalShellTokenSet = staticCompositionLocalOf<ShellTokenSet?> { null }
