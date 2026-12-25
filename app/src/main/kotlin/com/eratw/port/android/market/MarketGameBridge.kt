package com.eratw.port.android.market

import com.eratw.port.android.CleanRequest
import com.eratw.port.android.ModFinC3PackagedImport
import com.eratw.port.android.ModImportController
import com.eratw.port.android.ModImportFailureKind
import com.eratw.port.android.ModImportOutcome
import com.eratw.port.android.ModPackageCleaner
import com.eratw.port.android.ModPackageInventory
import com.eratw.port.android.ModEnablement
import com.eratw.port.android.ModRuntimeAssembly
import com.eratw.port.android.ModRt2WriteGate
import com.eratw.port.android.RT2_WRITE_GATE
import com.eratw.port.modhost.ModHostLog
import java.io.File
import java.io.IOException

/**
 * 桥内写闸忙态的封闭诊断原话（不直接上屏）：[MarketGameBridge.importInstalled] /
 * [MarketGameBridge.syncUninstalled] 的 onBusy 折成带此标记的失败结果，宿主据此改取
 * 既有三语忙拒短语（MarketBridgeUi.bridgeRejectedRt2Busy）。
 */
internal const val MARKET_RT2_BUSY_PROBLEM: String = "mods/rt2 正被其他导入占用，请稍后重试"

/** 市场删除入口 packageId 白名单：字母数字开头，仅含 `[A-Za-z0-9._-]`（F-H-05）。 */
private val MARKET_PACKAGE_ID_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

/**
 * 「市场已装包 → 装进游戏」的接线桥（CONTRACT-MKM-W2 §0，MKM-W2 波 mkm-wire lane）。
 *
 * 把市场库里**已装好**的包（[InstalledPack]）送进既有 R7 导入链（[ModImportController]：
 * 源留档 → 编译 → 转码 → `mods/rt2/` 三件套），并自带一份导入台账
 * （[MarketImportsLedger]，`<filesDir>/market/imports.jsonl`）支撑「更新重导后旧版清理」；
 * MKM-W4-UNLINK 波在此之上补双向面：末版本卸载联动（[syncUninstalled]）把装进游戏的
 * 产物三件套与台账记录一并清掉。全程零既有文件改动：byte[] 缝已存在（PickedModFile 直收
 * 本地字节），导入链与市场管线都只是被调用方。
 *
 * ## 数据面选择（契约要求写明）
 *
 * 1. **包清单来源 = `MarketVerifier.parsePackManifest`**（构造注入的 [MarketVerifier]
 *    接口；生产装配传 `MarketVerifierImpl`，装配点归 UI 波）。不自己拼 JSON 解析——
 *    清单校验闸（路径/重复/字节/sha 形态）是 W1 已验语义，桥复用不复制。
 * 2. **ModImportController 注入形态 = 工厂**（`controllerFactory: (gameRoot) -> Controller`），
 *    照 SettingsActivity `modImportController()` 的「无状态随用随建」形态（:1170-1174）：
 *    导入链每次导入现建，baseSource / ModStore 的生产装配由调用方在工厂里给，桥不持有
 *    任何导入链状态。
 * 3. **源态包输入 = 完整 `files/` 树折成的单个内存 zip**（[marketSourceArchiveOf]）：
 *    含 `version`/`requires`/稳定 `packageId` 的合并 `eratw-pack.json` 与全部资源/模板条目，
 *    交导入链既有 zip 真链，不再拆散装源旁路包元数据与身份冲突闸。
 *
 * 桥对市场 W1 文件面的引用只到市场骨架（MarketTypes.kt）的接口与数据类型，不 import
 * 任何 W1 实现类。
 *
 * ## 流程（§0.3 + §2.4 的端态判据）
 *
 * ① 已装目录定位（[MarketContract] 派生路径，缺 = [MarketBridgeOutcome.NotFound]）→
 * ② 读 pack.json 清单并整备完整 zip（缺席 / 读不出 / 解析拒 = STORAGE 面的
 * [MarketBridgeOutcome.ImportFailed]；零 ERB/ERH 源 = [MarketBridgeOutcome.EmptyPack]，
 * **导入链未被触达、mods 零落盘、台账零写入**）→ ③ 调导入链（失败原样折进
 * [MarketBridgeOutcome.ImportFailed]，台账不写）→ ④ 成功后簿记：查台账旧 packageId，
 * 与本次不同且旧全套在场就删旧（`.sources`/`.manifest`/`.erbm` 导入产物 + `<pkg>.settings`
 * 设置侧车 + `<pkg>.assets/` 资源整树，存在才删，不碰其它包），然后写台账；相同 = 原地替换
 * （导入链同名覆盖语义），无删除动作。
 *
 * **删除序取「导入成功之后、写台账之前」**（任务 §⑤ 流程）：失败安全的取舍——若先删旧
 * 再导入、导入半路失败，玩家手里的旧版本就两头落空（旧三件套已删、新三件套没成）；
 * 后删序下导入失败旧版原样保留，台账指向不变，失败只等于「什么都没发生」。契约 §2.4
 * 钉的是端态（旧三件套被删、新三件套在场、台账指向新包），两种序都满足；端态断言见
 * MarketGameBridgeTest。
 *
 * ## 线程
 *
 * 全部动作阻塞调用线程（照 install/import 既有口径，CONTRACT §0.5）：清单读取、编译
 * 链、台账 IO 都是同步调用，UI 侧自理后台线程。
 *
 * @param marketRoot 市场库根（`<filesDir>/market`；已装包与台账都在其下）。
 * @param gameRoot 游戏根（导入链的 mods/ 与 rt2 目录都从它派生，与控制器工厂同一根）。
 * @param controllerFactory 导入链构造工厂（见上「数据面选择」2）。
 * @param verifier 清单解析口（见上「数据面选择」1）。
 */
