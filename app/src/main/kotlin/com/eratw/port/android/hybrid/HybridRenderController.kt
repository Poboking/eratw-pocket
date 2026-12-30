package com.eratw.port.android.hybrid

import com.eratw.port.android.RenderOpenRow
import com.eratw.port.android.ui.design.ShellThemeId
import com.eratw.port.android.ui.design.shellThemeIdOf
import com.kotera.port.core.mod.ModRenderSink
import com.kotera.port.core.screen.ScreenKey
import com.kotera.port.core.screen.ScreenKeyBuilder
import com.kotera.port.core.screen.ScreenRow
import com.kotera.port.core.screen.ScreenRowControl
import com.kotera.port.render.canvas.ConsoleGridMetrics
import com.kotera.port.render.frame.ExtractionStats
import com.kotera.port.render.frame.FragmentDeliveryReport
import com.kotera.port.render.frame.FragmentExtractor
import com.kotera.port.render.frame.FragmentFrame
import com.kotera.port.render.frame.FragmentFrameSpec
import com.kotera.port.render.frame.FragmentHitGate
import com.kotera.port.render.frame.FragmentId
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.frame.FragmentSurface
import com.kotera.port.render.frame.FragmentSurfaceRegistry
import com.kotera.port.render.frame.HitPolicy
import com.kotera.port.render.frame.HitResolution
import com.kotera.port.render.frame.LayerClaim
import com.kotera.port.render.frame.LayerKind
import com.kotera.port.render.frame.ResolvedFragmentClaim
import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.api.PackageScreenManifest
import com.kotera.port.render.api.ScreenDeclValidator
import com.kotera.port.render.api.ScreenStateSnapshot
import com.kotera.port.modapi.render.RenderDecl
import com.kotera.port.modapi.render.RenderRegistration
import com.kotera.port.modapi.render.RenderStatus

/**
 * 接管一个包的全部片段槽位（HYBRID-UI-1 W2 共享协议；:app 侧实现与本接口同源）。
 *
 * 两个方法都是**被帧泵单拍驱动**的纯同步调用，实现方不许自己起线程、定时器或 Choreographer。
 * 本接口**没有**任何跨调用的帧缓冲（HYBRID-REFACTOR-1 P0-3）：一帧里先 [buildClaims] 声明
 * 要哪几个片段，注册表再按片段逐个调 [renderSlots]，每一片各交自己这一块的槽位。谁被成功
 * 交付只由注册表记账，实现方不保留「上一帧剩下的槽位」，因此也没有需要事后按声明集合过滤的
 * 残帧 —— 旧的三方法（beginFrame / present 写内部缓冲 / drainSlots）已删除。
 */
interface HybridSlotSurface {

    /**
     * 本帧要接管的片段声明（每帧重算：片段集合与矩形随屏变化）。
     *
     * @param screenKey 本帧屏指纹（同一屏内稳定）。
     * @param fragments 本帧提取出的全部片段（已按屏结构切好）。
     * @return 声明列表；空 = 本帧不接管任何片段。
     */
    fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim>

    /**
     * 把一个片段渲染成零到多个槽位。
     *
     * 只为本片段生成槽位，不许读取、追加或依赖同帧其它片段的产出（无副作用、可重入、可只调
     * 其中一片）。行号口径：片段矩形是**视口行**，返回值一律用**快照行**（视口行 + [FragmentFrame.visibleRowBase]）。
     *
     * @param frame 该片段的交付帧（活屏、屏指纹、可见行基址、单调时钟）。
     * @return 本片段这一帧的槽位；空表 = 本片段这帧不铺任何东西。
     */
    fun renderSlots(frame: FragmentFrame): List<HybridFragmentSlot>
}

/**
 * 混合覆盖层的生产枢纽（HYBRID-UI-1 W2 / R1–R3，HYBRID-REFACTOR-1 P0-3 收口）：把「一帧控制台」
 * 变成「一组槽位 + 一个命中闸」。
 *
 * 设计要点（硬约束，改之前先看波次契约）：
 * 1. **脏检测在控制器里，不在壳层里**：只认度量快照值相等 + 发布代数 + 可见行基址 + 函数键
 *    四项；静止帧零提取、零分配、零 present，壳层不必自己记忆任何东西。
 * 2. **关态彻底短路**：[setEnabled] 传 false 时同步关掉注册表、清空命中闸与脏键并立刻返回 OFF；
 *    [syncFrame] 关态连屏指纹都不构造。壳层因此可以无脑每帧调一次。
 * 3. **命中只有一条闸**：[interceptHit] 是本类唯一对外命中判定，壳层只把它交给
 *    CanvasConsoleView.fragmentHitInterceptor 这一个入口，不许在别处补判定。
 * 4. **死手开关白拿**：present 抛异常的片段由注册表按（包 + 片段）摘除，下一帧不再调用它，
 *    也不影响同包其它片段与命中闸的其余部分。
 * 5. **整个混合阶段独立异常隔离**：[syncFrame] 自己兜住提取 / 声明 / 交付 / 槽位组装里抛出的
 *    Exception，只累计失败计数并降级 [HybridOverlayState.OFF]（清命中闸），**绝不外抛** ——
 *    外层主帧泵的 UiFaultBreaker 是按游戏主帧计的，覆盖层坏了不许把游戏一起停掉。
 * 6. **BASE 层非贴底自动挂起**：玩家向上回看历史时不给 BASE 槽位（不铺整视口不透明底色），
 *    否则原版历史正文会被整块盖死；滚回底部下一帧自动恢复（原版 ScrollBar.Value == Maximum 口径）。
 *
 * 线程口径：只在 UI 线程（主帧泵）调用；内部不做同步，也没有自己的线程。
 *
 * @param registry 片段注册表（生产用缺省实例；单测可注入同一实例观察交付次数）
 * @param frameBudget 单帧耗时账本（HYBRID-UI-W3B §7-7，缺省 16ms 预算 / 240 帧窗口）
 */
