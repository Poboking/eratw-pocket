package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页**档位形状闸**（2026-11-26 `d2342e7a3` 重排之后补的哨兵）。
 *
 * 背景：那一笔把「已安装的 Mod / 运行概览 / 运行诊断 / 诊断导出 / 代码包信任 / 代码包概览 /
 * 加载顺序」七张卡从「移植版」档整体迁进「Mod 与素材」档，并给两张长卡加了折叠标题。
 * 迁移当次的定向单测（`SettingsStrings` / `SettingsLayout` / `SettingsListPolicy` 等）只钉
 * 文案与纯函数，**没有任何用例钉「哪张卡在哪一档、以什么相对顺序出现」** —— 因此后续任一
 * 重构把卡挪回 PORT、在 PORT 里留一份副本、或给 `item(key)` 复制一个同名 key，都不会报红，
 * 只会在真机上表现为「两张一样的卡」或「Mod 档缺了一块」。本类堵这个洞。
 *
 * 判据全部取自 [SettingsActivity] 的四档 `when (zone)` 分支源码（纯 JVM 文本，不实例化
 * Android Activity）。清单是**有意枚举**的：新增 / 移动 / 删除设置卡时同步改这里，属于
 * 有意的红（与 `AGENTS.md` §6.2 的条目点名清单同一口径）。
 */
class SettingsZoneShapeTest {

    // ------------------------------------------------------------------
    // 源码定位（工作目录随 gradle 入口变：候选口径同 SettingsWindowAssemblyTest）
    // ------------------------------------------------------------------

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        // 工作树是 CRLF；切片谓词按 \n 写，先归一。
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    private val settings: String = sourceOf("SettingsActivity.kt")

    /**
     * 取四档 `when (zone)` 里某一档的分支正文。
     *
     * 文件里有两处 `when (zone)`：一处是 `zoneTabLabel`（四行映射，在文件更早处），
     * 设置屏那一处是最后一个，从它开始切。最后一个分支（ABOUT）没有后续分支标记，
     * 以 `when` 之后正文共用的 `item(key = "restore-defaults")` 作右边界。
     */
    private fun zoneBlock(zone: String): String {
        val screenWhen = settings.lastIndexOf("when (zone) {")
        assertTrue("SettingsActivity 里找不到设置屏的四档 when (zone)", screenWhen >= 0)
        val body = settings.substring(screenWhen)
        val start = body.indexOf("SettingsZone.$zone -> {")
        assertTrue("四档分支里找不到 $zone", start >= 0)
        val following = ZONES
            .map { body.indexOf("SettingsZone.$it -> {") }
            .filter { it > start }
        val restore = body.indexOf("item(key = \"restore-defaults\"")
        assertTrue("四档之后的 restore-defaults 卡不见了（切片右边界失效）", restore > start)
        val end = (following + restore).minOrNull()
            ?: error("四档分支的右边界算不出来")
        return body.substring(start, end)
    }

