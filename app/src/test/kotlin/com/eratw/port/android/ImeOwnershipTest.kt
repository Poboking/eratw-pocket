package com.eratw.port.android

import com.eratw.port.platform.input.ImeOwner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IME 单主（W4B A2）的纯函数与源码面判据。
 *
 * ShellUi 是 Compose 运行时组件，app 的纯 JVM 单测无法实例化，故照
 * InputBarImeInsetTest 的口径钉接线与结构：
 * - TAKEOVER ⇒ 输入条不建 OutlinedTextField（无焦点请求、无键盘弹出路径）；
 * - 提交按钮留在 Row 里、仍走既有 doSubmit → onSubmit 链；
 * - 全文件不得出现 requestFocus / FocusRequester / keyboard.show。
 */
class ImeOwnershipTest {

    private fun shellUiSource(): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/ShellUi.kt"),
            File("../app/src/main/kotlin/com/eratw/port/android/ShellUi.kt"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 ShellUi.kt（试了 src/main 与 ../app/src/main 两处）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    private fun mainActivitySource(): String {
        val file = File("src/main/kotlin/com/eratw/port/android/MainActivity.kt")
        require(file.isFile) { "找不到 MainActivity.kt（cwd=" + File("").absolutePath + "）" }
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    @Test
    fun `TAKEOVER 档跳过文本框其余档保留`() {
        assertFalse("TAKEOVER 不得建可获焦输入节点", inputBarTextFieldAllowed(ImeOwner.TAKEOVER))
        assertTrue("INPUT_BAR 是旧行为", inputBarTextFieldAllowed(ImeOwner.INPUT_BAR))
        assertTrue("NONE 不改变输入条行为", inputBarTextFieldAllowed(ImeOwner.NONE))
    }

    @Test
    fun `ShellState 缺省仍归输入条`() {
        val src = shellUiSource()
        assertTrue(
            "缺省值必须是 INPUT_BAR，否则关态不是旧行为",
            src.contains("var imeOwner: ImeOwner by mutableStateOf(ImeOwner.INPUT_BAR)"),
        )
    }

    @Test
    fun `调用点按 imeOwner 派发且文本框被闸门包住`() {
        val src = shellUiSource()
        assertTrue(
            "InputBar 调用点必须传推导结果",
            src.contains("textFieldAllowed = inputBarTextFieldAllowed(state.imeOwner)"),
        )
        assertTrue(
            "textFieldAllowed=false 时整块 OutlinedTextField 必须不建",
            src.contains("if (textFieldAllowed) {\n            OutlinedTextField("),
        )
    }

    @Test
    fun `全文件没有任何主动抢焦点或弹键盘路径`() {
        val src = shellUiSource()
        listOf("requestFocus", "FocusRequester", "keyboard.show", "showSoftInput").forEach { token ->
            assertFalse("ShellUi.kt 不得出现该 token（IME 单主：只由用户点输入框触发）", src.contains(token))
        }
    }

    /** MainActivity 侧接线：每帧推导必须早于 250ms 节流早退，且全局只有一处推导。 */
    @Test
    fun `MainActivity 在节流早退之前每帧推导 imeOwner`() {
        val src = mainActivitySource()
        val derive = src.indexOf("val imeOwner = ImeOwnerPolicy.of(")
        val throttle = src.indexOf("if (!waitPageChanged && now - optionScanAt < OPTION_SCAN_MS) return")
        assertTrue("找不到 imeOwner 推导点（宿主每帧推导，壳层只读）", derive >= 0)
        assertTrue("找不到 250ms 节流早退", throttle >= 0)
        assertTrue(
            "推导必须早于节流早退：放在后面会让键盘归属慢一拍（那一整段每帧早退）",
            derive < throttle,
        )
        assertEquals(
            "推导只许一处：多一处就是两个真值源",
            1,
            Regex("""ImeOwnerPolicy\.of\(""").findAll(src).count(),
        )
        assertTrue(
            "TAKEOVER 时必须收掉旧焦点，否则重组会把键盘弹回来",
            src.contains("if (imeOwner == ImeOwner.TAKEOVER) shell.inputFocused = false"),
        )
    }

    @Test
    fun `提交按钮仍在闸门之外`() {
        val src = shellUiSource()
        val gate = "if (textFieldAllowed) {\n            OutlinedTextField("
        val idx = src.indexOf(gate)
        assertTrue("闸门结构必须先找到", idx >= 0)
        val after = src.substring(idx)
        assertTrue(
            "文本框闸门收起后必须紧跟提交按钮（提交链不受闸门影响）",
            after.contains(
                "\n        }\n        Spacer(Modifier.width(8.dp))\n        Button(\n" +
                    "            onClick = { doSubmit() },",
            ),
        )
    }
}