class MarketGameBridge(
    private val marketRoot: File,
    private val gameRoot: File,
    private val controllerFactory: (gameRoot: File) -> ModImportController,
    private val verifier: MarketVerifier,
) {

    private companion object {
        private const val TAG = "MarketGameBridge"
    }

    /** 导入台账（桥独占文件；文件名常量单源在 [MarketImportsLedger.FILE_NAME]）。 */
    private val ledger = MarketImportsLedger(File(marketRoot, MarketImportsLedger.FILE_NAME))

    /**
     * 市场桥两个写方法（[importInstalled] / [syncUninstalled]）共用的写闸形状（F-H-01）：
     * 抢到闸才跑 [block]，抢不到跑 [onBusy]。MARKET_BRIDGE 写者在本文件只此一处字面调用，
     * 与 ModRt2WriteWiringTest「每个 Writer 一个接线点」的结构闸对齐（铁律 11：闸形状单源）。
     */
    private fun <T> runMarketBridgeGate(onBusy: () -> T, block: () -> T): T =
        RT2_WRITE_GATE.withWriter(ModRt2WriteGate.Writer.MARKET_BRIDGE, onBusy, block)

    /**
     * 把一个市场已装包装进游戏（见类 KDoc 流程）。幂等性：同版本原地替换；换版本 =
     * 旧三件套清理 + 新包落位 + 台账改指。
     *
     * ERAFIN-C3：`mod-pack` kind 走**成品包导入合同**（[importInstalledModPack]；包的
     * `files/` 树带编译产物两件套，跳过编译链直接落 `mods/rt2`），旧三 kind 走既有源态
     * 编译链，路径互斥按 kind 分流。
     */
    fun importInstalled(pack: InstalledPack, modRuntimeEnabled: Boolean): MarketBridgeOutcome =
        // 写闸收敛进桥方法本身（F-H-01，铁律 11）：自动更新链、手动桥装等所有调用点自动受保护，
        // 不再靠宿主外层 withWriterAsync 逐点记得加（闸非重入，外层持闸会让内层必忙）。
        runMarketBridgeGate(
            onBusy = {
                MarketBridgeOutcome.ImportFailed(
                    ModImportOutcome.Failed(ModImportFailureKind.STORAGE, MARKET_RT2_BUSY_PROBLEM),
                )
            },
            block = { importInstalledInternal(pack, modRuntimeEnabled) },
        )

    private fun importInstalledInternal(pack: InstalledPack, modRuntimeEnabled: Boolean): MarketBridgeOutcome {
        // ERAFIN-C3 分流闸（guard：mod-pack 走成品包导入合同，旧三 kind 落进下方既有主体，
        // 主体与旧版逐位不变——基线里本函数的 ReturnCount 条目因此继续命中，不产生新红）。
        if (pack.kind == MarketContract.KIND_MOD) return importInstalledModPack(pack, modRuntimeEnabled)
        return importLegacySourcePack(pack, modRuntimeEnabled)
    }

    /**
     * 源态 kind（`kojo-pack` / `dict-pack` / `template-pack`）装进游戏：已装目录定位 →
     * 完整 `files/` 树合成单内存 zip（[marketSourceArchiveOf]，含 `version`/`requires`/稳定
     * `packageId` 元数据合并）→ 走导入链既有 zip 真链 → 簿记。
     *
     * 旧实现把包拆成散装 `.ERB/.ERH` 源，导致 `archiveZips` 为空（`version` 恒 `"1"`、
     * `requires` 全丢、资源/模板面丢光）且不同市场包同名源共享 `contentId` 互相覆盖。
     */
    private fun importLegacySourcePack(pack: InstalledPack, modRuntimeEnabled: Boolean): MarketBridgeOutcome {
        val packDir = File(File(File(File(marketRoot, MarketContract.PACKS_DIR), pack.kind), pack.id), pack.version)
        if (!packDir.isDirectory) return MarketBridgeOutcome.NotFound
        return when (val archive = marketSourceArchiveOf(pack, packDir, verifier)) {
            is MarketSourceArchive.Stop -> archive.outcome
            is MarketSourceArchive.Ready -> when (
                val outcome = controllerFactory(gameRoot)
                    .import(
                        listOf(archive.input),
                        modRuntimeEnabled = modRuntimeEnabled,
                        declaredOverrides = archive.declaredOverrides,
                    )
            ) {
                is ModImportOutcome.Failed -> MarketBridgeOutcome.ImportFailed(outcome)
                // B1 取消：市场桥不提供取消令牌，本态不可达（真到此处宁可炸也不误报包坏）。
                is ModImportOutcome.Cancelled -> error("市场桥导入不可取消：ModImportOutcome.Cancelled 不可达")
                is ModImportOutcome.Imported -> {
                    val newPackageId = outcome.detail.patchFileName.removeSuffix(ModPackageInventory.MODULE_EXTENSION)
                    val bookProblem = recordImport(pack, newPackageId)
                    bookProblem ?: MarketBridgeOutcome.Ok(newPackageId, outcome.detail)
                }
            }
        }
    }

    /**
     * `mod-pack` 已装包的装进游戏（ERAFIN-C3 成品包导入合同）：
     *
     * ① 已装目录定位（NotFound 语义与源态路径同形）→ ② 读 `pack.json` 清单
     * （verifier 解析，与源态路径同一条数据面）→ ③ 把 `files/` 树按清单条目**折成内存 zip
     * 字节**（[ModFinC3PackagedImport.importModPackLibrary]，条目名 = 剥 `files/` 前缀的
     * 包内相对路径——与 SAF 直选 zip 的条目形态逐位同形，成品包合同因此只写一份实现）
     * → ④ 成品包合同
     * （[ModFinC3PackagedImport.importPackagedModule]：身份自洽 + `artifact-sha256` 摘要
     * 对账 + `mods/rt2` 三件套落盘 + 资源/代码产物面）→ ⑤ 簿记（[recordImport] 与源态路径
     * 共用；packageId 取成品包 manifest 的自述身份，可能是非 `kojo-` 前缀——
     * [deletePackageArtifacts] 按 packageId 拼名删除，无前缀假设）。
     *
     * 两件套缺失（`pack.json` 不锚定 `<pkg>.manifest`+`<pkg>.erbm`）= 包不是合法成品包，
     * 折 STORAGE 失败（problem 是取证面原话，与既有「pack.json 读不出来」同一上屏通道）；
     * 导入链未被触达、`mods/` 零落盘、台账零写入。
     */
    private fun importInstalledModPack(pack: InstalledPack, modRuntimeEnabled: Boolean): MarketBridgeOutcome {
        val packDir = File(File(File(File(marketRoot, MarketContract.PACKS_DIR), pack.kind), pack.id), pack.version)
        if (!packDir.isDirectory) return MarketBridgeOutcome.NotFound
        val result = ModFinC3PackagedImport.importModPackLibrary(packDir, verifier, gameRoot, modRuntimeEnabled)
        return when (result) {
            is ModFinC3PackagedImport.LibraryOutcome.Failed -> MarketBridgeOutcome.ImportFailed(result.failure)
            is ModFinC3PackagedImport.LibraryOutcome.Imported -> {
                val newPackageId = result.detail.patchFileName
                    .removeSuffix(ModPackageInventory.MODULE_EXTENSION)
                val bookProblem = recordImport(pack, newPackageId)
                bookProblem ?: MarketBridgeOutcome.Ok(newPackageId, result.detail)
            }
        }
    }

    /**
     * 市场库卸载联动（CONTRACT-MKM-W4-UNLINK §0）：`(kind, id)` 的最后一个库版本被卸载后，
     * 由调用方（UI 卸载动作链）在 `MarketService.uninstall` 成功后传入库内剩余版本数。
     * 还有残留版本（[remainingVersions] != 0）⇒ 游戏产物归「最新在装版本」口径，不联动，
     * 出 [BridgeSyncOutcome.Kept]；卸到零 ⇒ 查 [MarketImportsLedger] 取该键的 packageId，
     * 删 `mods/rt2/` 该包的容器三件套（`.sources` / `.manifest` / `.erbm` 固定集合，存在才删，
     * 只碰本包不碰其它包）、随包附加侧车（设置 / 资源 / 模板 / 覆盖与身份侧车），再清台账该键
     * 记录，出 [BridgeSyncOutcome.Cleaned]。
     *
     * **删序 = 先删产物、后清台账**（契约 §0.3，与导入「成功后删旧、写台账最后」镜像）：
     * 中断时残留台账记录指向已删产物，下次同包装回 = 台账覆盖，无孤儿闸风险；反序（先清
     * 台账）会让半路失败的删除丢掉重试面 —— 记录没了，再调本函数查不到该删什么。
     *
     * **fail-soft**（契约 §0.4）：联动失败不抛出、不清台账（保重试面），返回
     * [BridgeSyncOutcome.Failed] 人话出口；市场卸载本身不受影响（卸载语义在先且已成功）。
     *
     * **零文件可删**（产物早被 gcOrphans 清过）⇒ [BridgeSyncOutcome.Cause.GamesAbsent]
     * 的 Kept（worker 对契约 §2.3 二选一的裁定，测试钉住）：一个字节不动，台账残留行是
     * 契约 §0.3 已 Bless 的安全态。
     *
     * 桥不算库账：[remainingVersions] 由调用方以 `installed()` 现算传入（契约 §0.2）；
     * 非 0 一律按「仍有在装版本」处理（负数视为调用方 bug，宁可不动手也不删错）。
     *
     * @param kind 市场包种类（与 [InstalledPack.kind] 同面）。
     * @param id 市场包 id（与 [InstalledPack.id] 同面）。
     * @param remainingVersions 卸载后该键在市场库里的剩余版本数（0 = 末版本已卸）。
     */
    fun syncUninstalled(kind: String, id: String, remainingVersions: Int): BridgeSyncOutcome {
        // 仍有在装版本 = 纯只读判定，不碰 rt2，不必抢写闸。
        if (remainingVersions != 0) return BridgeSyncOutcome.Kept(BridgeSyncOutcome.Cause.VersionsRemaining)
        // 末版本联动会删 mods/rt2 产物并清台账：与 SAF 导入/重编译共用同一把非重入写闸（F-H-01）。
        return runMarketBridgeGate(
            onBusy = { BridgeSyncOutcome.Failed(MARKET_RT2_BUSY_PROBLEM) },
            block = {
                // 相位一（台账查记录）→ 相位二（删三件套）→ 相位三（清台账）。
                when (val phase = lookupRecord(kind, id)) {
                    is SyncPhase.Record -> removeArtifacts(kind, id, phase.record)
                    is SyncPhase.Stop -> phase.outcome
                }
            },
        )
    }

    /** 相位一：台账查记录（读失败折 Failed；查无此键折 Kept(LedgerAbsent)，零删零写）。 */
    private fun lookupRecord(kind: String, id: String): SyncPhase = try {
        val found = ledger.lookup(kind, id)
        if (found == null) {
            SyncPhase.Stop(BridgeSyncOutcome.Kept(BridgeSyncOutcome.Cause.LedgerAbsent))
        } else {
            SyncPhase.Record(found)
        }
    } catch (e: IOException) {
        SyncPhase.Stop(BridgeSyncOutcome.Failed("卸载联动没做成：导入台账读不出来（${e.message}）"))
    }

    /**
     * 相位二：删本包三件套并按实删件数定态 —— 删除失败折 Failed（台账不清，保重试面）；
     * 零删 = 产物早不在，折 Kept(GamesAbsent)；有删 = 进相位三。
     */
    private fun removeArtifacts(kind: String, id: String, record: MarketImportRecord): BridgeSyncOutcome =
        when (ledgerReferencedByOtherKey(ledger, record.packageId, kind, id)) {
            null -> BridgeSyncOutcome.Failed("卸载联动没做成：导入台账读不出来（可重试）")
            true -> {
                // 另一市场键在台账里仍指向同一 packageId（历史版本碰撞残留/共享身份）：
                // 只清本键台账行，不删对方仍在引用的游戏产物，从根上杜绝「卸 A 删 B」。
                removeLedgerRowOnly(ledger, kind, id, record.packageId)
            }
            false -> when (
                val removal = deletePackageArtifacts(record.packageId, "卸载联动没做成：游戏产物三件套删除失败（可重试）")
            ) {
                is ArtifactRemoval.Problem -> BridgeSyncOutcome.Failed(removal.problem)
                is ArtifactRemoval.Done ->
                    if (removal.removed == 0) {
                        BridgeSyncOutcome.Kept(BridgeSyncOutcome.Cause.GamesAbsent)
                    } else {
                        removeLedgerRowOnly(ledger, kind, id, record.packageId)
                    }
            }
        }

    /**
     * ⑤ 簿记相位：查台账旧 packageId → 换包删旧三件 → 清停用标记（[ModEnablement]，这是工坊
     * 「启用」按钮的语义：导入成功即启用）→ 写台账。任一步失败 = LedgerFailed
     * （导入本体已落盘，人话必须交代；台账没记下本次，下次同包导入照「无旧版」路径自愈）。
     * 返回 null = 簿记干净，调用方出 Ok。
     */
    private fun recordImport(pack: InstalledPack, newPackageId: String): MarketBridgeOutcome.LedgerFailed? {
        val old = try {
            ledger.lookup(pack.kind, pack.id)
        } catch (e: IOException) {
            return ledgerFailedOf("导入已落盘，但台账读不出来（本次导入未记账）：${e.message}")
        }
        if (old != null && old.packageId != newPackageId &&
            ledgerReferencedByOtherKey(ledger, old.packageId, pack.kind, pack.id) == false
        ) {
            // 换包删旧三件套（存在才删；零删 = 旧产物早不在，同样算干净）。失败折 LedgerFailed。
            // 只有确认旧 packageId 无其它市场键引用（true/false/null 中明确 false）才删共享产物。
            val removal =
                deletePackageArtifacts(old.packageId, "导入已落盘，但旧版三件套删除失败（本次导入未记账）")
            if (removal is ArtifactRemoval.Problem) return ledgerFailedOf(removal.problem)
        }
        // 启用语义（2026-12-12）：导入成功 = 这个包被启用 ⇒ 清掉 `mods/rt2/<packageId>.off`。
        // 不清的话，玩家在游戏设置里停用过的包从工坊点「启用」只会重写产物，装配链仍按 .off
        // 把它摘下——表现就是「点了启用，还是未生效」，且按钮会一直挂着（活的假动作）。
        // 删失败不盖已落盘的导入：折 LedgerFailed 让玩家知道这次没真正启用。
        if (!ModEnablement.setEnabled(ModEnablement.rt2Dir(gameRoot), newPackageId, true)) {
            return ledgerFailedOf("导入已落盘，但停用标记删不掉（该包仍处于停用，请检查存储空间）")
        }
        try {
            ledger.upsert(
                MarketImportRecord(
                    kind = pack.kind,
                    id = pack.id,
                    version = pack.version,
                    packageId = newPackageId,
                    importedAtMs = System.currentTimeMillis(),
                ),
            )
        } catch (e: IOException) {
            return ledgerFailedOf("导入已落盘，但台账写不进去（本次导入未记账）：${e.message}")
        }
        return null
    }

    // ------------------------------------------------------------------
    // 私有派生与清理
    // ------------------------------------------------------------------

    /**
     * 删一个 packageId 的盘上全套（导入产物 + 设置侧车 + 资源目录 + 随包角色模板目录），
     * 导入换包与卸载联动两路共用的删除件。
     *
     * **删除面 = [ModPackageCleaner.MARKET_REPLACE]**（容器三件套 + `.settings` + `.assets/` +
     * `.chara/`）：成员名与路径拼装的唯一权威在 [ModPackageCleaner.MEMBER_TABLE]，本文件不写任何
     * 后缀字面量、也不再自备删除循环。逐件容错（单件失败不阻断后续件），失败件按同一重试面口径
     * 折 [ArtifactRemoval.Problem] 并点名（见下）。只动本 packageId 自己的件，rt2 目录里其它任何
     * 文件（别的包、内置资产、玩家手放件）一律不碰。
     *
     * **侧车不计入 [ArtifactRemoval.Done.removed]**：该计数只数容器三件套（`.sources` /
     * `.manifest` / `.erbm`），因为调用方的 `removed == 0` 决定「零文件可删 ⇒ Kept(GamesAbsent)」
     * 还是「有产物被删 ⇒ 进相位三/清台账」；把侧车算进去，会让「产物早被 gc 清掉、只剩残留设置」
     * 被误判成「有产物被删」而错误清台账。
     *
     * **侧车删除失败 = Problem（与导入产物同口径）**：市场链路的两路调用方都已把 Problem 折成
     * 人话失败出口（换包 = `LedgerFailed`「导入已落盘但本次未记账」、卸载联动 = `Failed`「可重试」）
     * 且都不清台账/不吞脏，重试面完整；静默留一个删不掉的 `.settings` 正是本笔要根治的
     * 「旧设置静默复活」缺陷本身，故不选 WARN + 继续。
     *
     * 已知重试态：若失败发生在导入产物已删完之后（如只剩侧车删不掉），重试时 removed == 0 会按
     * 契约落 `Kept(GamesAbsent)`（台账残留行 = §0.3 已 Bless 的安全态），但该轮仍会继续清侧车。
     */
    private fun deletePackageArtifacts(packageId: String, failurePrefix: String): ArtifactRemoval {
        // 台账 packageId 来自市场清单/导入自述，不可信：入口先过 ASCII 包名形状闸，拒绝路径
        // 分隔符与 `..`，从根上杜绝拼名穿越到 rt2 目录之外（F-H-05）。失败 fail-closed：
        // 卸载路折 Problem→Failed 不清台账可重试，换包路折 LedgerFailed。
        if (!isSafeMarketPackageId(packageId)) {
            return ArtifactRemoval.Problem("$failurePrefix：台账 packageId 形状非法，已拒绝删除（$packageId）")
        }
        val rt2 = ModRuntimeAssembly.manifestDirFor(gameRoot)
        // B-8 删除前 containment + 形状闸：packageId 来自市场导入台账，篡改值（../ 穿越 / 非法字符）
        // 不得借 ModPackageCleaner 越出 gameRoot 删盘。canonical 前缀照 ResourcePackStore 同形实现。
        if (!isInsideGameRoot(rt2) || !ModEnablement.isValidPackageId(packageId)) {
            ModHostLog.w(TAG, "市场换包/卸载删除被拒（越界或非法 packageId）pkg=$packageId rt2=$rt2")
            return ArtifactRemoval.Problem("$failurePrefix：删除目标越界或包名非法，已拒绝")
        }
        val report = ModPackageCleaner.clean(
            rt2,
            CleanRequest(
                packageId = packageId,
                members = ModPackageCleaner.MARKET_REPLACE,
                reason = "市场换包/卸载联动",
            ),
        )
        report.firstFailure()?.let { return ArtifactRemoval.Problem("$failurePrefix：$it") }
        // 计数只数容器三件套（见 KDoc）：removed == 0 决定走 Kept(GamesAbsent) 还是进相位三/清台账。
        val removed = report.removedCountOf(
            listOf(
                packageId + ModPackageInventory.SOURCES_EXTENSION,
                packageId + ModPackageInventory.MANIFEST_EXTENSION,
                packageId + ModPackageInventory.MODULE_EXTENSION,
            ),
        )
        return ArtifactRemoval.Done(removed)
    }

    /** 归一后的目标目录是否仍落在 gameRoot 之内（canonical 前缀，防符号链接 / 异常路径）。 */
    private fun isInsideGameRoot(target: File): Boolean {
        val root = runCatching { gameRoot.canonicalFile }.getOrElse { gameRoot.absoluteFile }
        val file = runCatching { target.canonicalFile }.getOrElse { target.absoluteFile }
        val rootPath = root.path.trimEnd(File.separatorChar) + File.separatorChar
        return file.path.startsWith(rootPath)
    }

    /**
     * 市场删除入口的 packageId 白名单（F-H-05）：字母数字开头，仅含 `[A-Za-z0-9._-]`，
     * 整串匹配 ⇒ 不含 `/`、`\`、`:`、空白，也不可能是 `.`/`..` 段；[ModPackageCleaner]
     * 内部再按此名拼容器/侧车成员，路径始终落在 rt2 目录内。
     */
    private fun isSafeMarketPackageId(packageId: String): Boolean =
        packageId.isNotEmpty() && MARKET_PACKAGE_ID_REGEX.matches(packageId)

}

