package com.eratw.port.android

/**
 * 口上包热变更（热启用 / 换版本 / 热摘除）在会话页边界的结果。
 *
 * 三类请求（[ModHotChangeRequests]）共用这一套枚举：设置页只消费结果种类，**原因细节
 * 只进日志**——避免把 `"applied" / "fallback:<原因>"` 这类协议串散落成硬编码字符串
 * （与仓内 `sealed interface ...Outcome` 的同口径）。
 */
sealed interface ModHotOutcome {

    /** 已换视图：热变更已生效，下一回合起可见。 */
    data object Applied : ModHotOutcome

    /** 入队后盘上产物被删（或请求已无意义）：静默作废。 */
    data object Skipped : ModHotOutcome

    /** 没能热生效：旧会话保持原样，回退「下次进入游戏生效」。 */
    data object Fallback : ModHotOutcome
}
