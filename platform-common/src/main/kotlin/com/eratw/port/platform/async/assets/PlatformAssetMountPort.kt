package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import com.kotera.port.core.async.resource.AssetMountPort

/**
 * 宿主资源表挂载目标（platform 侧窄接口）。
 *
 * 真实实现由宿主注册（例如 app 侧的资源表 / 位图池）；[PlatformAssetMountPort] 只转发，
 * 不直接改任何宿主资源表。**仅在 VM 线程**被 AssetTable 经 VmCommand 调用（铁律 1）。
 */
interface AssetMountTarget {

    /**
     * 挂载目标是否**线程安全且不碰 VM 数据面**（= 允许在 compute 线程直接挂载）。
     *
     * 缺省 `false`：只在 VM 线程经 `VmCommand` 挂载。纯宿主容器（位图池这类）可以置 `true`，
     * 让「解码完成即可见」不再依赖 VM 线程是否恰好在执行语句 —— 理由见
     * `AssetMountPort.mountsOffVmThread`。
     */
    val threadSafeMount: Boolean get() = false

    /** 把已解码产物挂到 [key] 的正式指针；返回 true = 挂载成功。仅 VM 线程调用。 */
    fun mount(key: AssetKey, value: Any?, generation: Long): Boolean

    /**
     * 回收 / 卸载正式指针（trimTo 回收 READY 句柄时经 VmCommand 调用）。
     *
     * @param expected 本次挂载的产物身份；目标池当前值与之匹配才移除并回收，不匹配（同键已被
     *   新挂载替换）时**不得回收新值**（F-L-02）；null = 兼容旧调用，按 key 移除当前值。
     */
    fun unmount(key: AssetKey, generation: Long, expected: Any?)

    /**
     * 端口注销（[PlatformAssetMountPort.unregister]）时的**同步** teardown 钩子。
     *
     * 与 [unmount] 的区别：[unmount] 是单键、按身份、经 VmCommand 的异步回收（邮箱代际过滤 +
     * VM 排空）；[close] 是注销瞬间的全量同步释放，**不依赖邮箱代际与 VM 排空**——换会话
     * shutdown 后异步 unmount 命令会被邮箱代际丢弃、或在 target=null 后短路，持有强引用表 /
     * 原生资源的目标不能只靠 GC finalizer 回收（A-5）。
     *
     * 持有挂载强引用表（如位图身份池）的目标必须覆写为锁内全量回收；无资源的目标用默认空实现。
     * 实现须幂等（重复注销 / 与迟到 unmount 并发时不得重复回收同一实例，回收回调自带 isRecycled
     * 保护）。
     */
    fun close() {}
}

/**
 * [AssetMountPort] 的 platform 实现（ASYNC-C2 四端口之一：MountPort）。
 *
 * 只做三件窄事：
 * 1. **代际闸**：命令代际与当前代际不符直接返回 false（交给 AssetTable 走 FAILED / 丢弃），
 *    绝不把旧代际产物挂进新会话；
 * 2. **目标转发**：代际相符时转发给已注册的 [AssetMountTarget]；
 * 3. **未注册显式失败**：没有 target 时返回 false 并写诊断，**不假装挂载成功**。
 *
 * 线程口径：VM 数据面目标的 mount/unmount 经 VmCommand 在 VM 线程调用；声明
 * [AssetMountTarget.threadSafeMount] 的位图目标允许 compute 线程离线程 mount。[target] 用
 * `@Volatile` 发布，mount/unmount/unregister 另由 [lifecycleLock] 串行化，保证注销 close 与
 * 在飞 mount 互斥（A-5）。
 *
 * @param currentGeneration 当前会话代际提供者（生产接 GameHost 的 asyncGeneration）。
 * @param diagnosticSink 诊断出口（未注册 / 代际不符 / target 异常）；null = 静默。
 */
