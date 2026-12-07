package com.eratw.port.android

import com.eratw.port.platform.storage.ModStore
import java.io.File

/**
 * 导入前的**只读预览**（导入确认面的一屏读数）：在真正调用
 * [ModImportController.import] 之前，把本次选中的文件算成一份玩家可读的摘要。
 *
 * ## 只读纪律（本文件最重要的一条）
 *
 * 本对象**绝不落盘、绝不改导入事务路径**：不建临时目录、不写 `mods/`、不碰 `rt2`（不写也不删）、
 * 不调用 [ModImportAssets.stage] / [ModImportMediaAssets.stage] 这类会写盘的入口。全部读数来自
 * 内存里的 zip 字节与对 `rt2` 的**只读列举/首行读**。预览失败不改变导入可行性：调用方拿到
 * [Preview.Unavailable] 仍可照常导入（见下条分工）。
 *
 * ## 与 S4 强校验的分工（限额只提示、不拦截）
 *
 * 本对象给出的限额预警（单文件 / 单树累计 / 两树合计，见 [PreviewWarning]）是**提前提示**，
 * 语义是「导入时很可能被整面拒掉」，**不是拦截**：真正的判据仍是 S4 的两个 `stage` 入口
 * （[ModImportAssets.stage] 的单文件 4 MiB / 累计 16 MiB，
 * [ModImportMediaAssets.stage] 的单文件 4/8 MiB、单树 16/32 MiB、合计 48 MiB），它们才是
 * 拒导/整面不导入的唯一权威。预览与 S4 的判据**同源**：这里只引用它们的 public 常量
 * （[ModImportAssets.MAX_RESOURCE_FILE_BYTES] 等），不复制魔数；单测按 [Limits] 注入小上限。
 *
 * ## 计数口径（尽量与 S4 的采信面一致，偏差在此明示）
 *
 * - 代码面：按 S4 解包口径算 `.erb` / `.erh` 源文件数（zip 条目取 `diskName` 后按 .erb/.erh 计），
 *   另外数 `.erbm`（已编译模块）条目；预览**不编译**，所以只报源文件与已编译模块的数量，
 *   不报函数数 / 指令数（要报就得先编译，那已经不是只读预览了）。
 * - 资源面（`.assets`）：只数 S4 会采信的条目（合法来源目录名 + 合法相对名 + 同来源先到先得），
 *   字节数按这些条目的解压后大小累加。
 * - 媒体面（`eratw-pack.json` 的 `resources` + 两棵树）：只数扩展名白名单内、名字合法、目录段
 *   与声明 `<dir>` 相符的条目；扩展名/名字不合法的条目在这里**静默跳过**（是否整面拒由 S4 判，
 *   预览不重复那套结构校验）。
 * - 跨包目录冲突：读 `rt2` 下其它 `*.media` 清单首行（`RT2MEDIA/1 dir=<dir>`）点名冲突包，
 *   跳过本次包自己的清单文件——**判据只有一份**：[ModImportMediaAssets.conflictingPackageId]
 *   （E3 语义去重前预览有一份只读复刻，任一边改判据就会让「预览点名的占用包」与「导入拒导
 *   点名的占用包」不一致）。
 *
 * ## packageId 的只读推导
 *
 * 冲突扫描要「跳过自身清单」，所以预览必须算出本次包身份。身份派生**只有一份实现**：
 * [ModPackageIds.forSourceNames] / [ModPackageIds.forDeclaredPackageId]（:himera-runtime，E3 语义去重
 * 时从预览与控制器两侧的副本下沉而来），预览与导入都只调它，不许在这里另发明一套哈希。
 * 单测用真控制器实例对拍这两个 id（反向证明见 ModImportPreviewTest）。
 */
internal object ModImportPreview {

    /**
     * 一次预览的限额（默认取 S4 的 public 常量，**不复制魔数**；单测注入小上限覆盖超限分支）。
     *
     * [media] 直接复用 [ModImportMediaAssets.MediaLimits]（S4 的同一枚对象），保证族判据不漂移。
     */
    internal data class Limits(
        val assetFileBytes: Long = ModImportAssets.MAX_RESOURCE_FILE_BYTES,
        val assetTotalBytes: Long = ModImportAssets.MAX_RESOURCE_TOTAL_BYTES,
        val media: ModImportMediaAssets.MediaLimits = ModImportMediaAssets.MediaLimits(),
    )

    /**
     * 算一份预览（纯内存 + 只读文件系统，见类 KDoc 的只读纪律）。
     *
     * 失败面一律收敛成 [Preview.Unavailable]（不抛）：空选择、zip 坏 / 加密 / 过
     * [ModZipGuard] 闸、纯资源包认不出载体元数据，都只让预览这一屏不可用，不影响导入。
     *
     * @param picked 导入页已选的源（与 [ModImportController.import] 同形；zip 的字节已读进内存）。
     * @param rt2Dir `mods/rt2`（只读取其下 `*.media` 清单首行）。
     * @param copy 玩家面语言档（只用于拼 [Preview.Unavailable] 的 reason）。
     */
    fun compute(
        picked: List<PickedModFile>,
        rt2Dir: File,
        copy: ModImportCopy = ModImportCopy.ZH,
        limits: Limits = Limits(),
    ): Preview {
        if (picked.isEmpty()) return Preview.Unavailable(copy.noFilesPicked)
        return when (val gathered = gather(picked, copy)) {
            is Gathered.Failed -> Preview.Unavailable(gathered.reason)
            is Gathered.Ok -> {
                val batch = BatchPreviewScan.of(gathered, limits, rt2Dir, copy)
                if (gathered.hasSources) {
                    sourcePreview(gathered, rt2Dir, limits, copy, batch)
                } else {
                    emptyPackPreview(gathered, rt2Dir, limits, copy, batch)
                }
            }
        }
    }

    /** 源包身份：[ModPackageIds.forSourceNames] 的薄委托（预览与导入同一实现，见对象头 KDoc）。 */
    fun sourcePackageId(diskNames: List<String>): String = ModPackageIds.forSourceNames(diskNames)

    /**
     * 预览的玩家面行（3–6 行 + 每条预警一行）：语言档只经 [copy] 进来，本函数不判语言。
     * 排版（放哪一屏、什么色调）留在 Compose 侧。
     */
    fun previewLines(preview: Preview, copy: ModImportCopy): List<String> = when (preview) {
        is Preview.Unavailable -> listOf(copy.fill(copy.previewUnavailableFormat, preview.reason))
        is Preview.Ready -> PreviewLineRenderer.readyLines(preview, copy)
    }

    // ------------------------------------------------------------------ 分流：源包 / 纯资源包

