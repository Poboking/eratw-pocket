package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * native 水位门槛按本机 native 自认上限算（2026-12-30 报告：OnePlus PJE110 / Android 16 / 0.2.490）。
 *
 * 放开档工作表缓存的 384 MiB 基线与 native 像素住所额都住在 Java 堆外；旧版固定 150 MiB 门槛
 * 把这些设计内驻留冤成「native 驻留偏高」。
 */
class RunDiagnosticsNativeThresholdTest {

    private fun summary(usedMiB: Long, maxMiB: Long, nativeMiB: Long): TrailSummary =
        RunDiagnostics.summarize(
            listOf("t=1000ms used=${usedMiB}MiB max=${maxMiB}MiB native=${nativeMiB}MiB pause"),
        )

    @Test
    fun `native 自认上限按档位与堆上限派生`() {
        // 放开档（API 36 + 512 MiB 堆）：工作表缓存 384 + 像素住所 min(512/2, 384) = 640
        assertEquals(640L, RunDiagnostics.nativeHighThresholdMiB(512L, sdkInt = 36))
        // 保守档（无宿主性质 / API 24）：192 + 256 = 448
        assertEquals(448L, RunDiagnostics.nativeHighThresholdMiB(512L, sdkInt = 0))
        assertEquals(448L, RunDiagnostics.nativeHighThresholdMiB(512L, sdkInt = 25))
        // 256 MiB 堆保守档：192 + 128 = 320
        assertEquals(320L, RunDiagnostics.nativeHighThresholdMiB(256L, sdkInt = 0))
        // 堆上限未知：回退固定门槛
        assertEquals(150L, RunDiagnostics.nativeHighThresholdMiB(0L, sdkInt = 36))
    }

    @Test
    fun `报告里的 409MiB native 落在自认上限内不再判偏高`() {
        val s = summary(430, 512, 409)
        assertEquals(DeathMode.NEITHER, RunDiagnostics.classify(s, sdkInt = 36))
        assertEquals(DeathMode.NEITHER, RunDiagnostics.classify(s, sdkInt = 0))
    }

    @Test
    fun `达到自认上限这一行才打 native 桶`() {
        assertEquals(DeathMode.NEITHER, RunDiagnostics.classify(summary(430, 512, 639), sdkInt = 36))
        assertEquals(DeathMode.NATIVE, RunDiagnostics.classify(summary(430, 512, 640), sdkInt = 36))
        assertEquals(DeathMode.NEITHER, RunDiagnostics.classify(summary(430, 512, 447), sdkInt = 0))
        assertEquals(DeathMode.NATIVE, RunDiagnostics.classify(summary(430, 512, 448), sdkInt = 0))
    }

    @Test
    fun `解释文案带出本机门槛而不是固定 150`() {
        val text = RunDiagnostics.modeExplanation(DeathMode.NATIVE, nativeHighMiB = 640)
        assertTrue(text.contains("640 MiB"))
    }
}