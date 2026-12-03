package com.eratw.port.android

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 口上包**热变更**请求队列（设置页 → 运行中会话）的单一入口。
 *
 * 三类变更共用同一条页边界纪律：设置页只入队（UI 线程零 VM 触碰），[GameHost] 在 VM
 * 线程的会话页边界 drain 后统一消费：
 * - [Request.Add]：新装 / 启用 —— 把单模块**尾部追加**进运行中程序
 *   （[com.eratw.port.core.proc.GameSession.appendModModule]），不整链重建；
 * - [Request.Update]：已启用包换版本 —— 产物已由市场更新链写好，按盘面**重建链**换视图
 *   （[com.eratw.port.core.proc.GameSession.rebuildModViews]）；
 * - [Request.Remove]：卸载 —— 产物已在设置页删掉，按盘面重建链换视图。
 *
 * 成功 = 下一回合即生效、不重开会话；失败 / 有活跃尾段帧 / 更新引入声明面时旧会话保持
 * 原样，宿主回退「下次启动生效」。队列 + 页边界与既有 `ModReinstallRequests` /
 * `ModSettingsNotifyChannel` 是同一条安全点纪律。
 */
object ModHotChangeRequests {

    /** 一条热变更请求；[packageId] 只用于结果回显与日志（重建按盘面取剩余模块）。 */
    sealed interface Request {
        val packageId: String

        /** 追加类（新装 / 启用）：需两件已落盘产物。 */
        data class Add(
            override val packageId: String,
            val manifestFile: File,
            val moduleFile: File,
        ) : Request

        /** 换版本类：产物已由调用方写好，重建按盘面取。 */
        data class Update(override val packageId: String) : Request

        /** 卸载类：产物已由调用方删掉，重建按盘面取。 */
        data class Remove(override val packageId: String) : Request
    }

    private val queue = ConcurrentLinkedQueue<Request>()

    /** packageId → 页边界结果；只在本进程内可读，供设置页回显。 */
    private val results = ConcurrentHashMap<String, ModHotOutcome>()

    /**
     * 入队。Add 需两件产物都存在，缺任一即拒收（返回 false），调用方按「下次启动生效」
     * 回退；Update / Remove 的产物状态由调用方负责，恒接收（返回 true）。
     * 同包重复请求只保留最后一次读数，避免旧结果覆盖新结果。
     */
    fun submit(request: Request): Boolean {
        if (request is Request.Add &&
            (!request.manifestFile.isFile || !request.moduleFile.isFile)
        ) {
            return false
        }
        results.remove(request.packageId)
        queue.add(request)
        return true
    }

    /**
     * 页边界判定「本拍不能重建」时的回流口：放回队尾，下一拍再试。
     * 与 [submit] 分开是因为此时盘上产物可能已删，不能再过 Add 的「文件存在」校验。
     */
    fun requeue(request: Request) {
        queue.add(request)
    }

    /** VM 线程页边界调用：取走全部积压（不回流）。 */
    fun drain(): List<Request> {
        if (queue.isEmpty()) return emptyList()
        val out = ArrayList<Request>()
        while (true) out += queue.poll() ?: break
        return out
    }

    fun publishResult(packageId: String, outcome: ModHotOutcome) {
        results[packageId] = outcome
    }

    fun resultOf(packageId: String): ModHotOutcome? = results[packageId]

    fun clear(packageId: String) {
        results.remove(packageId)
    }
}
