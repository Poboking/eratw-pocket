package com.eratw.port.android

import java.io.File

/**
 * 路 B（dex 包）的 ABI 双闸判定（ADR-013 D2 闸 2）+ 信任确认标记（D3）。
 *
 * 本对象**只做判定**：不扫 dex、不构 DexClassLoader、不碰磁盘上的 code/（那是 S4 装载片的接线面）。
 * 调用纪律（ADR-013 D2 硬约束）：[verdict] 必须在**任何 mod 代码执行之前**跑完——装载器拿到
 * `PackMeta` 后第一件事就是问它，拒绝即整包不装，绝不允许「先加载再拒」。
 *
 * 判据（两道，任一命中即拒；没有「表说兼容就放行」这条路）：
 * - 主判据（只比两边版本；surface 单调增，所以只有「太新」一种值得拒的情形）：
 *   `compiledSurface == null`（未声明，老包常态）⇒ [Verdict.AllowedUndeclared]；
 *   `compiledSurface <= engineApiVersion` 放行（包编译期的 ABI 不比引擎新，引擎向后兼容）；
 *   `compiledSurface > engineApiVersion` ⇒ [Verdict.Rejected]（包需要更新的引擎）。
 * - 闸 2（compat 表登记面，主判据通过后才看）：同一 surface 在表里登记「自引擎 v<minEngineApi>
 *   起提供」而 `engineApiVersion < minEngineApi`，说明这层作者面在当前引擎上确实不可用
 *   ⇒ [Verdict.Rejected]（fail-closed），理由里带 surface 与两侧版本三个数（包身份沿用装载链的
 *   `disk=` 段，不在这里复述）。
 *
 * 表闸只能**单向收紧**：它只在主判据已放行时追加拒绝，[Verdict.isAllowed] 只会从 true 变 false，
 * 没有任何放宽路径。表为空 / 缺该行（未登记）/ 有坏行 / 读失败（[ModCompatTable.load] 恒返回空表）
 * ⇒ 闸 2 无事可做，判定与接线该表之前逐位一致。随 APK 打包的表是恒等映射（surface N 自引擎 vN 起
 * 提供），所以真资产上闸 2 与主判据同结论、不多拒任何包——它不是第二真源，而是同一不等式的
 * 独立登记源：登记与版本表对不上时判定面必须能拒，而不是只在拒绝文案里提一句（ADR-013 D2）。
 */
object ModDexGate {

    /** 信任确认标记后缀：`<rt2>/<packageId>.trusted`（与 `.off` 禁用标记、`.media` 同域，ADR-013 D3）。 */
    const val TRUST_MARKER_SUFFIX: String = ".trusted"

    /** compat 表整行注释前缀。 */
    private const val COMPAT_COMMENT_PREFIX = "#"

    /** compat 表列分隔符（简单 TSV：`surface<TAB>minEngineApi`）。 */
    private const val COMPAT_COLUMN_SEPARATOR = '\t'

    /** compat 表每行必须恰好两列。 */
    private const val COMPAT_COLUMN_COUNT = 2

    /** surface 列下标。 */
    private const val SURFACE_COLUMN = 0

    /** minEngineApi 列下标。 */
    private const val MIN_ENGINE_API_COLUMN = 1

    private const val REJECT_REASON_FORMAT =
        "本包编译于 mod-api surface v%d，当前引擎 API v%d，需要更新引擎才能装载"

    private const val COMPAT_HINT_FORMAT = "（compat 表登记该 surface 自引擎 v%d 起提供）"

