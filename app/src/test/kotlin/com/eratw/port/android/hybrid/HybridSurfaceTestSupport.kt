package com.eratw.port.android.hybrid

import com.kotera.port.core.screen.ScreenKey
import com.kotera.port.render.canvas.ConsoleGridMetrics
import com.kotera.port.render.frame.FragmentFrame
import com.kotera.port.render.frame.FragmentId
import com.kotera.port.render.frame.FragmentKind
import com.kotera.port.render.frame.FragmentRect
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.frame.HitPolicy
import com.kotera.port.render.frame.LayerClaim
import com.kotera.port.render.frame.LayerKind
import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.view.ScreenScene

/**
 * 本波新测试共用的夹具与度量构造。
 *
 * 纯 JVM 单测没有 Robolectric，也没有 ConsoleScreen.gridMetrics 这类测试扩展，所以这里把
 * 坐标桥快照、片段快照与交付帧的构造各收一处：每个测试只关心自己的用例参数，不重复抄 6 个计量字段。
 */

/** 100x20 视口、8x16 像素格的坐标桥快照（与既有控制器用例同口径）。 */
internal fun testMetrics(
    visibleRowBase: Int = 0,
    viewportRows: Int = 20,
    viewportCols: Int = 100,
): ConsoleGridMetrics = ConsoleGridMetrics(
    contentLeftPx = 0f,
    contentTopPx = 0f,
    cellWidthPx = 8f,
    lineHeightPx = 16f,
    visibleRowBase = visibleRowBase,
    viewportRows = viewportRows,
    viewportCols = viewportCols,
)

/** 开态控制器：只注册被测包，避免别的内置面在断言里抢声明。 */
internal fun enabledController(vararg surfaces: Pair<String, HybridSlotSurface>): HybridRenderController {
    val controller = HybridRenderController()
    controller.setEnabled(true)
    for ((packageId, surface) in surfaces) controller.registerSurface(packageId, surface)
    return controller
}

/** 手工片段帧（直接测 renderSlots 的底座用例用；屏对象只作占位，底座不读它）。 */
internal fun frameFor(
    fragment: FragmentSnapshot,
    visibleRowBase: Int = 0,
    screen: ConsoleScreen = ConsoleScreen(clientWidth = 100, maxLog = 10, heightLines = 5),
): FragmentFrame = FragmentFrame(
    epoch = 1L,
    screenKey = null,
    fragment = fragment,
    visibleRowBase = visibleRowBase,
    screen = screen,
    scene = ScreenScene(),
    clockMs = 0L,
)

/**
 * 手工片段快照：身份 + 种类 + 矩形是必填三件真值，其余（实例号 / 控件 / 读数 / 文本）
 * 由用例按需 copy，避免一个十参工厂让每个调用点都得回头核对参数序。
 */
internal fun snapshotOf(
    key: String,
    role: String,
    kind: FragmentKind,
    rect: FragmentRect,
): FragmentSnapshot = FragmentSnapshot(
    id = FragmentId(screenKey = key, role = role),
    rect = rect,
    kind = kind,
    title = role,
)

/**
 * 给任意既有假面补一条整屏声明的装饰（HYBRID-OPEN-W4B W4B 单测脚手架）。
 *
 * 生产里的声明是面自己的固有属性（`.screens` 根属性 takeover="fullscreen"）；单测既有的假面
 * （宿主、BASE 探针、记账面）都不带声明，所以这里把「声明」与「交付」分开：交付仍走
 * [delegate]，档位推导只看到 [DeclaringSurface.takeover]。宿主本身**不许**声明整屏，依赖它
 * 自动升档的用例必须改走本装饰。
 *
 * @param delegate 真正声明的面（本装饰只转调，不另存槽位）
 * @param declaredTakeover 当前声明（缺省整屏接管；用例可中途改它模拟「不再声明」）
 */
internal class DeclaringSurface(
    private val delegate: HybridSlotSurface,
    var declaredTakeover: SurfaceTakeover = SurfaceTakeover.FULLSCREEN,
) : HybridSlotSurface, SurfaceTakeoverDeclaring {

    override val takeover: SurfaceTakeover
        get() = declaredTakeover

    override fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim> =
        delegate.buildClaims(screenKey, fragments)

    override fun renderSlots(frame: FragmentFrame): List<HybridFragmentSlot> =
        delegate.renderSlots(frame)
}

