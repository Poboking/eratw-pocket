package com.eratw.port.android.market

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 资源包安装的进程级取消令牌（app 壳层单例，先例见 [MarketPublishSession]）。
 *
 * 为什么不是 Activity 实例字段：855 MiB 的素材包下载要在后台线程跑几十秒，期间转屏 / 切语言
 * 会重建 Activity。若取消标志挂在旧实例上，新界面点取消只置位新实例的标志，旧下载线程读的还是
 * 旧实例 —— 取消静默失效。令牌放在进程级单例，UI 与后台线程恒共享同一份状态。
 *
 * 单飞由 `MarketUiState.installingKey` 保证（同一时刻只有一条安装在跑），所以一个令牌够用。
 * 启动安装前清零，四条收口路径（Ok / Rejected / Failed / Cancelled）及异常一律复位。
 */
object MarketResourceInstallSession {

    /** 当前这一轮资源包安装是否被玩家喊停。 */
    val cancel = AtomicBoolean(false)

    /**
     * 进程级单飞闸：已有一条资源包安装（下载或导入）在跑时，第二次点击直接丢弃。
     *
     * 为什么不能只靠 `MarketUiState.installingKey`：那一份是**界面态**，且落在 UI 线程的
     * 消息队列里——同一帧里的两次点击可能都读到「空闲」，于是两条安装线程同时往同一个
     * 游戏根写文件。工坊行按钮的禁用保的是体验，这里保的是并发正确性。
     */
    val busy = AtomicBoolean(false)

    /** 资源包导入台账文件名（挂 `<filesDir>/market/` 下，与会话取消/单飞同属资源包域）。 */
    const val LEDGER_FILE = "resource-imports.jsonl"
}
