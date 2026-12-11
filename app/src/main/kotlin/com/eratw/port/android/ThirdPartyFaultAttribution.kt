package com.eratw.port.android

import java.io.File

/** 归因结果：只有强证据才允许标成第三方，弱证据一律 [NONE]。 */
internal enum class ThirdPartyAttribution { THIRD_PARTY, NONE }

/**
 * 归因结论。[packageIds] 只含可真卸载的包；[quarantinedIds] 只含内置载体，处置面仅写停用标记。
 * [evidence] 只进报告正文供人工判读，不上屏。
 */
internal data class ThirdPartyFaultInfo(
    val attribution: ThirdPartyAttribution,
    val packageIds: List<String>,
    val quarantinedIds: List<String>,
    val evidence: String,
)

/**
 * 装配期活性快照：包 ID → 源根 / dex 类名前缀的只读映射，加本局拒载留痕与内置载体标识。
 * 由壳层在链装配时登记，崩溃 / 冷启补报从私有 filesDir 回读；归因函数只读本对象。
 */
internal data class ActivePackageSnapshot(
    val packageSources: Map<String, PackageSource> = emptyMap(),
    val assemblyEvidence: List<String> = emptyList(),
    val builtInCarrierIds: Set<String> = emptySet(),
) {
    /** 单个激活包的定位信息；[sourceRoot] 与 [relativeSourceRoot] 任一命中即算源路径证据。 */
    data class PackageSource(
        val dexClassPrefix: String,
        val sourceRoot: String,
        val relativeSourceRoot: String = "",
        val builtInCarrier: Boolean = false,
    )

    companion object {
        val EMPTY: ActivePackageSnapshot = ActivePackageSnapshot()
    }
}

private data class Evidence(val ids: List<String>, val reason: String)

private const val SNAPSHOT_RELATIVE = "eratw/thirdparty-active.snapshot"
private const val SNAPSHOT_VERSION = "tp1"
private const val FIELD_SEP = '\u001f'
private const val SOURCE_FIELDS = 6
private const val PAIR_FIELDS = 2
private const val EVIDENCE_LIMIT = 64
/** 运行期只接受单一包命中：多包命中无法定位责任包，一律 NONE，不给一键卸载。 */
private const val SINGLE_PACKAGE_HIT = 1
private const val INDEX_ID = 1
private const val INDEX_PREFIX = 2
private const val INDEX_ROOT = 3
private const val INDEX_RELATIVE = 4
private const val INDEX_FLAG = 5

/**
 * 装配期强证据只认「故障面」两类行：
 * - `mod.install pkg=<id> active=false ...`：该包在本局**装载失败**，是故障源（`active=true` 是正常装载，一律不入）；
 * - `mod.reject file=<路径> ...`：整链 / 单件拒载。
 *
 * 只认 canonical 形状，不做模糊匹配 —— 别把正常装载记成故障（那会把好包判成第三方锅）。
 */
private val INSTALL_LINE = Regex("^mod\\.install\\s+pkg=(\\S+)\\s+active=false(?:\\s|$)")
private val REJECT_LINE = Regex("^mod\\.reject\\s+file=(\\S+)")
private val PACKAGE_ID_SHAPE = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

/** 冻结的归因入口：装配期强证据 → 运行期强证据 → 无证据 NONE；全程只读、不抛异常。 */
internal object ThirdPartyFaultAttribution {
    const val REPORT_KIND = "第三方内容故障"

    const val EXTRA_PACKAGE_IDS = "eratw.thirdparty.packageIds"
    const val EXTRA_QUARANTINED_IDS = "eratw.thirdparty.quarantinedIds"
    const val EXTRA_GAME_ROOT = "eratw.thirdparty.gameRoot"
    const val EXTRA_HAS_ATTRIBUTION = "eratw.thirdparty.hasAttribution"

