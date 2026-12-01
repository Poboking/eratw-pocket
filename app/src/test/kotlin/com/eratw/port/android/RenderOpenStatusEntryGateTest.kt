package com.eratw.port.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「混合界面总开关关 ⇒ 不渲染空态卡」的门控钉子（HYB-W4B-B5）。
 *
 * 口径来自 [RenderOpenStatusEntry] 的三态语义：null = 无账本 / 总开关关 ⇒ 卡片整块不渲染
 * （[RenderOpenManageCard] 首行 `if (rows == null) return`，空态卡也在这条 return 之后）；
 * 空列表 = 装了口子但本局没有包申请接管 ⇒ 卡片保留、内部画空态。
 *
 * 门控本体是 [RenderOpenStatusEntry.gatedRows]（MainActivity 装配期只一行 install，壳层不做判断分支），
 * 所以这三条语义不需要 Compose / Robolectric 就能钉住。
 */
class RenderOpenStatusEntryGateTest {

    /** 认主身份：每个用例一份，@After 按它摘口子，避免污染同 JVM 里的其它用例。 */
    private val owner = Any()

    @After
    fun tearDown() {
        RenderOpenStatusEntry.uninstall(owner)
    }

    @Test
    fun `关态 provider 返回 null 读数口为 null`() {
        RenderOpenStatusEntry.install(owner) { null }
        assertNull(RenderOpenStatusEntry.read())
    }

    @Test
    fun `开态 provider 返回空列表 读数口非 null 空态保留`() {
        RenderOpenStatusEntry.install(owner) { emptyList() }
        val rows = RenderOpenStatusEntry.read()
        assertNotNull(rows)
        assertTrue(requireNotNull(rows).isEmpty())
    }

    @Test
    fun `gatedRows 关态返回 null 且不调用取数 lambda`() {
        var calls = 0
        RenderOpenStatusEntry.install(owner) {
            RenderOpenStatusEntry.gatedRows(false) {
                calls++
                listOf(RenderOpenRow(packageId = "example.hud_decor"))
            }
        }
        assertNull(RenderOpenStatusEntry.read())
        assertEquals("关态不得触碰控制器取快照", 0, calls)
    }

    @Test
    fun `gatedRows 开态原样透传 provider 三态`() {
        var calls = 0
        RenderOpenStatusEntry.install(owner) {
            RenderOpenStatusEntry.gatedRows(true) {
                calls++
                emptyList()
            }
        }
        val rows = RenderOpenStatusEntry.read()
        assertNotNull("开态空列表必须非 null（卡片保留、画空态）", rows)
        assertTrue(requireNotNull(rows).isEmpty())
        assertEquals(1, calls)
        assertNull("开态下 provider 自己报无账本时仍是 null", RenderOpenStatusEntry.gatedRows(true) { null })
    }
}