/**
 * 台账里除 `(selfKind, selfId)` 自身外是否还有**最新有效**记录指向同一 [packageId]；
 * `null` = 台账读失败（调用方按保守不删处理）。
 */
private fun ledgerReferencedByOtherKey(
    ledger: MarketImportsLedger,
    packageId: String,
    selfKind: String,
    selfId: String,
): Boolean? = try {
    ledger.all().associateBy { it.kind to it.id }.values.any {
        it.packageId == packageId && (it.kind != selfKind || it.id != selfId)
    }
} catch (e: IOException) {
    ModHostLog.w("MarketGameBridge", "读取市场导入台账判共享失败（保守不删游戏产物）：${e.message}")
    null
}

/** 只删本 `(kind, id)` 台账行、不动游戏产物（共享 packageId 时的安全卸载路径）。 */
private fun removeLedgerRowOnly(
    ledger: MarketImportsLedger,
    kind: String,
    id: String,
    packageId: String,
): BridgeSyncOutcome = try {
    ledger.remove(kind, id)
    BridgeSyncOutcome.Cleaned(packageId)
} catch (e: IOException) {
    BridgeSyncOutcome.Failed("卸载联动没做成：台账清不掉（下次可重试）：${e.message}")
}

/** 卸载联动完成后的游戏侧生效动作（纯判定，壳层只执行）。 */
internal enum class MarketUninstallEffect { NONE, HOT_REMOVE, RESTART_PENDING }