    fun attribute(active: ActivePackageSnapshot, faultText: String): ThirdPartyFaultInfo = runCatching {
        val assembly = assemblyEvidenceOf(active)
        val runtime = if (assembly == null) runtimeEvidenceOf(active, faultText) else null
        val hit = assembly ?: runtime
        if (hit == null) {
            val activeIds = active.packageSources.keys.distinct().sorted()
            ThirdPartyFaultInfo(
                attribution = ThirdPartyAttribution.NONE,
                packageIds = emptyList(),
                quarantinedIds = emptyList(),
                evidence = "无第三方归属证据；本局激活包：${activeIds.joinToString()}",
            )
        } else {
            val quarantined = hit.ids.filter { id ->
                id in active.builtInCarrierIds || active.packageSources[id]?.builtInCarrier == true
            }.distinct().sorted()
            val removable = hit.ids.filterNot { it in quarantined }.distinct().sorted()
            ThirdPartyFaultInfo(
                attribution = ThirdPartyAttribution.THIRD_PARTY,
                packageIds = removable,
                quarantinedIds = quarantined,
                evidence = hit.reason,
            )
        }
    }.getOrElse {
        ThirdPartyFaultInfo(ThirdPartyAttribution.NONE, emptyList(), emptyList(), "归因失败，按本项目故障处理")
    }
}

/**
 * 七个报告产生点共用的类型改写口径：命中第三方才换成 [REPORT_KIND]，NONE 时原样返回。
 * 不在此处拼接正文；证据串留给报告调用方按需追加。
 */
internal fun reportKind(
    original: String,
    active: ActivePackageSnapshot,
    faultText: String,
): String = reportKindOf(ThirdPartyFaultAttribution.attribute(active, faultText), original)

/** 已有 [ThirdPartyFaultInfo] 时复用它选类型，避免崩溃屏接线再算一遍归因。 */
internal fun reportKindOf(info: ThirdPartyFaultInfo, original: String): String =
    if (info.attribution == ThirdPartyAttribution.THIRD_PARTY) {
        ThirdPartyFaultAttribution.REPORT_KIND
    } else {
        original
    }

private fun assemblyEvidenceOf(active: ActivePackageSnapshot): Evidence? {
    val ids = ArrayList<String>()
    val reasons = ArrayList<String>()
    for (line in active.assemblyEvidence) {
        INSTALL_LINE.find(line)?.let { match ->
            val id = match.groupValues[1]
            // 形状闸与卸载面唯一真源同源（ModEnablement.isValidPackageId）：畸形 ID（`../evil`
            // 一类）一旦进 packageIds，卸载时会 require 抛错并中断整批卸载，故这里就挡掉。
            if (ModEnablement.isValidPackageId(id)) {
                ids += id
                reasons += "装配期装载失败：$id"
            }
        }
        REJECT_LINE.find(line)?.let { match ->
            val path = match.groupValues[1]
            val stem = File(path).nameWithoutExtension
            val fromActive = active.packageSources.entries.firstOrNull { entry ->
                val source = entry.value
                (source.sourceRoot.isNotBlank() && path.contains(source.sourceRoot)) ||
                    (source.relativeSourceRoot.isNotBlank() && path.contains(source.relativeSourceRoot))
            }?.key
            // 磁盘文件名形态优先，其次才回落到活性表里的已知包；两者都要过形状闸。
            val id = (if (PACKAGE_ID_SHAPE.matches(stem)) stem else fromActive)
                ?.takeIf { ModEnablement.isValidPackageId(it) }
            if (id != null) {
                ids += id
                reasons += "装配期拒载文件：$path"
            }
        }
    }
    return if (ids.isEmpty()) {
        null
    } else {
        Evidence(ids.distinct().sorted(), reasons.distinct().joinToString("；"))
    }
}

private fun runtimeEvidenceOf(active: ActivePackageSnapshot, faultText: String): Evidence? {
    if (faultText.isBlank()) return null
    val ids = ArrayList<String>()
    val reasons = ArrayList<String>()
    active.packageSources.forEach { entry ->
        val source = entry.value
        val hit = listOf(source.dexClassPrefix, source.sourceRoot, source.relativeSourceRoot)
            .filter { it.isNotBlank() }
            .firstOrNull { faultText.contains(it, ignoreCase = true) }
        if (hit != null) {
            ids += entry.key
            reasons += "运行期命中 $hit"
        }
    }
    active.builtInCarrierIds.forEach { id ->
        if (faultText.contains(id, ignoreCase = true)) {
            ids += id
            reasons += "运行期命中内置载体 $id"
        }
    }
    val unique = ids.distinct().sorted()
    return if (unique.size == SINGLE_PACKAGE_HIT) {
        Evidence(unique, reasons.distinct().joinToString("；"))
    } else {
        null
    }
}

/** 装配期快照清账：每次会话开始归零，失败行不跨会话继承。 */
internal fun clearActivePackageSnapshot(filesDir: File) {
    runCatching { File(filesDir, SNAPSHOT_RELATIVE).delete() }
}

