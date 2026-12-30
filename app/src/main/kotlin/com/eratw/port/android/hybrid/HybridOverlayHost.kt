package com.eratw.port.android.hybrid

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import com.eratw.port.android.ui.design.ClassicShellTheme
import com.eratw.port.android.ui.design.ProvidePilotSkin
import com.eratw.port.android.ui.design.ShellTheme
import com.eratw.port.android.ui.design.currentShellTheme
import com.eratw.port.android.ui.design.pilotScopedTheme
import com.eratw.port.android.ui.design.ShellThemeId
import com.eratw.port.android.ui.design.shellThemeOf
import com.kotera.port.render.frame.LayerKind
import kotlin.math.roundToInt

/**
 * 混合覆盖层在壳层上的**唯一装配入口**（铁律 11，HYBRID-REFACTOR-1 收口）。
 *
 * 横屏 [com.eratw.port.android.ShellUi] 与竖屏 PortraitShellContent 都只调本函数，不许各自
 * 再拼一份「放哪、多大、什么条件下出现」—— 两处逐字复制过一次，Z 序与尺寸口径立刻漂成两份。
 * 覆盖层的摆放全在这里定：本节点铺满所在 Box，父布局只负责把它声明在被覆盖的控制台之后。
 *
 * 关态零成本：[HybridOverlayHost] 第一行就 return，一个 Compose 节点都不建（不必再加 if 包一层，
 * 那会把「关态判据」复制成壳层里的第二份真值源）。
 *
 * **主题唯一的注入点**（SKIN-1 L1/L3）：覆盖层整棵树在这里经 [ProvidePilotSkin] 拿到主题 ——
 * 它内部仍只调一次 `ProvideShellTheme`，额外那层是「按屏指纹抑制」：非试点屏回落经典档，
 * 试点屏才吃传进来的主题。五个试点片段往下的组件（[com.eratw.port.android.ui.design.ShellStepper]
 * 等）与铺底都吃同一套令牌。壳层不必知道「谁是片段、谁要什么颜色」；缺省 = 经典档 = 改造前像素。
 *
 * @param state 本帧覆盖层状态（关态自带短路；作者声明的主题身份也在这份状态里）
 * @param onHybridSubmit 覆盖层按钮/输入提交回调（门禁收口在 HybridOverlaySubmitter）
 * @param theme 覆盖层使用的主题；**null = 跟随本帧声明**（[HybridOverlayState.themeId]），
 *   声明也没有时跟随壳层当前主题（[currentShellTheme]，即玩家设置页所选），壳层也没提供时落
 *   经典档，与改造前逐像素一致。显式传入仍然优先（预览与试点用）。
 */
@Composable
fun HybridOverlaySlot(
    state: HybridOverlayState,
    onHybridSubmit: (String) -> Unit,
    theme: ShellTheme? = null,
) {
    HybridOverlayHost(
        state = state,
        onHybridSubmit = onHybridSubmit,
        modifier = Modifier.fillMaxSize(),
        theme = overlayThemeOf(theme, state.themeId, currentShellTheme()),
    )
}

/**
 * 覆盖层最终主题：显式给的主题优先，其次作者声明身份，最后壳层当前主题（缺省经典档）。
 *
 * 抽成纯函数是为了让「声明 → 身份 → 实例」的最后一步回落能被单测逐态钉住，而不是埋在
 * Composable 体里只能靠读源码断言；身份到实例的映射收口在 [shellThemeOf] 一处，
 * 这里只表达优先级，不再写第二份回落。
 *
 * @param declared 调用方显式指定的主题（null = 不指定）
 * @param themeId 本帧作者声明的身份（[HybridOverlayState.themeId]，null = 没声明）
 * @param shell 壳层当前主题（玩家设置页所选，缺省经典档）
 * @return 生效主题（永不为 null）
 */
internal fun overlayThemeOf(
    declared: ShellTheme?,
    themeId: ShellThemeId?,
    shell: ShellTheme = ClassicShellTheme,
): ShellTheme = declared ?: if (themeId != null) shellThemeOf(themeId) else shell

/**
 * 混合覆盖层宿主（HYBRID-UI-1）：把 [HybridOverlayState] 里的片段按坐标桥精确叠到控制台上。
 *
 * **本函数是内部实现**：壳层只认 [HybridOverlaySlot]，避免装配口径在多处复刻。
 *
 * 五条硬约束：
 * 1. 关态零节点：enabled=false 或 slots 为空时在第一个 return 返回，不建 Box、不建子节点；
 * 2. 不透字（J4）：OVERLAY 档下 BASE / PANEL 先铺一块**不透明**面板色，再裁到自己的矩形，
 *    覆盖区域绝不透出下面的原版像素文字；DECOR 是装饰层，**不铺底色**，只把内容画在原版像素之上；
 * 3. 整屏档免铺底（HYBRID-OPEN-W4B A4）：[TakeoverMode.FULLSCREEN] 下 BASE 层**不再铺不透明底色**
 *    —— 原版绘制已由 [HybridRenderController.isCoveringOriginalDraw] 抑制，再铺一层就是双绘制。
 *    判据收敛在 [takeoverPaintsOpaqueBase] 一处，调用点不许各自再判一次档位；
 * 4. 层序固定 BASE → PANEL → DECOR：绘制序由 [HybridOverlayState.placedSlots] 给（按层稳定
 *    排序），本文件不再自己排；
 * 5. 触摸一律不拦：生产命中唯一闸门是 CanvasConsoleView.fragmentHitInterceptor →
 *    [HybridRenderController.interceptHit] → FragmentHitGate。本宿主**不装任何 pointerInput**
 *    （此前那颗 blanket detectTapGestures 会在 DOWN 相就把事件吃掉，让下层的历史滑动 /
 *    长按全部失效，2026-10-24 真机判例）。
 *
 * 像素到 dp 只在本文件换算一次；布局用 IntOffset，避免 Dp 取整把细格宽越叠越偏。
 *
 * @param state 本帧覆盖层状态
 * @param onHybridSubmit 覆盖层内的提交回调
 * @param modifier 铺满所在容器的修饰符
 * @param theme 覆盖层整棵树共享的主题（只经 [ProvidePilotSkin] 下发一次）
 */
