package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页开关的**「定义处 ↔ 消费处」计数锚**（2026-11-26 重排之后补的哨兵）。
 *
 * 失效模式（`AGENTS.md` §3.1 与 `eratw-pack` 的「漏带参数不报错」同型）：一个闸的读点散在
 * 多个调用方，某一轮重构把某个消费方改掉 / 摘掉 / 复制一份，编译全绿、页面照开，只有真机
 * 行为悄悄变（例如 dex 装载总闸少了某个消费方 = 玩家开了闸，某条装载路径仍按关处理）。
 * 契约 §2 给的出现成先例是 `UiPrefs.modDexLoaderEnabled` 的 13 处调用面 —— 行号会随重构漂移，
 * 所以锚的是**「文件 → 调用次数」登记表**（行号写在各方法的 KDoc 里供复核，但不参与断言）：
 * 新增或删除消费方 = 有意红，改这里之前先判断该消费方该不该读这个闸。
 *
 * 同一张表也管「启停标记」：设置页两处开关（Mod 列表行 / 口上包行）写同一份
 * `mods/rt2/<pkg>.off`，列表读数经 [ModManageScanner] 单路扫描，装配期消费走
 * `enabledOnly` / `disabledPackageIds`。三段各自登记，任何一段多出未登记读者都会红。
 */
class ModSwitchCallSiteAnchorTest {

    // ------------------------------------------------------------------
    // 源码定位：app/src/main 的 kotlin 包目录（工作目录 = app 模块，回退口径同既有测试）
    // ------------------------------------------------------------------

