package com.eratw.port.android.async.assets

import android.content.Context
import android.graphics.Bitmap
import com.eratw.port.android.async.SceneAssetReleaser
import com.eratw.port.android.async.SceneAssetReleasers
import com.eratw.port.core.async.EngineScope
import com.eratw.port.core.async.resource.AssetDecoder
import com.eratw.port.core.async.resource.AssetHandle
import com.eratw.port.core.async.resource.AssetKey
import com.eratw.port.core.async.resource.AssetSource
import com.eratw.port.core.async.resource.AssetStaging
import com.eratw.port.core.async.resource.AssetTable
import com.eratw.port.core.async.resource.LoadPriority
import com.eratw.port.core.host.async.CancellationToken
import com.eratw.port.core.host.async.VmCommandSink
import com.eratw.port.platform.async.assets.AndroidAssetSource
import com.eratw.port.platform.async.assets.AndroidBitmapAssetDecoder
import com.eratw.port.platform.async.assets.AssetMountTarget
import com.eratw.port.platform.async.assets.AssetTableImageProvider
import com.eratw.port.platform.async.assets.GameRootResourceKeyMapper
import com.eratw.port.platform.async.assets.HandlerMainThreadHop
import com.eratw.port.platform.async.assets.InMemoryAssetStaging
import com.eratw.port.platform.async.assets.PlatformAssetMountPort
import com.eratw.port.platform.async.assets.ResourceNameResolver
import com.eratw.port.platform.async.assets.SceneImageProvider
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 场景资源装配（ASYNC-C2 app 侧唯一装配包 `app/.../async/assets/`）。
 *
 * ## 职责
 * 把 platform 四端口（[AndroidAssetSource] / [AndroidBitmapAssetDecoder] / [AssetFileStaging] /
 * [PlatformAssetMountPort]）与 core-async 的 [AssetTable] 组合成一个进程内单例，
 * 并实现 A2 路冻结的收口契约 [SceneAssetReleaser]：
 * - [install] 装配并把自己注册进 [SceneAssetReleasers]；
 * - [onGenerationChanged] 在切场景 / 换会话代际变化时：取消本对象跟踪的在途装载
 *   （[AssetTable.cancel]）+ [AssetTable.trimTo] 归零无引用句柄（READY 经 VmCommand unmount）；
 * - [shutdown] 注销收口、卸载 target、清空引用（**不关闭 [EngineScope]**——scope 生命周期归 GameHost）。
 *
 * ## 代际取消的两层兜底
 * 1. GameHost 的 bump 序列先 `EngineScope.beginSession(newGen)`，旧代 loader 协程被 scope 取消，
 *    AssetTable.runLoad 走 CancellationException 收口（丢暂存、不挂载）；
 * 2. 本对象在 [onGenerationChanged] 里对经 [load]/[prefetch] 跟踪过的 key 显式调
 *    [AssetTable.cancel]（对 READY / 不存在的 key 安全返回 false），再 [AssetTable.trimTo] 清无引用句柄。
 *
 * 若宿主直接持有 [table] 调 `table.load(...)` 而不经本对象的 [load] 包装，跟踪集合不含该 key，
 * 但第 1 层 scope 代际取消仍生效；trimTo 仍回收全部零引用句柄。
 *
 * 线程口径：install/shutdown 在 VM 线程装配期调用；[onGenerationChanged] 由 GameHost 在
 * 代际 bump 后于 VM 线程回调；[load]/[prefetch] 可在 compute 线程调用（委托 AssetTable，内部并发安全）。
 */
object SceneAssets : SceneAssetReleaser {

    @Volatile
    private var table: AssetTable? = null

    @Volatile
    private var mountPort: PlatformAssetMountPort? = null

    @Volatile
    private var source: AssetSource? = null

    @Volatile
    private var staging: AssetStaging? = null

    @Volatile
    private var bitmapDecoder: AssetDecoder<Bitmap>? = null

    /** P2 生产取图 provider（AssetTable 收口）；仅 Android 便捷 install 装配，低层 install 为 null。 */
    @Volatile
    private var imageProvider: AssetTableImageProvider<Bitmap>? = null

    /** 挂载就绪回调出口（GameHost 接到 SpriteBitmapSource.notifyProviderDecodeReady）。 */
    @Volatile
    private var imageReadySink: ((String) -> Unit)? = null

    @Volatile
    private var currentGeneration: Long = 0L

    /** 宿主按当前装载更新的取消令牌提供者（供默认 Bitmap 解码器检查点使用）。 */
    @Volatile
    private var tokenProvider: (() -> CancellationToken?)? = null

    /** 经本对象 load/prefetch 跟踪的 key；代际切换时批量 cancel。 */
    private val trackedKeys: MutableSet<AssetKey> = ConcurrentHashMap.newKeySet()

    /** 是否已装配（GameHost 据此决定是否注册收口）。 */
    val isInstalled: Boolean get() = table != null

    /** 已装配的 AssetTable；未装配抛异常（装配前不应被调用）。 */
    fun table(): AssetTable = requireTable()

