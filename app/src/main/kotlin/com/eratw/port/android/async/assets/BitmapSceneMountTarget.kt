package com.eratw.port.android.async.assets

import android.graphics.Bitmap
import com.kotera.port.core.async.resource.AssetKey
import com.eratw.port.platform.async.assets.AssetMountTarget
import com.eratw.port.platform.async.assets.IdentityMountPool

/**
 * 场景位图的真实 [AssetMountTarget]（ASYNC-P2）：把 AssetTable 解码出的 `Bitmap`
 * 挂进进程内位图池，供 `AssetTableImageProvider.bitmap(resource)` 经挂载只读口查询，
 * 并在 [unmount] 时移除 + 回收。
 *
 * ## 线程与代际纪律（不另造一套）
 *
 * - **挂载允许离 VM 线程**（`threadSafeMount = true`，2026-12-06 审计 A-2）：本类的状态只有
 *   身份池 [IdentityMountPool]（内部 ConcurrentHashMap + 锁），不碰 `VariableStore` / 控制台 /
 *   事件四桶，因此在 compute 线程解码完成的那一刻直接挂入是安全的。这不是绕过 VM 线程纪律，
 *   而是「位图池不属于 VM 数据面」这一事实的显式声明 —— 否则「解码完成即可见」会被绑死在
 *   「VM 恰好在执行语句」上（输入等待期无人泵邮箱，新图要等玩家按键才上屏）；
 * - **卸载仍走 `VmCommand`**：回收会 `recycle()` 位图，必须与绘制帧串行（既有口径不变）；
 * - **代际闸在端口层**：`PlatformAssetMountPort` 已在转发前比较 `generation` 与当前代，
 *   旧代 mount/unmount 直接 false / 不转发，本类不再写第二套代际比较；
 * - **Bitmap 创建留在 UI 线程**：解码由 `AndroidBitmapAssetDecoder` 在 compute 派发器完成、
 *   产物随 mount 命令带到 VM 线程，本类只持有引用，不创建位图。
 *
 * ## 回收口径（F-L-02 根修）
 *
 * 身份与回收原子性收敛在 [IdentityMountPool]：[unmount] 只在池内当前位图与 [expected] 身份
 * 匹配时移除并回收；旧 unmount 命令晚到（同键已被新位图替换）时**不回收新值**。同键替换时
 * 旧位图由 pool 的 mount 替换路径在同一把锁内回收。回收前再判 `Bitmap.isRecycled` 防重复回收。
 * 调用方若需要更保守的延迟回收可注入自定义 recycler。
 *
 * 池是进程内强引用表：键为 core-async 的 `AssetKey(mount,path,variant)`，
 * 与 `core.vm.core.asset.AssetKey` 同名不同物，本波不合并。
 */
class BitmapSceneMountTarget(
    private val recycler: (Bitmap) -> Unit = { bitmap ->
        runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
    },
) : AssetMountTarget {

    private val pool = IdentityMountPool<Bitmap> { bitmap ->
        // 回收保护：IdentityMountPool 在同一把锁内完成 remove/put 与本回调，这里再判 isRecycled，
        // 防替换 / 卸载两条路径对同一实例重复 recycle。
        if (!bitmap.isRecycled) recycler(bitmap)
    }

    /**
     * 挂载成功后的观察者（ASYNC-P2 收口复核问题 2）：在**挂载发生的线程**成功挂入池后调用，
     * 参数为键与新位图。本池声明 `threadSafeMount = true` ⇒ 这就是解码完成的 compute 线程
     * （2026-12-06 审计 A-2 之后不再等 VM 泵）；其余目标仍在 VM 线程。
     * 由 SceneAssets 晚绑定为 `provider.handleMounted(key)`，经 key→resource 反向表把原资源串
     * 投回 `SpriteBitmapSource` 既有 decodeReadyListener 补重画（该回路内部再 post 主线程）。
     *
     * 用 `@Volatile var` 晚绑定：本 target 由 GameHost 先构造、AssetTableImageProvider 后装配，
     * 而挂载发生在异步解码完成之后，届时回调已就位。观察者异常被吞掉，绝不影响 mount 返回 true。
     */
    @Volatile
    var onMounted: ((AssetKey, Bitmap) -> Unit)? = null

    /** 纯并发容器的位图池：挂载可以离 VM 线程（见类头「线程与代际纪律」首条）。 */
    override val threadSafeMount: Boolean get() = true

    override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean {
        val bitmap = value as? Bitmap ?: return false
        pool.mount(key, bitmap)
        runCatching { onMounted?.invoke(key, bitmap) }
        return true
    }

    override fun unmount(key: AssetKey, generation: Long, expected: Any?) {
        when (expected) {
            null -> pool.unmount(key, null)
            is Bitmap -> pool.unmount(key, expected)
            else -> Unit // 身份类型不符：不动池（防御；生产 expected 恒为 Bitmap 或 null）
        }
    }

    /**
     * 端口注销时的同步全量回收（A-5）：委托 [IdentityMountPool.recycleAll] 在池锁内清空并
     * 逐个 `recycle()`，不经过 VmCommand 邮箱、不依赖代际/VM 排空。由
     * `PlatformAssetMountPort.unregister` 在摘 target 引用后于同一把端口锁内调用，与在飞
     * 离线程 mount 互斥；回收回调的 `isRecycled` 保护防与单键 unmount 重复回收。
     */
    override fun close() {
        pool.recycleAll()
    }

    /** 挂载池只读查询（供 AssetTableImageProvider 的 mountedLookup；未挂载返回 null）。 */
    fun bitmap(key: AssetKey): Bitmap? = pool.get(key)

    /** 当前池内位图数（诊断 / 测试用）。 */
    fun size(): Int = pool.size()
}
