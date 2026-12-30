package com.eratw.port.android.hybrid

import com.kotera.port.core.screen.ScreenKey
import com.kotera.port.render.frame.FragmentFrame
import com.kotera.port.render.frame.FragmentFrameSpec
import com.kotera.port.render.frame.FragmentId
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.frame.HitPolicy
import com.kotera.port.render.frame.LayerClaim
import com.kotera.port.render.frame.LayerKind

/**
 * 整屏接管宿主（HYBRID-OPEN-W4B A4）：把「宿主让出整屏」从散落的条件判断收成**一个装配点**。
 *
 * 职责边界（铁律 11）：
 * 1. 本类只做「声明一片 BASE + 交一帧可见行基址」，**不持有滚动状态**、不改 Viewport；
 *    每帧偏移的唯一真值源仍是 ConsoleScreen.viewport（经 [FragmentFrameSpec.visibleRowBase] 传进来）；
 * 2. 注册/注销一律经 [HybridRenderController] 的接管面登记表（内部只走既有
 *    registerSurface / unregisterSurface 路径），本类不直接碰 FragmentSurfaceRegistry；
 * 3. 档位是控制器的**推导输出**（架构组 2026-11-30 定稿）：本类只回答「我是否声明整屏接管」，
 *    至于什么时候真的接管由控制器按「唯一声明 + 本帧交付了 BASE」每帧推导，**本类不设档位**；
 * 4. 纯 JVM：不引用任何 Android API，不起线程、不起协程、不装定时器 —— 交付是帧泵单拍驱动的
 *    纯同步调用。
 *
 * 与非贴底的配合：原版历史回看时 viewport.atBottom 为 false，控制器会把 BASE 声明从本帧生效
 * 集合里挂起（[HybridRenderController] 的 activeClaims），于是本宿主这一段 BASE 不出槽位、
 * [HybridRenderController.isCoveringOriginalDraw] 随之为 false —— 原版照常绘制，不会出现
 * 「原版被抑制 + 接管块被挂起 = 空屏」。
 *
 * @param controller 生产控制器（档位真值源与登记表都在它手里）
 * @param packageId 本宿主的内置包标识（登记进控制器的内置包名册，设置页不展示、也不受玩家名册影响）
 */