    /**
     * 逐文件分流（只读，与 [ModImportController.import] 的 ⓪ 相位同形）：
     * - 非 zip：直接算一个源文件（diskName = displayName）；
     * - zip：一次 `entriesWhere` 只把源/已编译条目字节读进堆，其余条目只过 [ModZipGuard] 闸；
     *   一个源条目都没有的 zip 记为「空包」，留给纯资源包分支认元数据。
     */
    private fun gather(picked: List<PickedModFile>, copy: ModImportCopy): Gathered {
        val sourceNames = ArrayList<String>()
        val archiveZips = ArrayList<ByteArray>()
        val emptyZips = ArrayList<PickedModFile>()
        val items = ArrayList<GatheredItem>()
        // D4：源面预算判据的原料。与导入侧同口径（导入按 displayName 排序后按落盘名去重、
        // 先到者胜），在此逐源条目累好，交给 [dedupedSourceBytes] 一次算定。
        val sourceUnits = ArrayList<SourceUnit>()
        var compiledModuleCount = 0
        for (file in picked) {
            if (!ModZip.isZipName(file.displayName)) {
                sourceNames += file.diskName
                sourceUnits += SourceUnit(file.displayName, file.diskName, file.bytes)
                items += GatheredItem(
                    file.diskName,
                    listOf(file.diskName),
                    null,
                    file.bytes.size.toLong(),
                    mapOf(file.diskName to file.bytes),
                )
                continue
            }
            archiveZips += file.bytes
            val unpacked = readPreviewEntries(file, copy)
            val entries = (unpacked as? Unpacked.Ok)?.entries
            if (entries == null) return Gathered.Failed((unpacked as Unpacked.Failed).reason)
            val sources = entries.filterNot { isCompiledModuleName(it.name) }
            compiledModuleCount += entries.size - sources.size
            if (sources.isEmpty()) {
                emptyZips += file
                items += GatheredItem(file.displayName, emptyList(), file.bytes, file.bytes.size.toLong(), emptyMap())
            } else {
                val names = sources.map { diskNameOf(it.name) }
                sourceNames += names
                for (entry in sources) {
                    sourceUnits += SourceUnit(entry.name, diskNameOf(entry.name), entry.bytes)
                }
                items += GatheredItem(
                    file.displayName,
                    names,
                    file.bytes,
                    file.bytes.size.toLong(),
                    sources.associate { diskNameOf(it.name) to it.bytes },
                )
            }
        }
        return Gathered.Ok(
            sourceNames,
            archiveZips,
            emptyZips,
            compiledModuleCount,
            items,
            dedupedSourceBytes(sourceUnits),
            // A2/A3：同名源冲突的字节级判据（与导入侧同一个 `ModPackageIdentity.overwritesArchived`）
            // 要拿「本次这份源实际会写什么」，所以按导入侧同序去重后把字节留下。
            dedupedSourceBytesByName(sourceUnits),
        )
    }

    /**
     * 源面字节合计，**与导入侧逐字节同口径**：按 displayName 以 [ModStore.compareNames] 排序，
     * 再按落盘名去重（先到者胜），只累留档名单里的源字节。
     *
     * 为什么不在 gather 里边扫边加：导入侧是「先排序再去重再求和」，同名不同内容的两份源
     * 谁胜出取决于排序；预览若按选中顺序去重，边界上会和导入算出不同的合计（一两个文件的
     * 大小差），B4 的「两端同一判据」就名不副实。
     */
    private fun dedupedSourceBytes(units: List<SourceUnit>): Long =
        dedupedSourceBytesByName(units).values.sumOf { it.size.toLong() }

    /** 按导入侧同序去重后的「落盘名 → 本次字节」（先到者胜；同名源冲突判据的唯一输入）。 */
    private fun dedupedSourceBytesByName(units: List<SourceUnit>): Map<String, ByteArray> {
        val sorted = units.sortedWith { a, b -> ModStore.compareNames(a.displayName, b.displayName) }
        val out = LinkedHashMap<String, ByteArray>()
        for (unit in sorted) out.putIfAbsent(unit.diskName, unit.data)
        return out
    }

    /** 只把源 / 已编译条目字节读进堆；坏 zip / 闸门拒绝 ⇒ [Unpacked.Failed]（不抛）。 */
    private fun readPreviewEntries(file: PickedModFile, copy: ModImportCopy): Unpacked {
        val read = runCatching {
            ModZip.entriesWhere(file.bytes) { name ->
                ModStore.hasErbExtension(name) || ModStore.hasErhExtension(name) || isCompiledModuleName(name)
            }
        }
        return read.fold(
            onSuccess = { Unpacked.Ok(it) },
            onFailure = { error -> Unpacked.Failed(unpackReason(file, error, copy)) },
        )
    }

    /** 源包预览：代码面 + 资源面 + 媒体面（媒体目录取 `eratw-pack.json` 的 `resources`）。 */
    private fun sourcePreview(
        gathered: Gathered.Ok,
        rt2Dir: File,
        limits: Limits,
        copy: ModImportCopy,
        batch: BatchPreview,
    ): Preview {
        val names = gathered.sourceNames.distinct()
        val meta = packMetaOf(gathered.archiveZips)
        val contentId = sourcePackageId(names)
        // A2/A3：身份与导入侧**同一处解析**（[ModPackageIdentity.resolve]），「同名源是否真覆盖」
        // 用同一个字节级判据；解析出冲突时不再静默降级——身份仍取内容哈希供读数，同时出阻断级
        // 预警（文案 = 导入侧 `sourceNameConflictFormat` 原文）。
        val identity = resolveIdentity(
            IdentityInput(rt2Dir, contentId, meta.packageId, names, gathered.sourceBytesByName),
            copy,
        )
        val faces = FaceContext(identity.diskId, rt2Dir, limits, copy)
        val assets = assetsFace(gathered.archiveZips, faces)
        val media = mediaFace(gathered.archiveZips, meta.resources, faces)
        val code = CodeFace(
            sourceFileCount = names.size,
            erbFileCount = names.count { ModStore.hasErbExtension(it) },
            erhFileCount = names.count { ModStore.hasErhExtension(it) },
            compiledModuleCount = gathered.compiledModuleCount,
            // B6：有源包里的 .erbm 被 ModZip.unpack（ModZip.kt:158-161 只收 .erb/.erh/chara）
            // 静默过滤、既不编译也不落盘；预览不得再说「另含可直接运行的编译模块」。
            ignoredCompiledModules = gathered.compiledModuleCount,
        )
        val warnings = ArrayList<PreviewWarning>()
        // A3：跨包同名源冲突先上屏（阻断级：导入侧同一判据会整包拒导）。
        identity.conflict?.let { warnings += it }
        // C2：装前体检——缺前置包 / 依赖声明非法都在这一屏亮出来（导入侧用**同一判据**拒绝，
        // 见 requiresFailureMessage；这里只提示，玩家仍可点导入，届时会给明确的拒绝文案）。
        meta.requiresProblem?.let { problem -> warnings += PreviewWarning.RequiresInvalid(problem) }
        val missingDeps = missingRequiresOf(
            meta.requires,
            installedPackageIds(rt2Dir),
            carrierPackageIds(),
            faces.packageId,
        )
        if (missingDeps.isNotEmpty()) warnings += PreviewWarning.MissingRequires(missingDeps)
        // D4：源面预算在预览端先算一次——导入侧做同一判断（去重后/编译前），
        // 两端不同源就会出现「预览说能导、导入被拒」。
        if (ModImportLimits.sourceBudgetViolation(gathered.sourceBytes) != null) {
            warnings += PreviewWarning.SourceBudgetOver(ModImportLimits.SOURCE_TOTAL_BYTES, gathered.sourceBytes)
        }
        warnings += faces.warnings
        if (gathered.compiledModuleCount > 0) warnings += PreviewWarning.IgnoredCompiled(gathered.compiledModuleCount)
        return Preview.Ready(code, assets, media, (warnings + batch.warnings).distinct(), batch.packages)
    }

