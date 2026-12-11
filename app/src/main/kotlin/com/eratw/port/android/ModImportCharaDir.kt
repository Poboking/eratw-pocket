package com.eratw.port.android

import com.eratw.port.modhost.ModHostLog
import java.io.File
import java.io.IOException

// 从 ModImportController 抽出（B-6 事务体）：主文件行数闸 `ModImportControllerSplitTest` 的上限不允许
// 继续长在该文件里；语义仍只服务随包角色模板落盘，同包 internal，不另开抽象层。

/** 旧 chara 目录备份后缀（同目录 sibling，不被 `<pkg>.chara/` 成员扫描收录）。 */
private const val CHARA_BACKUP_SUFFIX = ".bak-"

/**
 * 随包角色模板目录的「备份 → 替换 → 失败回滚」事务（B-6）。
 *
 * 范式抄 `mod-runtime` 的 `ModImportMediaAssets`（备份旧件 → 删替换 → place → 失败回滚 →
 * finally 清备份），但那份是 mod-runtime 私有实现，**不跨模块引用**；chara 是整目录替换，
 * 用目录级 rename 备份比逐文件备份更简：
 *
 * 1. 旧 `<pkg>.chara/` 整体 `renameTo` 到同目录 `<pkg>.chara.bak-<nano>`（同卷一跳，不复制）；
 * 2. 建空新目录，按「先到者胜」去重后逐件 [writeEntry]；
 * 3. 任一件失败：删掉半成品新目录，把备份 `renameTo` 回原位恢复旧模板，再原样抛首错；
 * 4. 成功在 finally 删备份；回滚成功后备份已被移走，finally 删除是 no-op。
 *
 * 备份/半成品都在 `rt2Dir` 内、带 `.bak-` 后缀；进程崩溃留下的备份由启动残留 GC 按既有窗口收口。
 *
 * @return 实际写入的去重后模板件数。
 */
internal fun replaceCharaDirAtomically(
    charaDir: File,
    entries: List<Pair<String, ByteArray>>,
    writeEntry: (dir: File, diskName: String, bytes: ByteArray) -> Unit,
): Int {
    val backupDir = File(charaDir.parentFile, charaDir.name + CHARA_BACKUP_SUFFIX + System.nanoTime())
    // 回滚 rename 失败时备份是旧模板的唯一副本，finally 绝不能删它（否则回滚失败 = 永久丢数据）。
    var restoreFailed = false
    try {
        val prepError = prepareCharaReplacement(charaDir, backupDir)
        if (prepError != null) throw IOException(prepError)
        val seen = HashSet<String>()
        var written = 0
        for ((diskName, bytes) in entries) {
            // 多个 zip 混合选择时主名撞车：与源面 deduped 的「先到者胜」同口径。
            if (!seen.add(diskName)) continue
            writeEntry(charaDir, diskName, bytes)
            written++
        }
        return written
    } catch (e: IOException) {
        // 回滚：先删半成品新目录，再把备份整体 move 回原位。回滚自身失败只诊断、不盖首错。
        // 只接 IOException：生产写回调（ModArtifactIo.saveArtifact）与本 helper 的 rename/mkdirs
        // 都只抛 IO；未检异常属编程错误，不在这里吞成回滚。
        runCatching { charaDir.deleteRecursively() }
        if (backupDir.isDirectory) {
            val restored = runCatching { backupDir.renameTo(charaDir) }.getOrDefault(false)
            if (!restored) {
                restoreFailed = true
                ModHostLog.w(
                    "ModImportController",
                    "角色模板回滚失败，旧目录备份保留待人工恢复：${backupDir.absolutePath}（首错：${e.message}）",
                )
            }
        }
        throw e
    } finally {
        // 成功替换：清旧备份；回滚成功：备份已 rename 走，delete 是 no-op；回滚失败：保留备份。
        if (!restoreFailed) runCatching { backupDir.deleteRecursively() }
    }
}

/**
 * 备份旧 chara 目录到 [backupDir] 并建空新目录；返回 null = 就绪，否则返回可诊断错误串。
 * 不抛异常（ThrowsCount 收敛在 [replaceCharaDirAtomically] 主函数），备份/建目录失败由主函数统一抛。
 */
private fun prepareCharaReplacement(charaDir: File, backupDir: File): String? {
    // 备份失败则不再建目录（旧目录仍在原位，未被移动）；备份成功或本无旧目录时才建空新目录。
    val backupFailed = charaDir.isDirectory && !charaDir.renameTo(backupDir)
    val mkdirFailed = !backupFailed && !charaDir.mkdirs() && !charaDir.isDirectory
    return when {
        backupFailed -> "无法备份旧角色模板目录：${charaDir.absolutePath}"
        mkdirFailed -> "无法创建角色模板目录：${charaDir.absolutePath}"
        else -> null
    }
}
