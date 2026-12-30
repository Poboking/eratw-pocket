package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import java.util.concurrent.ConcurrentHashMap

/**
 * 同键挂载值的**身份池**（F-L-02 根修，纯 JVM 不碰 android.*）。
 *
 * 把「mount 替换 / unmount 身份校验 / 回收原子性」收敛在一处，[BitmapSceneMountTarget] 薄封装
 * 委托本类；纯 JVM 测试可用 String 假值钉死竞态语义，不必起 Android Bitmap 桩。
 *
 * ## 身份与回收规则
 *
 * - [mount]：同键旧值身份不同时，在**同一把锁内**替换并回收旧值（替换语义，不是泄漏）；
 * - [unmount]：
 *   - 池内当前值 === [expected]：移除并在锁内回收；
 *   - [expected] 非 null 且当前值 !== [expected]：旧 unmount 命令晚到（同键已被新挂载替换），
 *     **不回收、不删除当前值**——旧值在 mount 替换时已由 mount 路径回收；
 *   - [expected] 为 null：兼容无身份调用，按 key 移除并回收当前值；
 *   - 池内无记录：幂等空操作（重复 unmount / 已被替换移除）。
 *
 * 回收回调 [recycler] 在锁内被调用（与 put/remove 同临界区），实现方不得在回调里重入本池，
 * 也不得做耗时操作；[BitmapSceneMountTarget] 传入的 recycler 再做 `isRecycled` 保护。
 */
class IdentityMountPool<V : Any>(
    private val recycler: (V) -> Unit,
) {
    private val pool = ConcurrentHashMap<AssetKey, V>()
    private val lock = Any()

    /** 挂入 [value]；同键旧值身份不同则在锁内回收旧值。恒返回 true（容器无失败态）。 */
    fun mount(key: AssetKey, value: V): Boolean {
        synchronized(lock) {
            val previous = pool.put(key, value)
            if (previous != null && previous !== value) {
                runCatching { recycler(previous) }
            }
        }
        return true
    }

    /**
     * 按身份卸载。
     *
     * @return true = 本次确实移除并回收了一条记录；false = 身份不匹配 / 无记录 / null 兜底外的空操作。
     */
    fun unmount(key: AssetKey, expected: V?): Boolean {
        synchronized(lock) {
            val current = pool[key] ?: return false
            if (expected != null && current !== expected) {
                // 旧命令晚到：当前值是同键新挂载，绝不能回收（F-L-02）。
                return false
            }
            pool.remove(key)
            runCatching { recycler(current) }
            return true
        }
    }

    /**
     * 同步回收池内**全部**挂载值（teardown/注销用，A-5）：锁内清空并逐个走 [recycler]。
     *
     * 与 [unmount] 的区别：[unmount] 是单键、按身份、可经 VmCommand 异步执行；本方法是
     * 注销瞬间的全量收口，不依赖邮箱代际与 VM 排空——换会话 shutdown 后异步 unmount 会被
     * 代际丢弃或因 target=null 短路，旧位图不能只靠 GC finalizer 回收 native 内存。
     *
     * 幂等：空池 no-op；[recycler] 在锁内被调用（与 put/remove 同临界区，见类头线程约定），
     * 生产 recycler 自带 `isRecycled` 保护，与替换/单键卸载路径重复回收同一实例也安全。
     */
    fun recycleAll() {
        synchronized(lock) {
            if (pool.isEmpty()) return
            val values = ArrayList(pool.values)
            pool.clear()
            values.forEach { value -> runCatching { recycler(value) } }
        }
    }

    /** 只读查询当前挂载值（未挂载返回 null）。 */
    fun get(key: AssetKey): V? = pool[key]

    /** 当前池内条目数（诊断 / 测试用）。 */
    fun size(): Int = pool.size
}