class ScreenTakeoverHost(
    private val controller: HybridRenderController,
    val packageId: String = PACKAGE_ID,
) : HybridSlotSurface, SurfaceTakeoverDeclaring {

    /**
     * 本宿主**默认不声明**整屏接管：它是装配与单测用的脚手架，不是生产声明者。
     *
     * 生产路径的声明者是声明式面（`.screens` 根属性 `takeover="fullscreen"` ⇒
     * [DeclarativeRenderSurface] 覆写 [takeover]）。若这里直接声明 FULLSCREEN，控制器每帧都会
     * 因为「唯一声明 + 交付了 BASE」把原版绘制关掉，而本宿主的载荷只是占位卡片 —— 等于把整屏
     * 刷成一张占位图。所以整屏权限只授予真正铺满视口的那一类面。
     */
    override val takeover: SurfaceTakeover
        get() = SurfaceTakeover.NONE

    /** 本帧被声明为 BASE 的片段身份；null = 本帧没有可接管的片段。 */
    private var claimedFragmentId: FragmentId? = null

    /** 最近一次 [onFrame] 交回的可见行基址（只读记录，不回写任何滚动状态）。 */
    var visibleRowBase: Int = 0
        private set

    /** 是否已登记到控制器（[attach] 之后、[detach] 之前恒为 true；与档位是否生效无关）。 */
    val isAttached: Boolean
        get() = controller.isTakeoverRegistered(packageId)

    /**
     * 登记本宿主（幂等）。
     *
     * 登记只写控制器的接管面名册；**是否真的进注册表**由档位决定（[TakeoverMode.FULLSCREEN]
     * 才参与交付），所以 OVERLAY / OFF 档下 attach 不产生任何交付成本。
     */
    fun attach() {
        controller.attachTakeoverSurface(packageId, this)
    }

    /** 注销本宿主（幂等）：释放注册表条目并作废帧缓存，下一帧回到原版绘制。 */
    fun detach() {
        controller.detachTakeoverSurface(packageId)
    }

    /**
     * 每帧交接（壳层在帧泵里调一次）。
     *
     * 只读 [FragmentFrameSpec.visibleRowBase] 交回本类（供槽位从视口行换算到快照行），
     * **不写回**任何滚动状态；返回值是本帧原版绘制是否该被抑制，调用方直接拿去用，
     * 不许自己再组合「档位 + 是否贴底 + 有没有 BASE 槽位」三个条件。
     *
     * @param frame 本帧呈现面（可见行基址 / 场景 / 动画时钟）
     * @return true = 原版绘制应当让出（[HybridRenderController.isCoveringOriginalDraw]）
     */
    fun onFrame(frame: FragmentFrameSpec): Boolean {
        visibleRowBase = frame.visibleRowBase
        return controller.isCoveringOriginalDraw()
    }

    /**
     * 本帧声明：把**一个已存在的片段**声明成 BASE 层。
     *
     * 为什么必须挑一个既有片段：注册表按 (layer, fragmentId) 归组，声明里的片段身份必须在当帧
     * 片段表里存在，否则这条声明不会被交付（registry 的 candidateOf 直接丢弃）。声明矩形本身
     * 不重要 —— BASE 的份量是「整个可见区」，由控制器的 normalizeBase 统一改写成整视口
     * （单一换算点）。
     *
     * 优先级取本包专用档：与内置切片的 PANEL 声明**不同层**不冲突；同层竞争时（别的包也声明
     * 同一片 BASE）由四键仲裁保证整屏接管赢。
     *
     * @param screenKey 本帧屏指纹（本宿主不按屏过滤：整屏接管对所有屏生效）
     * @param fragments 本帧片段快照
     * @return 至多一条 BASE 声明；本帧没有片段时为空表
     */
    override fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim> {
        val anchor = fragments.firstOrNull()
        if (anchor == null) {
            claimedFragmentId = null
            return emptyList()
        }
        claimedFragmentId = anchor.id
        return listOf(
            LayerClaim(
                packageId = packageId,
                fragmentId = anchor.id,
                layer = LayerKind.BASE,
                priority = CLAIM_PRIORITY,
                order = 0,
                matchPrecision = MATCH_PRECISION,
                hitPolicy = HitPolicy.SWALLOW,
            ),
        )
    }

    /**
     * 把一个片段渲染成整屏槽位。
     *
     * 只为 [buildClaims] 选中的那一片出槽位（无副作用：不读、不写跨帧缓冲）；行号用**快照行**
     * （片段视口行 + [FragmentFrame.visibleRowBase]），列沿用片段矩形。BASE 的整视口改写由控制器
     * 的 normalizeBase 负责，本类不重复实现一遍度量换算。
     *
     * @param frame 该片段的交付帧
     * @return 本片段这一帧的槽位；不是声明的那一片时为空表
     */
    override fun renderSlots(frame: FragmentFrame): List<HybridFragmentSlot> {
        if (frame.fragment.id != claimedFragmentId) return emptyList()
        val rect = frame.fragment.rect
        return listOf(
            HybridFragmentSlot(
                id = SLOT_ID,
                rowStart = rect.rowStart + frame.visibleRowBase,
                rowEnd = rect.rowEnd + frame.visibleRowBase,
                colStart = rect.colStart,
                colEnd = rect.colEnd,
                swallowHit = true,
                payload = HybridFragmentPayload.InfoCard(title = frame.fragment.title, lines = emptyList()),
                layer = LayerKind.BASE,
            ),
        )
    }

    companion object {
        /** 内置整屏接管包标识（登记进控制器的内置包名册）。 */
        const val PACKAGE_ID: String = "eratw.builtin.takeover"

        /** 整屏槽位的稳定 id（Compose 侧 key 的组成部分，跨帧不变）。 */
        private const val SLOT_ID: String = "takeover.base"

        /** 声明优先级：压过内置切片的 PANEL 档（同层竞争时整屏接管赢）。 */
        private const val CLAIM_PRIORITY: Int = 100

        /** 匹配精度：整屏接管对任何屏都精确命中。 */
        private const val MATCH_PRECISION: Int = 3
    }
}