    /**
     * 空解包 zip 的预览：先判纯 DEX 代码包（Wave 3C），命中走代码包面；否则退回纯资源包面。
     *
     * 纯 DEX 包（根级 `code.mod` + `<pkg>.manifest`）没有源文件可数，代码面直接给包身份；资源面 /
     * 媒体面照旧扫 zip（可选的 `<pkg>.assets/` 与媒体资产仍会显示）。识别不命中（含形态可疑的坏包）
     * 一律交回 [assetPackPreview]，由它给出既有的不可用原因文案。
     */
    private fun emptyPackPreview(
        gathered: Gathered.Ok,
        rt2Dir: File,
        limits: Limits,
        copy: ModImportCopy,
        batch: BatchPreview,
    ): Preview {
        val shape = gathered.emptyZips.firstNotNullOfOrNull { item ->
            val scan = runCatching { ModDexPackImport.scan(item.bytes) }.getOrNull()
            (scan as? DexPackScan.Match)?.shape
        } ?: return assetPackPreview(gathered, rt2Dir, limits, copy, batch)
        val faces = FaceContext(shape.packageId, rt2Dir, limits, copy)
        val assets = assetsFace(gathered.archiveZips, faces)
        val media = mediaFace(gathered.archiveZips, null, faces)
        val code = CodeFace(0, 0, 0, gathered.compiledModuleCount, shape.packageId)
        return Preview.Ready(code, assets, media, (faces.warnings + batch.warnings).distinct(), batch.packages)
    }

    /**
     * 纯资源包预览：身份走自述包名哈希（[ModImportController.assetPackageIdFor] 同口径），
     * 认不出可信载体元数据 ⇒ [Preview.Unavailable]（文案与控制器 ⓪ 后置的 `emptyUnpackFailure` 同源）。
     */
    private fun assetPackPreview(
        gathered: Gathered.Ok,
        rt2Dir: File,
        limits: Limits,
        copy: ModImportCopy,
        batch: BatchPreview,
    ): Preview {
        val carrier = AssetPackCarrier.of(gathered.emptyZips)
            ?: return Preview.Unavailable(AssetPackCarrier.missingReason(gathered.emptyZips, copy))
        val packageId = ModImportController.assetPackageIdFor(carrier.declaredPackageId)
        val faces = FaceContext(packageId, rt2Dir, limits, copy)
        val assets = assetsFace(gathered.archiveZips, faces)
        val media = mediaFace(gathered.archiveZips, carrier.resources, faces)
        val code = CodeFace(0, 0, 0, gathered.compiledModuleCount)
        return Preview.Ready(code, assets, media, (faces.warnings + batch.warnings).distinct(), batch.packages)
    }

    // ------------------------------------------------------------------ 资源面 / 媒体面

    /** 三面共用的只读上下文：包身份、rt2 目录、限额、语言档与预警收集器。 */
    private class FaceContext(
        val packageId: String,
        val rt2Dir: File,
        val limits: Limits,
        val copy: ModImportCopy,
        val warnings: MutableList<PreviewWarning> = ArrayList(),
    )

    /** `.assets` 面：只数 S4 会采信的条目（合法来源目录名 + 合法相对名 + 同来源先到先得）。 */
    private fun assetsFace(archiveZips: List<ByteArray>, faces: FaceContext): AssetsFace {
        val scan = AssetPreviewScan(faces.packageId, faces.limits, faces.copy)
        for (zip in archiveZips) {
            val entries = ModZip.entriesWhere(zip) { name ->
                name.contains(ModImportAssets.ASSET_DIR_SUFFIX + "/")
            }
            for (entry in entries) scan.accept(entry)
        }
        faces.warnings += scan.warnings()
        return scan.face()
    }

    /** 媒体面：`null` = 没有声明 `<dir>`（S4 同口径：null/空 = 完全不动作）。 */
    private fun mediaFace(archiveZips: List<ByteArray>, dirName: String?, faces: FaceContext): MediaFace? {
        val dir = dirName?.takeIf { it.isNotEmpty() && ModImportAssets.isLegalSingleSegmentName(it) }
        if (dir == null) return null
        ModImportMediaAssets.conflictingPackageId(faces.rt2Dir, faces.packageId, dir)?.let { owner ->
            faces.warnings += PreviewWarning.MediaDirConflict(dir, owner)
        }
        val scan = MediaPreviewScan(dir, faces.limits.media, faces.copy)
        for (zip in archiveZips) {
            val entries = ModZip.entriesWhere(zip) { name -> ModImportMediaAssets.treeRootOf(name) != null }
            for (entry in entries) scan.accept(entry)
        }
        faces.warnings += scan.warnings()
        return scan.face()
    }
}

/**
 * A2/A3：一次身份解析的输入（参数打包：detekt 的函数参数上限是 5，六个参数会让新代码直接判红）。
 */
private class IdentityInput(
    val rt2Dir: File,
    val contentId: String,
    val declaredId: String?,
    val names: List<String>,
    val sourceBytesByName: Map<String, ByteArray>,
)

/**
 * A2/A3：源包身份解析的**唯一读点**（整批读数与逐包摘要都走这里）。
 *
 * 与导入侧逐字同判据：
 * - 「同名源是否真覆盖」= [ModPackageIdentity.overwritesArchived]（字节级：同字节重写不算覆盖）；
 * - 命中作者身份台账 ⇒ 复用盘上身份；
 * - 冲突 ⇒ **不静默降级**：身份仍取内容哈希供读数，同时返回阻断级预警（文案 = 导入侧
 *   `sourceNameConflictFormat` 原文），调用方负责上屏且不再读那个身份的旧版读数。
 */
