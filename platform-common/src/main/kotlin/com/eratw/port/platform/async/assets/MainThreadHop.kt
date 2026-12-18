package com.eratw.port.platform.async.assets

/**
 * UI 线程 hop：把「Bitmap 创建 / inBitmap 复用」从 compute 线程切到主线程执行。
 *
 * 生产用 `HandlerMainThreadHop`（Android 半区 `:platform-android`，`Handler(Looper.getMainLooper())`
 * + CountDownLatch 阻塞等待）；纯 JVM 单测注入同步实现（`{ it() }`），不碰 Android 桩。
 * 接口留在这里（`:platform-common`）是因为编排层 [AssetDecodePipeline] 与桌面/iOS 壳都要看见它 ——
 * 契约与实现分居两模块，是 CONTRACT-PLATFORM-SPLIT-A 的拆分口径。
 *
 * 为什么是阻塞式 hop 而不是 suspendCancellableCoroutine：platform 本轮不新增协程依赖
 * （解码协程上下文由 core-async 的 EngineScope 提供，本类只实现 `suspend fun decode`）；
 * compute 线程在 hop 上等待主线程结果是可接受的（JobSystem compute 池），取消由
 * `AndroidBitmapAssetDecoder` 的 `CancellationToken` 检查点 + 协程取消共同覆盖。
 *
 * 方法不声明泛型参数（Kotlin `fun interface` 的抽象方法不允许类型参数），返回 `Any?`，
 * 由编排层 [AssetDecodePipeline] 按已知产物类型（`PortBitmap`）转型。
 */
fun interface MainThreadHop {
    fun postAndAwait(block: () -> Any?): Any?
}

/** 解码失败（尺寸读不出 / BitmapFactory 返回 null / 主线程 hop 异常）；不吞异常，AssetTable 转 FAILED 可重试。 */
class AssetDecodeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