    /**
     * 闸 2 的拒绝理由：surface + 表登记的起供版本 + 当前引擎版本，一行可读。
     *
     * 只进日志与诊断/取证面（[Verdict.Rejected.reason] 的既有口径），**不是玩家可见文案**，
     * 不进任何域文案表。这里刻意不带包名：[PackMeta.packageId] 在 dex 装载链上是按设计为 null 的
     * （ModCodeCarrierProvider.kt:705-706 只投影装载闸读的两项），包身份由装载日志同一行的
     * `disk=<磁盘 id>` 给出（ModDexLoader.kt:362-368）——两处拼起来才是完整一句。
     */
    private const val COMPAT_REJECT_REASON_FORMAT =
        "本包编译于 mod-api surface v%d，compat 表登记该 surface 自引擎 v%d 起提供，" +
            "当前引擎 API v%d 够不着该面，拒载"

    /**
     * ABI 闸判定结论。
     *
     * 三态而不是 boolean：未声明（老包）与已声明且兼容在语义上不同——前者「没有证据」，
     * 后者「有证据且通过」；诊断/降级策略要能区分，别在调用点拿 `compiledSurface == null` 再猜一次。
     */
    sealed interface Verdict {
        /** 是否放行（装载器只、且必须只看这个）。 */
        val isAllowed: Boolean

        /** 未声明 `compiledSurface` 的老包：向后兼容放行。 */
        data object AllowedUndeclared : Verdict {
            override val isAllowed: Boolean get() = true
        }

        /** 已声明且不高于当前引擎 API：放行。 */
        data object Allowed : Verdict {
            override val isAllowed: Boolean get() = true
        }

        /**
         * 拒绝装载；[reason] 是给日志/诊断的句子（两边版本号都在其中），不上玩家可见文案表。
         *
         * [requiredApi] = 本笔拒绝所依据的「包要求的最低引擎 API」：闸 1 取包编译期 surface，
         * 闸 2 取自 compat 表登记的起供版本（表说这层 surface 要引擎 vN 才有）。装载侧据此投影
         * 「引擎太旧 + 版本缺口」给玩家提示；两闸都不给数值的拒绝（夹具/未来判据）保持 null，
         * 装载侧退回 [PackMeta.compiledSurface]，绝不凭空编一个版本号。
         */
        data class Rejected(val reason: String, val requiredApi: Int? = null) : Verdict {
            override val isAllowed: Boolean get() = false
        }
    }

    /**
     * compat 表读数（surface → 该 surface 起可用的最低引擎 API）。
     *
     * **参与判定，但只能收紧**：[verdict] 用它①补主判据拒绝的理由（表登记该 surface 的起供版本）、
     * ②在主判据已放行后按 [SurfaceCompatIncompatibility] 追加闸 2 的拒载。表为空 / 缺行 / 坏行 /
     * 读失败都不产生放行或拒绝——「表说兼容」永远不是放行依据，[Verdict.isAllowed] 只可能被表改成 false。
     * 由 [loadCompatTable] 构造；坏行已跳过并计进 [malformedLineCount]（只诊断）。
     */
    class SurfaceCompat internal constructor(
        private val minEngineApiBySurface: Map<Int, Int>,
        /** 解析时跳过的坏行数（诊断用；> 0 不影响任何判定）。 */
        val malformedLineCount: Int,
    ) {
        /** 表是否为空（空表 = 无任何降级信息，判定照常）。 */
        val isEmpty: Boolean get() = minEngineApiBySurface.isEmpty()

        /** surface 在表里登记的最低引擎 API；未登记 ⇒ null（不猜）。 */
        fun minEngineApiFor(surface: Int): Int? = minEngineApiBySurface[surface]

        companion object {
            /** 空表（缺省 compat；与传入空表判定完全一致）。 */
            val EMPTY: SurfaceCompat = SurfaceCompat(emptyMap(), 0)
        }
    }

