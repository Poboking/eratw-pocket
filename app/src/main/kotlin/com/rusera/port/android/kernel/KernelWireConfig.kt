package com.rusera.port.android.kernel

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * app 侧装配参数 → rusera-kernel-wire `KernelConfig` 字节编码器（K11 第四片）。
 *
 * 字节布局权威：`crates/rusera-kernel-wire/src/cmd.rs` 的 `KernelConfig::encode_into`
 * （约 77-97 行），全部小端：
 *
 * ```text
 * [0]     log_level u8
 * [1..9)  heap_soft_limit_bytes u64 LE（0 = 不限）
 * [9..13) window_max_blocks u32 LE（0 = 内核默认 8）
 * [13..17) flags u32 LE（M0 = 0）
 * [17]    has_log_path u8（0/1）；=1 后随 Text（u32 units_len + UTF-16LE 单元）
 * 其后    has_game_root u8（0/1）；=1 后随 Text
 * ```
 *
 * Text = `u32` UTF-16 代码元数 + 每元 2 字节小端；Kotlin String 内部即 UTF-16 char 序列，
 * `toByteArray(UTF_16LE)` 逐 char 输出，代理对与孤立代理原样保留。
 *
 * 本类只做 app 装配参数到**进程级 KernelConfig** 的映射与编码。GameSession 的其余装配参数
 * （program / metadata / modChain / csvContext / driver / sound / 输入 / 控制台度量等）不进
 * KernelConfig——它们在 Rust 会话轨经 SessionLoad / SessionTick / SessionInput / SessionConsole
 * 等 Cmd 传递，属后续片（r31+）的会话驱动适配层。
 *
 * wire 二进制格式权威在 Rust `rusera-kernel-wire`；若 `KernelConfig` 布局变更，必须同步本编码器，
 * 并由 host e2e（`crates/rusera-kernel-ffi/tests/app_boot_e2e.rs`）与真机 open 验证。
 * 本轮不新增 JNI 符号：编码字节经既有 `KernelBoot.open(ByteArray)` 传入。
 */
internal data class KernelBootConfig(
    /** 游戏根目录（GameHost `gameRoot.toString()`）；null/空 = 哨兵空根，内核回默认 bundle。 */
    val gameRoot: String? = null,
    /** 日志级别 u8（0 = 默认/关闭；语义归内核 runtime）。 */
    val logLevel: Int = 0,
    /** 内核堆软上限字节；0 = 不限。 */
    val heapSoftLimitBytes: Long = 0L,
    /** 块窗最多驻留块数；0 = 内核默认 8。 */
    val windowMaxBlocks: Int = 0,
    /** 保留标志位；M0 恒 0（KERNEL_FLAGS_NONE）。 */
    val flags: Int = 0,
    /** 可选内核日志文件路径；本轮默认 null（未编码，留 r31 接 app writeRoot）。 */
    val logPath: String? = null,
) {
    /** 编码为 wire `KernelConfig` 连续字节（规范形式：总是写出两个 presence 字节）。 */
    fun encode(): ByteArray {
        val capacity = FIXED_LEN + PRESENCE_BYTES + textByteSize(logPath) + textByteSize(gameRoot)
        val out = ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN)
        out.put(logLevel.toByte())
        out.putLong(heapSoftLimitBytes)
        out.putInt(windowMaxBlocks)
        out.putInt(flags)
        writeOptionalText(out, logPath)
        writeOptionalText(out, gameRoot)
        out.flip()
        val bytes = ByteArray(out.remaining())
        out.get(bytes)
        return bytes
    }

    private fun writeOptionalText(out: ByteBuffer, value: String?) {
        if (value == null) {
            out.put(PRESENT_NONE.toByte())
            return
        }
        out.put(PRESENT_PRESENT.toByte())
        out.putInt(value.length)
        out.put(value.toByteArray(Charsets.UTF_16LE))
    }

    private fun textByteSize(value: String?): Int =
        if (value == null) 0 else TEXT_LEN_PREFIX + value.length * UTF16_UNIT_BYTES

    private companion object {
        // 与 rusera-kernel-wire cmd.rs 常量逐值对齐（KERNEL_CONFIG_FIXED_LEN=17）。
        const val FIXED_LEN = 17
        const val PRESENCE_BYTES = 2 // has_log_path + has_game_root
        const val PRESENT_NONE = 0
        const val PRESENT_PRESENT = 1
        const val TEXT_LEN_PREFIX = 4 // u32 units_len
        const val UTF16_UNIT_BYTES = 2
    }
}