class PlatformAssetMountPort(
    private val currentGeneration: () -> Long,
    private val diagnosticSink: ((String) -> Unit)? = null,
) : AssetMountPort {

    @Volatile
    private var target: AssetMountTarget? = null

    /**
     * 挂载生命周期锁：把 mount / unmount / unregister 对 target 的访问串行化。
     *
     * 必要性（A-5）：位图目标声明 `threadSafeMount=true`，mount 可在 compute 线程离 VM 执行，
     * 而 unregister 在 VM 线程 teardown；若不互斥，可能出现「close 清空池后迟到的 mount 又挂入
     * 新值」的注销后孤儿。锁序固定为 port 锁 → target 内部锁（如 IdentityMountPool.lock）→
     * 回收回调；target 回调不重入本端口，无反向获取，故无死锁环。
     */
    private val lifecycleLock = Any()

    /** 宿主注册真实挂载目标（VM 线程装配期调用）。 */
    fun register(target: AssetMountTarget) {
        synchronized(lifecycleLock) {
            this.target = target
        }
    }

    /**
     * 注销目标（会话关闭 / 换会话时调用）。
     *
     * 注销即**同步**收口目标持有的挂载资源：先摘 target 引用（此后 mount/unmount 一律拒绝），
     * 再在同一把锁内调 [AssetMountTarget.close] 全量回收（A-5）。不能只置 null——之后异步
     * unmount 命令要么被邮箱代际丢弃、要么在 `target=null` 短路，旧位图仅靠 GC finalizer。
     * close 与在飞 mount/unmount 互斥，close 后迟到的 mount 因 target=null 被拒，不留孤儿。
     */
    fun unregister() {
        synchronized(lifecycleLock) {
            val target = target
            this.target = null
            target?.let { runCatching { it.close() } }
        }
    }

    /**
     * 离 VM 线程挂载能力：**跟随当前目标**。目标自己声明 [AssetMountTarget.threadSafeMount]，
     * 本端口只做转发 —— 判断权在「挂载进了什么容器」，不在端口。
     */
    override val mountsOffVmThread: Boolean
        get() = target?.threadSafeMount == true

    override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean = synchronized(lifecycleLock) {
        val current = currentGeneration()
        if (generation != current) {
            diagnose("代际不符，拒绝挂载：${key.keyId} cmdGen=$generation curGen=$current")
            return@synchronized false
        }
        val target = target ?: run {
            diagnose("未注册 AssetMountTarget，拒绝挂载（不假装成功）：${key.keyId}")
            return@synchronized false
        }
        try {
            val mounted = target.mount(key, value, generation)
            if (mounted && generation != currentGeneration()) {
                // TOCTOU 闭合（F-L-01）：入口代际检查通过后 target.mount 可能阻塞（位图池虽纯内存，
                // 但离线程挂载仍与换代并发），mount 返回时代际已变 ⇒ 刚挂入的这份必须立即带身份
                // 自撤（直接调 target，绕过本端口的代际闸——这是对本次 mount 的同步补偿，不是异步清理）。
                runCatching { target.unmount(key, generation, value) }
                diagnose("挂载期间代际变化，已自撤刚挂入的产物：${key.keyId} cmdGen=$generation curGen=${currentGeneration()}")
                false
            } else {
                mounted
            }
        } catch (t: Throwable) {
            diagnose("AssetMountTarget.mount 异常：${key.keyId} ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    override fun unmount(key: AssetKey, generation: Long, expected: Any?): Boolean = synchronized(lifecycleLock) {
        // A-1 口径①（写死）：代际闸只拦**无身份**的旧命令（expected == null，按 key 移除当前值，
        // 旧代命令可能误删新会话挂载）；带 expected 身份的补偿/清理卸载**豁免代际闸**，直接转发
        // target——身份池（IdentityMountPool）在 current !== expected 时 no-op，不可能误删同键新值，
        // 代际闸对它再拦一道只会让 AssetTable 的同步补偿被拒、留下挂载孤儿，且与本类 mount 后
        // TOCTOU 闭合（上方 :91 绕过闸直调 target）口径不一致。
        // 不选口径②（target 内部二次校验代际）：代际是端口/会话层概念，AssetMountTarget 与纯身份
        // 池都不持有当前代际，要求每个 target 各自比对等于把同一道闸复制到所有实现（耦合泄漏），
        // 闸收敛在本端口、身份保护收敛在身份池，两层各司其职。
        if (generation != currentGeneration() && expected == null) return@synchronized false
        val target = target ?: return@synchronized false
        try {
            target.unmount(key, generation, expected)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun diagnose(message: String) {
        runCatching { diagnosticSink?.invoke(message) }
    }
}
