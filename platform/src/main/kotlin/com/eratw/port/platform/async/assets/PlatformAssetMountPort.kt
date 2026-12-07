package com.eratw.port.platform.async.assets

import com.eratw.port.core.async.resource.AssetKey
import com.eratw.port.core.async.resource.AssetMountPort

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

    /** 回收 / 卸载正式指针（trimTo 回收 READY 句柄时经 VmCommand 调用）。 */
    fun unmount(key: AssetKey, generation: Long)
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
 * 线程口径：AssetTable 保证 mount/unmount 只在 VM 线程经 VmCommand 调用；[target] 用
 * `@Volatile` 保证宿主注册 / 注销对 VM 线程可见。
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

    /** 宿主注册真实挂载目标（VM 线程装配期调用）。 */
    fun register(target: AssetMountTarget) {
        this.target = target
    }

    /** 注销目标（会话关闭 / 换会话时调用）。 */
    fun unregister() {
        this.target = null
    }

    /**
     * 离 VM 线程挂载能力：**跟随当前目标**。目标自己声明 [AssetMountTarget.threadSafeMount]，
     * 本端口只做转发 —— 判断权在「挂载进了什么容器」，不在端口。
     */
    override val mountsOffVmThread: Boolean
        get() = target?.threadSafeMount == true

    override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean {
        val current = currentGeneration()
        if (generation != current) {
            diagnose("代际不符，拒绝挂载：${key.keyId} cmdGen=$generation curGen=$current")
            return false
        }
        val target = target ?: run {
            diagnose("未注册 AssetMountTarget，拒绝挂载（不假装成功）：${key.keyId}")
            return false
        }
        return try {
            target.mount(key, value, generation)
        } catch (t: Throwable) {
            diagnose("AssetMountTarget.mount 异常：${key.keyId} ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    override fun unmount(key: AssetKey, generation: Long): Boolean {
        if (generation != currentGeneration()) return false
        val target = target ?: return false
        return try {
            target.unmount(key, generation)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun diagnose(message: String) {
        runCatching { diagnosticSink?.invoke(message) }
    }
}
