package com.eratw.port.android.hybrid

import com.kotera.port.core.mod.ModRenderSink

/**
 * 会话级渲染声明的撤销柄（HYBRID-OPEN-W4A 装配层接线）。
 *
 * 装配期静态屏声明（RT2SCREENS 侧车）直接经构造参数 [sink] 登记进宿主，登记完必须记下「本会话
 * 声明过哪些包」，会话收口时逐包 [ModRenderSink.revokeAll] 一次——否则同包重装的新会话会看到
 * 上一局残留的声明（屏认领面漂移，重装语义不再是整包覆盖）。
 *
 * 契约：
 * - 逐包撤销，单包异常只吞掉：调用点在 lifecycle 之后的收口清理段，收口路径不许抛；
 * - 幂等：重复调用等价于一次，无声明时 revokeAll 返回 0、不改任何状态；
 * - 无时序语义：撤销只在会话收口发生，与页边界 / 渲染预算 / 屏认领无关。
 *
 * 纯 JVM、无静态可变全局：撤销集由构造参数给定，本类只持有不可变引用。
 */
class RenderSinkBinding(private val sink: ModRenderSink, private val packageIds: Set<String>) {

    /**
     * 逐包撤销本会话登记的全部屏声明。
     *
     * 单包失败收敛成静默跳过（不抛、不中断其余包）；重复调用无副作用。
     */
    fun revokeAll() {
        for (packageId in packageIds) {
            runCatching { sink.revokeAll(packageId) }
        }
    }
}
