package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页重排（`d2342e7a3`，2026-11-26）之后补的**三语计数闸**：分区标签、Mod 档组标题、
 * 「已安装的 Mod」与「口上包管理」两张卡的玩家面文案。
 *
 * 既有的反射完整性用例（`SettingsStringsTest.每条文案三种语言都非空且占位符一致`）只保证
 * 「三档都非空 + 占位符一致」：把英文抄成中文、或整条改错，它照样绿。`AGENTS.md` §6.2 要求
 * 域文案表的增删同步更新形状闸的计数 —— 重排这一波改了 `modGroupSubtitle` 却没有任何
 * 点名清单钉住这几个字段，本类补上：**条目数、逐条三语非空、可译条目三语互不重复、
 * 关键句逐字钉住**。改表不改这里 = 验收红（有意）。
 */
class SettingsZoneCopyGateTest {

    private val all = SettingsLanguage.entries.map { SettingsStrings.of(it) }

    // ------------------------------------------------------------------
    // 1. 分区标签 + Mod 档组标题/说明
    // ------------------------------------------------------------------

    @Test
    fun `分区标签与 Mod 档组标题三语钉住`() {
        // 条目点名清单：四档标签 + Mod 档组标题/说明（现有 6 条）。
        val keys: List<Pair<String, (SettingsStrings) -> String>> = listOf(
            "zonePortTab" to { s: SettingsStrings -> s.zonePortTab },
            "zoneEngineTab" to { s: SettingsStrings -> s.zoneEngineTab },
            "zoneModTab" to { s: SettingsStrings -> s.zoneModTab },
            "zoneAboutTab" to { s: SettingsStrings -> s.zoneAboutTab },
            "modGroupTitle" to { s: SettingsStrings -> s.modGroupTitle },
            "modGroupSubtitle" to { s: SettingsStrings -> s.modGroupSubtitle },
        )
        assertEquals("分区/组标题条目数变了（现有 6 条）", 6, keys.size)
        keys.forEach { (name, getter) ->
            all.map(getter).forEach { assertTrue("$name 有一档空文案", it.isNotEmpty()) }
        }

        // 档名是专名：zh 与 ja 同形是允许的，逐字钉住而不是断言三语互异。
        assertEquals("移植版", all[0].zonePortTab)
        assertEquals("Features", all[1].zonePortTab)
        assertEquals("移植版", all[2].zonePortTab)
        assertEquals("原版引擎", all[0].zoneEngineTab)
        assertEquals("Engine", all[1].zoneEngineTab)
        assertEquals("原版", all[2].zoneEngineTab)
        assertEquals("Mod", all[0].zoneModTab)
        assertEquals("Mods", all[1].zoneModTab)
        assertEquals("Mod", all[2].zoneModTab)
        assertEquals("关于", all[0].zoneAboutTab)
        assertEquals("About", all[1].zoneAboutTab)
        assertEquals("情報", all[2].zoneAboutTab)

        // 组标题/说明是可译文案：三语互不重复（漏翻会退化成同值）。
        assertEquals("Mod 档组标题三语重复", 3, all.map { it.modGroupTitle }.distinct().size)
        assertEquals("Mod 档组说明三语重复", 3, all.map { it.modGroupSubtitle }.distinct().size)
        assertEquals("Mod 与素材", all[0].modGroupTitle)
        assertEquals("Mods & assets", all[1].modGroupTitle)
        assertEquals("Mod と素材", all[2].modGroupTitle)

        // 重排后组说明的产品口径（d2342e7a3 改写）：三件事都得点名 —— 已装 Mod 的启停/卸载/诊断，
        // 以及素材包、口上补丁、Mod 市场的入口。漏一件玩家就会以为本档只干一件事。
        assertTrue("中文组说明没点诊断", all[0].modGroupSubtitle.contains("诊断"))
        assertTrue("中文组说明没点素材入口", all[0].modGroupSubtitle.contains("素材"))
        assertTrue("中文组说明没点口上入口", all[0].modGroupSubtitle.contains("口上"))
        assertTrue("中文组说明没点市场入口", all[0].modGroupSubtitle.contains("市场"))
        assertTrue("英文组说明没点诊断", all[1].modGroupSubtitle.contains("diagnose"))
        assertTrue("英文组说明没点素材入口", all[1].modGroupSubtitle.contains("asset"))
        assertTrue("英文组说明没点市场入口", all[1].modGroupSubtitle.contains("market"))
        assertTrue("日文组说明没点诊断", all[2].modGroupSubtitle.contains("診断"))
        assertTrue("日文组说明没点素材入口", all[2].modGroupSubtitle.contains("素材"))
        assertTrue("日文组说明没点市场入口", all[2].modGroupSubtitle.contains("マーケット"))
    }

    // ------------------------------------------------------------------
    // 2. 「已安装的 Mod」+「口上包管理」两张卡的点名清单
    // ------------------------------------------------------------------