    /** 分支里出现的 `item(key = "…")`，按出现顺序。 */
    private fun itemKeys(block: String): List<String> =
        Regex("""item\(key = "([^"]+)"""").findAll(block).map { it.groupValues[1] }.toList()

    // ------------------------------------------------------------------
    // 1. 四档枚举 / 缺省档 / 标签映射
    // ------------------------------------------------------------------

    @Test
    fun `四档枚举与缺省档保持移植版优先`() {
        val enumAt = settings.indexOf("private enum class SettingsZone(")
        assertTrue("找不到 SettingsZone 枚举", enumAt >= 0)
        val enumBody = settings.substring(enumAt).substringBefore("companion object")
        val order = ZONES.map { enumBody.indexOf("    $it(") }
        order.forEachIndexed { i, at ->
            assertTrue("SettingsZone 缺第 $i 档 ${ZONES[i]}（或写法变了）", at >= 0)
            if (i > 0) {
                assertTrue("SettingsZone 档序变了：${ZONES[i - 1]} 必须排在 ${ZONES[i]} 之前", order[i - 1] < at)
            }
        }
        assertTrue(
            "缺省档必须仍是 PORT（`val DEFAULT: SettingsZone = PORT`）：绝大多数玩家进设置页只为这一档",
            settings.contains("val DEFAULT: SettingsZone = PORT"),
        )
        // 标签映射：每一档都必须映射到自己的三语文案字段（删一档 / 换字段都在这里红）。
        val expectedLabels = mapOf(
            "PORT" to "zonePortTab",
            "ENGINE" to "zoneEngineTab",
            "MOD" to "zoneModTab",
            "WORKSHOP" to "zoneWorkshopTab",
            "ABOUT" to "zoneAboutTab",
        )
        expectedLabels.forEach { (zone, field) ->
            assertTrue(
                "zoneTabLabel 里 $zone 没有接到 text.$field",
                settings.contains("SettingsZone.$zone -> $field"),
            )
        }
    }

    // ------------------------------------------------------------------
    // 2. 档位归属：七张 Mod 卡只在 MOD 档，PORT 档不再留
    // ------------------------------------------------------------------

    @Test
    fun `Mod 管理卡只在 Mod 档出现且 PORT 档不残留`() {
        val port = zoneBlock("PORT")
        val mod = zoneBlock("MOD")
        val movedCards = listOf(
            "ui-mod-manage",
            "ui-mod-runtime-overview",
            "ui-mod-diagnostics",
            "ui-mod-diagnostic-export",
            "ui-mod-trust",
            "ui-mod-code-overview",
            "ui-mod-package-order",
            "mod-import",
            "kojo-manage",
            "plugin-policy",
        )
        movedCards.forEach { key ->
            // 只匹到 key 字面量为止：`mod-header` / `mod-import` 这类 item 还带 `span = …` 尾参。
            assertTrue("Mod 档缺卡：$key（d2342e7a3 的七张 Mod 卡必须留在 Mod 档）", mod.contains("item(key = \"$key\""))
            assertFalse("PORT 档残留了 $key：重排后 Mod 管理只归 Mod 档", port.contains("item(key = \"$key\""))
        }
        // 卡体组件也不许在 PORT 分支里被调用（防止换个 key 把卡搬回去）。
        val modOnlyCards = listOf(
            "ModManageCard(",
            "ModRuntimeOverviewCard(",
            "ModDiagnosticsCard(",
            "ModDiagnosticExportCard(",
            "ModTrustCard(",
            "ModCodeOverviewCard(",
            "ModPackageOrderCard(",
            "KojoManageCard(",
            "ModImportCard(",
        )
        // 工坊入口整链摘除（2026-12-04 迁独立标签档）：入口卡与概览读数不许以任何形式回流设置网格。
        assertFalse("MarketEntryCard 还留在页面里：工坊已迁为标签档，入口卡应整块删除", settings.contains("MarketEntryCard("))
        assertFalse("market-entry item 还在：工坊入口卡应随迁档删除", settings.contains("item(key = \"market-entry\""))
        modOnlyCards.forEach { card ->
            assertFalse("PORT 档还在渲染 $card：重排后它只属于 Mod 档", port.contains(card))
            assertTrue("Mod 档没有渲染 $card：卡被整块摘掉了？", mod.contains(card))
        }
    }

    // ------------------------------------------------------------------
    // 3. 卡序：两档的 item 顺序都是玩家可见的信息架构
    // ------------------------------------------------------------------

    @Test
    fun `PORT 档卡序固定`() {
        assertEquals(
            // 2026-12-04 PLUGIN-SPLIT-1：官方玩法（HIMERA）的档位面板已随机制迁出引擎，
            // 移植版 PORT 档不再有它；这条闸只拦「没打招呼的重排」，故清单同步删除该条目。
            "PORT 档的卡序变了（重排后的信息架构：存档 → 应用偏好（语言）→ 字号/画面 → 右栏/快捷 → 启动/维护 → 诊断）",
            listOf(
                "save-group-header",
                "save-import",
                "save-export",
                "ui-prefs-header",
                "language",
                "theme",
                "display-group-header",
                "ui-font",
                "ui-portrait-font",
                "ui-control",
                "ui-render-open",
                "ui-content-margin",
                "rail-group-header",
                "ui-rail-filter",
                "ui-rail-pinned",
                "ui-quick-macro",
                "launch-group-header",
                "ui-launch",
                "ui-advanced",
                "ui-diag",
            ),
            itemKeys(zoneBlock("PORT")),
        )
    }

    @Test
    fun `Mod 档卡序固定`() {
        // 2026-12-04 UI 收口定稿：功能卡在前（已装列表 → 补丁导入 → 三张素材卡 → 口上），
        // 低频技术项整组收进「高级与技术诊断」披露头（默认收起），工坊入口不再进本档列表。
        assertEquals(
            "Mod 档的卡序变了（功能卡 → 高级披露头 → 高级组内七卡 + 插件策略）",
            listOf(
                "mod-header",
                "ui-mod-manage",
                "mod-import",
                "resource-pack-background",
                "resource-pack-bgm",
                "resource-pack-archive",
                "kojo-manage",
                "mod-advanced-header",
                "ui-mod-runtime-overview",
                "ui-mod-diagnostics",
                "ui-mod-diagnostic-export",
                "ui-mod-player-diagnostics",
                "ui-mod-trust",
                "ui-mod-code-overview",
                "ui-mod-package-order",
                "plugin-policy",
            ),
            itemKeys(zoneBlock("MOD")),
        )
    }

    // ------------------------------------------------------------------
    // 4. item(key) 全页唯一：复制卡片的直接症状就是同名 key 出现两次
    // ------------------------------------------------------------------

    @Test
    fun `每个 item 的 key 全页唯一`() {
        val all = itemKeys(settings)
        assertTrue("只解析到 ${all.size} 个 item(key)，页面结构变了吗？", all.size >= 40)
        val duplicates = all.groupingBy { it }.eachCount().filterValues { it > 1 }
        assertTrue(
            "同一个 item key 出现了多次（复制卡片 / 漏改 key）：$duplicates",
            duplicates.isEmpty(),
        )
    }

    // ------------------------------------------------------------------
    // 5. 折叠接线：Mod 档功能卡统一默认折叠、标题行与正文可见性绑同一状态
    // ------------------------------------------------------------------

    @Test
    fun `长卡折叠接线仍在且默认收起`() {
        // 2026-12-04 UI 收口：玩家面默认只看卡标题，正文点开才出（rememberSaveable 记住选择）。
        val ui = sourceOf("ModManageUi.kt")
        assertTrue(
            "Mod 列表卡折叠态必须默认收起（玩家指令：所有功能卡统一默认折叠）",
            ui.contains("var expanded by rememberSaveable { mutableStateOf(false) }"),
        )
        assertTrue(
            "折叠标题必须接到 text.modManageTitle 与同一 expanded 状态",
            ui.contains("CollapsibleHeading(") &&
                ui.contains("title = text.modManageTitle,") &&
                ui.contains("onToggle = { expanded = !expanded },"),
        )
        // 正文可见性必须绑同一个 expanded：换一个变量就会出现「标题箭头与正文不同步」。
        val headingAt = ui.indexOf("CollapsibleHeading(")
        val visibilityAt = ui.indexOf("ShellVisibility(", headingAt)
        assertTrue("Mod 列表卡正文没有受折叠控制的 ShellVisibility", visibilityAt > headingAt)
        assertTrue(
            "正文可见性没有绑 expanded",
            ui.substring(visibilityAt).substringBefore(") {").contains("visible = expanded,"),
        )
        // 行内展开：同一行的箭头与详情区也必须同源。
        val row = ui.substringAfter("internal fun ModManageRow(")
        assertTrue("行内缺展开箭头", row.contains("ExpandChevron(expanded = expanded"))
        val rowVisibility = row.indexOf("ShellVisibility(")
        assertTrue("行内缺受控的详情区", rowVisibility >= 0)
        assertTrue(
            "行内详情区没有绑同一个 expanded",
            row.substring(rowVisibility).substringBefore(") {").contains("visible = expanded,"),
        )

        val kojo = sourceOf("KojoManageCard.kt")
        assertTrue(
            "口上包管理卡必须走同一套折叠件（标题取 kojoManageTitle，计数进 badge）",
            kojo.contains("ShellDisclosureSection(") &&
                kojo.contains("title = text.kojoManageTitle,") &&
                kojo.contains("badge = importedList?.size"),
        )
        assertTrue(
            "口上包管理卡必须默认收起（initiallyExpanded = false）",
            kojo.contains("initiallyExpanded = false"),
        )

    }

    /**
     * Mod 档其余功能卡的折叠接线（2026-12-04 UI 收口，从上一条用例拆出守 LongMethod 阈值）：
     * 素材卡 / 补丁导入卡默认收起，技术项整组收进「高级与技术诊断」披露头。
     */
    @Test
    fun `Mod 档功能卡统一默认折叠且高级组整组受控`() {
        // 素材三卡共用骨架：整卡走 CollapsibleSettingsCard 且默认收起。
        assertTrue(
            "素材卡骨架必须默认折叠（MaterialImportCard → CollapsibleSettingsCard initiallyExpanded=false）",
            settings.substringAfter("private fun MaterialImportCard(")
                .substringBefore("\n@Composable")
                .contains("initiallyExpanded = false"),
        )
        // 补丁导入卡：折叠态默认收起，状态签留在标题行右侧。
        val importCard = settings.substringAfter("private fun ModImportCard(")
            .substringBefore("\n/**\n * B5 失败台账回看")
        assertTrue(
            "补丁导入卡必须默认收起",
            importCard.contains("var expanded by rememberSaveable { mutableStateOf(false) }"),
        )
        assertTrue(
            "补丁导入卡标题行必须走 CollapsibleHeading 且状态签仍在标题行",
            importCard.contains("CollapsibleHeading(") && importCard.contains("ImportStateTag(state, copy)"),
        )

        // 「高级与技术诊断」披露组：默认收起 + 收起时整组不组合（item 在 if 块内）。
        assertTrue(
            "高级组折叠态必须默认收起（rememberSaveable mutableStateOf(false)）",
            settings.contains("var modAdvancedExpanded by rememberSaveable { mutableStateOf(false) }"),
        )
        assertTrue(
            "高级组七卡必须包在 if (modAdvancedExpanded) 里（收起时连组合都不发生）",
            settings.contains("if (modAdvancedExpanded) {"),
        )
        assertTrue(
            "高级组披露头必须进网格（item key = mod-advanced-header）",
            settings.contains("item(key = \"mod-advanced-header\""),
        )
    }

    private companion object {
        /** 五档在本仓的写死顺序（枚举声明序 = 顶栏标签序；工坊 2026-12-04 起为独立档）。 */
        val ZONES = listOf("PORT", "ENGINE", "MOD", "WORKSHOP", "ABOUT")
    }
}
