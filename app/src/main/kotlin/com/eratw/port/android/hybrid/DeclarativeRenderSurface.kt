package com.eratw.port.android.hybrid

import com.kotera.port.core.screen.ScreenKey
import com.kotera.port.render.api.FragmentClaimDecl
import com.kotera.port.render.api.PackageScreenManifest
import com.kotera.port.render.api.RenderContent
import com.kotera.port.render.api.RenderContext
import com.kotera.port.render.api.RenderDecl
import com.kotera.port.render.api.RenderNode
import com.kotera.port.render.api.RenderNodeValidator
import com.kotera.port.render.api.RenderTokenSet
import com.kotera.port.render.api.ScreenDeclValidator
import com.kotera.port.render.api.ScreenMatch
import com.kotera.port.render.api.ScreenStateSnapshot
import com.kotera.port.render.frame.FragmentFrame
import com.kotera.port.render.frame.FragmentId
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.frame.HitPolicy
import com.kotera.port.render.frame.LayerClaim
import com.kotera.port.render.frame.LayerKind

/**
 * 声明式接管面（HYBRID-OPEN-W4A）：把一个包的屏声明落成既有混合槽位。
 *
 * 输入是已校验的屏声明（装载期由 RT2SCREENS/1 解码并经 [ScreenDeclValidator] 复核），
 * 本类不再解释磁盘格式，只做三件事：
 * 1. 按 [ScreenMatch] 选中本帧命中的屏声明，把 [FragmentClaimDecl] 翻译成 [LayerClaim]；
 * 2. 把命中的片段渲染成 [HybridFragmentPayload.Declarative] 节点树（模板档由 [DeclarativeNodeFactory]
 *    提供，自定义档调用作者 lambda 并用 [RenderNodeValidator] 复检，非法即本片段不渲染）；
 * 3. 输出快照行坐标的槽位（视口行 + [FragmentFrame.visibleRowBase]），与既有切片同一口径。
 *
 * 安全默认：
 * - 带图片段（[FragmentSnapshot.hasGraphic]）默认避让，只有显式声明成 BASE 层才接管——浮岛里
 *   的图像不是声明方能重画的内容，误接管只会盖掉原版立绘；
 * - 自定义渲染体抛**普通异常**、返回 null、节点树非法，一律静默丢本片段（记日志面）：
 *   syncFrame 的整段兜底只该兜宿主自身的缺陷，作者代码的失败不该降级整帧；
 *   `Error`（OOM / StackOverflowError）不同档，原样上抛留给崩溃处理面，不许伪装成「没画」。
 *
 * 线程纪律：与控制器同线程（生产 = 主线程）。内部两张映射是帧内暂存，在 [buildClaims]
 * 里整体重建，不跨帧累积。
 *
 * @param packageId 本包唯一标识
 * @param declarations 已校验的屏声明（同包内 screenId 唯一）
 * @param snapshotProvider 当前整屏快照读取器（自定义渲染体经 [RenderContext.state] 读）
 * @param logSink 诊断日志面（取证行，非玩家可见文案）
 * @param rootTakeover 根级接管意图的 wire 值（缺省 null = 不声明；只有 fullscreen 升整屏档）
 * @param rootTheme 根级主题意图的 wire 值（缺省 null = 不声明；词表闭集在壳层，这里只透传 token）
 */
