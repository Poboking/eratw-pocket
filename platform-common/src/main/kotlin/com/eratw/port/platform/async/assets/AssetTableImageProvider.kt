package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetDecoder
import com.kotera.port.core.async.resource.AssetKey
import com.kotera.port.core.async.resource.AssetState
import com.kotera.port.core.async.resource.AssetTable
import com.kotera.port.core.async.resource.LoadPriority
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * [SceneImageProvider] 的生产实现：把按资源名取图统一接到 core-async [AssetTable]。
 *
 * ## 取图路径
 *
 * 1. [bitmap] 先经 [keyMapper] 把裸资源名解析成 core-async 键；解析不到直接返回 null，
 *    **不触发 load**（收口复核问题 1）；
 * 2. 键有效时先查 `AssetTable.get(key).peek()`：仅 READY 句柄给出解码产物，
 *    生产 `B = Bitmap` 时直接作为位图返回；
 * 3. 表内没有 READY 产物时，再问可选的 [mountedLookup]（app 侧真实挂载池
 *    `BitmapSceneMountTarget` 的只读口），覆盖「句柄已被 trim 但挂载命令尚未排空」的窗口；
 * 4. 仍没有则返回 null 并调 [request] 触发 `AssetTable.load`（单飞 / 依赖 / 代际 /
 *    失败重试全部由 AssetTable 负责，本类不另造缓存或工人）。
 *
 * [request] 每次调用都 `table.load(...).release()`：load 本身已 acquire 一次引用，
 * 本类不长期持有句柄（位图生命周期归挂载池与绘制帧），故立即 release，使句柄在
 * 无引用时可被 `trimTo` 回收。并发同键的单飞由 AssetTable 表内锁与 terminal 保证，
 * [requestCount] 只统计本口调用次数（可能大于实际解码次数），不代表解码次数。
 *
 * ## 键空间与裸名解析（收口复核问题 1）
 *
 * 一律使用 `core.async.resource.AssetKey(mount, path, variant)`，**不**与 trunk 另长出的
 * `core.vm.core.asset.AssetKey`（`@JvmInline value class AssetKey(val path)` + AssetClaim/
 * AssetIndex 身份底座）合并；本波不做两套键的归一（下一波再谈）。裸名 → 键的策略收敛在
 * [ResourceKeyMapper]：生产用 [GameRootResourceKeyMapper]（同源 `GameImageFiles.locate`
 * + GAME mount），台架 / 纯 JVM 测试可注入显式映射。
 *
 * ## 挂载就绪通知（收口复核问题 2）
 *
 * 解码完成 = 挂载成功。app 侧 `BitmapSceneMountTarget.mount`（位图池声明
 * `threadSafeMount`，故在 compute 线程解码完成时直接挂入；详见 `AssetMountPort.mountsOffVmThread`）
 * 成功后调 [handleMounted]；本类经 key→resource 反向表 [keyToResources] 反查原始资源串，
 * 逐个投给 [setReadyListener] 注入的回调（生产由 SceneAssets 接到
 * `SpriteBitmapSource.notifyProviderDecodeReady`，复用既有 mainHandler.post +
 * decodeReadyListener 补一次行级重画，不另造重画机制）。旧代挂载被
 * `PlatformAssetMountPort` 代际闸拒绝时 target.mount 不被调用，自然不回调。
 *
 * 线程口径：[bitmap] / [request] 可在 UI / VM 线程调用；`table.load` 内部并发安全，
 * 解码在 compute 派发器；挂载线程由目标能力决定（位图池 = compute 线程，VM 数据面 = VM 线程）；
 * [handleMounted] 在挂载线程被调，listener 实现须自行切主线程（生产复用 SpriteBitmapSource）。
 *
 * @param B 解码产物类型；生产为 `android.graphics.Bitmap`，纯 JVM 测试可用 String 等假产物。
 * @param table 已装配的资源句柄表（冻结契约，本类只调用不修改）。
 * @param decoder 解码端口（生产 `AndroidBitmapAssetDecoder`，产物 Bitmap）。
 * @param generation 当前会话代际提供者（生产接 GameHost.asyncGeneration::get，禁第二计数器）。
 * @param keyMapper 裸名 → 键策略（生产 GameRootResourceKeyMapper；null 时不装载）。
 * @param mountedLookup 可选的正式挂载池只读查询（app 侧 BitmapSceneMountTarget.bitmap）。
 * @param isDead 可选的产物失效判定（生产传 `Bitmap.isRecycled`）：表内 READY 产物或挂载池值
 *   若已被回收（旧 unmount 竞态 / 外部 recycle），[bitmap] 一律返回 null 并触发重取，
 *   绝不把死位图交给绘制（F-L-02 读取侧防御）。null = 不做失效判定（纯 JVM 假产物测试）。
 */