private fun resolveIdentity(input: IdentityInput, copy: ModImportCopy): IdentityRead {
    val modsDir = input.rt2Dir.parentFile ?: input.rt2Dir
    val resolution = ModPackageIdentity.resolve(
        rt2Dir = input.rt2Dir,
        contentId = input.contentId,
        declaredId = input.declaredId,
        sourceNames = input.names,
        overwritesArchived = ModPackageIdentity.overwritesArchived(modsDir, input.sourceBytesByName),
    )
    return when (resolution) {
        is ModPackageIdentity.Resolution.Resolved -> IdentityRead(resolution.diskId, null)
        is ModPackageIdentity.Resolution.Conflict -> IdentityRead(
            input.contentId,
            PreviewWarning.SourceNameConflict(
                copy.fill(
                    copy.sourceNameConflictFormat,
                    resolution.sourceName,
                    resolution.ownerDeclaredId ?: resolution.ownerDiskId,
                ),
            ),
        )
    }
}

/** [resolveIdentity] 的结论：[diskId] 供读数，[conflict] 非空 = 导入侧会整包拒导。 */
private class IdentityRead(val diskId: String, val conflict: PreviewWarning.SourceNameConflict?)

/**
 * [Preview.Ready] 的玩家面行（面行 + 批摘要行 + 每条预警一行）：语言档只经 [copy] 进来，
 * 本对象不判语言。排版（放哪一屏、什么色调）留在 Compose 侧。
 *
 * 拆成三个私有段是为了让「整批合并读数」与「逐包读数」互不缠绕：整批面行讲导入后会变成什么，
 * 批摘要行讲选了哪几个包，预警行只讲风险。
 */
private object PreviewLineRenderer {
    fun readyLines(preview: Preview.Ready, copy: ModImportCopy): List<String> =
        faceLines(preview, copy) + batchLines(preview, copy) +
            replacementLines(preview.packages, copy) + warningLines(preview.warnings, copy)

    /**
     * 盘上同包旧产物的替换提示行（KI-8 ①）：有旧 manifest 的包每包一条（单包 / 批量都出），
     * 月更重导前玩家先看到「装了会替换什么、旧版是什么时候导的」。
     */
    private fun replacementLines(packages: List<PackageFace>, copy: ModImportCopy): List<String> =
        packages.mapNotNull { face ->
            when {
                face.installedVersion == null -> null
                face.installedAtMillis > 0L -> copy.fill(
                    copy.previewReplaceFormat,
                    face.installedVersion,
                    formatImportTimestamp(face.installedAtMillis),
                )
                else -> copy.fill(copy.previewReplaceNoTimeFormat, face.installedVersion)
            }
        }

    /** 整批合并后的三面读数（与批摘要分开：这里描述「导入结果会是什么样」）。 */
    private fun faceLines(preview: Preview.Ready, copy: ModImportCopy): List<String> {
        val lines = ArrayList<String>()
        val code = preview.code
        val codePackId = code.codePackPackageId
        if (codePackId != null) {
            // Wave 3C 纯 DEX 代码包：没有源文件可数，直接给包身份（源文件行对它是全 0 噪声）。
            lines += copy.fill(copy.previewCodeDexPackFormat, codePackId)
        } else {
            lines += copy.fill(
                copy.previewCodeSourcesFormat,
                code.sourceFileCount,
                code.erbFileCount,
                code.erhFileCount,
            )
            // B6：只有「真会被导入」的 .erbm 才配「可直接运行」这句；混装包里被 ModZip.unpack
            // 静默过滤的那些（ignoredCompiledModules）已从差值里扣掉，避免误导（其告警另在
            // warningLines 里出）。
            val runnableModules = code.compiledModuleCount - code.ignoredCompiledModules
            if (runnableModules > 0) {
                lines += copy.fill(copy.previewCodeCompiledFormat, runnableModules)
            }
        }
        val assets = preview.assets
        lines += copy.fill(copy.previewAssetsFormat, assets.entryCount, mibText(assets.totalBytes))
        val media = preview.media
        if (media == null) {
            lines += copy.previewMediaNoneLine
        } else {
            lines += copy.fill(
                copy.previewMediaFormat,
                media.dirName,
                media.resourceEntryCount,
                mibText(media.resourceBytes),
                media.soundEntryCount,
                mibText(media.soundBytes),
            )
            if (media.extensions.isNotEmpty()) {
                val summary = media.extensions.joinToString(copy.nameListSeparator) { item ->
                    copy.fill(copy.previewExtensionCountFormat, item.extension, item.count)
                }
                lines += copy.fill(copy.previewExtensionsFormat, summary)
            }
        }
        return lines
    }

    /** 「共 N 个包」与逐包摘要 + B7 所选文件体积行。 */
    private fun batchLines(preview: Preview.Ready, copy: ModImportCopy): List<String> {
        val packages = preview.packages
        if (packages.size < 2) {
            return if (packages.size == 1) {
                listOf(copy.previewPackageCountSingleLine) + packages.map { selectedFileLine(it, copy) }
            } else {
                emptyList()
            }
        }
        return rowLines(packages, copy)
    }

    /** B7 一行：所选文件名 + 体积（MiB）。 */
    private fun selectedFileLine(face: PackageFace, copy: ModImportCopy): String =
        copy.fill(copy.previewSelectedFileFormat, face.displayName, mibText(face.fileBytes))

    /** 逐包摘要行：显示名 / 包身份 / 版本 / 源文件数 / 资源条目数（未知项用占位文案）。 */
    private fun rowLines(packages: List<PackageFace>, copy: ModImportCopy): List<String> {
        val lines = ArrayList<String>()
        lines += copy.fill(copy.previewPackageCountFormat, packages.size)
        for (face in packages) {
            lines += copy.fill(
                copy.previewPackageRowFormat,
                face.displayName,
                face.packageId ?: copy.previewPackageIdUnknown,
                face.version ?: copy.previewPackageVersionUnknown,
                face.sourceFileCount,
                face.assetEntryCount,
            )
            lines += selectedFileLine(face, copy)
        }
        return lines
    }