class DeclarativeRenderSurface(
    val packageId: String,
    declarations: List<RenderDecl>,
    private val snapshotProvider: () -> ScreenStateSnapshot? = { null },
    private val logSink: (String) -> Unit = {},
    private val rootTakeover: String? = null,
    private val rootTheme: String? = null,
) : HybridSlotSurface, SurfaceTakeoverDeclaring, SurfaceThemeDeclaring {

    private val decls: List<RenderDecl> = declarations.toList()

    private val factory = DeclarativeNodeFactory()

    private val claimOf: MutableMap<FragmentId, FragmentClaimDecl> = HashMap()

    private val screenIdOf: MutableMap<FragmentId, String> = HashMap()

    /** 本包装载的屏声明条数（设置页与作者面读数用）。 */
    val declaredScreens: Int
        get() = decls.size

    /**
     * 整屏接管意图：根声明了 takeover="fullscreen" 才 [SurfaceTakeover.FULLSCREEN]。
     *
     * 来源是声明模型根的 [PackageScreenManifest.takeover]（本类构造时透传，缺省 null = 不声明），
     * 归一与大小写口径复用 [PackageScreenManifest.parseTakeover]：未知值一律 [SurfaceTakeover.NONE]。
     */
    override val takeover: SurfaceTakeover
        get() = if (PackageScreenManifest.parseTakeover(rootTakeover) == null) {
            SurfaceTakeover.NONE
        } else {
            SurfaceTakeover.FULLSCREEN
        }

    /**
     * 本包声明的主题 token：来源是声明模型根的 [PackageScreenManifest.theme]（构造时透传），
     * 词法归一复用 [PackageScreenManifest.parseTheme]；词法非法当「没声明」，语义未知
     * （合法 token 但壳层词表里没有）原样上抛给壳层落经典档并记日志。
     */
    override val theme: String?
        get() = PackageScreenManifest.parseTheme(rootTheme)

    override fun buildClaims(screenKey: ScreenKey, fragments: List<FragmentSnapshot>): List<LayerClaim> {
        claimOf.clear()
        screenIdOf.clear()
        val decl = decls.firstOrNull { matches(it.match, screenKey) } ?: return emptyList()
        val out = ArrayList<LayerClaim>(decl.claims.size)
        for (fragment in fragments) {
            val claim = decl.claims.firstOrNull { claimMatches(it, fragment) }
            if (claim != null && !(fragment.hasGraphic && claim.layer != LayerKind.BASE)) {
                claimOf[fragment.id] = claim
                screenIdOf[fragment.id] = decl.screenId
                out += layerClaimOf(decl, fragment, claim)
            }
        }
        return out
    }

    override fun renderSlots(frame: FragmentFrame): List<HybridFragmentSlot> {
        val fragment = frame.fragment
        val claim = claimOf[fragment.id]
        val root = claim?.let { nodeOf(fragment, it, frame) }
        if (root == null) return emptyList()
        val base = frame.visibleRowBase
        return listOf(
            HybridFragmentSlot(
                id = factory.slotIdOf(fragment.id),
                rowStart = fragment.rect.rowStart + base,
                rowEnd = fragment.rect.rowEnd + base,
                colStart = fragment.rect.colStart,
                colEnd = fragment.rect.colEnd,
                swallowHit = claim.hitPolicy == HitPolicy.SWALLOW,
                payload = HybridFragmentPayload.Declarative(root),
                layer = claim.layer,
            ),
        )
    }

    private fun layerClaimOf(
        decl: RenderDecl,
        fragment: FragmentSnapshot,
        claim: FragmentClaimDecl,
    ): LayerClaim = LayerClaim(
        packageId = packageId,
        fragmentId = fragment.id,
        layer = claim.layer,
        priority = claim.priority,
        order = decl.claims.indexOf(claim),
        matchPrecision = precisionOf(claim),
        hitPolicy = claim.hitPolicy,
    )

    /** 片段 → 节点树：模板档走工厂，自定义档走作者 lambda（失败只丢本片段）。 */
    private fun nodeOf(fragment: FragmentSnapshot, claim: FragmentClaimDecl, frame: FragmentFrame): RenderNode? =
        when (val content = claim.content) {
            is RenderContent.Template -> factory.templateRoot(fragment, content.template, content.maxRows)
            is RenderContent.Custom -> customRoot(fragment, frame, content)
        }

    private fun customRoot(
        fragment: FragmentSnapshot,
        frame: FragmentFrame,
        content: RenderContent.Custom,
    ): RenderNode? {
        val state = snapshotProvider() ?: fallbackSnapshot(frame)
        val screenId = screenIdOf[fragment.id].orEmpty()
        val context = RenderContext(
            packageId = packageId,
            screenId = screenId,
            screenKey = state.screenKey,
            functionKey = state.functionKey,
            generation = state.generation,
            fragment = fragment,
            state = state,
            tokens = RenderTokenSet.DEFAULT,
            language = state.language,
        )
        val root = renderCustom(content, context, screenId)
        val violations = if (root == null) emptyList() else RenderNodeValidator.validate(root)
        if (root != null && violations.isNotEmpty()) {
            logSink("hybrid.render pkg=" + packageId + " screen=" + screenId + " custom=invalid " + violations.first())
            return null
        }
        return root
    }

    private fun renderCustom(
        content: RenderContent.Custom,
        context: RenderContext,
        screenId: String,
    ): RenderNode? = try {
        content.render(context)
    } catch (expectedFailure: Exception) {
        // 只吞作者的普通异常（本片段不渲染）；Error（OOM / StackOverflowError / ThreadDeath）
        // 原样上抛，交给 syncFrame 的崩溃处理面 —— 与 HybridRenderController 的 Error 纪律同口径。
        // 变量名按 detekt「预期内异常」约定命名（TooGenericExceptionCaught 的 allowedExceptionNameRegex），
        // 语义上确实「预期会失败、预期只丢这一片」。
        logSink("hybrid.render pkg=" + packageId + " screen=" + screenId + " custom=throw " + expectedFailure.message)
        null
    }

    private fun fallbackSnapshot(frame: FragmentFrame): ScreenStateSnapshot = ScreenStateSnapshot(
        generation = frame.epoch,
        screenKey = frame.screenKey?.stableId.orEmpty(),
        functionKey = frame.screenKey?.function.orEmpty(),
        visibleRowBase = frame.visibleRowBase,
        rows = frame.screen.snapshotText(),
        fragments = listOf(frame.fragment),
        hud = emptyList(),
        language = "",
    )

    private fun matches(match: ScreenMatch, screenKey: ScreenKey): Boolean {
        val shapeOk = screenKey.rows.size >= match.minRows &&
            (match.shapeHash == null || match.shapeHash == screenKey.shapeHash)
        if (!shapeOk) return false
        val function = screenKey.function.trim().uppercase()
        val pattern = match.function.trim().uppercase()
        return when {
            pattern == "*" -> true
            pattern.endsWith("*") -> function.startsWith(pattern.dropLast(1))
            else -> function == pattern
        }
    }

    private fun claimMatches(claim: FragmentClaimDecl, fragment: FragmentSnapshot): Boolean {
        val suffix = fragment.id.role.substringAfter('.', "")
        return claim.role.matches(fragment.kind) &&
            (claim.instance < 0 || claim.instance == fragment.id.instance) &&
            (claim.roleSuffix.isEmpty() || suffix == claim.roleSuffix)
    }

    private fun precisionOf(claim: FragmentClaimDecl): Int = if (claim.instance >= 0) {
        MATCH_PRECISION_EXPLICIT
    } else {
        MATCH_PRECISION_ROLE
    }

    private companion object {
        const val MATCH_PRECISION_ROLE: Int = 2
        const val MATCH_PRECISION_EXPLICIT: Int = 3
    }
}
