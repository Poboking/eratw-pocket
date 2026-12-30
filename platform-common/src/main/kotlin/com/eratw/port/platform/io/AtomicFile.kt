package com.eratw.port.platform.io

import com.kotera.port.platform.storage.AtomicFiles
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * 存档 IO 侧的**原子落盘**组件（ASYNC-C 第一期，宿主侧接线）。
 *
 * ## 契约（谁调用谁、失败语义）
 *
 * - 调用方：app 侧异步存档管线（`AsyncSavePipeline`），运行在 `JobSystem` 的 **io 单线程**上；
 *   本类**无锁、不保证多线程并发**，串行化由 io 单线程负责（顺带消灭「两个存档同时写」）。
 * - 落盘顺序：先写同目录 `*.tmp` 并 `fsync` → 旧档复制成 `*.bak`（上一版）→ `tmp` 原子
 *   rename 覆盖正式档。
 * - **失败保留原档**：最终 rename 之前的任何异常（tmp 写失败、备份失败、目录不可写）都不会
 *   动正式档；tmp 尽力清理。rename 成功后旧版本已在 `.bak`，正式档是新字节。
 * - 不做目录项 `fsync`：Android 上目录 fd 同步兼容性差，同目录 rename 的原子性由内核保证；
 *   文件内容耐久性由 tmp 的 `fd.sync()` 保证。掉电瞬间目录项是否落盘属 best-effort，
 *   与既有 `SaveFileIo` 口径一致（本组件只负责「写一半不毁档」）。
 *
 * 纯 `java.io` 实现（API 21 可用，不依赖 `java.nio.file`）；换名腿统一委托
 * `com.kotera.port.platform.storage.AtomicFiles`（唯一实现的三级退让，见 [renameOverwrite]）。
 */
object AtomicFile {

    /** 临时档后缀：`save.sav.tmp`。 */
    const val TMP_SUFFIX: String = ".tmp"

    /** 上一版备份后缀：`save.sav.bak`。 */
    const val BAK_SUFFIX: String = ".bak"

    /**
     * 一次原子写的结果。
     *
     * @property target 正式档路径（rename 成功后即新字节）
     * @property tmp 临时档路径（成功后已不存在；失败时可能残留，调用方无需处理）
     * @property backup 旧档备份；首次写（原档不存在）为 null
     * @property replaced 是否覆盖了既有正式档
     */
    data class Result(
        val target: File,
        val tmp: File,
        val backup: File?,
        val replaced: Boolean,
    )

    /**
     * 把 [bytes] 原子写入 [target]。
     *
     * @throws IOException 任一步失败；失败时正式档保持调用前状态（见类 KDoc）。
     */
    @JvmStatic
    fun write(target: File, bytes: ByteArray): Result {
        val parent = target.parentFile
            ?: throw IOException("目标没有父目录：$target")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("无法创建存档目录：$parent")
        }
        val tmp = File(parent, target.name + TMP_SUFFIX)
        val backup = File(parent, target.name + BAK_SUFFIX)

        // 1. 写 tmp 并 fsync：这一步失败绝不碰正式档。
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw IOException("写临时存档失败：$tmp", t)
        }

        // 2. 旧档复制成 .bak（复制而非移动：复制期间正式档仍在，备份失败可整体放弃）。
        val hadOld = target.isFile
        if (hadOld) {
            try {
                copyAndSync(target, backup)
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                throw IOException("备份旧存档失败：$target -> $backup", t)
            }
        }

        // 3. 原子替换正式档。
        // 目标若是已存在目录，rename 语义跨平台不一致（Windows 上 renameTo 可能把文件
        // 移进该目录并返回 true，而非覆盖失败）；先显式判失败；清掉 tmp 并抛出，
        // 绝不把字节写进一个目录路径。正常存档目标恒为文件，不会走到此分支。
        if (target.exists() && target.isDirectory) {
            runCatching { tmp.delete() }
            throw IOException("目标路径是已存在目录，无法作为存档文件覆盖：$target")
        }
        val renamed = renameOverwrite(tmp, target)
        if (!renamed) {
            // 走到这里说明 rename 没成功：正式档原封不动，清掉 tmp 后抛出，绝不静默丢档。
            runCatching { tmp.delete() }
            throw IOException("原子替换失败（原档保留）：$tmp -> $target")
        }
        return Result(target, tmp, if (hadOld) backup else null, hadOld)
    }

    /** 复制 [src] 到 [dst] 并 fsync 目标文件。 */
    private fun copyAndSync(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
                output.fd.sync()
            }
        }
    }

    /**
     * 同目录覆盖式 rename。
     *
     * 换名腿统一走 [AtomicFiles.moveIntoPlace]（全仓「同目录临时件 → 原子换名」的唯一实现）：
     * `renameTo`（Android/Linux 同目录原子覆盖）→ `Files.move(ATOMIC_MOVE)` → `Files.move(REPLACE_EXISTING)`。
     * 旧实现在「目标已存在 + 文件系统不支持原子换名」（Windows 单测 / 个别虚机盘）落到
     * delete+rename 的非原子窗口；统一后走 REPLACE_EXISTING（NTFS/POSIX 同目录 rename 本身即原子），
     * 正常 Android 路径的首跳 `renameTo` 与改前逐字节相同。
     */
    private fun renameOverwrite(tmp: File, target: File): Boolean =
        runCatching { AtomicFiles.moveIntoPlace(tmp, target) }.isSuccess
}
