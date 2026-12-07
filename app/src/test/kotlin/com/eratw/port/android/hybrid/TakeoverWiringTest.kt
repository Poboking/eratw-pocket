package com.eratw.port.android.hybrid

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 整屏接管的**宿主接线**哨兵（W4B Lane A / A4 集成面）。
 *
 * 机制本身（档位单源、覆盖判据、OFF 一帧回）由 [HybridRenderControllerTest] 与
 * [ScreenTakeoverHostTest] 真调覆盖；这里只钉 MainActivity 这一条装配线：绘制抑制口必须
 * 接到控制器的 `isCoveringOriginalDraw()`（两条件合一），且只接这一处 —— 谁另起一个
 * 「本帧要不要抑制」的布尔源，本类当场红。
 */
class TakeoverWiringTest {

    private val mainActivity: String by lazy {
        val file = File("src/main/kotlin/com/eratw/port/android/MainActivity.kt")
        require(file.isFile) { "找不到 MainActivity.kt（cwd=" + File("").absolutePath + "）" }
        file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    /** 抑制口只接控制器判据，且全局只有一处注入。 */
    @Test
    fun `绘制抑制口接到控制器的覆盖判据且只有一处`() {
        val src = mainActivity
        val wiring = "baseDrawSuppressed = { hybridController.isCoveringOriginalDraw() }"
        assertTrue("MainActivity 必须把抑制口接到控制器（否则整屏接管仍在画原版底图）", src.contains(wiring))
        assertEquals(
            "抑制口只许一处注入：多一处就是第二个真值源",
            1,
            Regex("""baseDrawSuppressed\s*=""").findAll(src).count(),
        )
        assertTrue(
            "注入必须在 consoleView 的 apply 块内（创建期一次装好，不靠每帧调用点记得补）",
            src.contains(").apply {") && src.indexOf(").apply {") < src.indexOf(wiring),
        )
    }

    /** 反向证明的静态面：控制器判据本身是「档位 + 本帧真交付覆盖 BASE」两条件，缺一即不抑制。 */
    @Test
    fun `覆盖判据是两条件与而非单看档位`() {
        val file = File("../app/src/main/kotlin/com/eratw/port/android/hybrid/HybridRenderController.kt")
        val fallback = File("app/src/main/kotlin/com/eratw/port/android/hybrid/HybridRenderController.kt")
        val controller = (if (file.isFile) file else fallback).readText(Charsets.UTF_8)
        val at = controller.indexOf("fun isCoveringOriginalDraw()")
        assertTrue("找不到 isCoveringOriginalDraw", at >= 0)
        val body = controller.substring(at, minOf(controller.length, at + 400))
        assertTrue(
            "必须同时要求 FULLSCREEN 档位",
            body.contains("takeoverMode == TakeoverMode.FULLSCREEN"),
        )
        assertTrue(
            "必须同时要求本帧真交付了覆盖 BASE（否则原版不绘 + 接管挂起 = 空屏）",
            body.contains("coveringBaseDelivered"),
        )
    }
}
