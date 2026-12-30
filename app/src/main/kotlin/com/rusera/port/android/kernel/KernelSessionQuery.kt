package com.rusera.port.android.kernel

import com.kotera.port.core.host.ConsoleOption
import com.kotera.port.core.host.InputRequest

/**
 * 内核主链的**只读查询面**（UI 线程 / 渲染回调读，改前散在 [com.eratw.port.android.GameHost] 的十处）。
 *
 * 返回类型全是可空的同一套约定：**null 只表示「内核没在跑」**（driver / console 槽为空），
 * 由壳层用 `?: <Kotlin 会话读数>` 回落；非 null 时一律是内核侧的确定读数 —— 包括「false」
 * （例如 driver 在跑但还没有帧 = 不是任意键等待，此时**不许**回落 Kotlin，改前同式）。
 * 这条约定是本类唯一容易写错的语义，逐个方法都在 KDoc 里标明 null 的判据。
 *
 * 线程：只读 `@Volatile` 槽与 driver 的 `@Volatile` 快照字段（`lastFrame` / `lastWaitGen`），
 * 与改前 GameHost 直接读同一批字段同源；不取锁、不跨线程调原生句柄。
 */
internal class KernelSessionQuery(private val handles: KernelSessionHandles) {

    /**
     * 当前等待的输入请求（数值/字符串/任意键 → [InputRequest]）。
     *
     * null = 内核没在跑，或刚到帧还没发布；两种都让壳层回落 Kotlin 会话读数（改前
     * `rustDriver?.let { it.lastFrame?.let(...) } ?: session?...` 同式）。
     */
    fun pendingRequest(): InputRequest? =
        handles.driver?.lastFrame?.let(RustDisplayMapper::inputRequestOf)

    /** 当前可点选项（内核控制台已发布帧的选项集）。null = 内核控制台不在位。 */
    fun options(): List<ConsoleOption>? = handles.console?.publishedOptions()

    /**
     * 按钮世代闸（判据归控制台所有，本类只转发）。null = 内核控制台不在位，
     * 非 null 的 false 是「按下不放行」，壳层不得回落。
     */
    fun isCurrentGeneration(value: String): Boolean? = handles.console?.isCurrentGeneration(value)

    /** 控制台发布代数（覆盖层脏检测）。null = 内核控制台不在位。 */
    fun revision(): Long? = handles.console?.revision

    /** 屏行尾窗（`limit` 语义见壳层 `consoleTailOf`）。null = 内核控制台不在位。 */
    fun tailText(limit: Int): List<String>? = handles.console?.tailText(limit)

    /**
     * 是否在等任意键。null = 内核没在跑（回落 Kotlin）；driver 在跑但还没帧时返回 **false**，
     * 与改前 `rustDriver?.let { it.lastFrame?.inputKind == ANY_KEY } ?: ...` 逐位等价。
     */
    fun awaitingAnyKey(): Boolean? {
        val driver = handles.driver ?: return null
        return driver.lastFrame?.inputKind == KernelSessionWire.INPUT_KIND_ANY_KEY
    }

    /**
     * 当前任意键等待是否禁止跳过（`FORCEWAIT` 的 `stopMesSkip`）；取值等待/无等待 = false。
     * null = 内核没在跑（回落 Kotlin）。
     */
    fun awaitingAnyKeyStopsSkip(): Boolean? {
        val driver = handles.driver ?: return null
        val frame = driver.lastFrame
        return frame != null && frame.state == KernelSessionWire.STATE_WAIT_INPUT &&
            frame.inputFlags and KernelSessionWire.INPUT_FLAG_STOP_MES_SKIP != 0
    }

    /**
     * 悬停闸：本轮是否正在等按钮/按键输入（原版 `canSelect` 同形：`IsWaitInputState && NeedValue`）。
     * null = 内核没在跑（回落 Kotlin）；driver 在跑但还没帧 = false。
     */
    fun awaitingInput(): Boolean? {
        val driver = handles.driver ?: return null
        val frame = driver.lastFrame
        return frame != null && frame.state == KernelSessionWire.STATE_WAIT_INPUT &&
            frame.inputKind != KernelSessionWire.INPUT_KIND_NONE
    }

    /** 等待点序号（单调；跳过开关按它给「同一等待只补一次 skip」去重）。null = 内核没在跑。 */
    fun inputWaitGeneration(): Long? = handles.driver?.lastWaitGen
}
