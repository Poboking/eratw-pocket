package com.eratw.port.android.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale

/**
 * 试点屏整屏重制的**作用域闸**（SKIN-1 L3 缺口 ①，2026-12-02）。
 *
 * ## 治的是什么
 * L1 只回答「这套令牌长什么样」，L2 只回答「主题从哪来」，两者都不回答「**哪个屏**该换皮」：
 * mod 包在清单根声明里写一次现代档，L2 就把整棵覆盖层树换成现代档 —— 同一次游玩里商店、指令、
 * 状态那些混合覆盖层屏会一起变样。L3 的验收口径恰恰相反：**重排只许发生在试点屏**，其它屏即使
 * 树上挂着现代主题，也必须按经典档出像素。本件落的就是这条「作用域抑制」。
 *
 * ## 三条规则（唯一一份，别处不许再写一版回落）
 * 1. 屏指纹为 null（宿主还没接线）⇒ **一律不重排**。宁可不换皮，也不在不知道这是哪张屏的情况下
 *    擅自重排版式 —— 那正是像素基线最容易崩的地方；
 * 2. 屏指纹命中 [PilotSkin.screens] 且主题是 [ShellThemeId.MODERN] ⇒ 重排，并保留下发的主题；
 * 3. 其它屏 ⇒ **只有现代档**回落经典档且不重排；经典档原样透传，TOUHOU（玩家设置页可选）在全部
 *    屏透传换皮。现代档的「回落」是抑制而不是丢弃：子树里读 [currentShellTokens] 的件拿到
 *    [DefaultShellTokenSet] 那套值，与 mod 没声明主题时逐位相同。
 *
 * ## 为什么屏名闭集放在设计系统里
 * 试点屏清单是**渲染侧的知识**（哪些原版函数名算试点），不是文案；闭集与归一都收在 [PilotSkin]
 * 一处，将来加第二张试点屏只改这里。
 *
 * ## 与宿主的接线点
 * 真正启用重排需要在覆盖层宿主上包一层 [ProvidePilotSkin]，并把**屏指纹**（原版函数名 / 屏名）
 * 一路带到那里。宿主（hybrid/HybridOverlayHost.kt）与控制器（屏指纹的来源）不在本路可写面，
 * 接线清单见交付消息。
 */
object PilotSkin {

    /**
     * 试点屏闭集（归一后的大写形式）。
     *
     * 当前只一张：新游戏自定义屏 NEWGAME_CUSTOM，其上的 CUSTOM_TERMINAL 函数就是试点 Composable
     * 的落点。两个名字都收进来，是因为宿主上报的屏指纹可能是「屏名」也可能是「函数名」，两者都该认。
     */
    val screens: Set<String> = setOf("NEWGAME_CUSTOM", "CUSTOM_TERMINAL")

    /**
     * 屏指纹归一：裁空白、剥一层成对双引号、再转大写。
     *
     * 转大写显式指定 [Locale.ROOT]：土耳其语环境下无参转大写会把 i 变成带点的 İ，屏名比较就成
     * 了机器相关的行为。
     *
     * @param raw 宿主播报的原文（可带引号、可带空白、可为 null）
     * @return 归一后的屏指纹；入参为空时是空串
     */
    fun normalize(raw: String?): String =
        raw?.trim()?.removeSurrounding("\"")?.trim()?.uppercase(Locale.ROOT).orEmpty()

    /**
     * 是否试点屏。
     *
     * @param raw 屏指纹原文（null / 空串 / 未知屏名一律 false）
     * @return 归一后是否落在 [screens] 闭集内
     */
    fun isPilotScreen(raw: String?): Boolean = normalize(raw) in screens
}

/**
 * 一次组合里生效的**试点作用域**：屏指纹 + 抑制前的主题 + 是否重排。
 *
 * 三项分开给而不是只给一个布尔：片段只需要 [active]，验收与排障却要分得清「是没接线
 * （[screenKey] 为 null）还是被判成非试点屏而抑制掉了」，只留布尔会把这两种情况糊成一样。
 *
 * @param screenKey 宿主播报的屏指纹原文，null = 还没接线
 * @param theme 树上原来那套主题（抑制前）
 */