    /** 预警逐条一行（只提示不拦截；批内目录共用与已装包目录冲突分开点名）。 */
    private fun warningLines(warnings: List<PreviewWarning>, copy: ModImportCopy): List<String> =
        warnings.map { warning ->
            when (warning) {
                is PreviewWarning.OverLimit -> copy.fill(
                    copy.previewLimitFormat,
                    warning.subject,
                    mibText(warning.limitBytes),
                    mibText(warning.observedBytes),
                )
                is PreviewWarning.CombinedOverLimit -> copy.fill(
                    copy.previewLimitCombinedFormat,
                    mibText(warning.limitBytes),
                    mibText(warning.observedBytes),
                )
                is PreviewWarning.MediaDirConflict -> copy.fill(
                    copy.previewConflictFormat,
                    warning.mediaDirName,
                    warning.ownerPackageId,
                )
                is PreviewWarning.SourceNameConflict -> warning.message
                is PreviewWarning.AssetsConflict -> warning.message
                is PreviewWarning.AssetsNotice -> warning.message
                is PreviewWarning.MediaExtensionRejected -> warning.message
                is PreviewWarning.MediaNotice -> warning.message
                is PreviewWarning.BatchMediaDirConflict -> copy.fill(
                    copy.previewBatchDirConflictFormat,
                    warning.firstName,
                    warning.secondName,
                    warning.mediaDirName,
                )
                is PreviewWarning.IgnoredCompiled -> copy.fill(copy.previewIgnoredCompiledFormat, warning.count)
                is PreviewWarning.SourceBudgetOver -> copy.fill(
                    copy.previewSourceBudgetOverFormat,
                    mibText(warning.observedBytes),
                    mibText(warning.limitBytes),
                )
                is PreviewWarning.MissingRequires -> copy.fill(
                    copy.previewMissingRequiresFormat,
                    warning.missing.joinToString(copy.nameListSeparator),
                )
                is PreviewWarning.RequiresInvalid -> copy.fill(copy.previewRequiresInvalidFormat, warning.entry)
            }
        }
}

/** 预览读数里的 MiB 保留一位小数（与 S4 告警里的整数 MiB 不冲突：这里给读数感）。 */
private fun mibText(bytes: Long): String = ModImportLimits.mibText(bytes)

/** 预览模型：可用（[Ready]）与不可用（[Unavailable]，预览失败不阻断导入）。 */
sealed interface Preview {
    /**
     * 预览成功的只读读数。
     *
     * @property packages 本批被选中的逐包摘要（空表 = 老调用点没给；单包也有一条，
     *   预览行据此决定出「单包」还是「共 N 个包 + 逐包行」）。
     */
    data class Ready(
        val code: CodeFace,
        val assets: AssetsFace,
        val media: MediaFace?,
        val warnings: List<PreviewWarning>,
        val packages: List<PackageFace> = emptyList(),
    ) : Preview

    /** 预览不可用：只说明这一屏为什么算不出来，调用方仍可继续导入。 */
    data class Unavailable(val reason: String) : Preview
}

/**
 * 代码面：源文件数与已编译模块数（预览不编译，因此没有函数数 / 指令数）。
 *
 * @property codePackPackageId 纯 DEX 代码包（Wave 3C）的包身份；非 null 时 [PreviewLineRenderer]
 *   改出代码包行、源文件行与已编译模块行都不出。null = 源包 / 纯资源包（既有行为）。
 */
data class CodeFace(
    val sourceFileCount: Int,
    val erbFileCount: Int,
    val erhFileCount: Int,
    val compiledModuleCount: Int,
    val codePackPackageId: String? = null,
    /**
     * B6 预览侧判据：混装包里因 [ModZip.unpack] 只收 `.erb/.erh/.chara` 而被静默过滤的
     * `.erbm`（已编译模块）条目数——它们既不会编译也不会随本包落盘。> 0 时预览端必须显式告警，
     * 不能再让玩家以为「另含可直接运行的编译模块」。纯资源包 / 纯 DEX 包恒 0。
     */
    val ignoredCompiledModules: Int = 0,
)

/** 资源面：`.assets` 会采信的条目数与解压后总字节。 */
data class AssetsFace(val entryCount: Int, val totalBytes: Long)

/**
 * 一个被选中的包的摘要（批导入预览的逐条读数）。
 *
 * @property packageId 包身份（与导入侧同口径：源包走源哈希、纯资源包走自述包名哈希）；
 *   非 zip 源文件也有一条自己的源哈希。null = 算不出来（只有认不出可信元数据的纯资源包）。
 * @property version 元数据采信的版本号；没有 zip / 元数据缺失或不可信 ⇒ null（显示为未知）。
 * @property mediaDirName 该包自己声明的旁挂资源目录（`resources`）；未声明 / 不可信 ⇒ null。
 * @property fileBytes 该包选中文件的原始字节数（B7：预览要显示所选文件名 + 体积）；
 *   非 zip 源文件 = 文件字节，zip = 整包字节。默认 0 供既有直接构造点免改。
 */
data class PackageFace(
    val displayName: String,
    val packageId: String?,
    val version: String?,
    val sourceFileCount: Int,
    val assetEntryCount: Int,
    val mediaDirName: String?,
    val fileBytes: Long = 0L,

    /**
     * 盘上同包旧产物的版本读数（KI-8 ①）：`mods/rt2/<id>.manifest` 在场才非 null，
     * 预览面据此出「将替换已装旧版」一行。只读，不写盘。
     */
    val installedVersion: String? = null,

    /** 旧 manifest 的 mtime（旧版导入时间，ISO 形上屏）；读不到 = 0，替换行走无时间格式。 */
    val installedAtMillis: Long = 0L,
)

/** 媒体面：声明 `<dir>` 下两棵树的条目数 / 字节数与扩展名分组。 */
data class MediaFace(
    val dirName: String,
    val resourceEntryCount: Int,
    val resourceBytes: Long,
    val soundEntryCount: Int,
    val soundBytes: Long,
    val extensions: List<ExtensionCount>,
)

/** 一个扩展名的条目数（按条目数降序、同数按扩展名升序排）。 */
data class ExtensionCount(val extension: String, val count: Int)

/**
 * 预览预警：**预览本身不拦截**（真判据在 S4，见 [ModImportPreview] 类 KDoc 的分工），但其中几条
 * 与导入侧是**同一硬拒判据**（跨包同名源、`.assets` 跨来源同名、媒体白名单外扩展名、源超预算、
 * 缺前置包）：这些的文案直接取导入侧模板原文，玩家在预览里读到的就是导入失败时会看到的那句，
 * 预览不再把「导入必拒」静默成「可以导入」。
 */
sealed interface PreviewWarning {
    /** 单个文件或单棵树累计超过 S4 上限：[subject] 是超额物（条目名 / 树路径 / 目录路径）。 */
    data class OverLimit(val subject: String, val limitBytes: Long, val observedBytes: Long) : PreviewWarning

    /** 两树合计超过 S4 的合计上限。 */
    data class CombinedOverLimit(val limitBytes: Long, val observedBytes: Long) : PreviewWarning

    /** 跨包目录冲突：`<dir>` 已被 [ownerPackageId] 声明，导入时 S4 会整包拒导。 */
    data class MediaDirConflict(val mediaDirName: String, val ownerPackageId: String) : PreviewWarning

    /**
     * A3：本次源清单与**别的**已装包同名且字节不同 ⇒ 导入侧整包拒导（`IDENTITY`）。
     *
     * [message] 直接用导入侧 `sourceNameConflictFormat` 的成品文案（同一模板、同一语言档），
     * 玩家在预览里看到的句子就是导入失败时的那句——预览不再把 `Conflict` 静默降级成「能用」。
     */
    data class SourceNameConflict(val message: String) : PreviewWarning

