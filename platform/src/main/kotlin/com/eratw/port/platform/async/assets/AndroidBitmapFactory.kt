package com.eratw.port.platform.async.assets

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.lang.ref.WeakReference

/**
 * [BitmapFactoryPort] 的 Android 薄绑定（ASYNC-C3 Decoder 拆层）。
 *
 * 本类**只做框架调用与类型转换**：构造 `BitmapFactory.Options` → 调
 * [BitmapFactory.decodeByteArray] → 把 `Bitmap` 包成纯值 [PortBitmap]；
 * 不包含任何分支决策（检查点 / 采样 / 复用匹配 / 失败包装都在 [AssetDecodePipeline]）。
 *
 * ## inBitmap 复用的原生侧状态
 * 编排层 [AssetDecodePipeline] 只按尺寸判定「这次允许复用」，真正挂 `Options.inBitmap`
 * 用的是本类持有的复用候选。两条硬约束（2026-12-06 审计 A-3 / A-5）：
 *
 * 1. **候选必须是可变位图**：Android 的 `inBitmap` 目标若不可变，解码直接抛
 *    `IllegalArgumentException: Unable to reuse an immutable bitmap as an image decoder target`。
 *    而 `BitmapFactory` 缺省返回**不可变**位图，所以本类每次解码都置 `inMutable = true`
 *    —— 不复用也没坏处（可变位图照样画），不置则「首张成功、第二张同尺寸必失败」。
 * 2. **候选只持弱引用**：强引用会让解码器成为位图的第二个所有者，
 *    `AssetTable.trimTo` → `unmount` → `recycle` 之后那张（立绘工作表可达 122 MiB 的）位图
 *    仍被钉在这里，「逐出即可回收」不成立。弱引用下：池里有人持有 ⇒ 复用照常命中；
 *    没人持有 ⇒ 允许 GC，复用自然退化为新建（本类按 `get() == null` 直接不挂 inBitmap，
 *    绝不抛）。
 * 3. **复用失败必须能退化**：候选即使还活着也可能不可用（已被 `recycle` 但尚未被 GC 收走、
 *    字节容量不足、配置不匹配）。这些都不该让「本来能解出来的图」失败，故：挂 `inBitmap`
 *    前先剔 `isRecycled`，解码抛错时**去掉候选重解一次**。
 *
 * 线程口径：仅在主线程 hop（[HandlerMainThreadHop]）内被调用，与 Bitmap 创建 / inBitmap
 * 原生状态同线程亲和。
 *
 * 真机行为（真实像素解码、inBitmap 复用命中、Handler 投递时序）不在纯 JVM 单测覆盖范围，
 * 见交付报告「只剩框架调用的类与行号」。
 */
class AndroidBitmapFactory : BitmapFactoryPort {

    /** 上一张成功解码的原生位图（仅主线程 hop 内读写；**弱引用**，见类头第 2 条）。 */
    @Volatile
    private var reusableBitmap: WeakReference<Bitmap>? = null

    override fun readBounds(bytes: ByteArray): ImageBounds? {
        if (bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val w = opts.outWidth
            val h = opts.outHeight
            if (w <= 0 || h <= 0) null else ImageBounds(w, h)
        } catch (_: Throwable) {
            null
        }
    }

    override fun decodeScaled(bytes: ByteArray, sample: Int, reuse: Boolean): PortBitmap? {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inDither = false
            // 复用的前提：本次产物必须可变（见类头第 1 条）。不置这一位，`reuse=true` 时
            // 第二张同尺寸解码必抛 IllegalArgumentException。
            inMutable = true
        }
        if (reuse) {
            // 弱引用已失效 ⇒ 没有候选可用：保持不挂 inBitmap，解码新建一张（不是错误）。
            // 候选可能是「已 recycle 但还没被 GC 收走」的对象（池逐出后 weak ref 尚未失效）：
            // 挂上去只会让整次解码抛 IllegalArgumentException，故先按 `isRecycled` 剔一次。
            val candidate = reusableBitmap?.get()
            if (candidate != null && !candidate.isRecycled) {
                opts.inBitmap = candidate
            } else {
                reusableBitmap = null
            }
        }
        val bitmap = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (t: Throwable) {
            // 候选坏了（尺寸容量不足 / 配置不匹配 / 判隙里被回收）不该让整张图解不出来：
            // 去掉 inBitmap 重解一次，第二次仍失败才算真解码失败。
            if (opts.inBitmap == null) {
                reusableBitmap = null
                throw t
            }
            reusableBitmap = null
            opts.inBitmap = null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
        if (bitmap == null) {
            reusableBitmap = null
            return null
        }
        reusableBitmap = WeakReference(bitmap)
        return PortBitmap(bitmap.width, bitmap.height, bitmap)
    }
}
