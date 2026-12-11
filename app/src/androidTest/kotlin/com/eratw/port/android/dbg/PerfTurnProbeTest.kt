package com.eratw.port.android.dbg

import android.os.Debug
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.eratw.port.core.code.Program
import com.eratw.port.core.loader.ProgramLoader
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * 设备侧**语句取指 / 回合**性能探针（PERF-TURN-PROBE-DEVICE，2026-12-11）。
 *
 * 把桌面 `StmtMaterializeProbeTest` 的三组读数搬到 ART 上，**不需要 UI、不需要点开局选项**：
 * 直接 `ProgramLoader.loadMapped` 真产物，按语句下标取指，读数落 JSONL。
 *
 * 1. `unbounded`：无界预算下的单价（随机冷 / 随机热 / 顺序 / intern 开关）；
 * 2. `131k-*`：512 MiB 档预算（131,072 条 = 32 块）下的三种取指形状 ——
 *    `seq`（纯顺序，参考上界）、`cluster`（随机起点 + 连续 150 条，真实回合形状）、
 *    `cluster-intern`（只开运行期 interning）、`cluster-release5k`（只加每 5,000 条整块回收）、
 *    `cluster-old`（两者叠加 = 0.2.490 行为复现）；
 * 3. `524k-*`：大堆档预算（524,288 条）同一聚簇长页。
 *
 * ## 跑法
 *
 * ```bash
 * adb push <erbc.v1> /data/local/tmp/erbc.v1
 * adb shell am instrument -w -e class com.eratw.port.android.dbg.PerfTurnProbeTest \
 *   -e erbc /data/local/tmp/erbc.v1 [-e sample 20000] [-e longpage 300000] \
 *   com.eratw.port.android.test/androidx.test.runner.AndroidJUnitRunner
 * adb pull /sdcard/Android/data/com.eratw.port.android/files/eratw/dbg/perf-probe.jsonl
 * ```
 *
 * 每行一个 JSON：`case/tier/intern/n/ms/perUs/mat/evi/tch/heapMB/gc0/gc1`。
 */
class PerfTurnProbeTest {

    @Test
    fun probe() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val erbcDir = File(
            args.getString("erbc")?.takeIf { it.isNotBlank() }
                ?: File(File(context.filesDir, "eratw"), "erbc.v1").absolutePath,
        )
        assertTrue("erbc 产物缺失：$erbcDir", File(erbcDir, "program.erbc").isFile)
        val sample = args.getString("sample")?.toIntOrNull() ?: 20_000
        val longPage = args.getString("longpage")?.toIntOrNull() ?: 300_000

        val outDir = File(context.getExternalFilesDir(null), "eratw/dbg")
        outDir.mkdirs()
        val out = File(outDir, "perf-probe.jsonl")
        out.writeText("")
        append(
            out,
            """{"meta":1,"device":"${android.os.Build.MODEL}","sdk":${android.os.Build.VERSION.SDK_INT},""" +
                """"heapMaxMB":${Runtime.getRuntime().maxMemory() / MIB},"sample":$sample,"longpage":$longPage}""",
        )

