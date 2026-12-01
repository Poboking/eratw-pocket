package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 声明式渲染接管清单的纯逻辑钉子（RENDER-OPEN，2026-11-29）。
 *
 * 排序 / 名册覆盖 / 筛选 / 摘要全在 RenderOpenManage，卡片只负责画 —— 所以这些规则不需要
 * Compose 就能钉住。重点三条：
 * 1. **名册是唯一权威**：行里带的 enabled 只当缺省，覆盖后以名册为准（否则玩家关不掉）；
 * 2. **排序稳定**：同 id 多 owner 各报一条时保持输入顺序，重组时列表不跳动；
 * 3. **摘要不受筛选影响**：徽标报总数，不是这一屏可见条数。
 */
class RenderOpenManageModelTest {

    private fun row(
        id: String,
        active: Int = 0,
        conflict: Int = 0,
        tombstone: Int = 0,
        enabled: Boolean = true,
    ): RenderOpenRow = RenderOpenRow(
        packageId = id,
        activeClaims = active,
        conflictCount = conflict,
        tombstonedCount = tombstone,
        enabled = enabled,
    )

    @Test
    fun `缺省行 全开 零计数`() {
        val r = RenderOpenRow(packageId = "a")
        assertTrue(r.enabled)
        assertEquals(0, r.activeClaims)
        assertFalse(r.hasActive)
        assertFalse(r.hasConflict)
        assertFalse(r.hasTombstone)
    }

    @Test
    fun `排序按包名升序 同 id 多 owner 保持输入顺序`() {
        val rows = listOf(
            row("com.z", active = 1),
            row("com.a", active = 2),
            row("com.m", active = 3),
        )
        assertEquals(listOf("com.a", "com.m", "com.z"), RenderOpenManage.sort(rows).map { it.packageId })

        val sameId = listOf(row("dup", active = 1), row("dup", active = 9), row("aaa", active = 5))
        assertEquals(
            "同 id 保序（稳定排序），否则同屏两条读数会互换",
            listOf("aaa", "dup", "dup"),
            RenderOpenManage.sort(sameId).map { it.packageId },
        )
        assertEquals(
            listOf(1, 9),
            RenderOpenManage.sort(sameId).filter { it.packageId == "dup" }.map { it.activeClaims },
        )
    }

    @Test
    fun `名册覆盖行的 enabled 行内值只当缺省`() {
        val rows = listOf(row("a", enabled = true), row("b", enabled = false))
        val merged = RenderOpenManage.withEnabled(rows, setOf("a", "c"))
        assertEquals(listOf(false, true), merged.map { it.enabled })
        assertEquals("未在名册里的一律算开", true, merged[1].enabled)
    }

    @Test
    fun `筛选 五个档位逐条`() {
        val rows = RenderOpenManage.withEnabled(
            listOf(
                row("active.on", active = 1),
                row("active.off", active = 1),
                row("idle.on", active = 0),
                row("conflict", active = 2, conflict = 1),
                row("tombstone", active = 0, tombstone = 1),
            ),
            setOf("active.off"),
        )
        assertEquals(5, RenderOpenManage.filter(rows, RenderOpenFilter.ALL).size)
        assertEquals(
            listOf("active.on", "conflict"),
            RenderOpenManage.filter(rows, RenderOpenFilter.ACTIVE).map { it.packageId },
        )
        assertEquals(
            listOf("conflict"),
            RenderOpenManage.filter(rows, RenderOpenFilter.CONFLICT).map { it.packageId },
        )
        assertEquals(
            listOf("tombstone"),
            RenderOpenManage.filter(rows, RenderOpenFilter.TOMBSTONED).map { it.packageId },
        )
        assertEquals(
            listOf("active.off"),
            RenderOpenManage.filter(rows, RenderOpenFilter.OFF).map { it.packageId },
        )
    }

    @Test
    fun `visible 先覆盖再筛选再排序`() {
        val rows = listOf(
            row("z.off", active = 1),
            row("b.idle", active = 0),
            row("a.on", active = 1),
        )
        assertEquals(
            listOf("a.on", "b.idle", "z.off"),
            RenderOpenManage.visible(rows, emptySet()).map { it.packageId },
        )
        assertEquals(
            "缺省档 ALL：关掉的包也留在清单里（开关得看得见，才关得回来）",
            listOf("a.on", "b.idle", "z.off"),
            RenderOpenManage.visible(rows, setOf("z.off")).map { it.packageId },
        )
        assertEquals(
            listOf(true, true, false),
            RenderOpenManage.visible(rows, setOf("z.off")).map { it.enabled },
        )
        assertEquals(
            listOf("z.off"),
            RenderOpenManage.visible(rows, setOf("z.off"), RenderOpenFilter.OFF).map { it.packageId },
        )
    }

    @Test
    fun `摘要计数 按覆盖后全量算 不受筛选影响`() {
        val rows = listOf(
            row("a", active = 1),
            row("b", active = 0, conflict = 1),
            row("c", active = 0, tombstone = 1),
            row("d", active = 0),
        )
        val s = RenderOpenManage.summarize(rows, setOf("d"))
        assertEquals(4, s.total)
        assertEquals(3, s.enabled)
        assertEquals(1, s.disabled)
        assertEquals(1, s.active)
        assertEquals(1, s.conflicted)
        assertEquals(1, s.tombstoned)
    }

    @Test
    fun `空清单 零摘要 且不抛`() {
        assertTrue(RenderOpenManage.visible(emptyList(), emptySet()).isEmpty())
        val s = RenderOpenManage.summarize(emptyList(), emptySet())
        assertEquals(0, s.total + s.enabled + s.disabled + s.active + s.conflicted + s.tombstoned)
    }

    @Test
    fun `名册里的包不在清单里也不影响别人`() {
        val rows = listOf(row("a", active = 1), row("b", active = 1))
        val visible = RenderOpenManage.visible(rows, setOf("ghost.package"))
        assertEquals(2, visible.size)
        assertTrue(visible.all { it.enabled })
    }
}
