package com.rusera.port.android.kernel

import android.util.Log
import com.eratw.port.android.BuildConfig

/**
 * app 主链 Rust 内核的 JNI 桥（Rust feature `android-jni`，随包打进默认 APK）。
 *
 * 真源：`crates/rusera-kernel-ffi/src/android_jni.rs`，符号名逐方法对应。句柄为 [open] 返回的
 * 不透明 token（Long，原生侧不解引用指针本身）：`call`/`drain`/`close`/`lastError` **只在 open 所在 VM
 * 线程使用**（跨线程返回 WRONG_THREAD 或 no-op）；唯一例外是 [abort]，可跨线程安全调用。
 *
 * 生命周期：[bootstrap] 负责默认关判定 + `System.loadLibrary` + ABI 自检 + 可选 [open]；
 * 会话驱动用 [KernelBootHandle.call]/[KernelBootHandle.drain]，诊断用 [KernelBootHandle.lastError]，
 * 释放用 [KernelBootHandle.close]。
 *
 * K11 第四片：GameHost 在 VM 线程装配点用 [KernelBootConfig] 编码进程级 KernelConfig 后调
 * [bootstrap]，open 成功做一次无请求 drain 活性探针并释放；VM 循环仍走 Kotlin `GameSession`，
 * call/drain 驱动输出帧/输入/存档的完整适配留 r31+。默认路径不 setprop、不 loadLibrary，
 * 故无 `librusera_kernel_ffi.so` 也不会在启动期崩溃。
 */
internal object KernelBoot {
    private const val TAG = "KernelBoot"
    private const val LIB_NAME = "rusera_kernel_ffi"
    private const val PROP_ENABLE = "rusera.kernel.boot"

    /** 内核 ABI 版本字（`0x0001_0000`）；JNI 绑定自检。 */
    @JvmStatic
    external fun abiVersion(): Int

    /**
     * 用 wire 编码的 `KernelConfig` 打开内核会话。
     *
     * @return 非 0 不透明句柄；`0` = 打开失败（诊断经 [lastError] 取）。
     */
    @JvmStatic
    external fun open(cfg: ByteArray): Long

    /**
     * 业务调用：`request` 为 wire 请求字节；`statusOut[0]` 回 c-abi 状态码；返回回复信封字节。
     * 回复字节由 JNI 层拷贝并释放原生缓冲，Kotlin 侧不接触裸指针。
     */
    @JvmStatic
    external fun call(handle: Long, request: ByteArray, statusOut: IntArray): ByteArray

    /** 拉取事件批：`statusOut[0]` 回状态码；返回 drain 回复信封字节。 */
    @JvmStatic
    external fun drain(handle: Long, statusOut: IntArray): ByteArray

    /**
     * 跨线程协作中止（**允许任意线程调用**）：原生侧只查句柄注册表并置位当前 VM 的共享
     * `Arc<AtomicBool>`，立即打断正在执行的 `call`/`SessionTick`，不读写会话对象本体，
     * 即使与 [close] 并发也不会产生 UAF；坏句柄/已关闭句柄安全 no-op。
     */
    @JvmStatic
    external fun abort(handle: Long)

    /** 关闭并释放句柄（坏句柄 / 非所有者线程在原生侧 no-op）。 */
    @JvmStatic
    external fun close(handle: Long)

    /** 最近一次错误诊断（UTF-8）；无错误或坏句柄返回 null。 */
    @JvmStatic
    external fun lastError(handle: Long): String?

    /**
     * 缺省开关来自构建期 `BuildConfig.eratwUseRustKernel`（`-PeratwUseRustKernel=0` 固定 Kotlin）；
     * 系统属性 `rusera.kernel.boot=0` 可运行期强制回退 Kotlin 主链。
     */
    @JvmStatic
    fun isEnabled(): Boolean {
        val override = runCatching { System.getProperty(PROP_ENABLE) }.getOrNull()
        return if (override == null) BuildConfig.eratwUseRustKernel else override != "0"
    }