/** 消费 modLogSink 的 canonical 行，只记两类强证据，不改行文本身。 */
internal fun recordAssemblyEvidence(filesDir: File, line: String) {
    if (!line.startsWith("mod.install pkg=") && !line.startsWith("mod.reject file=")) return
    val base = loadActivePackageSnapshot(filesDir)
    val evidence = (base.assemblyEvidence + line).distinct().takeLast(EVIDENCE_LIMIT)
    saveActivePackageSnapshot(filesDir, base.copy(assemblyEvidence = evidence))
}

/** 会话装载面就位后写全量活性表；保留装配期先落下的拒载证据。 */
internal fun mergeActivePackageSnapshot(
    filesDir: File,
    fresh: ActivePackageSnapshot,
): ActivePackageSnapshot {
    val base = loadActivePackageSnapshot(filesDir)
    val merged = fresh.copy(
        assemblyEvidence = (base.assemblyEvidence + fresh.assemblyEvidence)
            .distinct()
            .takeLast(EVIDENCE_LIMIT),
    )
    saveActivePackageSnapshot(filesDir, merged)
    return merged
}

/** 本局激活表回读：版本不符 / 读盘失败一律空表，由调用方降级成 NONE。 */
internal fun loadActivePackageSnapshot(filesDir: File): ActivePackageSnapshot = runCatching {
    val lines = File(filesDir, SNAPSHOT_RELATIVE).readLines()
    if (lines.firstOrNull() != SNAPSHOT_VERSION) {
        ActivePackageSnapshot.EMPTY
    } else {
        val sources = LinkedHashMap<String, ActivePackageSnapshot.PackageSource>()
        val builtIns = LinkedHashSet<String>()
        val evidence = ArrayList<String>()
        for (line in lines.drop(1)) {
            val parts = line.split(FIELD_SEP)
            when (parts.firstOrNull()) {
                "P" -> if (parts.size >= SOURCE_FIELDS) {
                    val id = parts[INDEX_ID]
                    sources[id] = ActivePackageSnapshot.PackageSource(
                        dexClassPrefix = parts[INDEX_PREFIX],
                        sourceRoot = parts[INDEX_ROOT],
                        relativeSourceRoot = parts[INDEX_RELATIVE],
                        builtInCarrier = parts[INDEX_FLAG] == "1",
                    )
                }
                "B" -> if (parts.size >= PAIR_FIELDS) builtIns += parts[1]
                "E" -> if (parts.size >= PAIR_FIELDS) evidence += parts[1]
            }
        }
        ActivePackageSnapshot(sources, evidence, builtIns)
    }
}.getOrDefault(ActivePackageSnapshot.EMPTY)

/** 写盘失败静默：快照是诊断增强，绝不能反过来打断装配。 */
internal fun saveActivePackageSnapshot(filesDir: File, snapshot: ActivePackageSnapshot) {
    runCatching {
        val file = File(filesDir, SNAPSHOT_RELATIVE)
        file.parentFile?.mkdirs()
        fun clean(value: String): String = value
            .replace(FIELD_SEP, ' ')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
        val lines = ArrayList<String>()
        lines += SNAPSHOT_VERSION
        snapshot.packageSources.forEach { entry ->
            val id = entry.key
            val source = entry.value
            lines += listOf(
                "P",
                id,
                source.dexClassPrefix,
                source.sourceRoot,
                source.relativeSourceRoot,
                if (source.builtInCarrier) "1" else "0",
            ).joinToString(FIELD_SEP.toString()) { clean(it) }
        }
        snapshot.builtInCarrierIds.sorted().forEach { id ->
            lines += listOf("B", id).joinToString(FIELD_SEP.toString()) { clean(it) }
        }
        snapshot.assemblyEvidence.takeLast(EVIDENCE_LIMIT).forEach { line ->
            lines += listOf("E", line).joinToString(FIELD_SEP.toString()) { clean(it) }
        }
        file.writeText(lines.joinToString("\n"))
    }
}

/** 内置载体中盘上没有 erbm 容器的那些：只能停用，不能真卸载。 */
internal fun builtInCarrierIdsWithoutContainer(rt2Dir: File?): Set<String> = runCatching {
    if (rt2Dir == null) {
        emptySet()
    } else {
        ModCarrierRegistry.versionDeclarations()
            .map { it.first }
            .filterNot { File(rt2Dir, "$it.erbm").isFile }
            .toSet()
    }
}.getOrDefault(emptySet())
