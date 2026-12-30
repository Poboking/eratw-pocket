package com.kotera.port.render.canvas

import com.kotera.port.render.HitTarget
import com.kotera.port.render.RunKind
import com.kotera.port.render.displaylist.DrawCmd
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 出帧口的焦点换色（`CanvasConsoleView.kt` 的 `focusForeCommands`）。
 *
 * 钉的是「Android 的 wgpu 帧也带焦点色」这条**接线**，不是判定规则本身（规则唯一来源是
 * `ScreenComposer.focusForeRgb`，另在 `:render`／`:render-ir` 有独立用例）：
 *
 * 1. 命中按钮段 → `fore` 换成 `focusFore`；同行邻居、正文段、别的行一个都不动；
 * 2. 换色只换**颜色**：行/列区间/背色/样式/kind/字形表逐字段不变，命令表长度与顺序不变，
 *    原表（逐帧复用缓冲）不被就地改写 —— 几何、z 序、命中表都在这条线的下游，任一被动都会红；
 * 3. 无高亮 ⇒ 原样返回同一个列表实例（零分配；这条同时证明「没高亮时帧不会多出焦点色」）。
 */
class FocusForeCommandsTest {

    /** 按钮字色与焦点色都取与正文可辨的值：焦点色用官方默认 `Config.FocusColor`。 */
    private val bodyFore = 0xE8E8E8
    private val buttonFore = 0x9CDCFE
    private val focusFore = 0xFFFF00

    private fun cmd(
        row: Int,
        colStart: Int,
        colEnd: Int,
        fore: Int,
        kind: RunKind = RunKind.BUTTON,
    ): DrawCmd = DrawCmd(
        row = row,
        colStart = colStart,
        colEnd = colEnd,
        fore = fore,
        back = null,
        styleMask = 0,
        kind = kind,
        glyphs = emptyList(),
    )

    /** 一屏三段的现场：`[4] 持ち物`（0..10）+ 间隔正文（10..13）+ `[5] ステータス`（13..27）。 */
    private fun commands(): List<DrawCmd> = listOf(
        cmd(0, 0, 10, buttonFore),
        cmd(0, 10, 13, bodyFore, RunKind.TEXT),
        cmd(0, 13, 27, buttonFore),
    )

    @Test
    fun focused_button_segment_gets_focus_fore() {
        val source = commands()
        val out = focusForeCommands(source, HitTarget(0, 13, 27, 5))

        assertEquals(focusFore, out[2].fore, "命中段必须换成 focusFore")
        assertEquals(buttonFore, out[0].fore, "同行邻居按钮不许跟着换色")
        assertEquals(bodyFore, out[1].fore, "正文段不许换色")
        assertEquals(3, out.size, "命令条数不许变")
    }

    @Test
    fun untouched_entries_are_the_same_instances() {
        val source = commands()
        val out = focusForeCommands(source, HitTarget(0, 13, 27, 5))

        assertSame(source[0], out[0], "未命中段必须原样复用（不重建、不动纸面）")
        assertSame(source[1], out[1], "未命中段必须原样复用（不重建、不动纸面）")
        assertTrue(source[2].fore == buttonFore, "原表（逐帧复用缓冲）不许被就地改写")
    }

    @Test
    fun recolor_changes_only_fore() {
        val source = commands()
        val before = source[2]
        val after = focusForeCommands(source, HitTarget(0, 13, 27, 5))[2]

        assertEquals(before.row, after.row)
        assertEquals(before.colStart, after.colStart)
        assertEquals(before.colEnd, after.colEnd)
        assertEquals(before.back, after.back)
        assertEquals(before.styleMask, after.styleMask)
        assertEquals(before.kind, after.kind)
        assertEquals(before.glyphs, after.glyphs)
        assertEquals(before.graphic, after.graphic)
        assertEquals(before.focusFore, after.focusFore)
    }

    @Test
    fun body_run_covering_the_same_columns_keeps_its_fore() {
        // kind 闸：同列区间但不是按钮段（正文里恰好与命中区间重叠）不许换色。
        val source = listOf(cmd(0, 0, 10, buttonFore), cmd(0, 10, 13, bodyFore, RunKind.TEXT))
        val out = focusForeCommands(source, HitTarget(0, 10, 13, 5))
        assertEquals(bodyFore, out[1].fore, "非按钮段不许换焦点色")
    }

    @Test
    fun focus_on_another_row_does_not_recolor() {
        val source = commands()
        val out = focusForeCommands(source, HitTarget(1, 13, 27, 5))
        assertEquals(buttonFore, out[2].fore, "行号不同的焦点不许命中本行")
    }

    @Test
    fun without_focus_the_same_list_is_returned() {
        val source = commands()
        assertSame(source, focusForeCommands(source, null), "无高亮时必须零分配、原样出帧")
    }
}