    @Test
    fun `Mod 管理与口上包文案三语计数齐备`() {
        // 条目点名清单：重排波及的两张卡（15 条静态文案）。改名 / 漏档 / 只补一种语言都在这里红。
        val keys: List<Pair<String, (SettingsStrings) -> String>> = listOf(
            "modManageTitle" to { s: SettingsStrings -> s.modManageTitle },
            "modManageEmpty" to { s: SettingsStrings -> s.modManageEmpty },
            "modManageHint" to { s: SettingsStrings -> s.modManageHint },
            "modManageExpandHint" to { s: SettingsStrings -> s.modManageExpandHint },
            "modManageToggleFailed" to { s: SettingsStrings -> s.modManageToggleFailed },
            "modManageUninstall" to { s: SettingsStrings -> s.modManageUninstall },
            "modManageDisabledTag" to { s: SettingsStrings -> s.modManageDisabledTag },
            "kojoManageTitle" to { s: SettingsStrings -> s.kojoManageTitle },
            "kojoManageHint" to { s: SettingsStrings -> s.kojoManageHint },
            "kojoManageEmpty" to { s: SettingsStrings -> s.kojoManageEmpty },
            "kojoManageOverrideListTitle" to { s: SettingsStrings -> s.kojoManageOverrideListTitle },
            "kojoManageOverrideNone" to { s: SettingsStrings -> s.kojoManageOverrideNone },
            "kojoManageUninstallConfirmTitle" to { s: SettingsStrings -> s.kojoManageUninstallConfirmTitle },
            "kojoManageUninstallConfirmOk" to { s: SettingsStrings -> s.kojoManageUninstallConfirmOk },
            "kojoManageUninstallConfirmCancel" to { s: SettingsStrings -> s.kojoManageUninstallConfirmCancel },
        )
        assertEquals("Mod/口上管理文案条目数变了（现有 15 条）", 15, keys.size)
        keys.forEach { (name, getter) ->
            val texts = all.map(getter)
            texts.forEach { assertTrue("$name 有一档空文案", it.isNotEmpty()) }
            assertEquals("$name 三语重复（漏翻会退化成同值）", 3, texts.distinct().size)
        }

        // 关键读数逐字钉住（换词 / 漏翻在这里红）。
        assertEquals("已安装的 Mod", all[0].modManageTitle)
        assertEquals("Installed mods", all[1].modManageTitle)
        assertEquals("インストール済み Mod", all[2].modManageTitle)
        assertEquals("还没有安装任何 Mod。", all[0].modManageEmpty)
        assertEquals("No mods installed yet.", all[1].modManageEmpty)
        assertEquals("卸载", all[0].modManageUninstall)
        assertEquals("Uninstall", all[1].modManageUninstall)
        assertEquals("アンインストール", all[2].modManageUninstall)
        assertEquals("已停用", all[0].modManageDisabledTag)
        assertEquals("disabled", all[1].modManageDisabledTag)
        assertEquals("無効", all[2].modManageDisabledTag)
        assertEquals("口上包管理", all[0].kojoManageTitle)
        assertEquals("Installed kojo packs", all[1].kojoManageTitle)
        assertEquals("口上パック管理", all[2].kojoManageTitle)

        // Mod 列表说明句讲「改完要重开一局」与「开关的对象」；口上卡说明句讲无感卸载口径。
        val restartWord = listOf("重开一局", "Restart the game", "ゲーム再起動")
        val toggleWord = listOf("开关", "Toggle", "オン・オフ")
        val hotWord = listOf("下一回合", "next turn", "次のターン")
        all.forEachIndexed { i, t ->
            assertTrue("${t.lang.stored} Mod 列表说明丢了重开口径", t.modManageHint.contains(restartWord[i]))
            assertTrue("${t.lang.stored} Mod 列表说明没讲开关对象", t.modManageHint.contains(toggleWord[i]))
            assertTrue("${t.lang.stored} 口上说明丢了无感卸载口径", t.kojoManageHint.contains(hotWord[i]))
        }
    }

    @Test
    fun `口上包参数化句式三语逐字钉住且不留槽位`() {
        // 四条带参数的读数：计数行、覆盖计数、导入时间格式、卸载确认正文。
        assertEquals("已导入 3 个口上包", all[0].kojoManageCount(3))
        assertEquals("3 kojo pack(s) imported", all[1].kojoManageCount(3))
        assertEquals("口上パック 3 件", all[2].kojoManageCount(3))
        assertEquals("覆盖本体函数 3 个", all[0].kojoManageOverrideCount(3))
        assertEquals("3 original function(s) overridden", all[1].kojoManageOverrideCount(3))
        assertEquals("本体関数 3 件を上書き", all[2].kojoManageOverrideCount(3))
        assertEquals("导入于 {0}", all[0].kojoManageImportedAtFormat)
        assertEquals("imported at {0}", all[1].kojoManageImportedAtFormat)
        assertEquals("導入日時：{0}", all[2].kojoManageImportedAtFormat)
        assertEquals(
            "卸载「口上甲」？该口上对本体的覆盖将恢复为原版，本包设置与数据一并删除。",
            all[0].kojoManageUninstallConfirm("口上甲"),
        )
        assertEquals(
            "Uninstall \"口上甲\"? The original lines it overrode will be restored, " +
                "and this pack's settings and data will be removed.",
            all[1].kojoManageUninstallConfirm("口上甲"),
        )
        assertEquals(
            "「口上甲」を削除しますか？上書きしていた本体の口上は元に戻り、このパックの設定とデータも削除されます。",
            all[2].kojoManageUninstallConfirm("口上甲"),
        )
        // 灌数后不许残留槽位（fill 单趟替换的自检；占位符一致性另由反射闸管）。
        all.forEach { t ->
            val line = t.kojoManageUninstallConfirm("口上甲")
            assertFalse("${t.lang.stored} 的卸载确认有槽位残留：$line", line.contains("{"))
        }
    }
}
