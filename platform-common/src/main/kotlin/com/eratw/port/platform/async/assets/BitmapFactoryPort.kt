package com.eratw.port.platform.async.assets

/**
 * 已创建位图的**纯值句柄**（ASYNC-C3 Decoder 拆层）。
 *
 * 生产侧 [AndroidBitmapFactory] 把 `android.graphics.Bitmap` 塞进 [handle]；
 * 纯 JVM 测试用假实现时可塞任意对象（如 `String`），编排层 [AssetDecodePipeline]
 * 不认识 Android 类型，只按 [width]/[height] 做 inBitmap 复用判定。
 *
 * @property width 解码产物宽（像素）。
 * @property height 解码产物高（像素）。
 * @property handle 平台原生位图句柄（生产 = `android.graphics.Bitmap`）。
 */
class PortBitmap(
    val width: Int,
    val height: Int,
    val handle: Any,
)

/**
 * BitmapFactory 两趟解码的**纯接口缝**（ASYNC-C3）。
 *
 * 签名里**不出现任何 `android.*` 类型**：不出现 `BitmapFactory.Options`、`Bitmap`、
 * `Bitmap.Config`。生产实现 [AndroidBitmapFactory] 只做「构造 Options → 调
 * `BitmapFactory.decodeByteArray` → 包成 [PortBitmap]」的薄胶水；全部分支逻辑
 * （检查点、采样、复用判定、失败包装）在纯 JVM 的 [AssetDecodePipeline]。
 *
 * 实现约定：
 * - [readBounds] 只读尺寸（`inJustDecodeBounds` 段），读不出 / 空字节 / 异常一律返回 null，不抛；
 * - [decodeScaled] 真正创建位图；返回 null 表示解码失败（由编排层转 [AssetDecodeException]）；
 *   抛异常同样由编排层捕获包装，实现自身不必吞。
 *
 * @param reuse 编排层判定「上一张位图尺寸与本次采样后尺寸匹配」为 true 时置 true；
 *   生产实现据此把内部持有的可复用 Bitmap 挂到 `Options.inBitmap`。
 */
interface BitmapFactoryPort {

    /** 只读图片尺寸（不分配像素）；失败返回 null。 */
    fun readBounds(bytes: ByteArray): ImageBounds?

    /** 按 [sample] 2 的幂采样解码；[reuse] 为 true 时允许复用实现内部持有的位图。 */
    fun decodeScaled(bytes: ByteArray, sample: Int, reuse: Boolean): PortBitmap?
}
