package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长文块的左竖条**不得再走 IntrinsicSize** —— 上报端点 `ca3cc3bd` 的回归哨兵。
 *
 * 背景：`ModImportUi` 的成功 / 失败块与设置页「借物表」块原本都是
 * `Row(fillMaxWidth().height(IntrinsicSize.Min))` + `Box(width).fillMaxHeight()` 竖条。
 * 三者都挂在外层 `verticalScroll` 的 Column 里，Compose 求 minIntrinsicHeight 时会以
 * minWidth=0 量文本：失败页的 message 是**编译错误全文**（动辄上万字符），按「每字一行」
 * 算出的高度会超过 Constraints 的 262143px 上限，抛
 * `IllegalArgumentException: Can't represent a width of 0 and height of 654491 in Constraints`
 * 当场崩掉整个导入页（0.2.486 真机 3 例 / 2 设备）。
 *
 * 修法 = 竖条改 `drawBehind` 按块高自绘，块高由内容自然决定；本闸钉住这两个文件不再出现
 * `IntrinsicSize`、且竖条自绘仍在。判据是纯 JVM 源码文本（不实例化 Android / Compose），
 * 源码定位口径同 `SettingsZoneShapeTest`。
 */
class LongTextBarShapeTest {

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    /** 去掉整行注释后的可执行源码（KDoc / 行注释里出现 `IntrinsicSize` 只作解释，不算违例）。 */
    private fun codeOf(name: String): String =
        sourceOf(name).lineSequence()
            .filterNot {
                val t = it.trimStart()
                t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
            }
            .joinToString("\n")

    @Test
    fun `长文块的竖条走 drawBehind 而不是 IntrinsicSize`() {
        for (name in listOf("ModImportUi.kt", "SettingsActivity.kt")) {
            val code = codeOf(name)
            assertFalse(
                "$name 又出现了 IntrinsicSize：长文块走内在高度会在 verticalScroll 里" +
                    "按 minWidth=0 量出超 262143px 的高度并崩溃（见类 KDoc 的 ca3cc3bd）。",
                code.contains("IntrinsicSize"),
            )
            assertTrue(
                "$name 里找不到 drawBehind 竖条：左竖条必须按块高自绘，别改回 Box + fillMaxHeight。",
                code.contains(".drawBehind {"),
            )
        }
    }
}
