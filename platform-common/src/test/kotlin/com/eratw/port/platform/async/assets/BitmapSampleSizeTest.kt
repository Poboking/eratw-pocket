package com.eratw.port.platform.async.assets

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [BitmapSampleSize] 纯函数单测（ASYNC-C2 Decoder 端口的 compute 段）。
 *
 * 只覆盖采样率数学；Bitmap 创建 / inBitmap 复用 / UI 线程 hop 属真机面，不在 JVM 单测。
 */
class BitmapSampleSizeTest {

    @Test
    fun `原图小于目标尺寸时不放大 采样率为 1`() {
        // 200x150 远小于 1000x1000：不得放大，保持 1:1。
        assertEquals(1, BitmapSampleSize.calculateInSampleSize(200, 150, 1000, 1000))
    }

    @Test
    fun `大图按 2 的幂降采样到不低于目标`() {
        // 4000x3000 → 目标 1000x750：4000/4=1000、3000/4=750 恰好，再翻一倍会低于目标 ⇒ 4。
        assertEquals(4, BitmapSampleSize.calculateInSampleSize(4000, 3000, 1000, 750))
    }

    @Test
    fun `原图与目标同尺寸时采样率为 1`() {
        assertEquals(1, BitmapSampleSize.calculateInSampleSize(1000, 750, 1000, 750))
    }

    @Test
    fun `未给目标尺寸时不缩放`() {
        assertEquals(1, BitmapSampleSize.calculateInSampleSize(4000, 3000, 0, 0))
    }

    @Test
    fun `非法输入返回 1 而不是抛异常`() {
        assertEquals(1, BitmapSampleSize.calculateInSampleSize(0, 3000, 1000, 750))
        assertEquals(1, BitmapSampleSize.calculateInSampleSize(4000, -1, 1000, 750))
    }

    @Test
    fun `宽高不等时受短边限制 不强行按另一维降采样`() {
        // 1000x4000 目标 1000x1000：宽已等于目标，再翻一倍宽会低于目标 ⇒ 采样率 1
        // （不放大，也不无视短边强行缩高）。
        assertEquals(1, BitmapSampleSize.calculateInSampleSize(1000, 4000, 1000, 1000))
        // 4000x3000 目标 1000x1000：两维都能翻一次（2000x1500≥1000），
        // 第二次高 750<1000 ⇒ 采样率 2。
        assertEquals(2, BitmapSampleSize.calculateInSampleSize(4000, 3000, 1000, 1000))
    }
}
