package com.eratw.port.android.ui.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eratw.port.android.ui.EratwInk

/**
 * 壳层**主题身份**（SKIN-1 L1 主题层，2026-12-01）。
 *
 * 三层划分（本文件只落 L1）：
 * 1. **L1 主题层**：颜色 / 排版 / 形状三组 token 收成一份可切换的 [ShellTokenSet]，由
 *    [ShellTheme] 给它一个身份与名字。换皮 = 换一棵子树的主题，不动任何组件；
 * 2. **L2 语义槽**：同一位置允许被不同「角色」的件替换（见 [ShellSemanticSlot]），本波只留
 *    接口占位，不实现；
 * 3. **L3 整屏重制**：按角色重排整屏版式，不在本波范围。
 *
 * ## 为什么身份要单独一个枚举，而不是在 [ShellTokenSet] 上加个字段
 * 令牌集是**纯值**（一组 Dp / TextStyle / Color），它回答「画多大、用什么色」；身份回答的是
 * 「这套值代表哪一种皮肤」。把身份塞进令牌集会让「同一套值换名」变得不可能，也会逼所有消费
 * 方在自己身上再加一个字段。身份留在 [ShellTheme]，令牌集保持可独立构造（测试可以直接比对
 * 两套值），这也是 [DefaultShellTokenSet] 能一行不改继续当默认值的原因。
 *
 * ## 零视觉回归
 * [ClassicShellTheme] 的令牌集**就是** [DefaultShellTokenSet]（同一个实例），且 [LocalShellTheme]
 * 缺省 null ⇒ [currentShellTheme] 回落经典主题。没有人在树上提供主题时，所有读 token 的组件
 * 与改造前逐位同像素（旧组件仍直接吃 [ShellShape] / [ShellType] / [EratwInk]，两条路在经典
 * 主题下画的是同一批值）。
 */
enum class ShellThemeId {

    /** 2026-11 以来一直在用的壳层外观：墨色面板 + 14dp 卡角 + 16sp 卡标题。 */
    CLASSIC,

    /** 现代化档：抬高的卡面、更大的圆角与字阶、更亮的强调色；墨色仍全部取自 [EratwInk]。 */
    MODERN,

    /**
     * TOUHOU 档（「幻想郷」）：墨绿底 + 朱强调、锐利小圆角、和风字阶的第三主题
     * （design/ui-touhou.md）。既可由 mod 包声明 `theme=touhou` 生效，也可由玩家在设置页
     * 主题选择里显式选中；默认档仍为 [CLASSIC]，未知/空值回落 [CLASSIC]。
     */
    TOUHOU,
}

/**
 * 一套壳层皮肤：身份 + 令牌集。
 *
 * 不是 data class：[ShellTokenSet] 本身是普通 class（带三枚派生函数），用 data class 只会
 * 拿到一个假的 copy 语义 —— 换皮是换一整个令牌集，不是改其中一个字段。
 *
 * @param id 主题身份（见 [ShellThemeId]）。
 * @param tokens 该身份对应的完整令牌集；[ClassicShellTheme] 直接引用 [DefaultShellTokenSet]。
 */
class ShellTheme(
    val id: ShellThemeId,
    val tokens: ShellTokenSet,
)

/**
 * 经典主题：壳层现状的那一套值。
 *
 * 刻意**引用** [DefaultShellTokenSet] 而不是再构造一份：两处各构造一次，迟早会有一处跟着
 * 常量改、另一处没跟上，换皮开关一拨就露出像素差。
 */
val ClassicShellTheme: ShellTheme = ShellTheme(ShellThemeId.CLASSIC, DefaultShellTokenSet)

/** 现代档的洗色强度：比经典档略重一档（抬高的卡面需要更明确的分区归属）。 */
private const val MODERN_WASH_ALPHA = 0.06f

/** 现代档的分区描边强度：比经典档更明显，配 [EratwInk.hairline] 的中间灰。 */
private const val MODERN_HAIRLINE_ALPHA = 0.45f

/** 现代档的按压叠色强度：按压区更大（圆角更圆），叠色稍重才看得见。 */
private const val MODERN_PRESS_ALPHA = 0.14f

/** 现代档的卡角：18dp（经典 14dp）。 */
private val MODERN_CARD_RADIUS = 18.dp