    /** B1：`.assets` 跨来源同名 ⇒ 导入侧整包拒导（`AssetConflictException`）；文案同导入侧模板。 */
    data class AssetsConflict(val message: String) : PreviewWarning

    /** B2/B3：`.assets` 同来源重名或条目名非法（导入侧只跳过 + WARN，不拦导入）。 */
    data class AssetsNotice(val message: String) : PreviewWarning

    /** C2：媒体面出现白名单外的扩展名 ⇒ 导入侧**媒体面整体不导入**；文案同导入侧模板。 */
    data class MediaExtensionRejected(val message: String) : PreviewWarning

    /** 媒体面条目名非法 / 重名（导入侧只跳过 + WARN）。 */
    data class MediaNotice(val message: String) : PreviewWarning

    /**
     * 同批目录共用：[firstName] 与 [secondName] 都在本批里声明了 [mediaDirName]。
     *
     * 导入侧把整批源文件合并成**一个**包，所以这两个包会共用同一份 `.assets` / 媒体目录；
     * 只提示不拦截（玩家自己决定要不要拆开导）。
     */
    data class BatchMediaDirConflict(
        val mediaDirName: String,
        val firstName: String,
        val secondName: String,
    ) : PreviewWarning

    /**
     * B6：有源包里带了 [count] 个 `.erbm`，但它们被 ModZip.unpack（只收 .erb/.erh/chara）静默
     * 过滤、不会随本次导入落盘。只提示不拦截——玩家可能是想直接装成品包，该拆开单独导。
     */
    data class IgnoredCompiled(val count: Int) : PreviewWarning

    /**
     * D4：源文件合计 [observedBytes] 超过导入侧源预算 [limitBytes]（[ModImportLimits.SOURCE_TOTAL_BYTES]）。
     *
     * 与本文件其余预警不同：这一条在导入侧是**硬拒**（控制器 ⓪″），不是「可能被拒」。
     * 预览仍只提示不拦截（玩家可以照点，导入会给出明确的源超限失败面），但文案要说清
     * 「导入时会被拒绝」，不能让玩家误以为只是提醒。
     */
    data class SourceBudgetOver(val limitBytes: Long, val observedBytes: Long) : PreviewWarning

    /**
     * C2：缺前置包（[missing] 按声明序去重，已点名包名）。导入侧**硬拒**（不是可能被拒）：
     * 装进去的包会在装配期被 `ModuleLinkOrder` 整链拒载，等于把玩家其余 Mod 一起拖下来。
     */
    data class MissingRequires(val missing: List<String>) : PreviewWarning

    /** C2：`requires` 声明无法解析（[entry] = 原条目或形态原因）。导入侧同样硬拒。 */
    data class RequiresInvalid(val entry: String) : PreviewWarning
}

/** 分流中间结果（[ModImportPreview.compute] 的中间态）：失败只带 [Preview.Unavailable] 的 reason。 */
private sealed interface Gathered {
    class Ok(
        val sourceNames: List<String>,
        val archiveZips: List<ByteArray>,
        val emptyZips: List<PickedModFile>,
        val compiledModuleCount: Int,
        val items: List<GatheredItem>,
        /**
         * D4：本批源文件的字节合计（按导入侧同口径去重后），与导入链 `deduped` 的合计逐字节相等。
         * 源面预算预警只读它，不在渲染层重算。
         */
        val sourceBytes: Long,
        /** A3：去重后的「落盘名 → 本次字节」，供同名源冲突判据与导入侧对同一份输入。 */
        val sourceBytesByName: Map<String, ByteArray>,
    ) : Gathered {
        val hasSources: Boolean
            get() = sourceNames.isNotEmpty()
    }

    class Failed(val reason: String) : Gathered
}

/**
 * 一个源条目（D4 源面预算的累加单位）：[displayName] 是排序键（zip 内相对路径 / 散装文件名），
 * [diskName] 是落盘名（去重键），[bytes] 是解压后字节数。
 */
private class SourceUnit(val displayName: String, val diskName: String, val data: ByteArray) {
    val bytes: Long
        get() = data.size.toLong()
}

/**
 * 一个被选中的包（逐包摘要的数据源）：zip 自带字节，非 zip 只有一个源文件。
 *
 * [sourceNames] 是该包自己的源条目主名（非 zip 就是 diskName）；为空 = 纯资源包（走自述元数据）。
 */
private class GatheredItem(
    val displayName: String,
    val sourceNames: List<String>,
    val zipBytes: ByteArray?,
    /** 选中文件的原始字节数（B7；zip = 整包字节、非 zip = 文件字节）。 */
    val fileBytes: Long,
    /** A3：该包自身源条目的「落盘名 → 字节」（同名源冲突判据与导入侧对同一份输入）。 */
    val sourceBytesByName: Map<String, ByteArray>,
)

    /** 批预览的逐包读数与批内预警（[Gathered.Ok] 的派生面，与整批合并读数分开）。 */
    private class BatchPreview(val packages: List<PackageFace>, val warnings: List<PreviewWarning>)

/**
 * 逐包摘要的只读扫描。
 *
 * 与整批面行的分工：整批面行说「导入后会变成一个什么样的包」，这里说「选中的每个包各是什么」。
 * 身份口径与整批同源（源包走源哈希、纯资源包走自述包名哈希），不另发明一套。
 */
private object BatchPreviewScan {
    fun of(gathered: Gathered.Ok, limits: ModImportPreview.Limits, rt2Dir: File, copy: ModImportCopy): BatchPreview {
        val warnings = ArrayList<PreviewWarning>()
        val packages = gathered.items.map { face(it, limits, rt2Dir, copy, warnings) }
        warnings += dirConflicts(packages)
        return BatchPreview(packages, warnings)
    }