    /**
     * 判定一个包能否在 `engineApiVersion` 的引擎上装载 dex。
     *
     * @param meta 已解析的包元数据（未声明 `compiledSurface` ⇒ 放行，老包常态）
     * @param engineApiVersion 当前引擎的 mod-api surface 版本（非负）
     * @param compat 兼容表读数；缺省空表 ⇒ 与接线该表之前逐位一致（表只能追加拒绝，不能放宽）
     */
    internal fun verdict(
        meta: PackMeta,
        engineApiVersion: Int,
        compat: SurfaceCompat = SurfaceCompat.EMPTY,
    ): Verdict {
        require(engineApiVersion >= 0) {
            "引擎 API 版本必须非负：$engineApiVersion（surface 从 0 起）"
        }
        val compiled = meta.compiledSurface ?: return Verdict.AllowedUndeclared
        return if (compiled > engineApiVersion) {
            // 闸 1（主判据）：包编译期的 ABI 比引擎新，引擎给不了这层作者面。
            Verdict.Rejected(rejectReason(compiled, engineApiVersion, compat), requiredApi = compiled)
        } else {
            // 闸 2（compat 登记面）：闸 1 放行了，但表登记「这层 surface 在当前引擎上还不可用」一样拒，
            // fail-closed；表里没这行 / 表为空 / 读失败 ⇒ null ⇒ 维持闸 1 的放行结论。
            ModCompatTable.incompatibilityOf(compiled, engineApiVersion, compat)
                ?.let { Verdict.Rejected(compatRejectReason(it), requiredApi = it.minEngineApi) }
                ?: Verdict.Allowed
        }
    }

