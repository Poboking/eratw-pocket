package com.eratw.port.android

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * ADR-013 D2 闸 2 的 compat 表**生成面**：表不再是手写件，而是从 `ModApi.kt` 派生的产物。
 *
 * 本类钉三条判据（改坏任一即红）：
 * - **漂移即红**：仓库内的 `app/src/main/assets/mod-api-abi-compat.tsv` 必须与
 *   `devtools/gen_abi_compat.py` 的当前输出逐字节一致。bump 了 `ModApi.VERSION`（= 引擎 API 面
 *   `:app` 侧 [MOD_ENGINE_API_VERSION]）却没重新生成，[生成器输出与仓库内资产逐字节一致] 直接红；
 *   这也是 `:app:checkAbiCompatTsv` 的测试面副本（双保险：CI 与本地都拦得住）。
 * - **破坏性查表分支**：surface 命中表行且引擎版本低于登记的起供版本 ⇒
 *   [SurfaceCompatIncompatibility] 三个数字齐（surface / minEngineApi / engineApiVersion），引擎够新 ⇒ null；
 *   表里没有该行 ⇒ [SurfaceCompatLookup.Unregistered]，**不当作不兼容**（ADR-013 D2：拒载权只在
 *   [ModDexGate.verdict] 的闸 2，未登记不构成拒绝依据、也不构成放行依据）。
 * - **缺失降级**：资产缺失 / 读失败 ⇒ 查表退化为 Unregistered、不抛（不许把 dex 装载链带死）。
 *
 * 生成器只认一个真源（`mod-api/src/main/kotlin/com/eratw/port/modapi/ModApi.kt` 的 `const val VERSION`
 * 与其对象 KDoc 版本表），脚本里不抄任何版本号 —— 所以本类不需要（也不许）自己维护一份版本清单。
 */
class ModCompatTableGeneratedTest {

    // ---- 判据 1：生成产物与仓库内资产一致（漂移即红）----

    @Test
    fun `生成器输出与仓库内资产逐字节一致`() {
        val repoRoot = repoRoot()
        val python = pythonExecutable()
        val script = File(repoRoot, "devtools/gen_abi_compat.py")
        assertTrue("生成器不在预期位置：${script.absolutePath}", script.isFile)
        val asset = File(repoRoot, "app/src/main/assets/${ModCompatTable.ASSET_NAME}")
        // 分仓布局：真源读取走同级 Kotera 根，输出仍钉本仓资产（--out 显式给）。
        val process = ProcessBuilder(
            python, script.absolutePath,
            "--root", engineRoot(repoRoot).absolutePath,
            "--out", asset.absolutePath,
            "--check",
        ).directory(repoRoot)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val finished = process.waitFor(PYTHON_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            fail("生成器 --check 超时（${PYTHON_TIMEOUT_SECONDS}s）：python=$python script=${script.absolutePath}")
        }
        assertEquals(
            "compat 表与 ModApi.kt 漂移（改了 VERSION 却没重新生成）。" +
                "修法：./gradlew --configure-on-demand :app:genAbiCompatTsv 后把产物一并提交。" +
                "生成器输出：\n$output",
            0,
            process.exitValue(),
        )
    }

    // ---- 判据 2：破坏性查表分支 ----

    @Test
    fun `表登记的 surface 在旧引擎上给出不兼容结论且三个数字齐全`() {
        val compat = ModCompatTable.load { assetText() }
        val surface = MOD_ENGINE_API_VERSION
        val hit = ModCompatTable.lookup(surface, compat)
        assertTrue(
            "真资产必须登记当前引擎 API 对应的 surface（否则表又落后于 ModApi.kt）：实际 $hit",
            hit is SurfaceCompatLookup.Registered,
        )
        val registered = hit as SurfaceCompatLookup.Registered
        assertEquals("surface v$surface 的起供版本 = 版本号自身（恒等映射，见表头登记口径）", surface, registered.minEngineApi)
        assertNull("引擎恰好够新时不是不兼容", registered.incompatibilityOn(surface))
        assertNull("引擎比登记版本更新更不是不兼容", registered.incompatibilityOn(surface + 1))

        val older = registered.incompatibilityOn(surface - 1)
        assertNotNull("引擎比登记版本旧 ⇒ 必须给出不兼容结论（这就是破坏性查表分支）", older)
        val incompatibility = requireNotNull(older)
        assertEquals(surface, incompatibility.surface)
        assertEquals(surface, incompatibility.minEngineApi)
        assertEquals(surface - 1, incompatibility.engineApiVersion)
        assertTrue(
            "诊断句子必须带三个数字，读的人不必再查表：实际 ${incompatibility.describe()}",
            incompatibility.describe().contains("v$surface") &&
                incompatibility.describe().contains("v${surface - 1}"),
        )
        assertEquals(
            "一步入口必须与两步（lookup + incompatibilityOn）逐字段同结论",
            incompatibility,
            ModCompatTable.incompatibilityOf(surface, surface - 1, compat),
        )
    }