@Composable
private fun HybridOverlayHost(
    state: HybridOverlayState,
    onHybridSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
    theme: ShellTheme = currentShellTheme(),
) {
    // 关态零节点：这条 return 必须留在 [ProvidePilotSkin] **之前** —— 主题节点也算一个 Compose
    // 节点，挪到里面就等于关态也建了一棵（与上面「关态零成本」的 KDoc 直接矛盾）。
    if (!state.enabled || state.slots.isEmpty() || state.metrics == null) return
    val placed = state.placedSlots()
    if (placed.isEmpty()) return
    val density = LocalDensity.current
    // 铺底与子树吃**同一档**主题：非试点屏被抑制回经典档时，底也不能还是现代面板色
    // （否则「作用域抑制」只挡住了内容、没挡住底色）。`pilotScopedTheme` 是纯函数，
    // 与 `ProvidePilotSkin` 内部那一步同源，不存在第二份判据。
    val scoped = pilotScopedTheme(state.screenKey, theme)
    val surface = scoped.tokens.colors.surface
    ProvidePilotSkin(screenKey = state.screenKey, theme = theme) {
        Box(modifier = modifier.fillMaxSize().clipToBounds()) {
            placed.forEach { item ->
                // 稳定 key = 槽位 id + 层：同一片段在 PANEL 与 DECOR 各出一块时节点不互相顶掉，
                // 滚动/重排也只按身份复用，payload 与命中区不会错位到别的槽位上。
                key(item.slot.id + "|" + item.slot.layer) {
                    val rect = item.rect
                    val width = with(density) { (rect.rightPx - rect.leftPx).coerceAtLeast(1f).toDp() }
                    val height = with(density) { (rect.bottomPx - rect.topPx).coerceAtLeast(1f).toDp() }
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(rect.leftPx.roundToInt(), rect.topPx.roundToInt()) }
                            .size(width, height)
                            .clipToBounds()
                            .then(paintModifierOf(item.slot.layer, state.takeoverMode, surface)),
                    ) {
                        HybridFragmentContent(item.slot, onHybridSubmit)
                    }
                }
            }
        }
    }
}

/**
 * 该层的铺底修饰符：BASE / PANEL 不透明遮盖，DECOR 只有裁剪（透明压字，点透传到原版）。
 *
 * @param layer 槽位所属层。
 * @param mode 本帧接管档位（判据只在 [takeoverPaintsOpaqueBase] 一处消费）。
 * @param surface 面板底色（来自主题令牌 [com.eratw.port.android.ui.design.ShellColorSet.surface]，
 *   经典档 = 改造前的墨色面板值，现代档 = 抬升一档的面板色）。
 * @return 该层的铺底修饰符。
 */
private fun paintModifierOf(layer: LayerKind, mode: TakeoverMode, surface: Color): Modifier = when (layer) {
    LayerKind.BASE -> if (takeoverPaintsOpaqueBase(mode)) Modifier.background(surface) else Modifier
    LayerKind.PANEL -> Modifier.background(surface)
    LayerKind.DECOR -> Modifier
}

/**
 * BASE 层在本档位是否还要铺不透明底色（纯函数，供单测直接钉语义）。
 *
 * 整屏接管（FULLSCREEN）下原版绘制已被 [HybridRenderController.isCoveringOriginalDraw] 抑制，
 * 覆盖层若再铺一块不透明底色就是同一个像素画两遍（双绘制 / 与接管内容叠色）。其余档位
 * （OFF / OVERLAY）必须保持「不透字」的既有口径 —— 原版还在底下画。
 *
 * @param mode 本帧接管档位。
 * @return true = BASE 层铺不透明底色。
 */
internal fun takeoverPaintsOpaqueBase(mode: TakeoverMode): Boolean = mode != TakeoverMode.FULLSCREEN

/** 按载荷分派到试点片段；载荷是密封接口，新增类型会在编译期逼掉这里的 when。 */
@Composable
private fun HybridFragmentContent(slot: HybridFragmentSlot, onSubmit: (String) -> Unit) {
    when (val payload = slot.payload) {
        is HybridFragmentPayload.StatusBar -> HybridStatusBarFragment(payload)
        is HybridFragmentPayload.Stepper -> HybridStepperFragment(payload, onSubmit)
        is HybridFragmentPayload.ButtonGroup -> HybridButtonGroupFragment(payload, onSubmit)
        is HybridFragmentPayload.InfoCard -> HybridInfoCardFragment(payload)
        is HybridFragmentPayload.DecorBadge -> HybridDecorBadgeFragment(payload)
        // v25 声明式渲染：节点树由 RenderNodeView 按壳层令牌绘制（作者决定结构，宿主决定令牌）。
        is HybridFragmentPayload.Declarative -> RenderNodeView(
            root = payload.root,
            tokens = payload.tokens,
            onSubmit = onSubmit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
