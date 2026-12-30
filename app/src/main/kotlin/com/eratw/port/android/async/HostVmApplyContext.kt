package com.eratw.port.android.async

import com.kotera.port.core.host.ConsoleSink
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.vars.VariableStore

/**
 * GameHost 帧泵排空邮箱时用的 VM 线程上下文（ASYNC-C 第一期）。
 *
 * ## 线程归属
 *
 * 只在 **VM 线程**构造与使用：[console]（`LineBufferConsoleSink`）与 [store]（[VariableStore]）
 * 都是 VM 线程独占面，工作线程绝不允许直接碰（架构铁律 1）。`EngineAsyncRuntime.pumpFrame`
 * 内部的 `VmMailbox.drain` 也只允许 VM 线程调用，本类把当前会话的这两个面与代际打包传入。
 *
 * @property console 当前 GameSession 的控制台（命令体在语句边界打印/改选项）
 * @property store 当前 GameSession 的变量仓
 * @property generation 当前会话代际；与邮箱命令入队时的 generation 不符即被邮箱丢弃
 */
internal class HostVmApplyContext(
    override val console: ConsoleSink,
    override val store: VariableStore,
    override val generation: Long,
) : VmApplyContext