    @Test
    fun `表里没有该行时不给不兼容结论也不抛`() {
        val empty = ModDexGate.SurfaceCompat.EMPTY
        val miss = ModCompatTable.lookup(MOD_ENGINE_API_VERSION, empty)
        assertTrue("空表 ⇒ Unregistered（不是不兼容）：实际 $miss", miss is SurfaceCompatLookup.Unregistered)
        assertEquals(MOD_ENGINE_API_VERSION, miss.surface)
        assertNull("空表下没有不兼容结论", ModCompatTable.incompatibilityOf(MOD_ENGINE_API_VERSION, 0, empty))
        val negative = ModCompatTable.lookup(-1, empty)
        assertTrue("负数 surface 属无意义输入，按未登记处理且不抛：实际 $negative", negative is SurfaceCompatLookup.Unregistered)

        // 合成表：登记的起供版本高于引擎时才不兼容（判据只有 engineApiVersion < minEngineApi）。
        val synthetic = ModCompatTable.load { "5\t7\n" }
        val registered = ModCompatTable.lookup(5, synthetic) as SurfaceCompatLookup.Registered
        assertEquals(7, registered.minEngineApi)
        assertNull("引擎 v7 恰好够新", registered.incompatibilityOn(7))
        assertEquals(6, requireNotNull(registered.incompatibilityOn(6)).engineApiVersion)
        assertNull("表里没 surface 6 这行 ⇒ 无结论", ModCompatTable.incompatibilityOf(6, 1, synthetic))
    }

    @Test
    fun `资产缺失或读失败时查表降级不炸`() {
        val missing = ModCompatTable.load { null }
        assertTrue("资产缺失 ⇒ 空表（行为 = 接线前逐位一致）", missing.isEmpty)
        assertTrue(
            "缺失时必须仍能查表且回 Unregistered，不许把 dex 装载链带死",
            ModCompatTable.lookup(MOD_ENGINE_API_VERSION, missing) is SurfaceCompatLookup.Unregistered,
        )
        val failed = ModCompatTable.load { throw IllegalStateException("AssetManager 读失败") }
        assertTrue(failed.isEmpty)
        assertNull(ModCompatTable.incompatibilityOf(MOD_ENGINE_API_VERSION, 0, failed))
    }

    // ---- 夹具 ----

    /**
     * 本仓根：从测试工作目录逐级上溯，找同时含 `devtools/gen_abi_compat.py` 与
     * `app/src/main/assets/` 的目录。公开仓是分仓布局，引擎真源 `mod-api/` 在同级 Kotera，
     * 单仓检出时才在本仓根内（见 [engineRoot]）。
     */
    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "devtools/gen_abi_compat.py").isFile &&
                File(dir, "app/src/main/assets").isDirectory
            ) {
                return dir
            }
            dir = dir.parentFile
        }
        error("找不到本仓根（上溯无 devtools/gen_abi_compat.py + app/src/main/assets）：cwd=${File("").absolutePath}")
    }

    /** 生成器读的 ModApi 真源所在根：单仓 = 本仓根；分仓 = 同级的 Kotera。 */
    private fun engineRoot(repoRoot: File): File {
        val self = File(repoRoot, "mod-api/src/main/kotlin/com/eratw/port/modapi/ModApi.kt")
        if (self.isFile) return repoRoot
        val sibling = File(repoRoot.parentFile, "Kotera")
        assertTrue(
            "找不到引擎真源：单仓应在 ${self.absolutePath}，分仓应在 ${sibling.absolutePath}",
            File(sibling, "mod-api/src/main/kotlin/com/eratw/port/modapi/ModApi.kt").isFile,
        )
        return sibling
    }

    /** 真资产文本：与 [ModCompatTableTest] 同源文件，路径仍经 [repoRoot] 解析（不依赖 cwd 层级）。 */
    private fun assetText(): String {
        val asset = File(repoRoot(), "app/src/main/assets/${ModCompatTable.ASSET_NAME}")
        assertTrue("资产不在预期位置：${asset.absolutePath}", asset.isFile)
        return asset.readText(Charsets.UTF_8)
    }

    /**
     * python 可执行文件：`ERATW_PYTHON` → `PATH` 上的 python/python3。
     * 找不到就**红**（附可执行修法），不 skip：skip 等于把这道闸静默关掉。
     */
    private fun pythonExecutable(): String {
        val override = System.getenv("ERATW_PYTHON")?.trim()
        if (!override.isNullOrEmpty()) return override
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        val names = if (isWindows) listOf("python.exe", "python3.exe") else listOf("python3", "python")
        val pathVar = System.getenv("PATH").orEmpty()
        for (dir in pathVar.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            for (name in names) {
                val candidate = File(dir, name)
                if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
            }
        }
        error(
            "找不到 python（试过 ERATW_PYTHON 与 PATH 上的 python/python3）：本仓 devtools 出包链本就依赖 python，" +
                "请装 python 或导出 ERATW_PYTHON=<python 绝对路径>。PATH=$pathVar",
        )
    }

    private companion object {
        /** 生成器是纯文本处理，正常亚秒级；给 120s 只为覆盖冷启动/杀软扫描。 */
        const val PYTHON_TIMEOUT_SECONDS: Long = 120L
    }
}