/**
 * 市场卸载联动后的生效规则：
 * - `Cleaned` 且为口上包且台账 `packageId` 已知 ⇒ 提交热摘除（`HOT_REMOVE`）；
 * - `Cleaned` 但非口上包（如已启用的 `mod-pack`），或口上包没拿到 `packageId` ⇒ 游戏产物已删，
 *   运行中会话仍驻留旧代码，必须置「下次重开生效」标记（`RESTART_PENDING`），修复旧实现
 *   只给启用置重开、卸载却不置标记的不对称缺口；
 * - 其余（Kept/Failed/未跑联动）不动游戏状态（`NONE`）。
 */
internal fun marketUninstallEffect(
    kind: String,
    hotPackageId: String?,
    syncOutcome: BridgeSyncOutcome?,
): MarketUninstallEffect = when {
    syncOutcome !is BridgeSyncOutcome.Cleaned -> MarketUninstallEffect.NONE
    kind == MarketContract.KIND_KOJO && hotPackageId != null -> MarketUninstallEffect.HOT_REMOVE
    else -> MarketUninstallEffect.RESTART_PENDING
}

/** 簿记面失败统一出口（[MarketBridgeOutcome.LedgerFailed] 的构造单点；文件级，压类函数数）。 */
private fun ledgerFailedOf(problem: String): MarketBridgeOutcome.LedgerFailed =
    MarketBridgeOutcome.LedgerFailed(problem)