class AssetTableImageProvider<B : Any>(
    private val table: AssetTable,
    private val decoder: AssetDecoder<B>,
    private val generation: () -> Long,
    private val keyMapper: ResourceKeyMapper? = null,
    private val mountedLookup: ((AssetKey) -> B?)? = null,
    private val isDead: ((B) -> Boolean)? = null,
) : SceneImageProvider<B> {

    private val requestCount = AtomicLong(0L)

    /** key → 经本口 request/bitmap 触发过装载的原始 resource 串集合（同名多别名都通知）。 */
    private val keyToResources = ConcurrentHashMap<AssetKey, MutableSet<String>>()

    /**
     * 失败键的退避截止时刻（epoch ms）—— 治「每帧重解风暴」（2026-12-06 审计 A-4）。
     *
     * [AssetTable.load] 对 FAILED 句柄的语义是「释放槽位、允许重请」，这对**按需调用**成立；
     * 但 [bitmap] 是**每帧每图**被绘制期调用的，于是「允许重请」被兑现成「每帧重请」：
     * 缺图 / 解码失败的文件会以帧率（60 Hz）反复整图解码。这条退避只作用于 [bitmap]
     * 那条轮询路：同键在 [FAILED_RETRY_BACKOFF_MS] 窗口内直接返回，不碰 AssetTable。
     *
     * [request] 是显式请求（场景重建、热装后重画、玩家重试），不受退避约束 ——
     * 把显式请求也拖慢 2 s 会改掉「失败可重试」既有契约（`SceneImagePipelineTest` 钉着它）。
     *
     * 成功路径（[bitmap] 拿到 READY 产物 / [handleMounted] 回调）会清掉本键记录，
     * 所以「文件后到（热装 MOD）/ 瞬时 IO 失败」仍能在下一轮自愈，不自愈中断。
     */
    private val failedRetryNotBefore = ConcurrentHashMap<AssetKey, Long>()

    @Volatile
    private var readyListener: ((String) -> Unit)? = null

    /** 本口 [request] 被调用的累计次数（诊断 / 旁路守卫测试用；不等于实际解码次数）。 */
    fun requestCount(): Long = requestCount.get()

    /** 注入挂载就绪回调（生产由 SceneAssets 转发到 SpriteBitmapSource 的既有重画口）。 */
    fun setReadyListener(listener: ((String) -> Unit)?) {
        readyListener = listener
    }

    /** 某键当前登记的原始资源串快照（诊断 / 测试用）。 */
    fun resourcesFor(key: AssetKey): Set<String> = keyToResources[key]?.toSet() ?: emptySet()

    /**
     * 挂载成功回调：由 app 侧挂载目标在成功挂入位图池后调用，线程 = 挂载发生的那条
     * （位图池声明 `mountsOffVmThread` ⇒ compute 线程；其余目标 = VM 线程）。
     * 反查该 key 对应的全部原始 resource 串并逐个通知；单个 listener 异常不影响其余别名。
     * 本方法只碰并发容器与 `@Volatile` 回调，故两处线程都安全；重画由 listener 内部 post 主线程。
     */
    fun handleMounted(key: AssetKey) {
        failedRetryNotBefore.remove(key)
        val listener = readyListener
        val resources = keyToResources[key]
        if (listener != null && resources != null) {
            resources.forEach { resource -> runCatching { listener(resource) } }
        }
    }

    override fun bitmap(resource: String): B? {
        val key = keyMapper?.keyFor(resource)
        val ready = key?.let {
            val tableValue = table.get(it)?.peek() as? B
            when {
                // 表内 READY 产物存活：直接用；已死（如被旧 unmount 回收）则落到挂载池再判一次。
                tableValue != null && isDead?.invoke(tableValue) != true -> tableValue
                else -> mountedLookup?.invoke(it)?.takeIf { candidate -> isDead?.invoke(candidate) != true }
            }
        }
        return when {
            ready != null -> {
                // ready 只可能来自非空 key（上面 key?.let 的产物），此处必定有键。
                key?.let { failedRetryNotBefore.remove(it) }
                ready
            }
            key != null -> {
                load(key, resource, respectFailureBackoff = true)
                null
            }
            else -> null
        }
    }

    override fun request(resource: String) {
        val key = keyMapper?.keyFor(resource)
        // 显式请求是「按需调用」语义：调用方（场景重建 / 热装 MOD 后重画 / 玩家重试）
        // 明确要求再试一次，不受失败退避约束 —— 退避只治绘制期的每帧轮询。
        if (key != null) load(key, resource, respectFailureBackoff = false)
    }

    private fun load(key: AssetKey, resource: String, respectFailureBackoff: Boolean) {
        if (respectFailureBackoff) {
            // 失败退避（A-4）：绘制期每帧都会走到这里，FAILED 键在窗口内不再发起装载。
            val now = System.currentTimeMillis()
            val existing = table.get(key)
            if (existing != null && existing.state == AssetState.FAILED) {
                val until = failedRetryNotBefore[key]
                if (until == null) {
                    // 首次观察到失败：登记窗口并直接返回（失败重请改由退避到期触发）。
                    failedRetryNotBefore[key] = now + FAILED_RETRY_BACKOFF_MS
                    return
                }
                if (now < until) return
                failedRetryNotBefore[key] = now + FAILED_RETRY_BACKOFF_MS
            }
        } else {
            failedRetryNotBefore.remove(key)
        }
        keyToResources.computeIfAbsent(key) { ConcurrentHashMap.newKeySet() }.add(resource)
        requestCount.incrementAndGet()
        // load 返回的句柄已 acquire 一次；本口不长期持有，立即 release（单飞 / 重试语义在表内）。
        val handle = table.load(
            key = key,
            priority = LoadPriority.NEAR,
            generation = generation(),
            decoder = decoder,
            // 显式请求（respectFailureBackoff=false）必须绕过表内失败冷却：否则 [request] 在冷却窗口内
            // 拿回的还是那个 FAILED 句柄，「失败可重试」契约被冷却吞掉（SceneImagePipelineTest 钉着）。
            forceRetry = !respectFailureBackoff,
        )
        handle.release()
    }

    private companion object {
        /** 失败键的重请退避窗口（2 s）：比一帧长得多，比「永远不重试」短，兼顾自愈。 */
        const val FAILED_RETRY_BACKOFF_MS = 2_000L
    }
}
