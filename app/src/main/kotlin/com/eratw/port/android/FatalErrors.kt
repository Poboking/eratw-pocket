package com.eratw.port.android

/**
 * 因果链最大下钻深度（防 `initCause` 自环把线程挂死）。
 *
 * 单源：本文件的判据与两个 `findXCauseOfType` 的缺省深度都引这一处。
 */
internal const val MAX_CAUSE_DEPTH = 16

/**
 * 「`Error` 不许被折成失败面」的**唯一判据**（壳层稳定性纪律的收口点）。
 *
 * ## 为什么单独有一份
 *
 * 更新下载、装载管线、VM 线程启动、崩溃处理器四处都是 `catch (Throwable)`：这个宽度是
 * 有意的（网络/IO/解析/反射什么都可能抛，逐段枚举必然漏），但**宽度一旦覆盖到
 * [VirtualMachineError]，失败面就变成了谎话**：
 *
 * - 堆耗尽被折成「网络失败」⇒ 退避重试把同一次分配再撞五遍（每条镜像一遍），进程在
 *   玩家的流量上慢慢死；
 * - 装载期 OOM 被折成「解包失败」上屏 ⇒ 崩溃处理器拿不到场景（`CrashForensics` 的最小
 *   分配取证路径才是给 OOM 准备的），现场永远留不下来；
 * - 「创建不出脚本线程」被折成「启动失败」⇒ 玩家看到的是可重试的假象，实际是资源耗尽。
 *
 * 所以纪律是：**先判是不是资源耗尽，是就原样抛回**（交给默认未捕获处理器 →
 * `CrashForensics` 走最小分配路径留证并快速失败），只剩普通异常才由本层折成失败面。
 *
 * 判据只看「因果链里有没有」——OOM 常被包在 `IOException("补丁产物编码失败：Java heap space")`
 * 这种转译层里（2026-11 真机读数），只看最外层类型一律漏判。
 *
 * ## 为什么在这里（而不是各调用点各写一份）
 *
 * `findLastCauseOfType` 此前是 `GameHost.kt` 的文件私有函数，别处要用只能复制一份 —— 一份
 * 判据复制成两份就是两套阈值（深度 16 / 8、只看最外层 / 看整条链），OOM 分流迟早出现
 * 「主泵认得、下载链认不得」。现在放在包级，同包的 `GameHost` / `UpdateManager` /
 * `LoadPipeline` / `CrashForensics` 直接可见，语义只有一条。
 */
internal object FatalErrors {

    /**
     * 资源耗尽类错误：因果链里出现 [VirtualMachineError]（OOM / 爆栈 / 内部错误）即判 true。
     *
     * 只看这一族、不把 [ThreadDeath] 算进来：后者是 `Thread.stop` 的产物，本仓不用它，
     * 真出现时也应由默认处理器收，和「重试会不会把资源撞得更狠」无关。
     */
    fun isResourceExhaustion(t: Throwable): Boolean = t.findLastCauseOfType<VirtualMachineError>() != null

    /**
     * 在 `catch (Throwable)` 的**第一行**调用：资源耗尽就原样抛回，其余交给本层的失败处理。
     *
     * 用法（唯一形态，别在调用点自己写 `if (t is OutOfMemoryError) throw t`）：
     *
     * ```
     * } catch (t: Throwable) {
     *     FatalErrors.rethrowIfFatal(t)
     *     ...普通失败面...
     * }
     * ```
     */
    fun rethrowIfFatal(t: Throwable) {
        if (isResourceExhaustion(t)) throw t
    }
}

/**
 * 因果链里**最后一个** [T]（最靠近根因的那个）。
 *
 * 「最后」而不是「第一个」：转译层（`IOException("...", oom)`）在前、真根因在后，
 * `oomDetail` 要展示的是根因的那一行消息，不是外层包装的。
 *
 * @param maxDepth 最大下钻深度（缺省 [FatalErrors] 的口径）
 */
internal inline fun <reified T : Throwable> Throwable.findLastCauseOfType(maxDepth: Int = MAX_CAUSE_DEPTH): T? {
    var node: Throwable? = this
    var match: T? = null
    var depth = 0
    while (node != null && depth < maxDepth) {
        if (node is T) match = node
        node = node.cause
        depth++
    }
    return match
}

/**
 * 因果链里**第一个** [T]（最靠近抛出点的那个）。
 *
 * 与 [findLastCauseOfType] 的分工：`CodeEE` 这类「带脚本位置」的异常要的是最外层那个
 * （位置信息由它携带），资源耗尽要的是最里层那个（根因读数）。
 */
internal inline fun <reified T : Throwable> Throwable.findFirstCauseOfType(maxDepth: Int = MAX_CAUSE_DEPTH): T? {
    var node: Throwable? = this
    var depth = 0
    while (node != null && depth < maxDepth) {
        if (node is T) return node
        node = node.cause
        depth++
    }
    return null
}