    /**
     * 一个包的摘要：版本 / 目录只取自它自己 zip 里可信的 `eratw-pack.json`；
     * 盘上同包旧产物读数（KI-8）：packageId 算得出来时读 `mods/rt2/<id>.manifest` 的版本与
     * 文件 mtime（旧版导入时间），月更重导前玩家先看到「装了会替换什么」。
     */
    private fun face(
        item: GatheredItem,
        limits: ModImportPreview.Limits,
        rt2Dir: File,
        copy: ModImportCopy,
        warnings: MutableList<PreviewWarning>,
    ): PackageFace {
        val zip = item.zipBytes
        if (zip == null) {
            return installedFace(
                base = PackageFace(
                    displayName = item.displayName,
                    packageId = ModImportPreview.sourcePackageId(listOf(item.displayName)),
                    version = null,
                    sourceFileCount = 1,
                    assetEntryCount = 0,
                    mediaDirName = null,
                    fileBytes = item.fileBytes,
                ),
                rt2Dir = rt2Dir,
            )
        }
        val meta = packMetaOf(listOf(zip))
        val names = item.sourceNames.distinct()
        // A2/A3：与导入侧同一解析 + 同一「真覆盖」判据；冲突**上屏**而不是静默降级成 contentId。
        val identity = if (names.isEmpty()) {
            null
        } else {
            resolveIdentity(
                IdentityInput(
                    rt2Dir,
                    ModImportPreview.sourcePackageId(names),
                    meta.packageId,
                    names,
                    item.sourceBytesByName,
                ),
                copy,
            )
        }
        identity?.conflict?.let { warnings += it }
        val packageId = identity?.diskId
            ?: meta.packageId?.takeIf { meta.trusted }?.let { ModImportController.assetPackageIdFor(it) }
        val base = PackageFace(
            displayName = item.displayName,
            packageId = packageId,
            version = meta.declaredVersion?.takeIf { meta.trusted },
            sourceFileCount = item.sourceNames.distinct().size,
            assetEntryCount = assetEntryCount(zip, packageId, limits),
            mediaDirName = meta.resources,
            fileBytes = item.fileBytes,
        )
        // 冲突时盘上那个身份不属本包：读它的 manifest 会给出错的「将替换 vX」，所以不读旧版读数。
        return if (identity?.conflict != null) base else installedFace(base, rt2Dir)
    }

    /**
     * 盘上同包旧产物读数（KI-8）：manifest 在场才填 [PackageFace.installedVersion] /
     * [PackageFace.installedAtMillis]（mtime 读不到 = 0，替换行走无时间格式）。只读，不写盘。
     */
    private fun installedFace(base: PackageFace, rt2Dir: File): PackageFace =
        when (val id = base.packageId) {
            null -> base
            else -> {
                val manifest = File(rt2Dir, id + ModPackageInventory.MANIFEST_EXTENSION)
                val installed = manifest.takeIf { it.isFile }?.let { installedManifestOf(rt2Dir, id) }
                if (installed == null) {
                    base
                } else {
                    base.copy(
                        installedVersion = installed.version,
                        installedAtMillis = manifest.lastModified(),
                    )
                }
            }
        }

    /** 该 zip 里 S4 会采信的资源条目数（判据复用 [AssetPreviewScan] 的 accept，不另写一套）。 */
    private fun assetEntryCount(zip: ByteArray, packageId: String?, limits: ModImportPreview.Limits): Int {
        val scan = AssetPreviewScan(packageId ?: "", limits)
        val entries = ModZip.entriesWhere(zip) { name ->
            name.contains(ModImportAssets.ASSET_DIR_SUFFIX + "/")
        }
        for (entry in entries) scan.accept(entry)
        return scan.face().entryCount
    }

    /**
     * 同批里两个包声明同一 `<dir>`：导入侧会把它们合并成一个包并共用该目录。
     *
     * 同一文件被重复选中时按两次列出摘要（不去重，玩家能看见自己点了两次），但两条摘要是同一个包身份，
     * 导入侧也只是同一份内容，故不参与互相点名。
     */
    private fun dirConflicts(packages: List<PackageFace>): List<PreviewWarning> {
        val out = ArrayList<PreviewWarning>()
        for (first in packages.indices) {
            val dir = packages[first].mediaDirName ?: continue
            val firstId = packages[first].packageId
            for (second in first + 1 until packages.size) {
                val other = packages[second]
                if (other.mediaDirName == dir && !sameIdentity(firstId, other.packageId)) {
                    out += PreviewWarning.BatchMediaDirConflict(dir, packages[first].displayName, other.displayName)
                }
            }
        }
        return out
    }

    /** 同一包身份（同文件重复选中）：同批里不当作「两个包共用目录」。 */
    private fun sameIdentity(firstId: String?, secondId: String?): Boolean =
        firstId != null && secondId == firstId
}

/** 一个 zip 的源条目读取结果（坏 zip / 闸门拒绝都不抛，折成 reason）。 */
private sealed interface Unpacked {
    class Ok(val entries: List<ModZip.Entry>) : Unpacked

    class Failed(val reason: String) : Unpacked
}

/**
 * `.assets` 扫描累加器：只读条目字节大小，不写盘。
 *
 * 告警面与导入侧 `ModImportAssets` **同判据同模板**（E3 语义去重）：条目名非法 / 同来源重名只
 * 提示；**跨来源同名**在导入侧是整包拒导，预览必须提前说出来（不然就是「预览说能导、导入被拒」）。
 */
private class AssetPreviewScan(
    private val packageId: String,
    private val limits: ModImportPreview.Limits,
    private val copy: ModImportCopy = ModImportCopy.ZH,
) {
    private val marker = ModImportAssets.ASSET_DIR_SUFFIX + "/"
    private val prefixes = HashMap<String, String>()
    private val notices = ArrayList<PreviewWarning>()
    private var entryCount = 0
    private var totalBytes = 0L
    private var overLimitName: String? = null
    private var overLimitBytes = 0L

    val assetDirPath: String
        get() = PACKAGE_DIR_PREFIX + packageId + ModImportAssets.ASSET_DIR_SUFFIX

    fun accept(entry: ModZip.Entry) {
        val markerAt = entry.name.indexOf(marker)
        val sourcePrefix = if (markerAt > 0) entry.name.substring(0, markerAt) else ""
        val relative = entry.name.substring(markerAt + marker.length)
        if (!ModImportAssets.isLegalSingleSegmentName(sourcePrefix) ||
            !ModImportAssets.isValidResourceName(relative)
        ) {
            notices += PreviewWarning.AssetsNotice(
                copy.fill(copy.resourceEntryInvalidNameFormat, entry.name),
            )
            return
        }
        val existing = prefixes[relative]
        if (existing != null) {
            notices += if (existing == sourcePrefix) {
                PreviewWarning.AssetsNotice(copy.fill(copy.resourceEntryDuplicateFormat, entry.name))
            } else {
                PreviewWarning.AssetsConflict(
                    copy.fill(
                        copy.resourcePrefixConflictFormat,
                        relative,
                        listOf(existing, sourcePrefix).joinToString(copy.nameListSeparator),
                    ),
                )
            }
            return
        }
        prefixes[relative] = sourcePrefix
        val size = entry.bytes.size.toLong()
        entryCount += 1
        totalBytes += size
        if (size > limits.assetFileBytes && overLimitName == null) {
            overLimitName = entry.name
            overLimitBytes = size
        }
    }

    fun warnings(): List<PreviewWarning> {
        val out = ArrayList(notices)
        overLimitName?.let { out += PreviewWarning.OverLimit(it, limits.assetFileBytes, overLimitBytes) }
        if (totalBytes > limits.assetTotalBytes) {
            out += PreviewWarning.OverLimit(assetDirPath, limits.assetTotalBytes, totalBytes)
        }
        return out
    }

    fun face(): AssetsFace = AssetsFace(entryCount, totalBytes)
}