class HybridRenderController(
    val registry: FragmentSurfaceRegistry = FragmentSurfaceRegistry(),
    val frameBudget: HybridFrameBudgetTracker = HybridFrameBudgetTracker(),
    private val languageProvider: () -> String = { DEFAULT_RENDER_LANGUAGE },
    /**
     * 取单调时钟（纳秒）。**纯函数注入缝**：生产恒缺省 [System.nanoTime]；单测注入定值时钟，
     * 让「帧预算记账」的断言不再依赖真实耗时。
     *
     * 为什么必须有这个缝：本控制器每帧记「这一帧花了多少纳秒」，用真实墙钟写的用例在全量并发
     * 负载下会抖（本机实测同一条用例三次读数 38.9 ms / 80.9 ms / 582 ms），那不是回归而是判据
     * 不稳。与 `fourPieceMove` / `PatchCompiler` 的纯函数参数缝同一条口径：无全局开关、无环境
     * 变量、无测试专用分支。
     */
    private val nanoClock: () -> Long = System::nanoTime,
) {

    /**
     * 已登记接管面（包名 → 适配器）。
     *
     * 并发口径（F-E-01）：VM 线程经 [SinkBridge] 写、UI 帧泵遍历，旧实现是普通 LinkedHashMap，
     * 帧泵迭代与 VM 线程 put/remove 并发会抛 CME 并被 syncFrame 吞成静默降级。这里改成
     * **写时复制不可变 Map + [Volatile] 发布**：写侧在 [sinkLock] 内复制一份 LinkedHashMap、
     * 改完整体替换（[registerSurface] / [unregisterSurface] / [removeSurfaceEntry]），读侧
     * （帧泵 [recomputeFrame]、[declaredTakeoverPackages]、[deriveOverlayTheme]、
     * [deliveredBaseOf]、[surfaceCount]）直接读引用并遍历，拿到的是永不被原地修改的快照，
     * 零锁、无 CME。保留 LinkedHashMap 插入序（帧泵按登记序 updateClaims，顺序即交付序）。
     */
    @Volatile
    private var surfaces: Map<String, SurfaceAdapter> = LinkedHashMap()

    private var cachedState: HybridOverlayState = HybridOverlayState.OFF
    private var gate: FragmentHitGate? = null
    private var delivery: FragmentDeliveryReport? = null

    private var frameRevision: Long = Long.MIN_VALUE
    private var frameRowBase: Int = Int.MIN_VALUE
    private var frameFunctionKey: String? = null
    private var frameMetrics: ConsoleGridMetrics? = null
    private var epoch: Long = 0L
    private var frameFailures: Int = 0
    private var lastFailureName: String? = null
    private var lastStats: ExtractionStats? = null

    /** 本帧是否真的交付了覆盖视口的 BASE 槽位（[isCoveringOriginalDraw] 的第二个条件）。 */
    private var coveringBaseDelivered: Boolean = false

    /** 最近一次「多面同时声明 FULLSCREEN」的签名（诊断去重用，不跨帧携带语义）。 */
    private var lastMultiTakeoverSignature: String? = null

    /** 最近一次「本帧主题声明」的签名（诊断去重用；主题本身每帧重算，不缓存身份）。 */
    private var lastSkinSignature: String? = null

    /** 玩家关掉的包名册（设置页写、渲染前查；缺省空 = 全开）。 */
    private var disabledPackages: Set<String> = emptySet()

    /** 宿主自管的 6 个内置接管面（不出现在设置页清单里）。 */
    private var builtInPackageIds: Set<String> = emptySet()

    /** 每帧快照构造器（进程内单调 generation）。 */
    private val snapshotBuilder = ScreenStateSnapshotBuilder(languageProvider)

    /** 最近一帧快照（声明式接管面的 [RenderContext.state] 来源）。 */
    private var lastSnapshot: ScreenStateSnapshot? = null

    /** 第三方经 [ModRenderSink] 声明的屏（包名 → 声明表，按声明顺序）。 */
    private val sinkDecls = LinkedHashMap<String, List<RenderDecl>>()

    /** 汇面同步锁：declare / revoke / status 可能在 VM 线程与 UI 线程交错调用。 */
    private val sinkLock = Any()

    /** 渲染面取证日志（拒载原因等；非玩家可见文案）。 */
    private var renderLogSink: (String) -> Unit = {}

    /** 最近一次算出的覆盖层状态（关态或降级后恒为 HybridOverlayState.OFF）。 */
    val state: HybridOverlayState
        get() = cachedState

    /**
     * 本帧接管档位（HYBRID-OPEN-W4B A4 的单一真值源，**永远是推导输出**）。
     *
     * [TakeoverMode.FULLSCREEN] 才允许 [isCoveringOriginalDraw] 为 true；[TakeoverMode.OVERLAY]
     * 是与既有行为逐位等价的叠加档；[TakeoverMode.OFF] 由总开关直接给。
     *
     * 推导口径（架构组定稿）：「谁有权整屏接管」= 面自己的 [SurfaceTakeover] 声明（固有属性，
     * 一处声明、这里读取）；「什么时候真接管」= 本帧是否真的交付了 BASE。所以写入口只有
     * [setEnabled]（OFF 与开闸基线）与每帧推导，壳层与接管宿主都不许自己设档位。
     */
    var takeoverMode: TakeoverMode = TakeoverMode.OFF
        private set

    /** [state] 的函数式等价物（与契约里的方法名一致）。 */
    fun currentState(): HybridOverlayState = cachedState

    /**
     * 整屏接管判据：原版绘制要不要让出（HYBRID-OPEN-W4B A4 的单一判据）。
     *
     * 为 true 的必要且充分条件是：档位为 [TakeoverMode.FULLSCREEN] **且**本帧真的交付了一块覆盖
     * 视口的 BASE 槽位。第二个条件不是冗余：玩家向上回看历史时 BASE 声明会被挂起（[activeClaims]），
     * 此时若只看档位就会「原版不画 + 接管块也没画」= 空屏，所以判据必须跟着本帧实际交付走。
     *
     * 判据由控制器自身状态推出，调用方不许自己再组合「档位 + 贴底 + 槽位集合」三个条件。
     *
     * @return true = 原版绘制应当让出（壳层据此抑制 drawScreen，但仍须照常泵帧）
     */
    fun isCoveringOriginalDraw(): Boolean =
        takeoverMode == TakeoverMode.FULLSCREEN && coveringBaseDelivered

    /** 最近一次交付报告（诊断与单测用）：关态或从未开过时为 null。 */
    fun lastDeliveryReport(): FragmentDeliveryReport? = delivery

    /** 已在 [surfaces] 里登记的包数（诊断用）。 */
    fun surfaceCount(): Int = surfaces.size

    /** 混合阶段内部异常累计次数（诊断与单测用；这些异常不会抛给帧泵，也不会拖停主帧）。 */
    fun failureCount(): Int = frameFailures

    /** 最近一次内部异常的异常类名（诊断用，便于汇报里写明是哪一类炸的）。 */
    fun lastFailureName(): String? = lastFailureName

    /**
     * 最近一帧的提取覆盖率读数（HYBRID-UI-W3B 阶段 2 的可观测入口）：总行数、识别行数、
     * 未识别行数与图元行数。关态或清空后为 null；与片段表来自同一次提取。
     */
    fun lastExtractionStats(): ExtractionStats? = lastStats

    /**
     * 单帧耗时账本的只读快照（HYBRID-UI-W3B §7-7）：总帧数、超 16ms 帧数、最近窗口 p95 与最大值。
     *
     * 关态不记账（[syncFrame] 在短路处就返回了），所以这里的读数只覆盖「覆盖层真正开着的帧」。
     * 返回不可变快照，可在任意线程读；本方法本身不做同步也不分配环形缓冲。
     */
    fun frameBudgetSnapshot(): FrameBudgetSnapshot = frameBudget.snapshot()

    /**
     * 登记一个接管方（通常一包一个）。
     *
     * 注册表没有单独的 register 方法：它按「包 + 声明」整体覆盖式 claim，所以这里先用**空声明**
     * 占位（claimCount 立刻可见），等下一帧 [syncFrame] 用真实声明覆盖。重复登记同 packageId
     * 视为换实现。
     *
     * @param packageId 包标识（冲突与死手开关的匹配键）
     * @param surface 接管方实现（无副作用 renderSlots 那一版）
     */
    fun registerSurface(packageId: String, surface: HybridSlotSurface) {
        val adapter = SurfaceAdapter(surface)
        replaceSurfaces { it[packageId] = adapter }
        registry.claim(packageId, adapter, emptyList())
        // 登记即尊重玩家名册：关着的包重新登记（装包 / 重连）也不许偷偷复活。
        if (packageId in disabledPackages) registry.suspend(packageId)
    }

    /**
     * 在 [sinkLock] 内复制当前 [surfaces]、交给 [mutate] 改副本、再整体发布。
     *
     * 所有 surfaces 写都走这一个口（含 VM 线程 SinkBridge 持锁重入与 UI 线程装配），
     * 读侧零锁；副本发布后旧 Map 不再被原地改动，帧泵手里的快照始终安全。
     */
    private inline fun replaceSurfaces(mutate: (MutableMap<String, SurfaceAdapter>) -> Unit) {
        synchronized(sinkLock) {
            val next = LinkedHashMap(surfaces)
            mutate(next)
            surfaces = next
        }
    }

    /** 仅摘除 map 条目（不动注册表、不作废帧脏键）；返回是否真的摘掉。帧末解绑专用。 */
    private fun removeSurfaceEntry(packageId: String): Boolean {
        var removed = false
        synchronized(sinkLock) {
            if (packageId in surfaces) {
                val next = LinkedHashMap(surfaces)
                next.remove(packageId)
                surfaces = next
                removed = true
            }
        }
        return removed
    }

    /**
     * 注销一个接管方（包卸载、会话关闭、作者撤回声明时调用）。
     *
     * 幂等：没登记过也直接返回，不抛。注销后强制作废四项脏键与命中闸并把缓存状态归 OFF ——
     * 否则下一帧会拿已注销包的缓存状态继续铺最后一帧的槽位，屏上就留下一块点不动的死图。
     *
     * @param packageId 包标识
     * @return true = 本次真的摘掉了登记或注册表条目
     */
    fun unregisterSurface(packageId: String): Boolean {
        val removed = removeSurfaceEntry(packageId)
        val released = registry.release(packageId)
        invalidateFrame()
        return removed || released
    }

    /**
     * 同步单包挂起名册（设置页关掉某些包的声明式接管时调用）。
     *
     * 只增量动注册表：名册内的包 suspend、移出名册的包 resume；内置接管面不受本名册影响
     * （名册是玩家面开关，内置面由宿主自管）。变更后作废脏键，下一帧必然重算。
     *
     * @param disabled 被玩家关闭的包集合（缺省空 = 全开）
     */
    fun setDisabledPackages(disabled: Set<String>) {
        val next = disabled.toSet()
        if (next == disabledPackages) return
        disabledPackages = next
        for (packageId in registry.registeredPackages()) {
            if (packageId in builtInPackageIds) continue
            if (packageId in next) registry.suspend(packageId) else registry.resume(packageId)
        }
        invalidateFrame()
    }

    /**
     * 设置页卡片的数据源：按包的只读读数。
     *
     * 口径 = 注册表里真实登记过的包（内置 6 包除外）+ 每包注册表 statsOf / isSuspended；
     * 不另存一份状态副本，卡片每次重组读到的就是渲染管线当下的事实。墓碑计数目前注册表不外露，
     * 先记 0（渲染面墓碑由注册表内部死手表处置）。
     *
     * @return 未排序的原始行（排序与筛选归 RenderOpenManage）
     */
    fun renderOpenRows(): List<RenderOpenRow> =
        registry.registeredPackages()
            .filter { it !in builtInPackageIds }
            .map { packageId ->
                val stats = registry.statsOf(packageId)
                RenderOpenRow(
                    packageId = packageId,
                    activeClaims = stats?.claims ?: 0,
                    conflictCount = stats?.conflicts ?: 0,
                    tombstonedCount = 0,
                    enabled = !registry.isSuspended(packageId),
                )
            }

    /**
     * 暴露成 mod 面渲染汇（v25 RENDER 唯一注入缝）：装配层把它塞进 ModHostWiring.renderSink，
     * 每个第三方 context 的 render 就落到这里。
     *
     * 语义：同一包多次 declare 是追加（每次一条屏声明）；revokeAll 整包清空并注销接管面。
     * 声明先过 ScreenDeclValidator 复核，非法只拒这一条（记日志、返回空句柄），不连带作废
     * 该包已经合法的屏 —— 一条坏声明不该把同包其余屏一起打死。
     *
     * @param logSink 拒载原因日志面（取证行）
     * @return 渲染汇实现
     */
    fun asModRenderSink(logSink: (String) -> Unit = {}): ModRenderSink {
        renderLogSink = logSink
        return SinkBridge()
    }

    private inner class SinkBridge : ModRenderSink {

        override fun declare(packageId: String, decl: RenderDecl): RenderRegistration {
            val accepted = synchronized(sinkLock) {
                val next = sinkDecls[packageId].orEmpty() + decl
                val violations = ScreenDeclValidator.validate(PackageScreenManifest(packageId, next))
                if (violations.isNotEmpty()) {
                    renderLogSink("hybrid.render pkg=" + packageId + " declare=invalid " + violations.first())
                    false
                } else {
                    sinkDecls[packageId] = next
                    publishLocked(packageId, next)
                    true
                }
            }
            if (!accepted) return RenderRegistration { }
            return RenderRegistration { revokeOne(packageId, decl) }
        }

        override fun revokeAll(packageId: String): Int = synchronized(sinkLock) {
            val removed = sinkDecls.remove(packageId)?.size ?: 0
            if (removed > 0) unregisterSurface(packageId)
            removed
        }

        override fun status(packageId: String): RenderStatus {
            val declared = synchronized(sinkLock) { sinkDecls[packageId]?.size ?: 0 }
            val stats = registry.statsOf(packageId)
            return RenderStatus(
                packageId = packageId,
                declaredScreens = declared,
                activeClaims = stats?.claims ?: 0,
                delivered = stats?.delivered ?: 0L,
                conflicts = stats?.conflicts ?: 0,
                failures = stats?.failures ?: 0,
                timeouts = stats?.timeouts ?: 0L,
                suspended = registry.isSuspended(packageId),
            )
        }
    }

    /** 按身份摘掉一条声明（declare 返回句柄的撤销路径，幂等）。 */
    private fun revokeOne(packageId: String, decl: RenderDecl) {
        synchronized(sinkLock) {
            val current = sinkDecls[packageId] ?: return
            var removed = false
            val next = current.filter { item ->
                if (!removed && item === decl) {
                    removed = true
                    false
                } else {
                    true
                }
            }
            if (!removed) return
            if (next.isEmpty()) {
                sinkDecls.remove(packageId)
                unregisterSurface(packageId)
            } else {
                sinkDecls[packageId] = next
                publishLocked(packageId, next)
            }
        }
    }

    /** 按包重建声明式接管面并整体覆盖登记（调用方须持 sinkLock）。 */
    private fun publishLocked(packageId: String, decls: List<RenderDecl>) {
        val surface = DeclarativeRenderSurface(
            packageId = packageId,
            declarations = decls,
            snapshotProvider = { lastSnapshot },
            logSink = renderLogSink,
            // 根级意图由 loader 逐屏盖章到每个 RenderDecl（架构组裁决 2）：这里读元素，不改
            // mod-api 的 declare 签名，生产装配行一个字符都不用动。
            rootTakeover = decls.firstOrNull()?.takeover,
            rootTheme = decls.firstOrNull()?.theme,
        )
        registerSurface(packageId, surface)
    }

    /**
     * 热切总开关（设置页改完回前台立刻生效的那条路）。
     *
     * 开：同步注册表 enabled，返回上次缓存状态（下一帧 [syncFrame] 重算，避免在 onResume
     * 里做提取）。关：同步注册表、清空脏键与命中闸、状态立即归 OFF，这一秒起零提取、零分配、
     * 零覆盖层节点，命中拦截立刻放行。
     *
     * @param enabled 新的开关值
     * @return 切换后的状态
     */
    fun setEnabled(enabled: Boolean): HybridOverlayState = when {
        !enabled -> setTakeoverMode(TakeoverMode.OFF)
        // 开总闸不该降档：已在 FULLSCREEN 就保持整屏接管（否则设置页每次 onResume 的
        // setEnabled(true) 都会把整屏档静默打回 OVERLAY）。只在关态开闸时补 OVERLAY，
        // 下一帧由推导决定是否升档（档位是输出，不是输入）。
        takeoverMode != TakeoverMode.OFF -> cachedState
        else -> setTakeoverMode(TakeoverMode.OVERLAY)
    }

    /**
     * 整屏接管宿主登记表（包标识 → 宿主；HYBRID-OPEN-W4B A4）。
     *
     * 与 [surfaces] 分开存是刻意的：surfaces 是「本帧真的在注册表里」的那一份，本表是
     * 「宿主装了谁」。档位切走时只释放前者，宿主仍留在本表里等下次切回来 —— 于是没有哪个
     * 调用点需要「记得重新登记」或「记得释放」。
     */
    private val takeoverBindings = LinkedHashMap<String, HybridSlotSurface>()

    /**
     * 登记一个整屏接管宿主（内置接管面的唯一装配点）。
     *
     * 只写登记表；**是否真的进注册表由档位决定**（[TakeoverMode.FULLSCREEN] 才参与交付），
     * 所以 OVERLAY / OFF 档下登记一个宿主是零交付成本的。包标识同时进内置包名册：设置页不展示、
     * 玩家名册（[setDisabledPackages]）也不会把它连带挂起。
     *
     * @param packageId 内置接管包标识
     * @param surface 整屏接管面
     */
    fun attachTakeoverSurface(packageId: String, surface: HybridSlotSurface) {
        builtInPackageIds = builtInPackageIds + packageId
        takeoverBindings[packageId] = surface
        // 绑定条件不是「档位 == FULLSCREEN」（那会和「交付 BASE 才升档」互为前提，永远升不上
        // 去），而是「注册表开着」：登记的宿主由每帧推导决定是否真的要，OVERLAY 档下它照样
        // 参与声明，只是推导不给 FULLSCREEN。
        if (registry.enabled) registerSurface(packageId, surface)
    }

    /**
     * 注销一个整屏接管宿主（幂等）。
     *
     * @param packageId 内置接管包标识
     * @return true = 本次真的摘掉了登记或注册表条目
     */
    fun detachTakeoverSurface(packageId: String): Boolean {
        val known = takeoverBindings.remove(packageId) != null
        val released = unregisterSurface(packageId)
        return known || released
    }

    /** 该包是否已登记为整屏接管宿主（诊断与单测用；与档位是否生效无关）。 */
    fun isTakeoverRegistered(packageId: String): Boolean = packageId in takeoverBindings

    /**
     * 写档位（**仅供关态收口与开闸基线**；FULLSCREEN 由每帧推导写，外部一律不许调）。
     *
     * 口径（架构组 2026-11-30 定稿）：档位永远是推导输出 ——「谁有权整屏接管」是面声明
     * （[SurfaceTakeover]），「什么时候真接管」由 [recomputeFrame] 按「唯一声明 + 本帧交付了
     * BASE」每帧算。这里只处理两种非推导输入：
     * - [TakeoverMode.OFF]：注册表关、整屏接管面全部释放、状态一帧内回 [HybridOverlayState.OFF]；
     * - [TakeoverMode.OVERLAY]：开闸基线（下一帧起由推导决定是否升到 FULLSCREEN）。
     *
     * 同档位重复设置是幂等的：不切档就不作废脏键，直接交回缓存状态（静止帧零重算）。
     *
     * @param mode 新档位
     * @return 切换后的状态（切到开态时返回 OFF，表示「下一帧才重算」）
     */
    internal fun setTakeoverMode(mode: TakeoverMode): HybridOverlayState {
        val unchanged = mode == takeoverMode
        takeoverMode = mode
        if (mode == TakeoverMode.OFF) {
            invalidateToOff()
        } else if (!unchanged) {
            registry.enabled = true
            invalidateFrame()
        }
        return cachedState
    }

    /** 关态收口：注册表关 + 整屏接管面释放 + 作废一帧缓存（档位切 OFF 的唯一路径）。 */
    private fun invalidateToOff() {
        registry.enabled = false
        releaseTakeoverSurfaces()
        invalidateFrame()
    }

    /**
     * 按面声明同步整屏接管宿主进注册表（**准备期**，先于本帧交付）。
     *
     * 绑定条件 = 面自己声明 [SurfaceTakeover.FULLSCREEN]，与档位无关 —— 否则「要进注册表才交付
     * BASE」与「交付 BASE 才升档」互为前提，永远升不上去（架构组 2026-11-30 裁决 2 第 3 点）。
     * 撤销路径直接动注册表与 [surfaces]，不走 [unregisterSurface]：那会作废本帧脏键，
     * 在重算中途把刚记下的帧键清掉。
     */
    private fun addDeclarationBindings() {
        for ((packageId, surface) in takeoverBindings) {
            if ((surface as? SurfaceTakeoverDeclaring)?.takeover != SurfaceTakeover.FULLSCREEN) continue
            if (!surfaces.containsKey(packageId)) registerSurface(packageId, surface)
        }
    }

    /**
     * 帧末摘掉「本帧不再声明整屏接管」的宿主（**只解绑，不再新增**）。
     *
     * 解绑必须晚于 drainSlots：帧前摘掉一个已绑定/已产出槽位的面，槽位仍留在 pending 里、
     * 引用却已释放的注册信息 ⇒ 竞态型偶发丢帧/NPE（架构组 m00583 时序硬约束）。
     */
    private fun releaseStaleDeclarationBindings() {
        for ((packageId, surface) in takeoverBindings) {
            if ((surface as? SurfaceTakeoverDeclaring)?.takeover == SurfaceTakeover.FULLSCREEN) continue
            if (removeSurfaceEntry(packageId)) registry.release(packageId)
        }
    }

    /** 本帧声明整屏接管的面（已登记面与宿主登记表取并集，按包标识去重）。 */
    private fun declaredTakeoverPackages(): List<String> =
        (surfaces.keys + takeoverBindings.keys).distinct().filter { packageId ->
            val surface = surfaces[packageId]?.surface ?: takeoverBindings[packageId]
            (surface as? SurfaceTakeoverDeclaring)?.takeover == SurfaceTakeover.FULLSCREEN
        }

    /**
     * 多面同时声明 FULLSCREEN 的诊断（同一签名只报一次，不刷屏）。
     *
     * 多声明**不回退到「随便挑一个」**：那会让两个整屏面互相盖成黑屏。正确处置是本帧留在
     * OVERLAY，由声明方自己修正意图。
     */
    private fun logMultipleTakeoverDeclarations(packages: List<String>) {
        val signature = "multi:" + packages.sorted().joinToString(",")
        if (signature == lastMultiTakeoverSignature) return
        lastMultiTakeoverSignature = signature
        renderLogSink("hybrid.takeover pkg=multi declares=" + signature + " mode=overlay")
    }

    /**
     * 本帧的壳层主题身份：只看**本帧真的交付了槽位**的包，取它们声明的主题 token。
     *
     * 口径与接管档位同构（都是推导输出、不是输入）：
     * - 没有包声明主题 ⇒ null（经典档，与声明通道上线前像素一致）；
     * - 恰好一种 token ⇒ 交给壳层词表归一，未知名字落经典档（不炸渲染）；
     * - 多种 token ⇒ null 并按签名去重报一条诊断。多包各要各的主题时不猜：随便挑一个会让
     *   同屏两包互相串色，正确处置是作者自己对齐。
     *
     * 为什么按「本帧 active」而不是「登记过的包」：声明了主题但本帧没上屏的包不该染色，
     * 否则装包先后顺序会让屏上出现「没内容却换了皮」的怪相。
     */
    private fun deriveOverlayTheme(active: List<ResolvedFragmentClaim>): ShellThemeId? {
        val declared = active.mapNotNull { entry ->
            val surface = surfaces[entry.claim.packageId]?.surface ?: return@mapNotNull null
            val token = (surface as? SurfaceThemeDeclaring)?.theme ?: return@mapNotNull null
            entry.claim.packageId to token
        }.distinct()
        if (declared.isEmpty()) {
            lastSkinSignature = null
            return null
        }
        val tokens = declared.map { it.second }.distinct()
        val id = tokens.singleOrNull()?.let { shellThemeIdOf(it) }
        val signature = declared.map { it.first + "=" + it.second }.sorted().joinToString(",")
        if (signature != lastSkinSignature) {
            lastSkinSignature = signature
            if (tokens.size > 1) {
                renderLogSink("hybrid.skin pkg=multi declares=" + signature + " mode=classic")
            } else if (id == null) {
                renderLogSink("hybrid.skin theme=" + tokens.single() + " unknown, mode=classic")
            }
        }
        return if (tokens.size == 1) id else null
    }

    /** 把整屏接管面全部从注册表释放（登记表保留，等下次切回 FULLSCREEN 再登记）。 */
    private fun releaseTakeoverSurfaces() {
        for (packageId in takeoverBindings.keys.toList()) unregisterSurface(packageId)
    }

    /**
     * 作废一帧缓存：四项脏键 + 命中闸 + 交付报告 + 覆盖率读数 + 快照 + 整屏判据 + 缓存状态。
     *
     * 单一复位点（HYBRID-OPEN-W4B A4）：既有 [setEnabled] / [unregisterSurface] /
     * [setDisabledPackages] 三处各抄过一份，第四份绝不许再抄。不动注册表总开关
     * （[FragmentSurfaceRegistry.enabled] 的开关是档位语义，只有 [setTakeoverMode] 与
     * [setEnabled] 的关态路径负责）。
     */
    private fun invalidateFrame() {
        frameRevision = Long.MIN_VALUE
        frameRowBase = Int.MIN_VALUE
        frameFunctionKey = null
        frameMetrics = null
        gate = null
        delivery = null
        lastStats = null
        lastSnapshot = null
        coveringBaseDelivered = false
        cachedState = HybridOverlayState.OFF
    }

    /**
     * 本帧实际生效的声明里有没有「整屏接管方交付的 BASE 槽位」。
     *
     * 三个条件缺一不可：层必须是 BASE、声明方必须是已登记的整屏接管宿主、该片段本帧真的产出了
     * BASE 槽位（只被 resolved 但 renderSlots 产空表不算覆盖）。
     *
     * @param active 本帧生效声明（[activeClaims] 的输出）
     * @return true = 整屏接管块真的上屏了
     */
    private fun deliveredBaseOf(packageId: String, active: List<ResolvedFragmentClaim>): Boolean =
        active.any { entry ->
            entry.claim.layer == LayerKind.BASE &&
                entry.claim.packageId == packageId &&
                surfaces[packageId]?.staged?.get(entry.claim.fragmentId).orEmpty()
                    .any { slot -> slot.layer == LayerKind.BASE }
        }

    /**
     * 主帧泵单拍：把一帧控制台同步成覆盖层状态。
     *
     * 关态 / 没有活屏 / 没有度量快照时清掉命中闸并返回 OFF（不构造屏指纹、不提取、不交付）。
     * 四项脏键都没变时直接返回缓存状态（静止帧零重算）。任何 Exception 都在本方法内消化成
     * 「这一帧没有覆盖层」：计数 +1、清闸、返回 OFF，不向调用方抛。
     *
     * @param screen 本帧活屏（CanvasConsoleView.activeConsoleScreen()）
     * @param functionKey 当前页面函数键（GameHost.currentScreenFunctionKey()）
     * @param frameRevision 控制台发布代数（GameHost.consoleFrameRevision()）
     * @param metrics 本帧坐标桥快照（CanvasConsoleView.gridMetricsSnapshot()）
     * @return 本帧覆盖层状态（不可变，可直接塞进 Compose 状态）
     */
    fun syncFrame(
        screen: ConsoleScreen?,
        functionKey: String?,
        frameRevision: Long,
        metrics: ConsoleGridMetrics?,
    ): HybridOverlayState {
        if (!registry.enabled || screen == null || metrics == null) {
            gate = null
            lastStats = null
            coveringBaseDelivered = false
            return HybridOverlayState.OFF
        }
        val startedAtNanos = nanoClock()
        val next = runCatching {
            if (frameChanged(functionKey, frameRevision, screen.visibleRowBase, metrics)) {
                recomputeFrame(screen, functionKey, frameRevision, metrics)
            } else {
                cachedState
            }
        }.getOrElse { t ->
            // 契约要求覆盖层任何异常都不许外抛拖死主帧泵；但 Error（含 OOM）仍走崩溃处理器，
            // 不许在这里被顺手吞掉。
            if (t !is Exception) throw t
            degradeToOff(t)
        }
        // 开态的每一帧都记账：脏帧重算与静止帧缓存返回都是真实的主帧成本，只记前者会让
        // p95 看不见「每帧都走一遍脏键比较」的底噪。关态在上面短路，不进本账本。
        frameBudget.record(nanoClock() - startedAtNanos)
        return next
    }

    /**
     * 失败降级：计数 +1、清命中闸、状态归 OFF 并返回它。
     *
     * 脏键**保留本帧的值**（[recomputeFrame] 进门就先记账），所以同一个坏帧不会因为状态是 OFF 就
     * 在 60fps 上反复重算 —— 下一次重试发生在屏内容真正变化（发布代数 / 函数键 / 基址 / 度量变）时。
     *
     * @param t 本帧吞掉的内部异常（只记类名，不留引用）
     */
    private fun degradeToOff(t: Exception): HybridOverlayState {
        frameFailures += 1
        lastFailureName = t.javaClass.simpleName
        gate = null
        lastStats = null
        coveringBaseDelivered = false
        cachedState = HybridOverlayState.OFF
        return cachedState
    }

    /** 脏键已变时重算一帧：指纹 → 提取 → 声明 → 交付 → 槽位 → 命中闸。 */
    private fun recomputeFrame(
        screen: ConsoleScreen,
        functionKey: String?,
        frameRevision: Long,
        metrics: ConsoleGridMetrics,
    ): HybridOverlayState {
        // 帧前只做新增绑定：声明 FULLSCREEN 的面必须在本帧就已进注册表，否则它交付不了 BASE、
        // 推导就永远升不了档（先破循环再算档位）。解绑一律留到帧末（见 releaseStaleDeclarationBindings）。
        addDeclarationBindings()
        // 脏键先记账再算：本帧若抛异常（下面任何一步），下一帧不会在同一坏帧上反复重试。
        this.frameRevision = frameRevision
        frameRowBase = screen.visibleRowBase
        frameFunctionKey = functionKey
        frameMetrics = metrics

        // P1-3：同一脏帧的正文只取一次，指纹与提取共享同一份快照 —— 两次取文在帧间滚动时
        // 可能拿到前后两屏，指纹与片段就会各说各话。
        val texts = screen.snapshotText()
        val screenKey = buildScreenKey(screen, functionKey, texts)
        // 同一份 texts 只喂一次提取：覆盖率读数与片段表必须来自同一帧快照，否则 stats 会与
        // 实际铺出来的槽位各说各话（一帧只取一次快照的口径同样覆盖 stats）。
        val extraction = FragmentExtractor.extractWithStats(screen, screenKey, texts)
        lastStats = extraction.stats
        val fragments = extraction.fragments
        epoch += 1
        // 每帧只构造一次不可变快照：自定义内容与命中的 RenderContext 都读它，不逐字段轮询活屏。
        lastSnapshot = snapshotBuilder.build(screen, functionKey, fragments)
        // 帧泵一次性快照：VM 线程可能在本帧期间替换 surfaces（写时复制），遍历与槽位回查都用
        // 这一份不可变快照，既不会 CME，也不会拿到「已被本帧 beginFrame 之外」的新适配器。
        val frameSurfaces = surfaces
        for ((packageId, adapter) in frameSurfaces) {
            adapter.beginFrame()
            registry.updateClaims(packageId, adapter, claimsOf(adapter.surface, screenKey, fragments))
        }
        val report = registry.deliverAll(
            epoch = epoch,
            screenKey = screenKey,
            fragments = fragments,
            screen = screen,
            frame = FragmentFrameSpec(visibleRowBase = frameRowBase),
        )
        delivery = report
        val active = activeClaims(report, screen.viewport.atBottom)
        val slots = mutableListOf<HybridFragmentSlot>()
        for (entry in active) {
            val adapter = frameSurfaces[entry.claim.packageId] ?: continue
            for (staged in adapter.staged[entry.claim.fragmentId].orEmpty()) {
                slots += normalizeBase(staged, metrics)
            }
        }
        gate = registry.hitGate(active, frameRowBase)
        // 档位是推导输出（架构组 2026-11-30 定稿）：恰好一个面声明 FULLSCREEN 且它本帧真的交付了
        // BASE ⇒ FULLSCREEN；否则 OVERLAY。降档在同一处写，[isCoveringOriginalDraw] 当帧就转 false，
        // 原版绘制不会被留在黑屏里等下一帧。
        val declaring = declaredTakeoverPackages()
        if (declaring.size > 1) logMultipleTakeoverDeclarations(declaring)
        val sole = declaring.singleOrNull()
        val baseDelivered = sole != null && deliveredBaseOf(sole, active)
        takeoverMode = if (baseDelivered) TakeoverMode.FULLSCREEN else TakeoverMode.OVERLAY
        coveringBaseDelivered = baseDelivered
        val next = HybridOverlayState(
            enabled = true,
            metrics = metrics,
            slots = slots.toList(),
            takeoverMode = takeoverMode,
            themeId = deriveOverlayTheme(active),
            // 屏指纹与片段提取共用同一份快照（:687），壳层据此判试点作用域，不另算一遍。
            // 只带函数键：壳层要的是「这是哪张屏」，形状/内容哈希属片段仲裁面，不该往状态里漏。
            screenKey = screenKey.function,
        )
        cachedState = next
        // 帧末解绑（时序硬约束 m00583）：此刻本帧的槽位已 drain 完，摘面不会留悬空引用。
        releaseStaleDeclarationBindings()
        return next
    }

    /**
     * 一个包的声明；声明可能来自第三方包，抛异常只等于「本包这帧不接管」。
     *
     * 异常不进 [cachedState] 也不改其它包的声明与交付 —— 本帧本包的片段没有声明、没有槽位，
     * 原版像素照常上屏（片段级降级）。
     *
     * @param surface 本包的接管面
     * @param screenKey 本帧屏指纹
     * @param fragments 本帧片段集合
     * @return 声明列表；本包抛异常时返回空表
     */
    private fun claimsOf(
        surface: HybridSlotSurface,
        screenKey: ScreenKey,
        fragments: List<FragmentSnapshot>,
    ): List<LayerClaim> = runCatching {
        surface.buildClaims(screenKey, fragments)
    }.getOrElse { t ->
        if (t !is Exception) throw t
        frameFailures += 1
        lastFailureName = t.javaClass.simpleName
        emptyList()
    }

    /**
     * 本帧生效的声明：交付成功（report.resolved）且允许上屏的那些。
     *
     * BASE 层特殊（HYBRID-REFACTOR-1 P1-2）：历史滚动非贴底时自动挂起。BASE 会被 [normalizeBase]
     * 铺满整个视口，而宿主对 BASE / PANEL 一律用不透明面板色打底，玩家正在回看的历史会被整块
     * 盖死。贴底判据与原版同源（ScrollBar.Value == Maximum），这里读 [ConsoleScreen.viewport] 的
     * atBottom。挂起只影响本帧槽位与命中闸：声明与交付照旧，滚回底部后下一帧自动恢复。
     *
     * @param report 本帧交付报告
     * @param atBottom 本帧是否贴底（历史没有被压到视口下方）
     * @return 允许进入槽位组装与命中闸的声明
     */
    private fun activeClaims(report: FragmentDeliveryReport, atBottom: Boolean): List<ResolvedFragmentClaim> =
        if (atBottom) {
            report.resolved
        } else {
            report.resolved.filter { it.claim.layer != LayerKind.BASE }
        }

    /**
     * 单点命中仲裁（壳层唯一入口）。
     *
     * @param snapshotRow 快照行（CanvasConsoleView.tap 给的就是这个口径，已含可见行基址）
     * @param col 半角格列
     * @return true = 覆盖层吞掉这一击（壳层不要把它递给引擎）；false = 放行
     */
    fun interceptHit(snapshotRow: Int, col: Int): Boolean {
        val active = if (registry.enabled) gate else null
        if (active == null) return false
        // 快照行直传：FragmentHitGate.resolve 内部只减一次 visibleRowBase（P0-2 的单一换算点），
        // 调用方一律给快照行。这里再减一次就是同一屏两套行号，滚动回看后整片命中错位。
        val resolution = active.resolve(snapshotRow, col)
        return resolution is HitResolution.Swallowed && resolution.claim.claim.hitPolicy == HitPolicy.SWALLOW
    }

    /**
     * BASE 层槽位的视口归一（W3-R3）。
     *
     * BASE 是「底图一块」：它的份量是**当前整个可见区**，不是它自己声明的那几行。片段提取器按行
     * 形状切出来的 BASE 矩形只覆盖正文那几行，滚动后行表还会少于视口行数（尾部留白），直接按原
     * 矩形铺底色就会在上下缘露出原版像素。所以这里统一改写成「基址行 .. 基址行 + 视口行数」×
     * 「0 .. 视口列数」——**用度量快照里的视口行数而不是屏幕总行数**，行表比视口短时右端也只到
     * 视口底，不会多铺一块空底。非 BASE 层原样返回（PANEL / DECOR 的矩形就是它的语义边界）。
     *
     * @param slot 本帧待上屏的槽位
     * @param metrics 本帧坐标桥快照
     * @return 归一后的槽位（BASE 层返回副本，其余返回原对象）
     */
    private fun normalizeBase(slot: HybridFragmentSlot, metrics: ConsoleGridMetrics): HybridFragmentSlot =
        if (slot.layer != LayerKind.BASE) {
            slot
        } else {
            slot.copy(
                rowStart = metrics.visibleRowBase,
                rowEnd = metrics.visibleRowBase + metrics.viewportRows,
                colStart = 0,
                colEnd = metrics.viewportCols,
            )
        }

    /** 四项脏键是否有变化。 */
    private fun frameChanged(
        functionKey: String?,
        frameRevision: Long,
        rowBase: Int,
        metrics: ConsoleGridMetrics,
    ): Boolean = this.frameRevision != frameRevision ||
        frameRowBase != rowBase ||
        frameFunctionKey != functionKey ||
        frameMetrics != metrics

    /**
     * 用**可见行正文 + 对齐后的控件**构造屏指纹。
     *
     * 必须带控件：提取器在行数一致时直接复用指纹里的行形状，不带控件的话步进条与按钮行会退化
     * 成正文，覆盖层就认不出该把哪几行交出去。控件按 hit 行基址对齐到可见行（与提取器同一
     * 口径：偏移 = hitRowBase - visibleRowBase）。
     *
     * P1-3：正文由调用方一次取好传进来（[recomputeFrame] 的本帧快照），本方法不再回屏取文；
     * 提取器走三参重载吃同一份 texts，一帧只调一次 [ConsoleScreen.snapshotText]。
     *
     * @param screen 本帧屏
     * @param functionKey 本帧函数键（可为空）
     * @param texts 本帧可见行快照（与提取器共享）
     */
    private fun buildScreenKey(screen: ConsoleScreen, functionKey: String?, texts: List<String>): ScreenKey {
        val offset = screen.hitRowBase - screen.visibleRowBase
        val controlsByRow = LinkedHashMap<Int, MutableList<ScreenRowControl>>()
        for (target in screen.buttons.all()) {
            val row = target.row + offset
            if (row < 0 || row >= texts.size) continue
            controlsByRow.getOrPut(row) { mutableListOf() } += ScreenRowControl(
                label = target.label.orEmpty(),
                submitValue = target.value.toString(),
                colStart = target.colStart,
                colEnd = target.colEnd,
            )
        }
        val rows = texts.mapIndexed { index, text ->
            ScreenRow(text, controlsByRow[index] ?: emptyList())
        }
        return ScreenKeyBuilder.build(functionKey.orEmpty(), rows)
    }

    companion object {
        /**
         * 构造生产默认控制器：内置接管面集中在这一处装配，壳层只调本工厂，不散落注册代码。
         *
         * @param registry 可注入注册表（测试用）；缺省为新建的关态注册表。
         */
        /** 宿主缺省渲染语言（与 mod 面缺省语言同口径；壳层可在构造时覆盖）。 */
        private const val DEFAULT_RENDER_LANGUAGE = "zh"

        fun createDefault(
            registry: FragmentSurfaceRegistry = FragmentSurfaceRegistry(),
            /** 取时钟（纳秒）：生产缺省 [System.nanoTime]；单测注入定值时钟见 [nanoClock]。 */
            nanoClock: () -> Long = System::nanoTime,
        ): HybridRenderController = HybridRenderController(registry, nanoClock = nanoClock).apply {
            builtInPackageIds = setOf(
                CustomTerminalSurface.PACKAGE_ID,
                ShopMainSurface.PACKAGE_ID,
                TrainCommandSurface.PACKAGE_ID,
                StatusScreenSurface.PACKAGE_ID,
                CharaListSurface.PACKAGE_ID,
                SaveLoadSurface.PACKAGE_ID,
            )
            registerSurface(CustomTerminalSurface.PACKAGE_ID, CustomTerminalSurface())
            registerSurface(ShopMainSurface.PACKAGE_ID, ShopMainSurface())
            registerSurface(TrainCommandSurface.PACKAGE_ID, TrainCommandSurface())
            registerSurface(StatusScreenSurface.PACKAGE_ID, StatusScreenSurface())
            registerSurface(CharaListSurface.PACKAGE_ID, CharaListSurface())
            registerSurface(SaveLoadSurface.PACKAGE_ID, SaveLoadSurface())
            // 整屏接管宿主：装配只在这一处（档位为 OFF/OVERLAY 时零交付成本，不必等壳层登记）。
            attachTakeoverSurface(ScreenTakeoverHost.PACKAGE_ID, ScreenTakeoverHost(this))
        }
    }
}

