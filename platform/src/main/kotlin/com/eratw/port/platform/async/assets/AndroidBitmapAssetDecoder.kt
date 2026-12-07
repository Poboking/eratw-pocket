package com.eratw.port.platform.async.assets

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import com.eratw.port.core.async.resource.AssetDecoder
import com.eratw.port.core.host.async.CancellationToken
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/**
 * UI 线程 hop：把「Bitmap 创建 / inBitmap 复用」从 compute 线程切到主线程执行。
 *
 * 生产用 [HandlerMainThreadHop]（`Handler(Looper.getMainLooper())` + CountDownLatch 阻塞等待）；
 * 纯 JVM 单测注入同步实现（`{ it() }`），不碰 Android 桩。
 *
 * 为什么是阻塞式 hop 而不是 suspendCancellableCoroutine：platform 本轮不新增协程依赖
 * （解码协程上下文由 core-async 的 EngineScope 提供，本类只实现 `suspend fun decode`）；
 * compute 线程在 hop 上等待主线程结果是可接受的（JobSystem compute 池），取消由
 * [AndroidBitmapAssetDecoder] 的 [CancellationToken] 检查点 + 协程取消共同覆盖。
 *
 * 方法不声明泛型参数（Kotlin `fun interface` 的抽象方法不允许类型参数），返回 `Any?`，
 * 由编排层 [AssetDecodePipeline] 按已知产物类型（[PortBitmap]）转型。
 */
fun interface MainThreadHop {
    fun postAndAwait(block: () -> Any?): Any?
}

/** 主线程 Handler 实现：post 到主 Looper，compute 线程阻塞等结果 / 异常。 */
class HandlerMainThreadHop(
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : MainThreadHop {

    override fun postAndAwait(block: () -> Any?): Any? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Any?>(null)
        val error = AtomicReference<Throwable?>(null)
        handler.post {
            try {
                result.set(block())
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                latch.countDown()
            }
        }
        latch.await()
        error.get()?.let { throw it }
        return result.get()
    }
}

/** 解码失败（尺寸读不出 / BitmapFactory 返回 null / 主线程 hop 异常）；不吞异常，AssetTable 转 FAILED 可重试。 */
class AssetDecodeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Bitmap 资源解码器（core-async [AssetDecoder] 的 platform 实现，产物类型 [Bitmap]）。
 *
 * ## ASYNC-C3 拆层后的薄绑定
 * 本类**只剩装配与类型转换**：持有纯 JVM 编排层 [AssetDecodePipeline]（泛型 `B=Bitmap`），
 * 把 [BitmapFactoryPort]（生产 [AndroidBitmapFactory]）、[MainThreadHop]（生产
 * [HandlerMainThreadHop]）与取消令牌喂给它；`decode` 直接委托。全部分支逻辑
 * （检查点顺序、bounds/decode null、异常包装、inBitmap 尺寸匹配复用与失败清空）在
 * [AssetDecodePipeline]，由 `AssetDecodePipelineTest` 用假 port + 同步 hop + `String` 产物覆盖；
 * 本类除 `handle as Bitmap` 转型外不再有 if/else 分支。
 *
 * ## 显式两步，不可合并
 * 1. **compute 段**（[AssetDecodePipeline.decode] 函数体，跑在 EngineScope 的 compute 派发器）：
 *    `inJustDecodeBounds` 只读尺寸（不分配像素）→ [BitmapSampleSize] 纯函数算 2 的幂采样率；
 *    入口 / 读尺寸后 / 算采样率后 / 进 UI hop 前各做一次 [CancellationToken] 检查点。
 * 2. **UI 线程段**（[mainThreadHop]）：[AndroidBitmapFactory.decodeScaled] 真正创建 [Bitmap]，
 *    以及 `opts.inBitmap` 复用都必须在主线程。宿主渲染 / 位图池与 Canvas 绘制同线程亲和，
 *    `inBitmap` 复用涉及 native 位图状态，跨线程复用会与渲染线程竞争；故绝不把这一步并入 compute。
 *
 * ## 取消
 * 冻结契约 `AssetDecoder.decode(bytes)` 没有显式 token 参数，故取消检查点经构造注入的
 * [tokenProvider]（生产由装配层接到当前装载 token）；`throwIfCancelled()` 抛
 * `AsyncCancelledException`，AssetTable 按取消收口（不写诊断行、回写空串）。协程级取消
 * （`AssetTable.cancel` → loaderJob.cancel）在 suspend 边界同样生效。
 *
 * ## 失败
 * 任何解码 / 创建失败都抛 [AssetDecodeException]（不 catch 吞掉），AssetTable 捕获后 FAILED、
 * 丢弃暂存、旧挂载指针不动，可重新请求。
 *
 * @param targetWidth 期望宽（0 = 不按宽降采样）；[targetHeight] 同理。
 * @param mainThreadHop UI 线程 hop（生产默认 [HandlerMainThreadHop]，测试注入同步假实现）。
 * @param tokenProvider 当前装载取消令牌提供者；null = 不做令牌检查（仅靠协程取消）。
 * @param factory 两趟解码缝（生产 [AndroidBitmapFactory]；测试可注入假实现）。
 */
class AndroidBitmapAssetDecoder(
    private val targetWidth: Int = 0,
    private val targetHeight: Int = 0,
    private val mainThreadHop: MainThreadHop = HandlerMainThreadHop(),
    private val tokenProvider: (() -> CancellationToken?)? = null,
    private val factory: BitmapFactoryPort = AndroidBitmapFactory(),
) : AssetDecoder<Bitmap> {

    private val pipeline = AssetDecodePipeline<Bitmap>(
        targetWidth = targetWidth,
        targetHeight = targetHeight,
        hop = mainThreadHop,
        tokenProvider = tokenProvider,
        factory = factory,
        mapResult = { it.handle as Bitmap },
    )

    override suspend fun decode(bytes: ByteArray): Bitmap = pipeline.decode(bytes)
}
