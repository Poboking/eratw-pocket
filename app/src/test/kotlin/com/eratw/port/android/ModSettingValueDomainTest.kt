package com.eratw.port.android

import com.kotera.port.core.patch.BoolSettingDeclaration
import com.kotera.port.core.patch.IntSettingDeclaration
import com.kotera.port.core.patch.StrSettingDeclaration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * per-mod 设置编辑的**取值域锚**（「已安装的 Mod」卡 → 条目详情 → Mod 设置区的值编辑）。
 *
 * 重排（`d2342e7a3`）把带设置编辑区的 Mod 卡整体迁进 Mod 档，但这一路的**值域校验**
 * （`validateSettingEdit`：整数按作者声明的 min/max 修正、非数字拒绝、非整数类型直通）
 * 此前没有任何单测 —— 反射式文案闸只覆盖文案，任何把 `coerceIn` 改成直通、把 `Fix`
 * 改成直接 `Commit` 的改法都编译全绿、真机上却能把越界值写进盘。
 *
 * 取值域的真源是 manifest 的作者声明（`IntSettingDeclaration.min/max`，task-4 的设计：
 * 每个 mod 自己声明区间，壳层不另定档位），与 `emuera.config` 的 `ConfigSpec.guiIntRange`
 * 是两套独立的值域（后者由 `SettingsModel.constraintOf` 管，`PortFactoryConfigTest` 已钉）。
 * 本类钉前者；两套都要求「越界不落盘、先修正再确认」同一条交互口径。
 */
class ModSettingValueDomainTest {

    private val zh = SettingsStrings.of(SettingsLanguage.ZH)

    private fun volumeDecl(min: Long? = 0L, max: Long? = 10L): IntSettingDeclaration =
        IntSettingDeclaration("cfg.volume", default = 5L, min = min, max = max, title = "音量")

    @Test
    fun `整数在声明区间内原样提交`() {
        val decl = volumeDecl()
        assertEquals(SettingEditOutcome.Commit("7"), validateSettingEdit(zh, decl, "7"))
        assertEquals("下边界原样提交", SettingEditOutcome.Commit("0"), validateSettingEdit(zh, decl, "0"))
        assertEquals("上边界原样提交", SettingEditOutcome.Commit("10"), validateSettingEdit(zh, decl, "10"))
        // 前后空白按 ConfigItem 口径 trim 后可解析。
        assertEquals(SettingEditOutcome.Commit("7"), validateSettingEdit(zh, decl, " 7 "))
    }

    @Test
    fun `越界先修正再确认_不直接落盘`() {
        val decl = volumeDecl()
        val below = validateSettingEdit(zh, decl, "-3")
        assertEquals("低于下限修正到 min", SettingEditOutcome.Fix("0", zh.modSettingClamped("0")), below)
        val above = validateSettingEdit(zh, decl, "999")
        assertEquals("高于上限修正到 max", SettingEditOutcome.Fix("10", zh.modSettingClamped("10")), above)
        // 文案要点名修正后的值（玩家得能照着改），且这是 Fix 不是 Commit（不自动写盘）。
        assertTrue("修正提示没点名修正值", (above as SettingEditOutcome.Fix).notice.contains("10"))
        assertTrue("修正提示应取域文案表", zh.modSettingClamped("10") == above.notice)
    }

    @Test
    fun `未声明区间的整数不设上下限`() {
        val open = volumeDecl(min = null, max = null)
        assertEquals(SettingEditOutcome.Commit("1234567890123"), validateSettingEdit(zh, open, "1234567890123"))
        assertEquals(SettingEditOutcome.Commit("-999999"), validateSettingEdit(zh, open, "-999999"))
        // 只声明一侧时，另一侧仍不设限。
        assertEquals(SettingEditOutcome.Commit("-5"), validateSettingEdit(zh, volumeDecl(min = null), "-5"))
        assertEquals(SettingEditOutcome.Commit("999999"), validateSettingEdit(zh, volumeDecl(max = null), "999999"))
    }

    @Test
    fun `非数字输入不提交而是回显修正`() {
        val decl = volumeDecl()
        val letters = validateSettingEdit(zh, decl, "abc")
        assertEquals(
            "非数字必须给「请输入整数」而不是落盘",
            SettingEditOutcome.Fix("abc", zh.modSettingInvalidInt),
            letters,
        )
        // 小数 / 科学计数法同样不是整数。
        assertTrue("小数不该被当成整数", validateSettingEdit(zh, decl, "1.5") is SettingEditOutcome.Fix)
        assertTrue("空串不该被当成整数", validateSettingEdit(zh, decl, "") is SettingEditOutcome.Fix)
        assertFalse("非数字不得走 Commit", letters is SettingEditOutcome.Commit)
    }

    @Test
    fun `非整数类型原样提交`() {
        val bool = BoolSettingDeclaration("cfg.auto", default = true, title = "自动")
        assertEquals("布尔值不做数值区间校验", SettingEditOutcome.Commit("false"), validateSettingEdit(zh, bool, "false"))
        val text = StrSettingDeclaration("cfg.name", default = "x", title = "名称")
        assertEquals("字符串不被当数字截断", SettingEditOutcome.Commit("任意 文本"), validateSettingEdit(zh, text, "任意 文本"))
    }
}