/**
 * 把无副作用接管面挂到纯 JVM 注册表上的适配器（HYBRID-REFACTOR-1 P0-3 的关键一环）。
 *
 * 注册表按片段调 [present]；这里只把**这一个片段**的产出暂存到本帧的局部表（键 = 片段身份），
 * 帧末由控制器只取 report.resolved 里的生效片段并进槽位。present 抛异常、被超时摘除、或在同
 * 片段仲裁里输掉的片段，产出都没有机会进入本帧槽位 —— 不需要旧实现那种「事后按声明集合过滤」
 * 的 fail-open 兜底。暂存表每帧开始由 [beginFrame] 清空，不跨帧累积。
 *
 * @param surface 无副作用的接管面实现
 */
private class SurfaceAdapter(val surface: HybridSlotSurface) : FragmentSurface {

    /** 本帧逐片段产出（键 = 片段身份）；[beginFrame] 清空，帧末由控制器按 resolved 取用。 */
    val staged: HashMap<FragmentId, List<HybridFragmentSlot>> = HashMap()

    /** 清空上一帧的暂存（每帧在声明之前调一次）。 */
    fun beginFrame() {
        staged.clear()
    }

    override fun present(frame: FragmentFrame) {
        val produced = surface.renderSlots(frame)
        if (produced.isNotEmpty()) staged[frame.fragment.id] = produced
    }
}
