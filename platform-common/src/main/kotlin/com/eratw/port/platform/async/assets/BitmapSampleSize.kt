package com.eratw.port.platform.async.assets

/**
 * 图片原始尺寸（纯 JVM 数据面，不碰 `android.graphics.BitmapFactory`，便于单测）。
 * 生产侧由 `BitmapFactory.Options.inJustDecodeBounds` 读出后映射成本类。
 */
data class ImageBounds(val width: Int, val height: Int)

/**
 * 采样率计算（Decoder 的 **compute 纯函数段**）。
 *
 * 口径（Android 官方 `BitmapFactory.calculateInSampleSize` 同族）：
 * - 输入尺寸非法（<=0）或未给目标尺寸（[reqWidth]/[reqHeight] <= 0）⇒ 不缩放，返回 1；
 * - **不放大**：原图两维都不大于目标时直接返回 1（小图不被拉伸）；
 * - 否则按 2 的幂翻倍采样，直到「降采样后两维仍 >= 目标」的最大采样率，
 *   保证解码结果不小于请求尺寸（由调用方再做 UI 线程缩放 / 绘制）。
 *
 * 本函数无 Android 依赖、无副作用，可在纯 JVM 单测覆盖；Bitmap 创建 / inBitmap 复用
 * 属于 UI 线程段，见 `AndroidBitmapAssetDecoder`。
 */
object BitmapSampleSize {

    fun calculateInSampleSize(
        outWidth: Int,
        outHeight: Int,
        reqWidth: Int,
        reqHeight: Int,
    ): Int {
        if (outWidth <= 0 || outHeight <= 0) return 1
        if (reqWidth <= 0 || reqHeight <= 0) return 1
        // 不放大：原图已经小于等于目标，保持 1:1。
        if (outWidth <= reqWidth && outHeight <= reqHeight) return 1

        var sample = 1
        val halfWidth = outWidth / 2
        val halfHeight = outHeight / 2
        // 每轮翻倍，直到再翻一倍会让某一维低于目标为止。
        while (halfWidth / sample >= reqWidth && halfHeight / sample >= reqHeight) {
            sample *= 2
        }
        return sample
    }
}