        unitPriceGroup(out, erbcDir, sample)
        settle()
        longPageGroup(out, erbcDir, longPage)
        settle()
        bigHeapGroup(out, erbcDir, longPage)
        Log.i(TAG, "探针完成 → $out")
    }

    /** 第 1 组：无界预算（2,097,152 条槽）——「一条语句值多少钱」。 */
    private fun unitPriceGroup(out: File, erbcDir: File, sample: Int) {
        val p = loadProgram(erbcDir)
        p.applyRuntimeCacheTier(1 shl 21)
        val total = p.statementCount
        val rnd = Random(SEED)
        val randomIdx = IntArray(sample) { rnd.nextInt(total) }
        val seqStart = total / 3
        measure(out, p, Case("random-$sample", "unbounded", false), sample) { i ->
            p.statement(randomIdx[i])
        }
        measure(out, p, Case("random-$sample-hot", "unbounded", false), sample) { i ->
            p.statement(randomIdx[i])
        }
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("seq-$sample", "unbounded", false), sample) { i ->
            p.statement(seqStart + i)
        }
        p.setRuntimeInternForDiag(true)
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("random-$sample", "unbounded", true), sample) { i ->
            p.statement(randomIdx[i])
        }
        p.setRuntimeInternForDiag(false)
    }

    /** 第 2 组：131k 档（真机 512 MiB 档）长页五档 —— 逐因素分离 interning 与页中回收。 */
    private fun longPageGroup(out: File, erbcDir: File, longPage: Int) {
        val p = loadProgram(erbcDir)
        p.applyRuntimeCacheTier(1 shl 17)
        val total = p.statementCount
        val clustered = clusteredIndices(total, longPage)
        measure(out, p, Case("longpage-$longPage", "131k-seq", false), longPage) { i ->
            p.statement(i % total)
        }
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("longpage-$longPage", "131k-cluster", false), longPage) { i ->
            p.statement(clustered[i])
        }
        p.setRuntimeInternForDiag(true)
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("longpage-$longPage", "131k-cluster-intern", true), longPage) { i ->
            p.statement(clustered[i])
        }
        p.setRuntimeInternForDiag(false)
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("longpage-$longPage", "131k-cluster-release5k", false), longPage) { i ->
            p.statement(clustered[i])
            if ((i + 1) % RELEASE_EVERY == 0) p.releaseRuntimeCodeCaches(1)
        }
        p.setRuntimeInternForDiag(true)
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("longpage-$longPage", "131k-cluster-old", true), longPage) { i ->
            p.statement(clustered[i])
            if ((i + 1) % RELEASE_EVERY == 0) p.releaseRuntimeCodeCaches(1)
        }
        p.setRuntimeInternForDiag(false)
    }

    /** 第 3 组：524k 档（≥768 MiB 档）同一聚簇长页。 */
    private fun bigHeapGroup(out: File, erbcDir: File, longPage: Int) {
        val p = loadProgram(erbcDir)
        p.applyRuntimeCacheTier(1 shl 19)
        val clustered = clusteredIndices(p.statementCount, longPage)
        measure(out, p, Case("longpage-$longPage", "524k-cluster", false), longPage) { i ->
            p.statement(clustered[i])
        }
    }

    /**
     * 「函数聚簇」取指序列：随机起点 + 连续 [CLUSTER_LEN] 条（近似一次函数体执行）。
     * 纯顺序扫会让重物化落在同一批已缓存的页上，把预算与回收的代价抹平
     * （2026-12-11 首轮实测：纯顺序三档 16.5/17.0/17.1 µs 无差别）。
     */
    private fun clusteredIndices(total: Int, n: Int): IntArray {
        val rnd = Random(SEED + 1)
        val out = IntArray(n)
        var k = 0
        while (k < n) {
            val start = rnd.nextInt(total)
            val len = minOf(CLUSTER_LEN, total - start, n - k)
            for (j in 0 until len) out[k + j] = start + j
            k += len
        }
        return out
    }

    /** 单档计时与读数；`n` 是循环次数（`body` 的 i 从 0 起）。 */
    private fun measure(out: File, program: Program, c: Case, n: Int, body: (Int) -> Unit) {
        program.resetStatementTouchProfile()
        val gc0 = gcCount()
        val snap0 = program.codeCacheSnapshot()
        val t0 = System.nanoTime()
        for (i in 0 until n) body(i)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        val snap1 = program.codeCacheSnapshot()
        val perUs = (ms * 1000.0 / n).let { (it * 100).toLong() / 100.0 }
        val mat = (snap1?.materializedStatements ?: 0) - (snap0?.materializedStatements ?: 0)
        val evi = (snap1?.statementEvictions ?: 0) - (snap0?.statementEvictions ?: 0)
        val tch = snap1?.statementTouchedBlocks ?: 0
        val line = """{"case":"${c.name}","tier":"${c.tier}","intern":${c.intern},"n":$n,""" +
            """"ms":$ms,"perUs":$perUs,"mat":$mat,"evi":$evi,"tch":$tch,""" +
            """"heapMB":${heapUsedMb()},"gc0":$gc0,"gc1":${gcCount()}}"""
        append(out, line)
        Log.i(TAG, line)
    }

    private fun loadProgram(erbcDir: File): Program =
        ProgramLoader.loadMapped(File(erbcDir, "program.erbc").toPath())

    private fun append(out: File, line: String) {
        out.appendText(line + "\n")
    }

    private fun heapUsedMb(): Int {
        val rt = Runtime.getRuntime()
        return ((rt.totalMemory() - rt.freeMemory()) / MIB).toInt()
    }

    private fun gcCount(): String =
        runCatching { Debug.getRuntimeStat("art.gc.gc-count") ?: "-" }.getOrDefault("-")

    /** 组间让上一组的映射与对象图有时间被后台 GC 回收（读数里带 gc 计数，不做显式回收）。 */
    private fun settle() {
        runCatching { Thread.sleep(150) }
    }

    /** 单档标签（参数收敛成一条 record，避免超长参数表）。 */
    private data class Case(val name: String, val tier: String, val intern: Boolean)

    companion object {
        private const val TAG = "PERF-PROBE"
        private const val SEED = 20260226L
        private const val CLUSTER_LEN = 150
        private const val RELEASE_EVERY = 5_000
        private const val MIB = 1024L * 1024L
    }
}
