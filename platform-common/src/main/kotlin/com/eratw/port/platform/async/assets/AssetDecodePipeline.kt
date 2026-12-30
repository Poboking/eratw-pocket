package com.eratw.port.platform.async.assets

import com.kotera.port.core.host.async.AsyncCancelledException
import com.kotera.port.core.host.async.CancellationToken

/**
 * Bitmap 解码的**纯 JVM 编排层**（ASYNC-C3 Decoder 拆层）。
 *
 * 本类不 import 任何 `android.*`，持有 [BitmapFactoryPort]（生产 [AndroidBitmapFactory]）
 * 与 [MainThreadHop]（生产 [HandlerMainThreadHop]），负责原 `AndroidBitmapAssetDecoder`
 * 里的**全部分支逻辑**，使这些逻辑可在纯 JVM 单测用假 port + 同步 hop + `String` 产物钉死：
 *
 * 1. 检查点顺序：入口 → 读尺寸后 → 算采样后 → 进 hop 前（算采样后那次）→ hop 内；
 * 2. `readBounds` 返回 null → [AssetDecodeException]（不进 hop、不调 decode）；
 * 3. `decodeScaled` 返回 null → [AssetDecodeException]，并清空复用位图；
 * 4. `decodeScaled` 抛异常 → 包装成 [AssetDecodeException]（带 cause），并清空复用位图；
 * 5. hop 自身抛异常 → 包装成 [AssetDecodeException]；但 [AsyncCancelledException] 与
 *    已包装的 [AssetDecodeException] 原样透传（取消不包装、不吞）；
 * 6. inBitmap 复用判定：上一张产物的**尺寸**与本次采样后尺寸匹配才复用，
 *    失配立即清摘要并以 `reuse=false` 重建；任何失败后清空复用状态。
 *
 * 泛型 [B] 是最终产物类型（生产 = `android.graphics.Bitmap`，由 [mapResult] 从
 * [PortBitmap.handle] 转型；JVM 测试可用 `String`）。复用状态在本类内**只留宽高两个 Int**，
 * 原生位图候选由 [AndroidBitmapFactory] 以弱引用持有并在 `reuse=true` 时挂到 `Options.inBitmap`
 * ——判定权在本层，框架调用只是薄翻译；两层都**不强引用**位图，否则逐出后仍被钉住（A-5）。
 *
 * 线程口径：与旧解码器一致，`decode` 跑在 compute 线程，hop 阻塞等待主线程；
 * 本类无共享可变状态之外的副作用，[reusableWidth] / [reusableHeight] 仅在 hop 内
 * （UI 线程）读写，`@Volatile` 兜底可见性。
 *
 * @param targetWidth 期望宽（0 = 不按宽降采样）；[targetHeight] 同理。
 * @param hop UI 线程 hop（生产 [HandlerMainThreadHop]，测试注入同步实现）。
 * @param tokenProvider 当前装载取消令牌提供者；null = 不做令牌检查（仅靠协程取消）。
 * @param factory 两趟解码缝（生产 [AndroidBitmapFactory]，测试假实现）。
 * @param mapResult 把 port 返回的 [PortBitmap] 映射成最终产物 [B]（生产做 `handle as Bitmap`）。
 */
class AssetDecodePipeline<B : Any>(
    private val targetWidth: Int = 0,
    private val targetHeight: Int = 0,
    private val hop: MainThreadHop,
    private val tokenProvider: (() -> CancellationToken?)? = null,
    private val factory: BitmapFactoryPort,
    private val mapResult: (PortBitmap) -> B,
) {

    /**
     * 上一张成功解码产物的**尺寸**（仅 hop 内读写；0 = 无可用复用候选）。
     *
     * 只存两个 `Int` 而不是 `PortBitmap`（2026-12-06 审计 A-5）：`PortBitmap.handle` 是原生
     * `Bitmap` 的**强引用**，留着它等于让解码器成为位图的第二个所有者 ——
     * `AssetTable.trimTo` → `unmount` → `recycle` 之后位图仍被钉住，逐出等于没逐出
     * （工作表单张可达 122 MiB）。尺寸匹配仍然成立，真正的位图候选由
     * [AndroidBitmapFactory] 以**弱引用**持有：池里有人持有则复用命中，无人持有则自然新建。
     */
    @Volatile
    private var reusableWidth: Int = 0

    /** 与 [reusableWidth] 同源的高。 */
    @Volatile
    private var reusableHeight: Int = 0

    /** 执行完整解码编排；失败抛 [AssetDecodeException]，取消抛 [AsyncCancelledException]。 */
    fun decode(bytes: ByteArray): B {
        // 检查点 1：入口，已取消立即抛，不碰尺寸读取与 hop。
        checkpoint()

        // 步骤 1（compute）：读尺寸 + 纯函数算采样率。
        val bounds = factory.readBounds(bytes)
            ?: throw AssetDecodeException("无法读取图片尺寸（空字节或非图片格式）")
        // 检查点 2：读尺寸后。
        checkpoint()
        val sample = BitmapSampleSize.calculateInSampleSize(
            bounds.width, bounds.height, targetWidth, targetHeight,
        )
        // 检查点 3：算采样后、进 hop 前。
        checkpoint()

        val scaledW = bounds.width / sample
        val scaledH = bounds.height / sample

        val decoded = try {
            hop.postAndAwait {
                // 检查点 4：hop 内（UI 线程），取消在真正创建位图前生效。
                checkpoint()

                val previousW = reusableWidth
                val previousH = reusableHeight
                val reuse = previousW == scaledW && previousH == scaledH
                if (!reuse) {
                    // 尺寸失配或首次：不挂 inBitmap，交给 port 新建；清掉旧尺寸摘要。
                    reusableWidth = 0
                    reusableHeight = 0
                }

                val portBitmap = try {
                    factory.decodeScaled(bytes, sample, reuse)
                } catch (t: Throwable) {
                    reusableWidth = 0
                    reusableHeight = 0
                    throw AssetDecodeException(
                        "BitmapFactory 解码异常：${t.javaClass.simpleName}: ${t.message}", t,
                    )
                } ?: run {
                    reusableWidth = 0
                    reusableHeight = 0
                    throw AssetDecodeException(
                        "BitmapFactory 解码返回 null（采样率=$sample，${bounds.width}x${bounds.height}）",
                    )
                }
                // 只记尺寸，不留位图强引用（见 reusableWidth 的 KDoc）。
                reusableWidth = portBitmap.width
                reusableHeight = portBitmap.height
                portBitmap
            } as PortBitmap
        } catch (cancelled: AsyncCancelledException) {
            // 取消不是解码失败：原样透传，由 AssetTable 按取消收口。
            throw cancelled
        } catch (decodeFailure: AssetDecodeException) {
            // 编排层已包装过的解码失败（null / 异常）原样抛，不二次包装。
            throw decodeFailure
        } catch (t: Throwable) {
            // hop 自身失败（Handler 投递 / 等待异常等）：包装成解码失败，不穿透端口边界。
            throw AssetDecodeException(
                "主线程解码 hop 异常：${t.javaClass.simpleName}: ${t.message}", t,
            )
        }

        return mapResult(decoded)
    }

    private fun checkpoint() {
        tokenProvider?.invoke()?.throwIfCancelled()
    }
}