/**
 * 卸载联动相位一（台账查记录）的出口：[Record] = 记录在手、进删除相位；[Stop] = 整个
 * 动作到此为止（[BridgeSyncOutcome] 已定形，调用方原样返回）。
 */
private sealed interface SyncPhase {
    /** 台账记录就绪（packageId 即删除名单的来源）。 */
    data class Record(val record: MarketImportRecord) : SyncPhase

    /** 提前收口：携带既定的 Kept / Failed 出口。 */
    data class Stop(val outcome: BridgeSyncOutcome) : SyncPhase
}

/**
 * 三件套 + 侧车删除相位的出口（导入换包与卸载联动两路共用）：[Done] = 名单走完（[Done.removed]
 * = 实删导入产物件数，0 = 产物本就不在场；设置侧车/资源目录不计数）；[Problem] = 某件删除
 * 失败即收口（含删不掉的侧车）。
 */
private sealed interface ArtifactRemoval {
    /** 名单走完：[removed] = 实删导入产物件数（0 = 三件本就不在场；侧车清掉也不加数）。 */
    data class Done(val removed: Int) : ArtifactRemoval

    /** 中途失败：[problem] 人话点名删不掉的文件，调用方折各自的失败出口。 */
    data class Problem(val problem: String) : ArtifactRemoval
}

/**
 * 「装进游戏」能不能开始的单飞判据（纯函数，零 IO、零 Android）：市场侧自己的闸
 * （[MarketViewModel.MarketUiState.installingKey]，装/更/卸/清扫/桥五条动作共用）与
 * `mods/rt2` 的进程级写闸（[com.eratw.port.android.ModRt2WriteGate]）任一占着就不许开始。
 *
 * 为什么判据收在桥这一层：桥是唯一真正把包送进 `mods/rt2` 的市场动作（源码面与
 * `mod-pack` 两条子路都从这里进），「能不能开始」与「它会不会写盘」是同一件事，判据跟着
 * 写者走，UI 只消费结论（[MarketBridgeUi.bridgeImportEnabled] 是它的一层壳）。
 *
 * [rt2Busy] 由调用方在 UI 线程读好传入（= `RT2_WRITE_GATE.isBusy`）：本函数不持有闸、不
 * 抢闸 —— 真正抢占在宿主入口那一拍（A3 第二段接线），这里只回答「现在能不能按」。
 */
internal fun bridgeImportAllowed(installingKey: String?, rt2Busy: Boolean): Boolean =
    installingKey == null && !rt2Busy