    private val mainSources: Map<String, String> by lazy {
        val dir = listOf(
            File("src/main/kotlin/com/eratw/port/android"),
            File("../app/src/main/kotlin/com/eratw/port/android"),
        ).firstOrNull { it.isDirectory }
            ?: error("找不到 app/src/main 的 kotlin 包目录")
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".kt") }
            ?: error("列不出 ${dir.path} 下的 .kt")
        files.associate { it.name to it.readText(Charsets.UTF_8).replace("\r\n", "\n") }
    }

    /** 某个调用符号（含左括号，天然排除 KDoc 里的无括号引用）在「文件 → 次数」上的分布。 */
    private fun callSites(symbol: String): Map<String, Int> {
        val pattern = Regex(Regex.escape(symbol))
        return mainSources
            .mapValues { (_, text) -> pattern.findAll(text).count() }
            .filterValues { it > 0 }
            .toSortedMap()
    }

    private fun sourceOf(name: String): String =
        mainSources[name] ?: error("找不到 $name（app/src/main 的 kotlin 包内）")

    /** 设置屏源码（多处接线断言共用；单次读盘，也避免同一字符串字面量散落触发重复字面量规则）。 */
    private val activitySource: String by lazy { sourceOf(ACTIVITY) }

    private fun assertRegistry(
        subject: String,
        expected: Map<String, Int>,
        actual: Map<String, Int>,
    ) {
        assertEquals(
            "$subject 的消费面登记表变了：新增/删除调用方必须在这里登记（行号见各方法 KDoc），" +
                "并先判断该调用方是否真的该读这个闸",
            expected,
            actual,
        )
        assertEquals("$subject 的调用总次数变了", expected.values.sum(), actual.values.sum())
    }

    // ------------------------------------------------------------------
    // 1. dex 装载总闸：契约 §2 点名的先例（13 处 → 拆分后现值 8 处）
    // ------------------------------------------------------------------

    @Test
    fun `dex 装载总闸读取面登记表`() {
        // 现值行号（2026-11-30 重定位）：ModCodeCarrierProvider.kt:282、ModCodeOverviewUi.kt:110、
        // ModDexLoader.kt:398、ModDexCarrierSource.kt:350、SettingsActivity.kt:2381/:4084/:4091/:6326。
        assertRegistry(
            subject = "UiPrefs.modDexLoaderEnabled",
            expected = mapOf(
                "ModCodeCarrierProvider.kt" to 1,
                "ModCodeOverviewUi.kt" to 1,
                "ModDexLoader.kt" to 1,
                "ModDexCarrierSource.kt" to 1,
                ACTIVITY to 4,
            ),
            actual = callSites("UiPrefs.modDexLoaderEnabled("),
        )
        // 定义面仍在 UiPrefs 单处：键、读、带读回校验的写。
        val prefs = sourceOf("UiPrefs.kt")
        assertTrue("dex 总闸的键不见了", prefs.contains("const val KEY_MOD_DEX_LOADER"))
        assertTrue("dex 总闸的玩家读点不见了", prefs.contains("fun modDexLoaderEnabled(context: Context)"))
        assertTrue("dex 总闸的写点不见了", prefs.contains("fun setModDexLoader(context: Context, enabled: Boolean)"))
        assertTrue("dex 总闸的注入读层不见了", prefs.contains("internal fun readModDexLoader(sp: SharedPreferences)"))
        assertTrue(
            "dex 总闸的注入写层不见了",
            prefs.contains("internal fun persistModDexLoader(sp: SharedPreferences, enabled: Boolean)"),
        )
    }

    // ------------------------------------------------------------------
    // 2. per-mod 启停标记：写点登记（设置页两卡都要走同一写入口）
    // ------------------------------------------------------------------

    @Test
    fun `启停标记写点登记表`() {
        // 现值行号：SettingsActivity.kt:3425（单项）/ :3461（批量）、KojoManageCard.kt:112（口上行）。
        assertRegistry(
            subject = "ModEnablement.setEnabled",
            expected = mapOf(
                // TP-FAULT：崩溃屏的「卸载并禁用」也读这条闸（2026-12-11 新增消费点）。
                "CrashScreenActivity.kt" to 1,
                "KojoManageCard.kt" to 1,
                // 失败屏的「停用相关附加内容 / 停用全部附加内容」两条路径。
                "MainActivity.kt" to 2,
                ACTIVITY to 2,
            ),
            actual = callSites("ModEnablement.setEnabled("),
        )
        // 写点只许在设置页两个 UI 文件 / 崩溃屏 / 失败屏处置里：装配/扫描/注册表不许反写 marker
        //（那会让「设置页是唯一写面」这条不变量失效，重开询问也就没有触发点）。
        val writers = callSites("ModEnablement.setEnabled(").keys
        assertEquals(
            "启停标记只许由设置页两张卡、崩溃屏卸载与失败屏停用动作写：$writers",
            // TP-FAULT（2026-12-11）：崩溃屏的「卸载并禁用」是第三个写面 —— 第三方内容故障要能一键停用，
            // 而那一刻玩家不在设置页。它仍属「显式用户动作」，不破「不许让装配/扫描反写 marker」这条。
            setOf("KojoManageCard.kt", ACTIVITY, "CrashScreenActivity.kt", "MainActivity.kt"),
            writers,
        )
    }

    // ------------------------------------------------------------------
    // 3. 启停标记的读取/装配消费分登记
    // ------------------------------------------------------------------

    @Test
    fun `启停标记读取与装配消费分登记`() {
        // 设置页读数：扫描器单路（ModManageModel.kt:141）+ dex 载体的运行期复核（ModDexCarrierSource.kt:231）
        // + 设置页代码包概览卡的启用标记过滤（SettingsActivity.kt:2673）。
        assertRegistry(
            subject = "ModEnablement.isDisabled",
            expected = mapOf(
                "ModDexCarrierSource.kt" to 1,
                "ModManageModel.kt" to 1,
                ACTIVITY to 1,
            ),
            actual = callSites("ModEnablement.isDisabled("),
        )
        // 装配期消费一：按包名集合过滤（载体注册 / dex 载体供给）。
        assertRegistry(
            subject = "ModEnablement.disabledPackageIds",
            expected = mapOf(
                "ModCodeCarrierProvider.kt" to 1,
                "ModCarrierRegistry.kt" to 2,
                ACTIVITY to 1,
            ),
            actual = callSites("ModEnablement.disabledPackageIds("),
        )
        // 装配期消费二：按模块/清单过滤（RT2 运行时装配 / 链式装配两条入口）。
        assertRegistry(
            subject = "ModEnablement.enabledOnly",
            expected = mapOf(
                "ModChainAssembly.kt" to 2,
                "ModRuntimeAssembly.kt" to 1,
            ),
            actual = callSites("ModEnablement.enabledOnly("),
        )
    }

    // ------------------------------------------------------------------
    // 4. 两张卡的 Switch 都绑扫描真源（不各读一份盘面）
    // ------------------------------------------------------------------

    @Test
    fun `两张卡的开关都绑扫描真源`() {
        val ui = sourceOf("ModManageUi.kt")
        assertTrue("Mod 列表行的开关必须绑扫描出的 enabled", ui.contains("checked = mod.enabled,"))
        assertTrue(
            "Mod 列表行开关必须把新值交给宿主回调（拖回写入口不在这里）",
            ui.contains("onCheckedChange = { enabled -> actions.onToggle(mod, enabled) },"),
        )
        assertFalse(
            "Mod 列表不许自己读 .off / isDisabled：真源只有扫描器一处",
            ui.contains("isDisabled") || ui.contains("\".off\""),
        )
        val model = sourceOf("ModManageModel.kt")
        assertTrue(
            "扫描器的 enabled 必须来自 ModEnablement.isDisabled（与开关写同一真源）",
            model.contains("enabled = !ModEnablement.isDisabled(rt2Dir, packageId),"),
        )

        val kojo = sourceOf("KojoManageCard.kt")
        assertTrue(
            "口上行必须是「本地覆盖优先、否则扫描值」：先画新值再等重扫",
            kojo.contains("val enabled = overrides[mod.packageId] ?: mod.enabled"),
        )
        assertTrue("口上行的 Switch 必须绑这个合成值", kojo.contains("checked = enabled,"))
        assertTrue("口上行开关必须走卡体回调", kojo.contains("onCheckedChange = actions.onToggle,"))
        assertTrue(
            "口上启停写盘必须走同一个 ModEnablement.setEnabled",
            kojo.contains("if (ModEnablement.setEnabled(rt2Dir, mod.packageId, enabled))"),
        )
        assertTrue(
            "写盘失败必须撤掉本地覆盖（否则开关会停在假值上）",
            kojo.contains("toggleOverrides = toggleOverrides - mod.packageId"),
        )
        assertFalse(
            "口上卡不许自己读 .off / isDisabled：与 Mod 列表同一真源",
            kojo.contains("isDisabled") || kojo.contains("\".off\""),
        )
    }

    // ------------------------------------------------------------------
    // 5. 首扫在 IO、未完成不先报「一个都没装」（重排的体感判据）
    // ------------------------------------------------------------------

    @Test
    fun `首扫未完成不先报空态且扫描移出主线程`() {
        val activity = activitySource
        assertTrue(
            "首扫必须在 IO 线程（主线程首帧不许被扫盘卡住）",
            activity.contains("modManageScan = withContext(Dispatchers.IO) { ModManageScanner.scan(modManageRoot) }"),
        )
        assertTrue(
            "首扫进行态必须作为 readouts.scanning 传进卡片",
            activity.contains("scanning = modScanBusy,"),
        )
        val ui = sourceOf("ModManageUi.kt")
        assertTrue(
            "首扫中只出进度/占位，不出「还没装」的空态",
            ui.contains("if (scanning && scan.mods.isEmpty())"),
        )
        assertTrue(
            "空态文案必须被 !scanning 挡住（先空后满的闪烁就是这个洞）",
            ui.contains("if (!scanning)"),
        )
        // 口上卡同口径：produceState 初值 null = 首扫中，进度分支必须排在空态分支之前。
        val kojo = sourceOf("KojoManageCard.kt")
        assertTrue(
            "口上卡首扫初值必须是 null（扫完才谈空态）",
            kojo.contains("produceState<List<InstalledMod>?>(initialValue = null"),
        )
        val progressAt = kojo.indexOf("importedList == null ->")
        val emptyAt = kojo.indexOf("importedList.isEmpty() ->")
        assertTrue("口上卡缺「首扫中」分支", progressAt >= 0)
        assertTrue("口上卡缺空态分支", emptyAt >= 0)
        assertTrue("「首扫中」分支必须排在空态之前", progressAt < emptyAt)
    }

    // ------------------------------------------------------------------
    // 6. 批量启停的「重开生效」标记判据：部分失败也要询问
    // ------------------------------------------------------------------

    @Test
    fun `批量启停部分失败仍需重开标记`() {
        assertTrue("全部成功 ⇒ 盘面已变，必须置标记", modBatchRestartPending(allowedCount = 3, failedCount = 0))
        assertTrue("部分失败 ⇒ 成功项盘面已变，仍要置标记", modBatchRestartPending(allowedCount = 3, failedCount = 1))
        assertFalse("全部失败 ⇒ 盘面没动，不置标记", modBatchRestartPending(allowedCount = 3, failedCount = 3))
        assertFalse("没有允许项 ⇒ 不置标记", modBatchRestartPending(allowedCount = 0, failedCount = 0))
        // 接线：批量路径必须过这条判据，不得退回「全成功才置」。
        val batch = activitySource.substringAfter("val onBatchToggleMod:")
        assertTrue(
            "批量路径必须用统一判据（否则部分失败时玩家收不到重开询问）",
            batch.contains("if (modBatchRestartPending(allowed.size, failed.size)) {"),
        )
        assertTrue("判据内仍要真的置位", batch.contains("UiPrefs.setModRestartPending(context)"))
    }

    private companion object {
        /** 设置屏文件名（多个登记表共用；只写一处字面量，避免重复字面量规则误伤）。 */
        const val ACTIVITY = "SettingsActivity.kt"
    }
}