/** 现代档的嵌块角：12dp（经典 10dp）。 */
private val MODERN_INSET_RADIUS = 12.dp

/** 现代档的芯片 / 行内小按钮角：12dp（经典 9dp，凑到整圆一侧）。 */
private val MODERN_CHIP_RADIUS = 12.dp

/** 现代档的细条角：3dp（经典 2dp）。 */
private val MODERN_BAR_RADIUS = 3.dp

/** 现代档的小签角：6dp（经典 4dp）。 */
private val MODERN_TAG_RADIUS = 6.dp

/** 现代档的弹层角：28dp（经典 24dp）。 */
private val MODERN_SHEET_RADIUS = 28.dp

/**
 * 现代主题：同一批墨色重新组合出的「抬高、更圆、更大一号」。
 *
 * 三条自我约束：
 * 1. 颜色**只从 [EratwInk] 取**，本文件不出现任何字面色值 —— 换墨色仍是改一处；
 * 2. 间距与动效**不动**：间距是版式责任（L3），动效节奏是壳层同拍的东西，主题只管观感；
 * 3. 与经典主题**必须可分辨**（卡面、描边、强调色、卡角、正文字阶五项都不同），由
 *    ShellThemeTest 逐项钉住，防止「建了个现代主题其实跟经典一模一样」。
 */
val ModernShellTheme: ShellTheme = ShellTheme(ShellThemeId.MODERN, modernShellTokenSet())

/**
 * TOUHOU 主题（「幻想郷」）：19 色参考色板经 [touhouShellTokenSet] 映射成既有语义槽，
 * 间距沿用 [ShellSpace] 并追加 8 枚版式 token，形状为 4/2/2/1/2/8dp，动效 13 枚新档
 * 加 5 枚未定义档回落经典值（见 [touhouShellTokenSet] 的 TODO）。
 *
 * 可作为第三档被玩家在设置页选中（也仍可由 mod 包 `theme=touhou` 声明）：[shellThemeOf]
 * 显式传 [ShellThemeId.TOUHOU] 才返回本实例，null 与未知身份仍回落 [ClassicShellTheme]；
 * 构造只发生一次。
 */
val TouhouShellTheme: ShellTheme = ShellTheme(ShellThemeId.TOUHOU, touhouShellTokenSet())

/**
 * 按身份取主题；null 与未知身份一律回落经典主题（开关没接上 / 存档里是旧值时不炸）。
 *
 * @param id 目标身份，null = 没指定。
 * @return 对应主题实例（不会新建对象）。
 */
fun shellThemeOf(id: ShellThemeId?): ShellTheme = when (id) {
    ShellThemeId.MODERN -> ModernShellTheme
    ShellThemeId.TOUHOU -> TouhouShellTheme
    ShellThemeId.CLASSIC, null -> ClassicShellTheme
}

/**
 * 把 wire 值归一成主题身份：裁空白、剥一层成对双引号、大小写不敏感按 [ShellThemeId.name] 匹配。
 *
 * 这是 mod 包声明通道（RT2SCREENS 根级 theme 属性）与宿主身份枚举之间**唯一**的翻译点：
 * 声明层只保证 token 词法合法（小写字母/数字与点横线下划线），词表闭集在这里。空值、
 * 未知名字一律 null（= 按未声明处理，落经典档），不抛——作者的意图写错不该炸渲染。
 *
 * @param raw 声明原文（可带引号，可缺省）
 * @return 匹配到的身份，或 null
 */
fun shellThemeIdOf(raw: String?): ShellThemeId? {
    val token = raw?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
    if (token.isEmpty()) return null
    return ShellThemeId.entries.firstOrNull { it.name.equals(token, ignoreCase = true) }
}

/**
 * 组合链上的主题：null = 没人提供过 ⇒ 读方回落 [ClassicShellTheme]。
 *
 * 用 [staticCompositionLocalOf]：本值在一次组合里不会变（换皮 = 换一棵子树），与
 * [LocalShellTokenSet] 同一口径。
 */
val LocalShellTheme = staticCompositionLocalOf<ShellTheme?> { null }

/**
 * 当前主题（永不返回 null）。
 *
 * @return 树上提供的主题；没人提供时为 [ClassicShellTheme]。
 */