    /** 默认 Bitmap 解码器（UI 线程 hop + 可选令牌检查点）；未装配为 null。 */
    fun defaultBitmapDecoder(): AssetDecoder<Bitmap>? = bitmapDecoder

    /**
     * 渲染侧取图缝（ASYNC-P2）：生产 provider 由本对象在 Android 便捷 [install] 中装配，
     * 内部走 AssetTable；未 install / 仅低层 install 时返回 null，SpriteBitmapSource 退回 legacy 直解。
     */
    fun imageProvider(): SceneImageProvider<Bitmap>? = imageProvider

    /**
     * 宿主注入「图片挂载就绪」回调（GameHost 在 installGraphics 拿到 SpriteBitmapSource 后接
     * `notifyProviderDecodeReady`）。provider 挂载成功后经此把原 resource 串投回既有重画口；
     * 未注入时就绪事件不触发重画（位图仍在挂载池，下一帧自然重绘可见）。
     */
    fun setImageReadySink(sink: ((String) -> Unit)?) {
        imageReadySink = sink
    }

    /** 宿主更新当前装载令牌提供者（换会话 / 换 token 时调用）。 */
    fun setTokenProvider(provider: (() -> CancellationToken?)?) {
        tokenProvider = provider
    }

    /**
     * 低层装配：直接注入四个端口与 AssetTable 依赖（scope / 邮箱）。
     *
     * @param scope GameHost 自持的 EngineScope（AssetTable 用它派发装载协程）。
     * @param sink VmCommand 邮箱（生产 = `runtime.mailbox`，VmMailbox 实现 VmCommandSink）。
     * @param source 资源源（platform AndroidAssetSource）。
     * @param staging 暂存区（platform AssetFileStaging）。
     * @param mountPort 挂载端口（platform PlatformAssetMountPort，内部已带代际闸）。
     * @param sizeEstimator 句柄字节估算（trimTo 预算用；默认 0 = 不按字节预算，仅按引用回收）。
     * @param diagnosticSink 诊断出口。
     * @return 装配好的 AssetTable（宿主可直接 load，或用本对象的 [load] 包装以获得代际跟踪）。
     */
    fun install(
        scope: EngineScope,
        sink: VmCommandSink,
        source: AssetSource,
        staging: AssetStaging,
        mountPort: PlatformAssetMountPort,
        sizeEstimator: (AssetHandle<*>) -> Long = { 0L },
        diagnosticSink: ((String) -> Unit)? = null,
    ): AssetTable {
        val assetTable = AssetTable(scope, sink, source, staging, mountPort, sizeEstimator)
        this.table = assetTable
        this.source = source
        this.staging = staging
        this.mountPort = mountPort
        this.currentGeneration = scope.currentGeneration
        SceneAssetReleasers.current = this
        return assetTable
    }

    /**
     * Android 便利装配：用 [context] 构建 platform 三端口（assets 源 / cacheDir 暂存 / 挂载端口），
     * 并建一个默认 Bitmap 解码器；挂载目标 [mountTarget] 由宿主注册（未注册时 MountPort 显式 false + 诊断）。
     *
     * @param currentGeneration 当前会话代际提供者（生产接 GameHost 的 asyncGeneration::get）。
     * @param resourceResolverProvider 裸名→真实文件解析器的懒提供者（生产返回 installGraphics
     *   创建的同一份 `GameImageFiles`；因 installAsyncDispatcher 早于 installGraphics，必须懒绑定）。
     */
    fun install(
        scope: EngineScope,
        sink: VmCommandSink,
        context: Context,
        gameRoot: File,
        currentGeneration: () -> Long,
        mountTarget: AssetMountTarget? = null,
        sizeEstimator: (AssetHandle<*>) -> Long = { 0L },
        diagnosticSink: ((String) -> Unit)? = null,
        resourceResolverProvider: (() -> ResourceNameResolver?)? = null,
    ): AssetTable {
        val assetSource = AndroidAssetSource.forGameRoot(context.assets, gameRoot, diagnosticSink)
        // 暂存用**内存**实现而非 `AssetFileStaging`（2026-12-06 审计 A-1）：
        // 本装配的解码产物恒为 `android.graphics.Bitmap`，磁盘暂存对它既不可序列化
        // （`DefaultAssetStagingSerializer` 当场抛 IllegalArgumentException ⇒ 每张图必然 FAILED、
        // 按名文件图永不显示），也没有任何读者（挂载池才是正式指针）。事务语义由
        // `InMemoryAssetStaging` 的令牌换代原样保留，详见其类头。
        val assetStaging = InMemoryAssetStaging()
        val mount = PlatformAssetMountPort(currentGeneration, diagnosticSink)
        mountTarget?.let { mount.register(it) }
        val decoder = AndroidBitmapAssetDecoder(
            mainThreadHop = HandlerMainThreadHop(),
            tokenProvider = { tokenProvider?.invoke() },
        )
        this.bitmapDecoder = decoder
        val assetTable = install(scope, sink, assetSource, assetStaging, mount, sizeEstimator, diagnosticSink)
        // ASYNC-P2：生产取图 provider 由 SceneAssets 装配；真实挂载池（BitmapSceneMountTarget）
        // 作为只读查询口接上，provider.bitmap 先查表内 READY 句柄，再查挂载池，未就绪自行 acquire。
        val sceneTarget = mountTarget as? BitmapSceneMountTarget
        // 裸名 → 真实文件的同源解析器懒绑定：GameImageFiles 在 installGraphics 才创建，
        // 晚于本 install（attachSession 先 installAsyncDispatcher，后 installGraphics），
        // 故经 provider lambda 在实际取图时才取 GameHost 注入的实例，复用同一份索引；
        // 再由 GameRootResourceKeyMapper 相对化到 GAME 键，provider 只认 keyMapper 策略。
        val lazyResolver = resourceResolverProvider?.let { provider ->
            ResourceNameResolver { resource -> provider()?.locate(resource) }
        }
        val keyMapper = lazyResolver?.let { GameRootResourceKeyMapper(it, gameRoot) }
        this.imageProvider = AssetTableImageProvider(
            table = assetTable,
            decoder = decoder,
            generation = currentGeneration,
            keyMapper = keyMapper,
            mountedLookup = sceneTarget?.let { target -> { key -> target.bitmap(key) } },
            // 读取侧防御（F-L-02）：表内/挂载池位图若已被回收（旧 unmount 竞态），不得交给绘制。
            isDead = { bitmap -> bitmap.isRecycled },
        ).also { provider ->
            // 挂载成功（位图池声明 threadSafeMount ⇒ 解码完成的 compute 线程直接回调，不再等 VM 泵）
            // → provider 反查原 resource 串 → imageReadySink（GameHost 接
            // SpriteBitmapSource.notifyProviderDecodeReady，复用主线程 decodeReadyListener 重画）。
            provider.setReadyListener { resource -> imageReadySink?.invoke(resource) }
        }
        // 真实位图池挂载成功后回调 provider.handleMounted（旧代被端口代际闸拒绝时不会走到）。
        sceneTarget?.onMounted = { key, _ -> this.imageProvider?.handleMounted(key) }
        return assetTable
    }