class PilotSkinScope(
    val screenKey: String?,
    val theme: ShellTheme,
) {

    /** 是否试点屏（与 [active] 分开：试点屏 + 经典档 = 不重排，但也不叫「被抑制」）。 */
    val pilotScreen: Boolean = PilotSkin.isPilotScreen(screenKey)

    /**
     * 是否启用整屏重排：试点屏 + 现代档。
     *
     * 片段只看这一项。现代档才重排，是因为经典档的验收口径是**像素零差** —— 经典主题下走进
     * 重排版式哪怕只差一个内距，也是回归。
     */
    val active: Boolean = pilotScreen && theme.id == ShellThemeId.MODERN
}

/** 缺省作用域：屏指纹未知 ⇒ 一律不重排（见 [PilotSkin] 文件头的规则 1）。 */
val UnscopedPilotSkin: PilotSkinScope = PilotSkinScope(screenKey = null, theme = ClassicShellTheme)

/**
 * 组合链上的试点作用域。
 *
 * 用 [staticCompositionLocalOf]：一次组合内不变（换皮 = 换一棵子树），与 [LocalShellTheme] 同口径
 * —— 缺省值本身就让「没接线」落成 [UnscopedPilotSkin]，不需要调用方各自兜一次。
 */
val LocalPilotSkin = staticCompositionLocalOf { UnscopedPilotSkin }

/**
 * 当前试点作用域（永不返回 null）。
 *
 * @return 树上提供的作用域；没人提供时是 [UnscopedPilotSkin]
 */
@Composable
fun currentPilotSkin(): PilotSkinScope = LocalPilotSkin.current

/**
 * 当前是否处于「试点屏整屏重制」状态 —— 片段分支的**唯一判据**。
 *
 * 留一个布尔入口而不是让片段自己读 [LocalPilotSkin]：判据只有一处，将来加规则（比如按角色
 * 而不是按屏名）不必再改五个片段。
 *
 * @return true = 该走重排版式
 */
@Composable
fun pilotSkinActive(): Boolean = currentPilotSkin().active

/**
 * 按屏指纹决定这一屏该用哪套主题：试点屏给原主题；非试点屏只抑制 [ShellThemeId.MODERN]（回落
 * 经典档），CLASSIC 原样透传，TOUHOU 是玩家选的整体换皮、在全部屏透传。
 *
 * 纯函数（不读组合链），验收用例直接打表：这是「作用域抑制」里能被单测钉死的那一半，另一半
 * 是 [pilotSkinActivates] 的布尔判据。
 *
 * @param screenKey 屏指纹原文
 * @param theme 树上原主题
 * @return 该屏实际生效的主题
 */
fun pilotScopedTheme(screenKey: String?, theme: ShellTheme): ShellTheme =
    if (theme.id == ShellThemeId.MODERN && !PilotSkin.isPilotScreen(screenKey)) ClassicShellTheme else theme

/**
 * 该屏是否启用整屏重排（纯函数版，语义与 [PilotSkinScope.active] 逐位一致）。
 *
 * @param screenKey 屏指纹原文
 * @param theme 树上原主题
 * @return true = 试点屏且现代档
 */
fun pilotSkinActivates(screenKey: String?, theme: ShellTheme): Boolean =
    PilotSkin.isPilotScreen(screenKey) && theme.id == ShellThemeId.MODERN

/**
 * 给一棵子树装**试点作用域**：同时下发抑制后的主题与作用域本身。
 *
 * 与直接调 [ProvideShellTheme] 的区别：这里多了「按屏指纹抑制」这一步 —— 非试点屏拿到的是经典
 * 主题（于是保像素），只有试点屏才吃到传进来的主题；[LocalPilotSkin] 再把「要不要重排」告诉片段。
 *
 * 宿主侧的接法（示意；宿主不在本路可写面）：
 *
 *     ProvidePilotSkin(screenKey = state.screenKey, theme = theme) { ... }
 *
 * @param screenKey 屏指纹原文（null = 未接线 ⇒ 抑制）
 * @param theme 期望下发的主题（来自 mod 包声明，见 L2）
 * @param content 子树内容
 */
@Composable
fun ProvidePilotSkin(
    screenKey: String?,
    theme: ShellTheme,
    content: @Composable () -> Unit,
) {
    val scopedTheme = remember(screenKey, theme) { pilotScopedTheme(screenKey, theme) }
    val scope = remember(screenKey, theme) { PilotSkinScope(screenKey = screenKey, theme = theme) }
    ProvideShellTheme(theme = scopedTheme) {
        CompositionLocalProvider(LocalPilotSkin provides scope, content = content)
    }
}
