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
 *   （[com.kotera.port.core.proc.GameSession.appendModModule]），不整链重建；
 * - [Request.Update]：已启用包换版本 —— 产物已由市场更新链写好，按盘面**重建链**换视图
 *   （[com.kotera.port.core.proc.GameSession.rebuildModViews]）；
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
        data class Update(
            override val packageId: String,
            /**
             * 盘面指纹（MODHOT-1 盘面热更新带入；市场 / 设置页动作触发时为 null）。
             *
             * 非 null 时与 [appliedFingerprint] 逐字比对：相同即「这份盘面已经跑在会话里」，
             * 提交与 drain 两道都直接丢弃 —— 盘面观察者与写盘方（更新链）各自入队同一份盘面时
             * 只重建一次。
             */
            val fingerprint: String? = null,
        ) : Request

        /** 卸载类：产物已由调用方删掉，重建按盘面取。 */
        data class Remove(override val packageId: String) : Request
    }

    private val queue = ConcurrentLinkedQueue<Request>()

    /** packageId → 页边界结果；只在本进程内可读，供设置页回显。 */
    private val results = ConcurrentHashMap<String, ModHotOutcome>()

    /**
     * packageId → 最近一次**成功生效**的盘面指纹（MODHOT-1）。
     *
     * 语义是「这份盘面已经在跑」，不是「这份盘面合法」。只在页边界判 Applied 时由宿主写入
     * （见 [GameHost.publishHotChange]），本类不自己去量盘 —— 量盘口径唯一来源是
     * `ModDiskFingerprint`，注入进来就多一条会漂的定义。
     */
    private val appliedFingerprints = ConcurrentHashMap<String, String>()

    /**
     * 入队。Add 需两件产物都存在，缺任一即拒收（返回 false），调用方按「下次启动生效」
     * 回退；Update / Remove 的产物状态由调用方负责，恒接收（返回 true）。
     * 同包重复请求只保留最后一次读数，避免旧结果覆盖新结果。
     */
    fun submit(request: Request): Boolean {
        // Add 需两件产物在盘；Update 带指纹时与已生效读数比对（同一份盘面只重建一次）。
        val acceptable = when (request) {
            is Request.Add -> request.manifestFile.isFile && request.moduleFile.isFile
            else -> !isStale(request)
        }
        if (!acceptable) return false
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

    /** VM 线程页边界调用：取走全部积压（不回流）；已被后续生效读数追平的盘面变更就地丢弃。 */
    fun drain(): List<Request> {
        if (queue.isEmpty()) return emptyList()
        val out = ArrayList<Request>()
        var request = queue.poll()
        while (request != null) {
            // 入队后到本拍之间，同一份盘面可能已经由另一条路生效（requeue / 双入口）：
            // 此处再对一次读数，保证「一份盘面只重建一次」在消费端也成立。
            if (!isStale(request)) out += request
            request = queue.poll()
        }
        return out
    }

    /**
     * 该请求所指盘面是否**已经跑在会话里**（只有带指纹的 `Update` 才可能陈旧）。
     *
     * 提交端与 drain 端共用这一份判据：两处各写一遍就会漂成两套去重口径。
     */
    private fun isStale(request: Request): Boolean =
        request is Request.Update &&
            request.fingerprint != null &&
            appliedFingerprints[request.packageId] == request.fingerprint

    fun publishResult(packageId: String, outcome: ModHotOutcome) {
        results[packageId] = outcome
    }

    fun resultOf(packageId: String): ModHotOutcome? = results[packageId]

    /**
     * 页边界判 Applied 时记账：这份盘面已跑在会话里。
     *
     * 只该由宿主在**真正换过视图之后**调用（见 `GameHost.publishHotChange` / `drainHotAdds`）；
     * 提前记账会让后续同一份盘面的请求被误吞。
     */
    fun markApplied(packageId: String, fingerprint: String) {
        appliedFingerprints[packageId] = fingerprint
    }

    /** 最近一次已生效的盘面指纹（诊断 / 测试面）；从未生效过 = null。 */
    fun appliedFingerprint(packageId: String): String? = appliedFingerprints[packageId]

    /**
     * 忘掉读数（卸载生效时调用）：同名包重新装回后必须还能热生效 —— 否则若新产物把
     * `长度/最后修改` 保成与上次一致（`cp -a` / `adb push -p` 一类），观察者会把它当成
     * 「已经在跑」而永久拒收。
     */
    fun forgetApplied(packageId: String) {
        appliedFingerprints.remove(packageId)
    }

    fun clear(packageId: String) {
        results.remove(packageId)
    }
}