    /** 装载并跟踪 key（代际切换时可批量 cancel）；语义同 [AssetTable.load]。 */
    fun <T : Any> load(
        key: AssetKey,
        priority: LoadPriority = LoadPriority.NEAR,
        generation: Long,
        dependencies: List<AssetKey> = emptyList(),
        decoder: AssetDecoder<T>,
    ): AssetHandle<T> {
        trackedKeys.add(key)
        return requireTable().load(key, priority, generation, dependencies, decoder = decoder)
    }

    /** 预取并跟踪 key；语义同 [AssetTable.prefetch]。 */
    fun <T : Any> prefetch(
        keys: List<AssetKey>,
        priority: LoadPriority,
        generation: Long,
        decoder: AssetDecoder<T>,
    ) {
        keys.forEach { trackedKeys.add(it) }
        requireTable().prefetch(keys, priority, generation, decoder)
    }

    /**
     * A2 冻结收口契约：代际变化时作废旧代在途 / 暂存 / 无引用句柄。
     * 由 GameHost 在 bump 代际后于 VM 线程回调（与 A2 SceneGenerationTest 的调用序列一致）。
     */
    override fun onGenerationChanged(oldGeneration: Long, newGeneration: Long) {
        currentGeneration = newGeneration
        val assetTable = table ?: return

        // 1. 取消本对象跟踪的在途装载（cancel 对 READY / 不存在 key 返回 false，安全）。
        val snapshot = ArrayList(trackedKeys)
        snapshot.forEach { key ->
            runCatching { assetTable.cancel(key) }
        }
        trackedKeys.clear()

        // 2. 归零无引用句柄：READY 经 VmCommand unmount，FAILED/CANCELLED 直接移除；
        //    仍被引用（count>0）的句柄保留，不误杀正在使用的资源。
        runCatching { assetTable.trimTo(0L) }
    }

    /**
     * 关停：注销收口、卸载挂载目标、清空引用。**不关闭 [EngineScope]**（scope 由 GameHost 统一
     * cancelGracefully / close，见第二轮 shutdownForExit）。
     *
     * 位图的确定性回收不依赖 trimTo 投递的异步 unmount 命令（换会话时它们会被邮箱代际丢弃或在
     * target=null 后短路，A-5）：[PlatformAssetMountPort.unregister] 会在摘 target 引用后同步调用
     * `BitmapSceneMountTarget.close()` → 身份池全量 recycle。这里的 trimTo(0) 只是表侧尽力清理
     * （摘槽 / 丢暂存），其 post 失败也不影响随后的同步 close。
     */
    fun shutdown() {
        SceneAssetReleasers.current = null
        trackedKeys.clear()
        runCatching { table?.trimTo(0L) }
        mountPort?.unregister()
        table = null
        mountPort = null
        source = null
        staging = null
        bitmapDecoder = null
        imageProvider = null
        imageReadySink = null
        tokenProvider = null
        currentGeneration = 0L
    }

    private fun requireTable(): AssetTable =
        table ?: error("SceneAssets 尚未 install（先在 GameHost 装配期调用 install）")
}
