package com.eratw.port.android.market

import com.eratw.port.android.ModRt2Paths
import java.io.File

/**
 * 一个市场包在**游戏侧**的生效态（C3「库内已装 / 游戏已生效」双状态里的右半边）。
 *
 * @param version 台账末条记下的包版本（= 那次导入落进 `mods/rt2` 的市场包版本，不是 file system
 *   时间戳折的版本）。
 * @param live `mods/rt2/<packageId>.manifest` 当时在盘**且该包未被停用**（导入产物在位、玩家
 *   没在游戏设置里按 `.off` 摘掉它）。产物被 GC / 手工删 / 卸载联动删掉、或玩家停用后为 false：
 *   台账还留着「这个包曾装进游戏」的事实，所以是**未生效**而不是「不知道」。
 */
data class MarketGameState(
    val version: String,
    val live: Boolean,
)

/**
 * 游戏侧生效态的派生（C3 双状态，纯函数 + 一次在盘判定，零 Android 依赖）。
 *
 * 判据单源：市场导入台账 [MarketImportsLedger]（谁被装进过游戏、装的是哪个包身份）+
 * `mods/rt2/<packageId>.manifest`（那份产物现在还在不在）。两者缺一都不猜：
 *
 * - 台账里没有这个 `(kind,id)` 的记录 ⇒ 表里没有该键，行内状态留空。玩家可能用补丁导入 /
 *   手工放过同名包，那个身份的 `packageId` 我们不知道，编一个「未生效」会是假读数。
 * - 台账有记录 ⇒ 出 [MarketGameState]：版本参与上屏判定（库内版本与台账版本不一致时，本版本
 *   一定不在游戏里），`live` 直接取自 manifest 是否在盘。
 *
 * 键 = [keyOf]（`kind/id`，不带版本）：同 `(kind,id)` 的市场包在游戏侧只可能有一个「最后一次
 * 导入」的事实，版本差异由消费方比对各行的版本得出，不派生第二个键面。
 */
internal object MarketGameEffect {

    /** 一个市场包在生效态表里的键（`kind/id`；kind 与 id 都是校验过的受控字符集，不含 `/`）。 */
    fun keyOf(kind: String, id: String): String = "$kind/$id"

    /**
     * 已装包列表 → 游戏侧生效态表（只包含台账里真有记录的包）。
     *
     * @param installed 市场库里的已装包（含同包多版本；调用方按包去重后同一 `kind/id` 只会
     *   在结果里占一个键——这里不负责去重，键天然收敛）。
     * @param records [MarketImportsLedger.all] 的原样读数（append 序；同键多条 = 历史，取末条，
     *   与台账「每键最新一条生效」同口径）。
     * @param rt2Dir 游戏侧 `mods/rt2` 目录（[ModRt2Paths.manifestDirFor]；不存在 = 全部未生效）。
     * @param disabledPackageIds 盘上被玩家**停用**的包（`mods/rt2/<packageId>.off` 在场，
     *   [com.eratw.port.android.ModEnablement.disabledPackageIds]）：停用 = 该包的 manifest 与
     *   `.erbm` 一并摘出装配，产物文件却还在盘 —— 只看 manifest 在盘会把「停用」报成「已启用」，
     *   玩家在工坊里就再看不到「启用」按钮（2026-12-12 边界）。缺省空集 = 只按产物在位判。
     */
    fun of(
        installed: List<InstalledPack>,
        records: List<MarketImportRecord>,
        rt2Dir: File,
        disabledPackageIds: Set<String> = emptySet(),
    ): Map<String, MarketGameState> {
        if (installed.isEmpty() || records.isEmpty()) return emptyMap()
        // 同键多条 = 追加历史：associateBy 后写覆盖先写 ⇒ 末条生效（台账读路径的同一口径）。
        val latest = records.associateBy { keyOf(it.kind, it.id) }
        val out = LinkedHashMap<String, MarketGameState>(installed.size * 2)
        for (pack in installed) {
            val key = keyOf(pack.kind, pack.id)
            val record = latest[key] ?: continue
            val manifestOnDisk = File(rt2Dir, record.packageId + ModRt2Paths.MANIFEST_EXTENSION).isFile
            out[key] = MarketGameState(
                version = record.version,
                live = manifestOnDisk && record.packageId !in disabledPackageIds,
            )
        }
        return out
    }
}