    /**
     * 解析 compat 表文本（简单 TSV，列：`surface<TAB>minEngineApi`）。
     *
     * 空行与 `#` 注释行跳过；列数不对 / 数字解析失败 / 负值 / surface 超上限 ⇒ 跳行并累加
     * [SurfaceCompat.malformedLineCount]，**不抛异常**；坏行只会让闸 2 少一条登记，绝不会放开任何包。
     * 同一 surface 重复出现时后值覆盖前值（表由本仓维护，重复是笔误不是语义）。
     */
    fun loadCompatTable(text: String): SurfaceCompat {
        val rows = mutableMapOf<Int, Int>()
        var malformed = 0
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(COMPAT_COMMENT_PREFIX)) return@forEach
            val columns = line.split(COMPAT_COLUMN_SEPARATOR)
            val surface = columns.getOrNull(SURFACE_COLUMN)?.trim()?.toIntOrNull()
                ?.takeIf { it in 0..PACK_META_MAX_COMPILED_SURFACE }
            val minEngineApi = columns.getOrNull(MIN_ENGINE_API_COLUMN)?.trim()?.toIntOrNull()
                ?.takeIf { it >= 0 }
            if (columns.size != COMPAT_COLUMN_COUNT || surface == null || minEngineApi == null) {
                malformed++
                return@forEach
            }
            rows[surface] = minEngineApi
        }
        return SurfaceCompat(rows, malformed)
    }

    /**
     * 信任确认标记文件名：`<packageId>.trusted`（ADR-013 D3，落在 rt2 目录）。
     *
     * 包名形态复用 [ModEnablement.isValidPackageId]（单源，禁止另抄一套字符规则）：只允许字母数字
     * 与 `.` `_` `-`、不得以符号开头 ⇒ 结果名不含路径分隔符，拼进 rt2 目录不会越界。
     *
     * @throws IllegalArgumentException packageId 形态非法
     */
    fun trustMarkerName(packageId: String): String {
        require(ModEnablement.isValidPackageId(packageId)) {
            "非法 packageId（只允许字母数字与 . _ -，且不得以符号开头）：$packageId"
        }
        return packageId + TRUST_MARKER_SUFFIX
    }

    /**
     * 该包是否已被玩家显式信任：rt2 目录下存在**普通文件** `<packageId>.trusted`。
     *
     * 路径判据与 [ModTrustStore] 共用同一份实现（`TrustMarkerFiles.path`）：规范化父目录、
     * 拒绝符号链接标记、复核解析后仍在 rt2 根内。缺失 / 目录 / 符号链接 / 越界 ⇒ false。
     *
     * 注意：本函数只判「标记在位」。凭证与产物的绑定判据是 [isTrustedForArtifact]——
     * 装载链必须用后者（ADR-013 D3 ②：信任授权的是**这一份字节**，不是这个包名）。
     */
    fun isTrusted(rt2Dir: File, packageId: String): Boolean {
        // 包名形态闸与 trustMarkerName 单源：非法 id 一律抛出，不静默吞成 false
        // （调用方拿非法 id 来问信任本身就是缺陷，静默 false 会让它在下游变成「未信任」假象）。
        trustMarkerName(packageId)
        return TrustMarkerFiles.path(rt2Dir, packageId)?.isFile == true
    }

    /**
     * 该包装载 [artifactSha256] 这一份产物是否已被授权：标记在位 **且** 绑定摘要命中。
     *
     * 判据（fail-closed，ADR-013 D3）：
     * 1. 标记路径不经共用实现 ⇒ false（缺失 / 目录 / 符号链接 / 越界一律不认）；
     * 2. 标记内容里**没有任何** [DIGEST_LINE_PREFIX] 行（空文件 / 老版本空标记）⇒ false ——
     *    不把「旧版空标记」当成对任意字节的授权，重导同名不同字节的包必须重新信任；
     * 3. 有绑定行：任一行的摘要与 [artifactSha256] 逐字相等（忽略大小写）⇒ true，否则 false。
     *
     * @param artifactSha256 本次实际装载产物的完整 64 位 sha256（大小写不敏感）
     */
    fun isTrustedForArtifact(rt2Dir: File, packageId: String, artifactSha256: String): Boolean {
        val actual = artifactSha256.trim()
        if (actual.isEmpty()) return false
        return boundDigests(rt2Dir, packageId).any { it.equals(actual, ignoreCase = true) }
    }

    /**
     * 标记里是否绑定了**至少一条**产物摘要（设置页/诊断面读数用，不参与装载判定）。
     *
     * 空标记 / 无 [DIGEST_LINE_PREFIX] 行 ⇒ false：这类标记在 [isTrustedForArtifact] 下不放行
     * 任何产物，读数面据此提示玩家重新信任。
     */
    fun hasBoundDigest(rt2Dir: File, packageId: String): Boolean =
        boundDigests(rt2Dir, packageId).isNotEmpty()

    /** 绑定摘要行前缀：一行一条 `sha256=<64 位小写 hex>`（与 [ModTrustStore] 的写侧同源）。 */
    const val DIGEST_LINE_PREFIX: String = "sha256="

    /** 标记里解析出的绑定摘要（升序无关；读失败 / 标记不在位 ⇒ 空表 = fail-closed）。 */
    private fun boundDigests(rt2Dir: File, packageId: String): List<String> = runCatching {
        val marker = TrustMarkerFiles.path(rt2Dir, packageId)?.takeIf { it.isFile }
            ?: return@runCatching emptyList()
        marker.readLines(Charsets.UTF_8).mapNotNull { line ->
            val text = line.trim()
            if (!text.startsWith(DIGEST_LINE_PREFIX)) {
                null
            } else {
                text.removePrefix(DIGEST_LINE_PREFIX).trim().takeIf { it.isNotEmpty() }
            }
        }
    }.getOrDefault(emptyList())

    private fun compatRejectReason(incompatibility: SurfaceCompatIncompatibility): String =
        COMPAT_REJECT_REASON_FORMAT.format(
            incompatibility.surface,
            incompatibility.minEngineApi,
            incompatibility.engineApiVersion,
        )

    private fun rejectReason(compiledSurface: Int, engineApiVersion: Int, compat: SurfaceCompat): String {
        val base = REJECT_REASON_FORMAT.format(compiledSurface, engineApiVersion)
        val introduced = compat.minEngineApiFor(compiledSurface) ?: return base
        return base + COMPAT_HINT_FORMAT.format(introduced)
    }
}