    /**
     * 引导：被 `rusera.kernel.boot=0` 关闭时返回 null；否则装载 `.so`、校验 ABI、按配置 [open]。
     * 任何装载 / ABI / open 失败都返回 null（调用方回退 Kotlin 主链），不向调用方抛异常。
     *
     * @param wireConfig wire 编码 `KernelConfig`；null/空 = 仅装载 + ABI 自检（会话 open 留待适配片）。
     * @return 非 null 表示桥可用（[KernelBootHandle.handle] 为 0 表示尚未 open）；null = 回退。
     */
    @JvmStatic
    fun bootstrap(wireConfig: ByteArray?): KernelBootHandle? {
        if (!isEnabled()) return null
        return try {
            System.loadLibrary(LIB_NAME)
            val abi = abiVersion()
            if (abi <= 0) {
                Log.w(TAG, "kernel ABI 异常 abi=$abi，回退 Kotlin 主链")
                return null
            }
            if (wireConfig == null || wireConfig.isEmpty()) {
                Log.i(TAG, "eratw_kernel_ffi 装载+ABI 自检通过 abi=$abi；wireConfig 未就绪，暂不 open，VM 仍走 Kotlin 主链")
                KernelBootHandle(0L)
            } else {
                val h = open(wireConfig)
                if (h == 0L) {
                    Log.w(TAG, "KernelBoot.open 失败，回退 Kotlin 主链")
                    null
                } else {
                    Log.i(TAG, "KernelBoot.open 成功 handle=$h（call/drain 驱动适配待后续片）")
                    KernelBootHandle(h)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "eratw_kernel_ffi 引导失败，回退 Kotlin 主链: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }
}

/**
 * 一次 call/drain 的结果。[status] 为 c-abi 状态码（wire `STATUS_OK = 0`）；[envelope] 为
 * 回复信封（call）或事件批信封（drain）字节，由 JNI 层拷贝并释放原生缓冲。
 */
internal class KernelCallResult(val status: Int, val envelope: ByteArray) {
    /** c-abi 成功码为 0；本地句柄无效 / JNI 异常用负数，不会误判为成功。 */
    val ok: Boolean get() = status == STATUS_OK

    private companion object {
        const val STATUS_OK = 0
    }
}

/**
 * 引导结果；[handle] 非 0 时持有 open 会话，[close] 释放（须在 open 所在 VM 线程）。
 *
 * 会话驱动（K11 第四片）：[call] 发 wire 请求字节、[drain] 拉事件批、[lastError] 取诊断；
 * 三者都在 open 所在线程调用（c-abi 单线程所有权）。[close] 幂等，坏句柄 / 非所有者线程在原生侧 no-op。
 */
internal class KernelBootHandle internal constructor(val handle: Long) {
    /** 业务调用：[request] 为 wire 请求字节；返回状态码 + 回复信封。句柄无效 / JNI 异常返回非 0 状态。 */
    fun call(request: ByteArray): KernelCallResult {
        if (handle == 0L) return KernelCallResult(LOCAL_NOT_OPEN, ByteArray(0))
        val statusOut = IntArray(1)
        val bytes = try {
            KernelBoot.call(handle, request, statusOut)
        } catch (t: Throwable) {
            return KernelCallResult(LOCAL_CALL_FAILED, ByteArray(0))
        }
        return KernelCallResult(statusOut[0], bytes)
    }

    /** 拉取事件批（无请求载荷）；返回状态码 + drain 信封。 */
    fun drain(): KernelCallResult {
        if (handle == 0L) return KernelCallResult(LOCAL_NOT_OPEN, ByteArray(0))
        val statusOut = IntArray(1)
        val bytes = try {
            KernelBoot.drain(handle, statusOut)
        } catch (t: Throwable) {
            return KernelCallResult(LOCAL_CALL_FAILED, ByteArray(0))
        }
        return KernelCallResult(statusOut[0], bytes)
    }

    /** 最近一次内核错误诊断（UTF-8）；无错误 / 坏句柄返回 null。 */
    fun lastError(): String? =
        if (handle == 0L) null else runCatching { KernelBoot.lastError(handle) }.getOrNull()

    /**
     * 请求跨线程中止正在执行的内核调用（**可从 UI 等任意非 owner 线程调用**）。
     * 只发中止信号，不关闭句柄；会话收尾与 [close] 仍须回到 owner VM 线程执行。
     */
    fun abort() {
        if (handle != 0L) runCatching { KernelBoot.abort(handle) }
    }

    /** 关闭并释放句柄（须在 open 所在 VM 线程）；重复调用安全。 */
    fun close() {
        if (handle != 0L) runCatching { KernelBoot.close(handle) }
    }

    private companion object {
        const val LOCAL_NOT_OPEN = -1
        const val LOCAL_CALL_FAILED = -2
    }
}
