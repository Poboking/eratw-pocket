package com.rusera.port.android.kernel

import com.kotera.port.core.fn.TextBoxHost

/**
 * 内核主链的**入力面**（跨线程入口，改前散在 [com.eratw.port.android.GameHost] 的六个提交点）。
 *
 * 每个方法都是「有 driver 就投递、没有就返回 false」的同一种形状 —— 壳层因此写成
 * `if (kernel.input.postInput(text)) return`，回落 Kotlin 会话的那一半留在壳层（那是 oracle 路径），
 * 「现在是谁在跑」这一份判断只在本类身后的 [KernelSessionHandles]。
 *
 * 线程：**任意线程可调**。全部投递都进 [RustKernelDriver] 的本地队列（synchronized + notifyAll），
 * 由 VM 线程在下一拍取出执行；绝不跨线程碰原生句柄（唯一例外是 [KernelSessionController.requestStop]
 * 走的原生 `abort`，那在 driver 内部）。
 */
internal class KernelSessionInput(private val handles: KernelSessionHandles) {

    /** 文本提交（回车/按钮值）：投进 driver 队列，VM 线程折叠成 `Line(text)`。 */
    fun postInput(text: String): Boolean {
        val driver = handles.driver ?: return false
        driver.postInput(text)
        return true
    }

    /**
     * 在 VM 线程执行的非文本会话动作（文本框镜像、配置合并等）。
     *
     * @return true = 已投递（有 driver）；false = 内核未在跑，调用方自己回落
     */
    fun postSessionAction(action: (RustKernelSession) -> Unit): Boolean {
        val driver = handles.driver ?: return false
        driver.postSessionAction(action)
        return true
    }

    /** 鼠标点色字 `RESULT` 值（wire `INPUT_VALUE_MAPPED_COLOR`）。 */
    fun submitMappedColor(color: Long): Boolean =
        submitValue(KernelSessionWire.INPUT_VALUE_MAPPED_COLOR, color)

    /**
     * CBG 按钮原语值 + 指针现场（wire `INPUT_VALUE_PRIMITIVE`，Rust `submit_cbg_button`）。
     *
     * 任意线程可调：捕获不可变值/坐标/按钮位后投进 driver 队列，仅在 VM 线程编码并调用内核。
     * 左键缺省位 `0x100000L` 走 marker1 22B；右键等非缺省位走 marker2+i64 30B。坐标按客户区
     * 顶左原点原样传，底左 Y=`clientYFromTop-clientHeightPx` 与颜色落槽由 Rust exec 统一计算。
     * fallback 仍由调用方交给 Kotlin `QueueInputSink.submitCbgButtonValue` 五参权威口。
     */
    fun submitCbgButtonValue(
        value: Long,
        clientX: Int = 0,
        clientYFromTop: Int = 0,
        clientHeightPx: Int = 0,
        mouseButtonBits: Long = KernelSessionWire.INPUT_MOUSE_BUTTON_LEFT_BITS,
    ): Boolean = submitValue(
        KernelSessionWire.INPUT_VALUE_PRIMITIVE,
        value,
        KernelSessionWire.InputPointerWire(clientX, clientYFromTop, clientHeightPx, mouseButtonBits),
    )

    /**
     * 设置页热更的已落地键值，合并进会话 GETCONFIG 原始表。
     *
     * 空表不投递（改前同式：`pairs.isEmpty()` 早退）。投递体捕获整张表，VM 线程一拍内逐对 `setConfig`。
     */
    fun pushConfig(pairs: List<Pair<String, String>>): Boolean {
        val driver = handles.driver
        if (driver == null || pairs.isEmpty()) return false
        driver.postSessionAction { session ->
            for ((key, value) in pairs) session.setConfig(key, value)
        }
        return true
    }

    /**
     * 控制台文本框宿主（脚本 `GETTEXTBOX` / `SETTEXTBOX` 的壳层镜像，懒建并缓存）。
     *
     * @return null = 内核未在跑（调用方回落 Kotlin 会话的 `builtinHost.textBox`）
     */
    fun textBoxHost(): TextBoxHost? {
        val driver = handles.driver ?: return null
        return handles.textBox
            ?: RustTextBoxHost(driver::postSessionAction).also { handles.textBox = it }
    }

    private fun submitValue(
        kind: Int,
        value: Long,
        pointer: KernelSessionWire.InputPointerWire? = null,
    ): Boolean {
        val driver = handles.driver ?: return false
        driver.postSessionAction { session -> session.submitInputValue(kind, value, pointer) }
        return true
    }
}
