package com.kotera.port.render.canvas

import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 滚动入口收敛的**注入面**哨兵（W4B Lane A / A3，按架构组裁决从模块依赖改为注入）。
 *
 * 绘制模块不认识 platform 服务层：canvas 只负责把裸像素位移交出去，换算与零头结转由壳层
 * 注入的 lambda 完成（唯一来源仍是 platform 的换算器实例，canvas 不复制第二份）。
 */
class ScrollEntryInjectionTest {

    private val canvas: String by lazy {
        Path.of("").toAbsolutePath()
            .resolve("src/main/kotlin/com/eratw/port/render/canvas/CanvasConsoleView.kt")
            .readText()
    }

    private val projectRoot: Path by lazy {
        var dir: Path? = Path.of("").toAbsolutePath()
        while (dir != null && !dir.resolve("settings.gradle.kts").toFile().isFile) dir = dir.parent
        requireNotNull(dir) { "找不到工程根（settings.gradle.kts）" }
        dir
    }

    private fun project(relative: String): String = projectRoot.resolve(relative).readText()

    private fun bodyOf(signature: String): String {
        val start = canvas.indexOf(signature)
        assertTrue(start >= 0, "找不到 $signature")
        val open = canvas.indexOf('{', start)
        assertTrue(open >= 0, "$signature 后没有函数体")
        var depth = 0
        for (i in open until canvas.length) {
            when (canvas[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return canvas.substring(open + 1, i)
            }
        }
        error("$signature 的函数体没有配平")
    }

    /** 依赖方向：canvas 不 import platform、不持有换算器实例、构建脚本不挂 platform 工程。 */
    @Test
    fun `canvas 不认识 platform 也不持有换算器`() {
        assertFalse(canvas.contains("import com.eratw.port.platform"), "绘制模块不许 import platform（层级倒挂）")
        assertFalse(canvas.contains("ScrollLineAccumulator()"), "换算器实例只在壳层，canvas 不许自建")
        val build = project("render-canvas/build.gradle.kts")
        assertFalse(build.contains("project(\":platform\")"), "canvas 的依赖不许挂上 platform 服务层")
    }

    /** 换算与清零头成对注入，会话销毁成对解除（别把旧宿主钉在死 View 上）。 */
    @Test
    fun `换算与清零头成对注入且会话销毁复位`() {
        assertTrue(canvas.contains("var scrollLineSink: ((Float) -> Int)? = null"))
        assertTrue(canvas.contains("var scrollLineReset: (() -> Unit)? = null"))
        assertTrue(
            bodyOf("fun scrollByPixels(").contains("scrollLineSink?.invoke(deltaPx)"),
            "付行必须走注入方",
        )
        assertTrue(
            bodyOf("fun resetScrollAccumulator()").contains("scrollLineReset?.invoke()"),
            "清零头必须转发给注入方",
        )
        val release = bodyOf("fun releaseSession()")
        assertTrue(release.contains("scrollLineSink = null"), "会话销毁必须解除注入")
        assertTrue(release.contains("scrollLineReset = null"), "会话销毁必须解除注入")
    }

    /** 本类里不许再出现第二份取整/取负副本（方向与零头口径只有累加器一处）。 */
    @Test
    fun `canvas 里没有第二份取整或取负副本`() {
        val scroll = bodyOf("fun scrollByPixels(")
        assertFalse(scroll.contains("roundToInt"), "取整口径只在换算器一处")
        assertFalse(scroll.contains("-deltaPx"), "方向口径只在累加器一处（调用处不许取负）")
    }

    /** 壳层装配：唯一实例 + 成对注入 + 按下清零头 + 拖动交裸位移。 */
    @Test
    fun `MainActivity 装配期注入唯一换算器实例`() {
        val ma = project("app/src/main/kotlin/com/eratw/port/android/MainActivity.kt")
        assertTrue(ma.contains("private val scrollLineAccumulator = ScrollLineAccumulator()"), "壳层持有唯一实例")
        assertTrue(
            ma.contains("scrollLineAccumulator.add(dy, consoleView.lineHeightPx())"),
            "付行口必须接累加器（唯一换算来源）",
        )
        assertTrue(ma.contains("scrollLineReset = { scrollLineAccumulator.reset() }"), "清零头口必须接累加器")
        assertTrue(ma.contains("consoleView.resetScrollAccumulator()"), "按下必须先清零头")
        assertTrue(
            ma.contains("consoleView.scrollByPixels(event.y - lastY, consoleView.lineHeightPx())"),
            "拖动只交裸位移（正 = 回看更早，不许取负）",
        )
    }
}