@Composable
fun currentShellTheme(): ShellTheme = LocalShellTheme.current ?: ClassicShellTheme

/**
 * 当前令牌集的**唯一读取口径**。
 *
 * 两处来源合并在这里，是为了让「有人提供了令牌集但没提供主题」这种半接线状态也有确定答案：
 * 令牌集优先（它更具体），其次主题自带的令牌集，最后经典主题。所有组件与试点片段都只经本
 * 函数读，别处不许再写一版回落逻辑（否则换皮时会出现「同一屏两种回落」）。
 *
 * @return 生效的令牌集。
 */
@Composable
fun currentShellTokens(): ShellTokenSet = LocalShellTokenSet.current ?: currentShellTheme().tokens

/**
 * 给一棵子树换皮：同时提供主题身份与令牌集，子树里的组件（以及声明式渲染的节点树）自动
 * 吃到新值，组件自己不需要任何参数。
 *
 * 只提供这两项、不提供别的：主题层是**渲染参数的替换**，不是业务状态的注入面（作用域抑制、
 * 缩略图、状态快照分别归 L2 / L3 的缺口，别在这里塞）。
 *
 * @param theme 目标主题。
 * @param content 子树内容。
 */
@Composable
fun ProvideShellTheme(theme: ShellTheme, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalShellTheme provides theme,
        LocalShellTokenSet provides theme.tokens,
        content = content,
    )
}

/**
 * 现代档的完整令牌集。
 *
 * 颜色全部是既有墨色的**重组**：卡面抬到 [EratwInk.raised]、描边抬到 [EratwInk.hairline]、
 * 强调色换成更亮的 [EratwInk.iconActive]；正文 / 次文 / 警示 / 危险四档保持现状（读的是同一个
 * 屏幕、同一个语料，语义色不该随皮肤漂）。
 *
 * @return 现代主题的令牌集（每次调用新建；调用方应直接用 [ModernShellTheme]）。
 */
private fun modernShellTokenSet(): ShellTokenSet = ShellTokenSet(
    colors = ShellColorSet(
        surface = EratwInk.raised(),
        surfaceAlt = EratwInk.panelAlt(),
        border = EratwInk.hairline(),
        text = EratwInk.text(),
        textDim = EratwInk.textDim(),
        textMuted = EratwInk.textMuted(),
        accent = EratwInk.iconActive(),
        warn = EratwInk.warn(),
        danger = EratwInk.danger(),
        washAlpha = MODERN_WASH_ALPHA,
        hairlineAlpha = MODERN_HAIRLINE_ALPHA,
        pressAlpha = MODERN_PRESS_ALPHA,
    ),
    space = DefaultShellTokenSet.space,
    type = ShellTypeSet(
        title = ShellType.Title.copy(fontSize = 17.sp, lineHeight = 23.sp),
        section = ShellType.Section.copy(fontSize = 15.sp, lineHeight = 21.sp),
        body = ShellType.Body.copy(fontSize = 15.sp, lineHeight = 22.sp),
        caption = ShellType.Caption.copy(lineHeight = 19.sp),
        label = ShellType.Label.copy(fontSize = 12.sp, lineHeight = 17.sp),
        tab = ShellType.Tab.copy(fontSize = 13.sp, lineHeight = 19.sp),
        overline = ShellType.Overline,
        figure = ShellType.Figure.copy(fontSize = 19.sp, lineHeight = 25.sp),
    ),
    shape = ShellShapeSet(
        cardRadius = MODERN_CARD_RADIUS,
        insetRadius = MODERN_INSET_RADIUS,
        chipRadius = MODERN_CHIP_RADIUS,
        barRadius = MODERN_BAR_RADIUS,
        tagRadius = MODERN_TAG_RADIUS,
        sheetRadius = MODERN_SHEET_RADIUS,
        card = RoundedCornerShape(MODERN_CARD_RADIUS),
        inset = RoundedCornerShape(MODERN_INSET_RADIUS),
        chip = RoundedCornerShape(MODERN_CHIP_RADIUS),
        bar = RoundedCornerShape(MODERN_BAR_RADIUS),
        tag = RoundedCornerShape(MODERN_TAG_RADIUS),
        sheet = RoundedCornerShape(MODERN_SHEET_RADIUS),
    ),
    motion = DefaultShellTokenSet.motion,
)
