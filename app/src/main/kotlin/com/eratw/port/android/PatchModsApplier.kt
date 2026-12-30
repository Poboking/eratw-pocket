package com.eratw.port.android

import android.content.Context
import com.kotera.port.core.update.ModPatchChannel
import com.eratw.port.modhost.ModHostLog
import java.io.File
import java.security.MessageDigest

/**
 * 官方 mod 修复补丁的**应用器**（PATCH-AUTO）：清单 `modpatch-<pkg>` 组下载完成后的落盘与热换装入队。
 *
 * ## 它补的是哪一段
 *
 * 语料修复走既有数据包通道（`UpdateManager.stageAssetsBundle` → 下次启动装载前应用）；
 * mod 域与数据包域分离（`mods/rt2` 不进文件级摘要，`GameAssetInstallerTest` 钉着），主人的
 * 非语料修复此前没有任何下发通道。本类把下载好的成品包合同 zip（`ModFinC3PackagedImport`
 * 的根级 `<pkg>.manifest` + `<pkg>.erbm` 形态）落进 `mods/rt2/`，并对**已装载**的包提交
 * [ModHotChangeRequests.Request.Update] —— 会话在跑 = 页边界热换装、下一回合生效（真无感）；
 * 不在跑 = 下次装载吃新盘面，积压请求被 `GameHost.loadAndRun` 开头的 `drain()` 丢弃（安全）。
 *
 * ## 纪律（与契约 PATCH-AUTO §2 同源）
 *
 * - **失败面 fail-closed**：任何校验不过 / 导入失败都返回失败读数，绝不在 `mods/rt2` 留半套
 *   （三件套事务落盘保旧版本，`ModFinC3PackagedImportPhases.persistPackagedTrio` 既有纪律），
 *   绝不抛出调用方（更新面把游戏搞崩是本末倒置）。
 * - **单调账**：`UiPrefs.modPatchAppliedVersion` 记「本机已应用的修复序号」，只应用比账新的
 *   版本 —— 清单里的旧补丁不会反复下载应用；记账在**导入成功之后**（提前记账会永久吞掉一次修复）。
 * - **清单↔zip 对账**：清单键声明的 [ModPatchChannel.packageId] 必须与 zip 内 manifest 主名
 *   一致，不一致按坏组忽略（core 解析器只验键形状，跨面一致性在这里这一拍兜住）。
 *
 * 线程口径：调用方（`UpdateDownloadService` 的下载线程）负责出 UI 线程；本类不碰主线程。
 */
internal object PatchModsApplier {

    private const val TAG = "PatchModsApplier"

    /** 单包应用的终态读数：[applied] = 导入成功且已入队热换装（或包未装载、只落盘）。 */
    data class Outcome(
        val packageId: String,
        val applied: Boolean,
        val message: String,
    )

    /**
     * 应用一个补丁包。全路径 runCatching 包裹：任何异常折失败读数，不抛。
     *
     * @param gameRoot 游戏根（调用方按 `GameStorage(context).gameRoot()` 取，进程内定格）
     * @param zipFile 已下载并完成 sha 复检的成品包 zip（下载管线 `UpdateManager.download` 核过；
     *   这里再核一次 [ModPatchChannel.artifact] 的 sha/size —— 下载到应用之间隔着队列与进程回收，
     *   与 `applyStagedBundleIfPresent` 的「动盘之前复检」同一理由）
     */
    fun apply(context: Context, gameRoot: File, zipFile: File, entry: ModPatchChannel): Outcome =
        // B-5：补丁落 mods/rt2 与市场桥 / SAF 导入 / 卸载共用进程级写闸，抢不到立刻失败读数，
        // 不排队（闸严格互斥、非重入）。闸收在本拥有类，下载线程调用点无需各自记得取闸（铁律 11）。
        RT2_WRITE_GATE.withWriter(
            ModRt2WriteGate.Writer.PATCH_APPLY,
            onBusy = {
                ModHostLog.w(TAG, "补丁应用抢闸失败（另一写链占用 mods/rt2）pkg=${entry.packageId}")
                Outcome(
                    entry.packageId,
                    applied = false,
                    message = "补丁应用失败：mods/rt2 正被其它导入/卸载占用，请稍后重试",
                )
            },
        ) {
            val result = runCatching { applyChecked(context, gameRoot, zipFile, entry) }
            result.getOrElse {
                Outcome(entry.packageId, applied = false, message = "补丁应用失败：${it.message ?: it.javaClass.simpleName}")
            }
        }

