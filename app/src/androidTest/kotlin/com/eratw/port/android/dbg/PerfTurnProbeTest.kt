package com.eratw.port.android.dbg

import android.os.Debug
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.kotera.port.core.code.Program
import com.kotera.port.core.loader.ProgramLoader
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

        // 先跑预算档（argCostGroup）：交错重复读数要求设备状态干净，而越往后跑 GC 计数越高、
        // 堆越碎，所以把要下结论的这组放最前。
        // `-e groups a,b` 只跑指定组（每组 3 轮交错，全跑要 9 分钟以上，单跑才方便复现）。
        val groups = args.getString("groups")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        fun want(name: String) = groups == null || name in groups

        if (want("argcost")) {
            argCostGroup(out, erbcDir)
            settle()
        }
        if (want("unit")) {
            unitPriceGroup(out, erbcDir, sample)
            settle()
        }
        if (want("longpage")) {
            longPageGroup(out, erbcDir, longPage)
            settle()
        }
        if (want("bigheap")) {
            bigHeapGroup(out, erbcDir, longPage)
            settle()
        }
        if (want("split")) {
            splitGroup(out, erbcDir, longPage)
            settle()
        }
        if (want("strmemo")) {
            strMemoGroup(out, erbcDir, longPage)
        }
        Log.i(TAG, "探针完成 → $out")
    }

    /**
     * 第 5 组：**一条物化花在哪**（PERF-STMT-SPLIT，2026-12-11）。
     *
     * 先跑 1/3 页让 JIT 热起来，再清零分段计数、把剩下的 2/3 页跑完，读
     * `[解码 ns, 堆准入 ns, 写缓存 ns, 次数]`。三者相加 ≈ 慢路径单价，剩下的差额是
     * 锁竞争、快路径命中判定与循环本身。
     */
    private fun splitGroup(out: File, erbcDir: File, longPage: Int) {
        val p = loadProgram(erbcDir)
        p.applyRuntimeCacheTier(1 shl 17)
        val clustered = clusteredIndices(p.statementCount, longPage)
        val warm = longPage / 3
        for (i in 0 until warm) p.statement(clustered[i])
        p.releaseRuntimeCodeCaches(1)
        p.setRuntimeProfileForDiag(true)
        measure(out, p, Case("split-$longPage", "131k-cluster", false), longPage - warm) { i ->
            p.statement(clustered[warm + i])
        }
        val prof = p.runtimeProfileForDiag()
        p.setRuntimeProfileForDiag(false)
        val paths = prof?.get(3) ?: 0L
        if (prof != null && paths > 0) {
            append(
                out,
                """{"case":"split-breakdown","paths":$paths,""" +
                    """"decodeUs":${(prof[0] / 1000.0 / paths).round2()},""" +
                    """"admissionUs":${(prof[1] / 1000.0 / paths).round2()},""" +
                    """"storeUs":${(prof[2] / 1000.0 / paths).round2()}}""",
            )
        }
    }

    private fun Double.round2(): Double = (this * 100).toLong() / 100.0

    /**
     * 第 6 组：**串表短串备忘的命中方式**（PERF-STRMEMO，2026-12-12）。
     *
     * 桌面读数（`StringMemoProbeTest`）给出「下标截断 262k（现状）9.65 µs/条 → 直接映射
     * 524k 5.97」，本条把它搬到 ART：同一簇形长页、每档重新装载，只切备忘方式。
     * 命中判据：直接映射档的 `perUs` 显著低于 `truncate-262144`，且 `heapMB` 不涨过 8 MiB
     * （槽表 = key 4 B + 值引用 4 B，524,288 槽合计 4 MiB）。
     */
    private fun strMemoGroup(out: File, erbcDir: File, longPage: Int) {
        val page = minOf(longPage, 200_000)
        val dims = listOf<Pair<String, (Program) -> Unit>>(
            // 缺省已改成直映射 262,144 槽，所以截断档必须显式关掉直映射才是真对照。
            "truncate-262144" to { p: Program ->
                p.setRuntimeShortMemoDirectSlotsForDiag(0)
                p.setRuntimeShortMemoLimitForDiag(1 shl 18)
            },
            "truncate-1048576" to { p: Program ->
                p.setRuntimeShortMemoDirectSlotsForDiag(0)
                p.setRuntimeShortMemoLimitForDiag(1 shl 20)
            },
            "direct-262144" to { p: Program -> p.setRuntimeShortMemoDirectSlotsForDiag(1 shl 18) },
        )
        // 先远预热：换一段索引把 JIT 烧热，再测目标序列 —— 否则「档位跑在前面」就成了
        // 「还没被 JIT 编译」的同义词（本轮实测 void 单价 6.8 → 50.0 µs 就是这么来的）。
        val best = DoubleArray(dims.size) { Double.MAX_VALUE }
        val all = List(dims.size) { ArrayList<Double>() }
        var indices: IntArray? = null
        var warm: IntArray? = null
        for (r in 0 until ROUNDS) {
            for (j in dims.indices) {
                val slot = (j + r) % dims.size
                val (label, configure) = dims[slot]
                val p = loadProgram(erbcDir)
                p.applyRuntimeCacheTier(1 shl 17)
                configure(p)
                val idx = indices ?: clusteredIndices(p.statementCount, page).also { indices = it }
                val w = warm ?: clusteredIndices(p.statementCount, page / 2).also { warm = it }
                for (k in 0 until page / 2) p.statement(w[k])
                val t0 = System.nanoTime()
                for (k in 0 until page) p.statement(idx[k])
                val us = (System.nanoTime() - t0) / 1000.0 / page
                all[slot].add(us)
                if (us < best[slot]) best[slot] = us
                append(
                    out,
                    """{"case":"inter-strmemo-$page","tier":"$label","round":$r,""" +
                        """"perUs":${(us * 100).toLong() / 100.0},"heapMB":${heapUsedMb()},""" +
                        """"gc1":${gcCount()}}""",
                )
            }
        }
        for (j in dims.indices) {
            val avg = all[j].average()
            append(
                out,
                """{"case":"inter-min-strmemo-$page","tier":"${dims[j].first}",""" +
                    """"perUs":${(best[j] * 100).toLong() / 100.0},"avgUs":${(avg * 100).toLong() / 100.0},""" +
                    """"samples":${all[j].size}}""",
            )
        }
    }

    /**
     * 第 7 组：**decode 成本的形状**（PERF-ARGCOST，2026-12-12）。
     *
     * 设备已成事实：串表命中方式改动只值 5%（`strmemo` 三档 30.15 / 31.42 / 28.61），
     * 说明 28 µs 的 decode 里字符串不是大头。这一组把语句按**参数形态**二分：
     *
     * - `void`：`args` 是 `VoidArgument`（无参数记录，解码只读语句头）；
     * - `args`：带参数记录（要读标签 + 参数头 + 值 + 表达式子节点）。
     *
     * 判据：`void` 与 `args` 的差 = 参数树成本；`void` 的绝对值 = 固定开销
     * （映射窗口读 + 对象头分配 + 串表取值）。两者决定下一刀切哪里 ——
     * 若 `void` 已接近 `args`，则参数树扁平化无意义，只能走扁平流。
     */
    private fun argCostGroup(out: File, erbcDir: File) {
        val classify = loadProgram(erbcDir)
        classify.applyRuntimeCacheTier(1 shl 21)
        val total = classify.statementCount
        // 样本必须来自**同一个聚簇序列**（PERF-ARGCOST-SHAPE）：随机下标会让每条语句都撞
        // 不同语句块 + 不同节点块，单价里 90% 是块重建，参数树成本被淹掉 —— 实测随机样本
        // void 19.2 / args 118.8 µs，而同样代码在聚簇页上只有 9~10 µs。改成按簇取样，
        // 两组的局部性一致，差值才是「参数树 vs 只读语句头」。
        val scan = clusteredIndices(total, ARG_SAMPLE * 40)
        val voidIdx = IntArray(ARG_SAMPLE)
        val argIdx = IntArray(ARG_SAMPLE)
        var nv = 0
        var na = 0
        for (i in scan) {
            if (nv >= ARG_SAMPLE && na >= ARG_SAMPLE) break
            val s = classify.statement(i)
            if (s.args.javaClass.simpleName == "VoidArgument") {
                if (nv < ARG_SAMPLE) voidIdx[nv++] = i
            } else if (na < ARG_SAMPLE) {
                argIdx[na++] = i
            }
        }
        for ((label, idx) in listOf("void" to voidIdx, "args" to argIdx)) {
            val p = loadProgram(erbcDir)
            p.applyRuntimeCacheTier(1 shl 17)
            // 远预热（PERF-ARGCOST-HOT）：样本只有 5,000 条，不预热就落在解释态，读出来是
            // 132 µs/条 —— 那是「JIT 还没编译」的价格，不是参数树的价格。换一段 20,000 条
            // 的索引先把热方法编译掉，再测目标样本。
            val warmIdx = clusteredIndices(p.statementCount, ARG_SAMPLE * 4)
            for (k in warmIdx.indices) p.statement(warmIdx[k])
            measure(out, p, Case("argcost-hot-n${idx.size}", label, false), idx.size) { k ->
                p.statement(idx[k])
            }
        }
        // 节点预算的因果档：同一个「带参」样本集，只动节点表上界（缺省 1<<19 = 524,288）。
        // 首轮读数：args 档 nod=1546/5000（31% 的取指撞上节点重建）；524k → 1M 把单价
        // 108.4 → 72.0 µs（-34%）、nod 1546 → 28；1M → 4M 只再降 4%（边际）。
        // 这里先用长页（200k 条混合形状、接近真实回合）复核这个收益是否保持。
        for (node in intArrayOf(1 shl 19, 1 shl 20, 1 shl 21, 1 shl 22)) {
            val p = loadProgram(erbcDir)
            p.applyRuntimeCacheTier(1 shl 17, nodeEntries = node)
            val clustered = clusteredIndices(p.statementCount, NODE_PAGE)
            measure(out, p, Case("nodepage-$NODE_PAGE", "node$node", false), NODE_PAGE) { k ->
                p.statement(clustered[k])
            }
        }
        // 两个预算的**交互档**（PERF-STMT x NODE）+ 方法学修正（PERF-INTERLEAVE）。
        //
        // 事故记录：同一档 node2M 在两轮单次顺序测量里是 18.62 和 34.47 µs —— 差别不在代码，
        // 在宿主机（GC 计数整场从 404 涨到 521、堆碎片、JIT 状态）。单次顺序测法在这台机器上
        // 噪声到 ±40%，不足以支撑「某档更优」的结论。改成：档位轮转交错、每档跑 ROUNDS 轮、
        // 取 min（噪声只加不减，min 是最接近真值的估计），每档每轮都新装 Program（避免复用实例
        // 让后跑的档白拿已物化的便宜）。
        interleavedGroup(
            out,
            erbcDir,
            Sweep(
                NODE_PAGE,
                ROUNDS,
                "node",
                intArrayOf(1 shl 19, 1 shl 20, 1 shl 21, 1 shl 22),
                tierOf = { _, node -> (1 shl 17) to node },
            ),
        )
        interleavedGroup(
            out,
            erbcDir,
            Sweep(NODE_PAGE, ROUNDS, "raw", intArrayOf(0, 1), { _, _ -> (1 shl 17) to (1 shl 20) }) { p, dim ->
                // 只翻「跳过 raw 解码」这一个开关，差值就是「每条语句解一整行源码」的价格。
                p.setRuntimeSkipRawForDiag(dim == 1)
            },
        )
    }

    /**
     * 交错重复测量：`dims` 是档位列表，`tierOf` 把档位映射成 (语句表, 节点表) 预算。
     * 每轮把档位顺序整体轮转一格，抵消「越跑越热」；每档只保留 min，最后打一条 `min-` 汇总。
     */
    private fun interleavedGroup(
        out: File,
        erbcDir: File,
        sweep: Sweep,
    ) {
        val page = sweep.page
        val rounds = sweep.rounds
        val tag = sweep.tag
        val dims = sweep.dims
        val tierOf = sweep.tierOf
        val best = DoubleArray(dims.size) { Double.MAX_VALUE }
        var indices: IntArray? = null
        var warm: IntArray? = null
        for (r in 0 until rounds) {
            for (j in dims.indices) {
                val slot = (j + r) % dims.size
                val (stmt, node) = tierOf(dims[slot], dims[slot])
                val dim = dims[slot]
                val p = loadProgram(erbcDir)
                p.applyRuntimeCacheTier(stmt, nodeEntries = node)
                sweep.configure(p, dim)
                val idx = indices ?: clusteredIndices(p.statementCount, page).also { indices = it }
                val w = warm ?: clusteredIndices(p.statementCount, page / 2).also { warm = it }
                // 远预热：换一段索引把 JIT 烧热，再测目标序列。不预热的话「跑在后面的档」
                // 就是「已经被编译过的档」（同一代码 22 µs vs 8.5 µs，见 strmemo 组）。
                for (k in 0 until page / 2) p.statement(w[k])
                val t0 = System.nanoTime()
                for (k in 0 until page) p.statement(idx[k])
                val us = (System.nanoTime() - t0) / 1000.0 / page
                if (us < best[slot]) best[slot] = us
                append(
                    out,
                    """{"case":"inter-$tag-$page","tier":"$dim","round":$r,""" +
                        """"perUs":${(us * 100).toLong() / 100.0},"heapMB":${heapUsedMb()},""" +
                        """"gc1":${gcCount()}}""",
                )
            }
        }
        for (j in dims.indices) {
            val us = (best[j] * 100).toLong() / 100.0
            append(out, """{"case":"inter-min-$tag-$page","tier":"${dims[j]}","perUs":$us}""")
        }
    }

    /** 语句表三档在节点表抬到 2M 之后是否还该保持 64k（PERF-STMT x NODE-2M）。 */
    private fun interleavedStmtGroup(out: File, erbcDir: File, page: Int, rounds: Int) {
        val best = DoubleArray(3) { Double.MAX_VALUE }
        val dims = intArrayOf(1 shl 15, 1 shl 16, 1 shl 17)
        var indices: IntArray? = null
        var warm: IntArray? = null
        for (r in 0 until rounds) {
            for (j in dims.indices) {
                val slot = (j + r) % dims.size
                val stmt = dims[slot]
                val p = loadProgram(erbcDir)
                p.applyRuntimeCacheTier(stmt, nodeEntries = 1 shl 21)
                val idx = indices ?: clusteredIndices(p.statementCount, page).also { indices = it }
                val w = warm ?: clusteredIndices(p.statementCount, page / 2).also { warm = it }
                for (k in 0 until page / 2) p.statement(w[k])
                val t0 = System.nanoTime()
                for (k in 0 until page) p.statement(idx[k])
                val us = (System.nanoTime() - t0) / 1000.0 / page
                if (us < best[slot]) best[slot] = us
                append(
                    out,
                    """{"case":"inter-stmtx2m-$page","tier":"$stmt","round":$r,""" +
                        """"perUs":${(us * 100).toLong() / 100.0},"heapMB":${heapUsedMb()},""" +
                        """"gc1":${gcCount()}}""",
                )
            }
        }
        for (j in dims.indices) {
            val us = (best[j] * 100).toLong() / 100.0
            append(out, """{"case":"inter-min-stmtx2m-$page","tier":"${dims[j]}","perUs":$us}""")
        }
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
        // 第 4 组：**按条记账下的真实工作集档**。设备实测一个 30 万条聚簇长页只用到
        // ~4.9 万条互异语句（建模：491 块 × 平均 609 条/块 ≈ 30 万次取指里的真条目数远小于它），
        // 旧口径 131k 槽只装得下 19.5k 条，等于「账面 4 倍、实际 1/6」。按条记账后
        // 64k / 32k 条才是与真实驻留量同量级的候选预算 —— 更小的账 = 更少的 GC。
        // 第 4 组：**节点预算**。语句预算 131k 固定，只动节点表（缺省 1 shl 19 = 524,288）。
        // 设备实测 20 万条取指里节点逐出 1,272 次（每 157 条一次重解），而分段计时显示
        // 解码占 74–85% —— 节点重解是解码侧唯一还能调的配置旋钮。
        p.applyRuntimeCacheTier(1 shl 17, nodeEntries = 1 shl 20)
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("longpage-$longPage", "131k-node1m", false), longPage) { i ->
            p.statement(clustered[i])
        }
        p.applyRuntimeCacheTier(1 shl 17, nodeEntries = 1 shl 22)
        p.releaseRuntimeCodeCaches(1)
        measure(out, p, Case("longpage-$longPage", "131k-nodeUnbounded", false), longPage) { i ->
            p.statement(clustered[i])
        }
        p.releaseRuntimeCodeCaches(1)
        p.applyRuntimeCacheTier(1 shl 16)
        measure(out, p, Case("longpage-$longPage", "64k-cluster", false), longPage) { i ->
            p.statement(clustered[i])
        }
        p.releaseRuntimeCodeCaches(1)
        p.applyRuntimeCacheTier(1 shl 15)
        measure(out, p, Case("longpage-$longPage", "32k-cluster", false), longPage) { i ->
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
        val nod = (snap1?.nodeEvictions ?: 0) - (snap0?.nodeEvictions ?: 0)
        val line = """{"case":"${c.name}","tier":"${c.tier}","intern":${c.intern},"n":$n,""" +
            """"ms":$ms,"perUs":$perUs,"mat":$mat,"evi":$evi,"tch":$tch,"nod":$nod,""" +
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

    /**
     * 一次档位扫描的全部参数（[interleavedGroup] 用）：把「页长 / 轮数 / 标签 / 档位表 /
     * 档位→预算映射」收成一条记录，免得函数签名越过 detekt 的参数条数闸。
     */
    private data class Sweep(
        val page: Int,
        val rounds: Int,
        val tag: String,
        val dims: IntArray,
        val tierOf: (Int, Int) -> Pair<Int, Int>,
        /** 档位专属的附加武装（如只翻一个诊断开关）；在预算武装之后调用。 */
        val configure: (Program, Int) -> Unit = { _, _ -> },
    )

    companion object {
        private const val TAG = "PERF-PROBE"
        private const val SEED = 20260226L
        private const val CLUSTER_LEN = 150
        private const val RELEASE_EVERY = 5_000
        private const val MIB = 1024L * 1024L

    /** 参数形态二分的每组样本数（[argCostGroup]）：5,000 条 × 28 µs ≈ 0.14 s，噪声可接受。 */
    private const val ARG_SAMPLE = 5_000

    /** 节点预算复核用的长页条数（[argCostGroup] 末段）：与 `strmemo` 同量级、混合语句形状。 */
    private const val NODE_PAGE = 200_000

    /** 交错重复轮数（[interleavedGroup]）：单轮在这台宿主机上噪声 ±40%，三轮回转够把档间距压到 ±8%。 */
    private const val ROUNDS = 3
    }
}