/** 媒体面扫描累加器（两棵树各一份 [MediaUsage]；只读条目字节大小，不写盘）。 */
private class MediaPreviewScan(
    private val dirName: String,
    private val limits: ModImportMediaAssets.MediaLimits,
    private val copy: ModImportCopy = ModImportCopy.ZH,
) {
    private val resource = MediaUsage(limits.maxResourceFileBytes)
    private val sound = MediaUsage(limits.maxSoundFileBytes)
    private val seen = HashSet<String>()
    private val extensionCounts = LinkedHashMap<String, Int>()
    private val notices = ArrayList<PreviewWarning>()

    fun accept(entry: ModZip.Entry) {
        val ref = ModImportMediaAssets.classifyMediaEntry(entry.name, dirName)
        if (ref == null) {
            return
        } else if (!ModImportAssets.isValidResourceName(ref.relativeName)) {
            notices += PreviewWarning.MediaNotice(copy.fill(copy.mediaEntryInvalidNameFormat, entry.name))
        } else if (!seen.add(entry.name)) {
            notices += PreviewWarning.MediaNotice(copy.fill(copy.mediaEntryDuplicateFormat, entry.name))
        } else if (!ModImportMediaAssets.isAllowedResource(ref.root, ref.relativeName)) {
            // C2：导入侧遇到白名单外扩展名置 `rejected`（媒体面整体不导入），预览必须同结论。
            val allowed = ModImportMediaAssets.allowedExtensionsOf(ref.root).joinToString(copy.nameListSeparator)
            notices += PreviewWarning.MediaExtensionRejected(
                copy.fill(copy.mediaExtensionRejectedFormat, entry.name, allowed),
            )
        } else {
            val extension = ModImportMediaAssets.extensionOf(ref.relativeName)
            extensionCounts[extension] = (extensionCounts[extension] ?: 0) + 1
            val usage = if (ref.root == ModImportMediaAssets.RESOURCE_ROOT) resource else sound
            usage.add(entry.name, entry.bytes.size.toLong())
        }
    }

    fun warnings(): List<PreviewWarning> {
        val out = ArrayList(notices)
        resource.overLimitName?.let {
            out += PreviewWarning.OverLimit(it, limits.maxResourceFileBytes, resource.overLimitBytes)
        }
        if (resource.totalBytes > limits.maxResourceTotalBytes) {
            out += PreviewWarning.OverLimit(
                ModImportMediaAssets.RESOURCE_ROOT + dirName,
                limits.maxResourceTotalBytes,
                resource.totalBytes,
            )
        }
        sound.overLimitName?.let {
            out += PreviewWarning.OverLimit(it, limits.maxSoundFileBytes, sound.overLimitBytes)
        }
        if (sound.totalBytes > limits.maxSoundTotalBytes) {
            out += PreviewWarning.OverLimit(
                ModImportMediaAssets.SOUND_ROOT + dirName,
                limits.maxSoundTotalBytes,
                sound.totalBytes,
            )
        }
        val combined = resource.totalBytes + sound.totalBytes
        if (combined > limits.maxCombinedBytes) {
            out += PreviewWarning.CombinedOverLimit(limits.maxCombinedBytes, combined)
        }
        return out
    }

    fun face(): MediaFace = MediaFace(
        dirName,
        resource.entryCount,
        resource.totalBytes,
        sound.entryCount,
        sound.totalBytes,
        sortedExtensions(),
    )

    private fun sortedExtensions(): List<ExtensionCount> =
        extensionCounts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { ExtensionCount(it.key, it.value) }
}

/** 单棵树的累加状态：条目数、总字节、首个超单文件上限的条目（只报一个，避免刷屏）。 */
private class MediaUsage(private val maxFileBytes: Long) {
    var entryCount = 0
        private set
    var totalBytes = 0L
        private set
    var overLimitName: String? = null
        private set
    var overLimitBytes = 0L
        private set

    fun add(name: String, size: Long) {
        entryCount += 1
        totalBytes += size
        if (size > maxFileBytes && overLimitName == null) {
            overLimitName = name
            overLimitBytes = size
        }
    }
}

/** 纯资源包的可信载体元数据（自述包名 + 媒体目录）；与控制器 `isTrustedCarrierMeta` 同判据。 */
private data class AssetCarrier(val declaredPackageId: String, val resources: String?)

/** 纯资源包载体认领：按选择顺序取第一个可信元数据（与控制器 `importWithoutSources` 同序）。 */
private object AssetPackCarrier {
    fun of(emptyZips: List<PickedModFile>): AssetCarrier? {
        for (file in emptyZips) {
            val metaEntry = ModZip.fixedEntryBytes(file.bytes, PACK_META_ENTRY_NAME, PACK_META_MAX_ENTRY_BYTES)
            val meta = parsePackMeta(metaEntry)
            val declared = meta.packageId
            if (declared != null && meta.ignored != PackMetaIgnore.PACKAGE_ID_PREFIX) {
                return AssetCarrier(declared, meta.resources)
            }
        }
        return null
    }

    /** 一个可信载体都没有时的 reason（与控制器 `emptyUnpackFailure` 同一文案分流）。 */
    fun missingReason(emptyZips: List<PickedModFile>, copy: ModImportCopy): String {
        val first = emptyZips.firstOrNull() ?: return copy.noFilesPicked
        return if (ModZipAssetProbe.looksLikeAssetPack(first.bytes)) {
            copy.fill(copy.zipLooksLikeAssetPackFormat, first.displayName)
        } else {
            copy.fill(copy.zipNoEntriesFormat, first.displayName)
        }
    }
}

/** `.assets` 目录在 gameRoot 下的前缀（`mods/rt2/<packageId>.assets`）。 */
private const val PACKAGE_DIR_PREFIX: String = "mods/rt2/"

/** zip 条目落盘名（`ModImportController` 的 `PickedModFile.diskName` 对 zip 条目的同口径）。 */
private fun diskNameOf(entryName: String): String = entryName.substringAfterLast('/')

/** 已编译补丁模块（只看名字，不解析内容：预览不装载）。 */
private fun isCompiledModuleName(name: String): Boolean =
    name.endsWith(ModPackageInventory.MODULE_EXTENSION, ignoreCase = true)

/** 预览失败的 reason：闸门拒绝给玩家面定位文案，其余给「解包失败 + 原话」。 */
private fun unpackReason(file: PickedModFile, error: Throwable, copy: ModImportCopy): String =
    when (error) {
        is ModZipGuard.Rejected -> ModZipGuard.rejectMessage(copy, file.displayName, error)
        else -> copy.fill(copy.zipUnpackFailedFormat, file.displayName, detailText(error))
    }

/** 异常原话（与控制器 `detailText` 同口径：没有 message 也不许抛二次异常）。 */
private fun detailText(error: Throwable): String =
    error.message ?: error::class.simpleName ?: "null"
