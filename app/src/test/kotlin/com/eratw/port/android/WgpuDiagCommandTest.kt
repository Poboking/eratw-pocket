package com.eratw.port.android

import com.eratw.port.android.render.WgpuDiagCommand
import com.eratw.port.android.render.WgpuDiagProbe
import com.eratw.port.android.render.WgpuFrameCapture
import com.eratw.port.android.render.WgpuRenderDiag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `wgpu` 诊断命令与 PixelCopy 抓帧判据的定向单测（CONTRACT-CONVERGE-S4 §9 裁决 3）。
 *
 * 钉三件事：
 * 1. **命令解析**：`wgpu` = 读数、`wgpu png` = 抓帧、其它 = usage（不猜）；
 * 2. **降级返回**：未装配 → 明确说「本进程没有 wgpu 会话」；读数口抛异常 → 折成一行文本
 *    （诊断面绝不把 `EXC` 甩给轮询线程，也绝不返回空串）；
 * 3. **抓帧前置判据**（纯函数）：API 26 边界、非 debug 包、Surface 未就绪、尺寸为 0
 *    四种拒绝各自可读 —— 24/25 明确报「不支持」而不是产出一张空图。
 *
 * 真机取帧本身（PixelCopy 回执、PNG 落盘）只能真机验，JVM 上钉的是**判据与文案**。
 */
class WgpuDiagCommandTest {

    // ---- 命令解析 -----------------------------------------------------------

    @Test
    fun `空参数走只读读数`() {
        val probe = RecordingProbe()
        WgpuDiagCommand.installProbeForTest(probe)
        try {
            val out = WgpuDiagCommand.execute("")

            assertEquals(probe.readoutText, out)
            assertEquals(listOf("readout"), probe.calls)
        } finally {
            WgpuDiagCommand.installProbeForTest(null)
        }
    }

    @Test
    fun `png子命令走抓帧且大小写不敏感`() {
        val probe = RecordingProbe()
        WgpuDiagCommand.installProbeForTest(probe)
        try {
            val out = WgpuDiagCommand.execute("  PNG ")

            assertEquals(probe.captureText, out)
            assertEquals(listOf("capture"), probe.calls)
        } finally {
            WgpuDiagCommand.installProbeForTest(null)
        }
    }

    @Test
    fun `未知子命令回usage且不碰读数口`() {
        val probe = RecordingProbe()
        WgpuDiagCommand.installProbeForTest(probe)
        try {
            val out = WgpuDiagCommand.execute("restart")

            assertTrue(out.startsWith(WgpuDiagCommand.USAGE))
            assertTrue(out.contains("收到: restart"))
            assertTrue(probe.calls.isEmpty())
        } finally {
            WgpuDiagCommand.installProbeForTest(null)
        }
    }

    @Test
    fun `读数口抛异常时折成文本并带用法`() {
        WgpuDiagCommand.installProbeForTest(
            object : WgpuDiagProbe {
                override fun readout(): String = error("读原生句柄炸了")
                override fun capture(): String = ""
            },
        )
        try {
            val out = WgpuDiagCommand.execute("")

            assertTrue(out.contains("wgpu 诊断不可用"))
            assertTrue(out.contains("读原生句柄炸了"))
            assertTrue(out.contains(WgpuDiagCommand.USAGE))
        } finally {
            WgpuDiagCommand.installProbeForTest(null)
        }
    }

    @Test
    fun `测试注入null还原到生产读数口`() {
        WgpuDiagCommand.installProbeForTest(RecordingProbe())
        WgpuDiagCommand.installProbeForTest(null)

        // 生产读数口在「本进程没挂过 wgpu」时给的是这句，而不是空串（区分「没装」与「装了读不到」）。
        val out = WgpuRenderDiag.readout()

        assertTrue(out.contains("没有 wgpu 装配"))
    }

    // ---- 抓帧判据（纯函数） -------------------------------------------------

    @Test
    fun `API26以上且debug包且Surface就绪时才允许抓帧`() {
        assertNull(WgpuFrameCapture.refusal(26, true, true, 1080, 2400))
        assertNull(WgpuFrameCapture.refusal(34, true, true, 720, 1280))
    }

    @Test
    fun `API24与25明确不支持`() {
        for (api in listOf(24, 25)) {
            val why = WgpuFrameCapture.refusal(api, true, true, 1080, 2400)

            assertTrue("API $api 应明确拒绝", why != null)
            assertTrue(why!!.contains("API 26+"))
        }
    }

    @Test
    fun `非debug包拒绝抓帧而读数仍可用`() {
        val why = WgpuFrameCapture.refusal(34, debuggable = false, surfaceValid = true, width = 1080, height = 2400)

        assertTrue(why!!.contains("只给 debug 包"))
    }

    @Test
    fun `Surface未就绪与零尺寸各自有可读原因`() {
        val invalid = WgpuFrameCapture.refusal(34, true, surfaceValid = false, width = 1080, height = 2400)
        val zero = WgpuFrameCapture.refusal(34, true, surfaceValid = true, width = 0, height = 0)

        assertTrue(invalid!!.contains("Surface 尚未就绪"))
        assertTrue(zero!!.contains("尺寸为 0x0"))
    }

    @Test
    fun `命令名与DevTools登记表一致`() {
        // DevToolsHost 的 when 分支与 DIAG_COMMANDS 都引这一个常数；名字漂了就与 adb 脚本对不上。
        assertEquals("wgpu", WgpuDiagCommand.NAME)
        assertTrue(READONLY_COMMANDS.contains(WgpuDiagCommand.NAME))
        assertTrue(WgpuDiagCommand.USAGE.contains("wgpu png"))
    }

    private class RecordingProbe : WgpuDiagProbe {
        val calls = mutableListOf<String>()
        val readoutText = "ready=true adapter: fake\nstats(15): instances=0"
        val captureText = "抓帧成功 1080x2400 → /dev/null/wgpu-frame.png（1 B）"

        override fun readout(): String {
            calls += "readout"
            return readoutText
        }

        override fun capture(): String {
            calls += "capture"
            return captureText
        }
    }
}