package com.eratw.port.android

import com.kotera.port.core.patch.ManifestCodec
import java.io.File

/**
 * C1 老盘身份台账回填：给「C1 之前装上、盘上没有 .packid」的包补写作者自述包名。
 *
 * ## 为什么需要它
 *
 * C1 的身份去重只在**写侧**落地：作者自述包名（`eratw-pack.json` 的 `packageId`）在导入时
 * 才被记进 `mods/rt2/<磁盘身份>.packid`。C1 之前装的包没有这份台账，作者一改源文件名再重导，
 * 就按内容哈希派生出第二个身份、与老包并存（在册缺口「C1 老盘」）。
 *
 * ## 判据边界：只回填「盘上有作者身份证据」的包，其余不猜
 *
 * 磁盘上能证明「这个包是哪个作者包」的只有两处，且都是导入链自己写下的：
 * 1. `<磁盘身份>.codeid`（[ModCodeIdentity]）：代码包的**运行期身份**就是作者声明的包名；
 * 2. 纯资源载体（manifest-only，见 [ModPackageInventory.isManifestOnlyCarrier]）的 manifest
 *    `meta.displayName`：导入链按构造把**自述包名**写在这里（载体分支的 `displayName = selfName`）。
 *
 * 第二处额外用「磁盘身份 == [ModPackageIds.forDeclaredPackageId]（自述名）」交叉验证：载体身份
 * 本来就是自述名的派生哈希，对不上说明侧车被改过 / 是手放件，一律不回填。
 *
 * 普通 ERB 口上老包（既无代码产物、也不是载体）盘上**没有任何**作者身份线索：manifest 里
 * 的 `packageId` 是磁盘身份（`ModImportCompilePipeline` 落的是 `identity ?: packageIdFor(...)`），
 * 不能拿来冒充自述名。这类包按 [ModPackageIdentity] 的既有边界「读不出就不猜」处理，不回填；
 * 等作者用同名源清单重导时，[ModPackageIdentity.record] 会顺手把台账补上，之后改名才可正确接手。
 *
 * ## 并发与幂等
 *
 * 由 [ModPackageIdentity.resolve] 在每次身份解析前调用（导入与预览共用这一处），不建线程；
 * 每轮扫一遍盘，已有台账的包直接跳过；逐包 runCatching，单包写失败
 * 不影响其它包、也不让本次导入失败——回填是历史数据的修补，不是本次导入的前置条件。
 * 重入安全：已有 `.packid` 的包直接跳过，第二次调用返回 0。
 */
internal object ModPackageIdentityBackfill {

    /**
     * 扫 [rt2Dir] 补写缺失的身份台账。
     *
     * @return 本次实际写出的台账条数（0 = 无需回填 / 无证据 / 写失败）
     */
    fun run(rt2Dir: File): Int {
        if (!rt2Dir.isDirectory) return 0
        val entries = rt2Dir.listFiles().orEmpty().toList()
        val mapped = declaredToDisk(rt2Dir, entries)
        val candidates = entries
            .filter { it.isFile && it.name.endsWith(ModPackageInventory.MANIFEST_EXTENSION) }
            .map { it.name.removeSuffix(ModPackageInventory.MANIFEST_EXTENSION) }
            .filter { diskId -> !File(rt2Dir, ModPackageIdentity.fileName(diskId)).isFile }
            .mapNotNull { diskId -> declaredIdOf(rt2Dir, diskId)?.let { declared -> diskId to declared } }
        // 自述名 → 候选磁盘身份：只有「唯一候选」且「盘上没有任何包已映射到它」才写。
        // 两个老包自述同名（或台账已指向别人）都不动盘 —— 身份唯一性是硬判据，不猜。
        return candidates
            .groupBy({ it.second }, { it.first })
            .count { (declared, diskIds) ->
                diskIds.size == 1 && declared !in mapped && write(rt2Dir, diskIds.single(), declared)
            }
    }

    /** 盘上已有台账：自述包名 → 磁盘身份。坏档 / 读不出一律不进表（不覆盖、不猜）。 */
    private fun declaredToDisk(rt2Dir: File, entries: List<File>): Map<String, String> {
        val mapped = HashMap<String, String>()
        for (entry in entries) {
            if (!entry.isFile || !entry.name.endsWith(ModPackageInventory.PACK_ID_EXTENSION)) continue
            val diskId = entry.name.removeSuffix(ModPackageInventory.PACK_ID_EXTENSION)
            ModPackageIdentity.readDeclaredId(rt2Dir, diskId)?.let { mapped[it] = diskId }
        }
        return mapped
    }

    /**
     * 一个老包盘上的作者身份证据；两种证据都不成立 = null（不回填）。
     *
     * 顺序：先看 `.codeid`（代码包，单一事实源），再看纯资源载体的 manifest 显示名；两条结果都
     * 过 [ModEnablement.isValidPackageId] 形态闸。`.codeid` 坏档直接放弃（不降级去猜 manifest）。
     */
    private fun declaredIdOf(rt2Dir: File, diskId: String): String? =
        if (!ModEnablement.isValidPackageId(diskId)) {
            null
        } else {
            when (val codeId = ModCodeIdentity.read(rt2Dir, diskId)) {
                is CodeIdSidecar.Bound -> codeId.runtimePackageId
                CodeIdSidecar.Corrupt -> null
                CodeIdSidecar.Absent -> carrierDeclaredId(rt2Dir, diskId)
            }
        }

    /** 纯资源载体的自述名证据：manifest 显示名 **且** 磁盘身份 = 自述名的派生哈希（交叉验证）。 */
    private fun carrierDeclaredId(rt2Dir: File, diskId: String): String? {
        if (!ModPackageInventory.isManifestOnlyCarrier(diskId, rt2Dir)) return null
        val declared = File(rt2Dir, diskId + ModPackageInventory.MANIFEST_EXTENSION)
            .takeIf { it.isFile }
            ?.let { runCatching { ManifestCodec.decode(it.readBytes()).displayName }.getOrNull() }
        // 对不上说明 displayName 不是导入链写的自述名（手放件 / 改过的侧车），不猜。
        return declared?.takeIf {
            ModEnablement.isValidPackageId(it) && ModPackageIds.forDeclaredPackageId(it) == diskId
        }
    }

    /** 写一条台账；写失败只吞掉本包（历史修补不该把本次导入连坐）。 */
    private fun write(rt2Dir: File, diskId: String, declared: String): Boolean =
        runCatching { ModPackageIdentity.record(rt2Dir, diskId, declared) }.isSuccess
}