    private fun applyChecked(context: Context, gameRoot: File, zipFile: File, entry: ModPatchChannel): Outcome {
        val pkg = entry.packageId
        val bytes = zipFile.readBytes()
        val pair = ModFinC3PackagedImport.packagedPairOf(bytes)
        val pre = precheckBytes(pkg, bytes, pair, entry)
        if (pre.rejection != null) return Outcome(pkg, applied = false, message = pre.rejection)
        return importAndRecord(
            context = context,
            rt2Dir = ModRuntimeAssembly.manifestDirFor(gameRoot),
            bytes = bytes,
            pair = checkNotNull(pre.pair),
            entry = entry,
        )
    }

    /** 下载到应用之间复检的纯读数（契约 §2-2）：[rejection] 非空 = 丢弃原话，[pair] 仅在通过时非空。 */
    internal data class Precheck(
        val rejection: String?,
        val pair: ModFinC3PackagedImport.PackagedPair?,
    )

    /**
     * sha / 大小 / 形态 / 身份四道闸（纯函数，无 Android 依赖，单测直测）。
     *
     * 下载与落盘之间隔着队列与进程回收，字节可能已被下载目录的清理或重放覆盖，所以动盘之前
     * 逐道复检。任一不过即丢弃 —— 绝不在 `mods/rt2` 留半套（fail-closed，契约 §2）。
     */
    internal fun precheckBytes(
        pkg: String,
        bytes: ByteArray,
        pair: ModFinC3PackagedImport.PackagedPair?,
        entry: ModPatchChannel,
    ): Precheck {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
        val rejection = when {
            !sha.toHexString().equals(entry.artifact.sha256Hex, ignoreCase = true) ->
                "补丁包 sha 与清单不符，已丢弃"
            bytes.size.toLong() != entry.artifact.sizeBytes ->
                "补丁包大小与清单不符（${bytes.size} ≠ ${entry.artifact.sizeBytes}），已丢弃"
            pair == null ->
                "补丁包不是成品包形态（缺根级 manifest/.erbm 两件套）"
            pair.stem != pkg ->
                "补丁包身份不符：清单声明 $pkg，包内是 ${pair.stem}"
            else -> null
        }
        return Precheck(rejection, if (rejection == null) pair else null)
    }

    /** 校验通过后的落盘 + 记账 + 热换装入队；单出口失败读数，成功只一条路径。 */
    private fun importAndRecord(
        context: Context,
        rt2Dir: File,
        bytes: ByteArray,
        pair: ModFinC3PackagedImport.PackagedPair,
        entry: ModPatchChannel,
    ): Outcome {
        val pkg = entry.packageId
        val outcome = ModFinC3PackagedImport.importPackagedModule(
            zip = PickedModFile(entry.artifact.fileName, bytes),
            pair = pair,
            rt2Dir = rt2Dir,
            copy = ModImportCopy.of(UiPrefs.settingsLanguage(context)),
            modRuntimeEnabled = UiPrefs.modRuntime(context),
        )
        if (outcome is ModImportOutcome.Failed) {
            return Outcome(pkg, applied = false, message = "补丁导入被拒：${outcome.message}")
        }
        // 记账在导入成功之后（契约 §2 纪律）：提前记账会让后续同一版本的补丁被单调闸永久吞掉。
        UiPrefs.setModPatchAppliedVersion(context, pkg, entry.version)
        // 热换装入队：指纹 = 落盘后现量（ModDirWatch 同一来源）。已装载包在页边界换视图；
        // 未装载包的请求会被下次 loadAndRun 开头的 drain() 丢弃（落盘本身已是生效语义）。
        val fingerprint = ModDiskFingerprint.of(rt2Dir, pkg)
        ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update(packageId = pkg, fingerprint = fingerprint))
        return Outcome(pkg, applied = true, message = "补丁已应用（v${entry.version}），下一回合生效")
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
}
