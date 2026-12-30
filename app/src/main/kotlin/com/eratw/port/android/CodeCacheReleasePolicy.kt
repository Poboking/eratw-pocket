package com.eratw.port.android

/**
 * 代码缓存堆压回收的水位线（used/max 百分比，两个调用点共用）。
 *
 * 为什么需要这条自救：代码缓存**有上界 ≠ 上界够小**。2026-11-26 真机报告（512 MiB 堆、
 * 崩溃时 used 461 MiB）里账面点名只有 149 MiB；桌面浸泡的类直方图把差额指到解码结点簇
 * （结点对象 + 字面串 + 容器，约 120~150 MiB）—— 那是「丢了重解即可」的缓存，不是活数据。
 * 上界收小会把正常推进拖进逐条重解码，所以走**压力触发**：稳态零成本，堆吃紧时整块还回去。
 *
 * **2026-12-12 撤回**：曾按「真机 eq 480/512 才判死」的推理把水位提到 95%、并叠页中 1/4 分片
 * 与长页负判据（页已跑 8 s 就不还）。这三条一起把「堆吃紧就还」改成了「堆很紧、且页不长、
 * 且本页还没还过、且只还 1/4」—— 在本项目堆长期饱和（116 份直接 OOM + 账面差 ≈380 MiB
 * 未归因）的前提下，这是把回收闸往后挪，属负优化；而设备实测页中回收开与关**没有差别**
 * （22.06 vs 21.06 µs/条），收益本就为零。故：水位回 88%，页中回收关（见
 * [codeCacheReleaseDue] 第二段），分片与负判据随之不再生效。
 */
internal const val CODE_CACHE_RELEASE_HEAP_PERCENT = 88L

/**
 * 页中回收的**长页负判据**：页已经跑了这么久就不再还。
 *
 * **已不生效**（2026-12-12 页中回收整体关掉，见 [CODE_CACHE_RELEASE_HEAP_PERCENT] 的 KDoc）：
 * 判据留在 [codeCacheReleaseDue] 里只是为了让重开时行为不变，不参与当前决策。
 * 原意是：页已结束时清缓存只影响**下一页**起步，页中清掉则让本页剩下的每一条语句都冷读重物化。
 */
internal const val CODE_CACHE_RELEASE_MIDPAGE_MAX_PAGE_MS = 8_000L

/**
 * 两次堆压回收的最小间隔（毫秒）。
 *
 * 回收的代价是「下一轮逐条重解码」，间隔太密等于把热代码反复驱逐（页中检查点 250 ms 一次，
 * 真按水位每拍回收会把长页拖成龟速）。30 s 与图形回收同量级：真 OOM 现场一次回收就能腾出
 * 上百 MiB，足够撑过一整段。
 */
internal const val CODE_CACHE_RELEASE_MIN_GAP_MS = 30_000L

/**
 * 页中回收的分块分母：只还最冷的 1/4 块（回合边界整块还）。
 *
 * **已不生效**：页中回收已关，宿主固定传 `divisor = 1`。留着是为了重开时不必再调参。
 */
internal const val CODE_CACHE_RELEASE_MIDPAGE_DIVISOR = 4

/** 百分比判据的基数（`used * 100 / max` 的整数口径），单列一条免吃 MagicNumber。 */
private const val PERCENT_BASE = 100L

/**
 * 现在该不该做这一发堆压回收。
 *
 * **纯函数**：宿主 `GameHost.releaseCodeCachesIfHeapHigh` 只负责取数、调用与记账，判据本身
 * 在这里集中（同目录曾有 `CodeCacheReleasePolicyTest`，2026-12-12 随「删低价值测试」批次移除）。
 *
 * 五条闸（全过才动手）：
 * 1. 堆上限可读（`maxMiB > 0`，宿主拿不到读数时不动手）；
 * 2. 冷却已过（`sinceLastReleaseMs < 0` = 从未回收过，等价于旧的「冷却已过」）；
 * 3. 页中不重复清同一页（`releasedInThisPage`）；
 * 4. 页中只对短页动手（`pageMs < [CODE_CACHE_RELEASE_MIDPAGE_MAX_PAGE_MS]`）；
 * 5. 水位到 [CODE_CACHE_RELEASE_HEAP_PERCENT]。
 *
 * **第 3~4 条现在恒不生效**：页中回收已关（`midPage` 直接判 false，2026-12-12 撤回，理由见
 * [CODE_CACHE_RELEASE_HEAP_PERCENT] 的 KDoc）。保留参数与判据是为了不拆调用点形状 ——
 * 要重开只需删掉下面那句早退，但**先拿真实回合证明它值**：设备实测开与关是 22.06 vs 21.06。
 *
 * @param sinceLastReleaseMs 距上一次回收的毫秒数；负值 = 从未回收
 * @param midPage true = 页中检查点调用点，false = 回合边界调用点
 * @param releasedInThisPage 本页是否已经清过一次（只对 [midPage] 有意义）
 * @param pageMs 本页已跑的毫秒数（回合边界传 0）
 */
internal fun codeCacheReleaseDue(
    usedMiB: Long,
    maxMiB: Long,
    sinceLastReleaseMs: Long,
    midPage: Boolean,
    releasedInThisPage: Boolean,
    pageMs: Long,
): Boolean {
    // 页中回收关：回合边界已有一次整块还，页中再还一次只让本页剩下的每条语句冷读重物化，
    // 而实测没有收益（22.06 vs 21.06 µs/条）。
    if (midPage) return false
    // sinceLastReleaseMs < 0 = 从未回收过（等价于旧的「冷却已过」）。
    val coolEnough = sinceLastReleaseMs < 0L || sinceLastReleaseMs >= CODE_CACHE_RELEASE_MIN_GAP_MS
    // 一页最多清一次：页中清第二次等于把刚热起来的语句再驱逐一遍。
    val pageFresh = !midPage || !releasedInThisPage
    // 长页负判据：页已跑过 8 s 就别动它，还了也马上重物化。
    val pageShort = !midPage || pageMs < CODE_CACHE_RELEASE_MIDPAGE_MAX_PAGE_MS
    val overWater = maxMiB > 0L && usedMiB * PERCENT_BASE / maxMiB >= CODE_CACHE_RELEASE_HEAP_PERCENT
    return coolEnough && pageFresh && pageShort && overWater
}

/**
 * 堆档 → 语句条目缓存上界（条）。
 *
 * 口径自 2026-12-11（PERF-STMT-BUDGET-ENTRIES）起有两处变化，都来自**设备实测**而不是估算：
 *
 * 1. 核心侧的逐出闸改成**按条记账**（见 `ErbcStream.kt` 的 `runtimeEntryBudget`）：这里的
 *    条数就是真实驻留条数。改造前预算被折成块数（4,096 槽/块），块内填充稀疏时有效容量只有
 *    账面的一成多 —— 同一个 131,072 实际只装得下约 1.95 万条，等于「账面 4 倍、实际 1/6」。
 * 2. 中档（含 512 MiB 挡）曾**下调**到 65,536：ART 上 30 万条聚簇长页实测
 *    131,072 条 → 23.1 µs/条、驻留 85 MB；65,536 条 → 22.6 µs/条、驻留 55 MB、逐出 879 次。
 * 3. 那次下调的**前提后来没了**：它在节点表还是 524,288 时测的，那时节点先撞逐出闸，
 *    语句表抬不抬都看不出来。节点表抬到 2,097,152 后按「档位轮转 × 三轮取 min」重测
 *    （[PerfTurnProbeTest.interleavedStmtGroup]）：32,768 / 65,536 / 131,072 三档 min 为
 *    25.21 / 25.38 / **23.90** µs，三轮里 131,072 每轮都是最快 ⇒ 中档**抬回** 131,072。
 *
 * 分档（判据是**堆上限**而不是当前可用，与 `MemoryBudget` 的档位口径一致）：
 *
 * - `< 384 MiB`（兼容/低内存档，含 256 MiB 档）→ 131,072（基线上界，不动）；
 * - `384 ~ 767 MiB`（含 512 MiB 挡、真机 largeHeap 576 MB）→ 131,072（≈36 MiB）；
 * - `≥ 768 MiB`（768 / 1024 / 放开档）→ 131,072（≈36 MiB）。
 *
 * 注意：这是**上界**不是常驻 —— 条目缓存只在真正物化到的工作集上分配。
 */
internal fun stmtEntryBudgetFor(maxMiB: Long): Int = when {
    maxMiB < TIER_MID_MIN_MIB -> TIER_BASE_ENTRIES
    maxMiB < TIER_HIGH_MIN_MIB -> TIER_MID_ENTRIES
    else -> TIER_HIGH_ENTRIES
}

/**
 * 堆档自适应的**节点表**条目上界（PERF-NODE-BUDGET，2026-12-12，设备实测）。
 *
 * 为什么单独分档而不是沿用核心侧缺省 `RUNTIME_NODE_ENTRY_BUDGET`（524,288）：0.2.490 之后
 * 设备实测（ART，指令模型探针）给出两条：
 *
 * 1. **带参语句是无参语句的 15 倍**：`argcost` 5,000 条样本 void 7.2 µs/条、args 108.4 µs/条，
 *    而 args 档的 `nod`（节点块逐出）达 1,546/5,000 = 31% —— 表达式节点被 LRU 反复扫掉后重解。
 * 2. **抬节点预算直接兑现**：同一批 kwargs 语句 524,288 → 1,048,576 把单价从 108.4 压到
 *    72.0 µs（-34%）、nod 1,546 → 28；200k 条**混合形状长页**上 524k → 1M → 2M → 4M 分别是
 *    24.94 / 21.77 / **18.62** / 22.78 µs，且三档的常驻堆（heapMB 201/214/214/214）**没有差别**
 *    —— 节点不是内存问题，是「预算把工作集扫出去」的问题。
 * 3. 4M 档两轮分别 20.72 / 22.78（一轮更优、一轮退化），没有一致的增益，故不取。
 * 4. **但上面三条都是「JIT 未编译」状态下量的**（2026-12-12 复核）：把每档先跑半页另一段索引
 *    预热、再按档位轮转跑三轮取 min/avg，200k 条混合长页四档变成 524,288 → 9.79 /
 *    1,048,576 → 9.79 / 2,097,152 → 10.87 / 4,194,304 → 11.27 µs —— 大预算不再有任何优势，
 *    2M 反而慢 10%（表更大、跨缓存行）。冷态（未预热）读数 29.08 / 27.12 / 21.28 / 25.05 里
 *    那个「2M 最好」是编译进度差异冒充的。回合的第一步会被 JIT 吃掉，但一条 100 万语句的
 *    回合里 99% 的时间跑在热态，所以按热态取档。
 * 5. 折中取 1,048,576：热态与 524,288 打平（9.79 vs 9.79）、冷态比 524,288 好 7%（27.12 vs
 *    29.08），常驻只多 6 MiB。
 * 6. **2026-12-12 撤回（见 §8）**：第 5 条那 7% 是单次顺序测量的产物，同一份代码节点表 2M 档
 *    先后测出 18.62 与 34.47 µs（JIT 编译进度冒充档位差异）。修好量法后重测，1,048,576 与
 *    524,288 在**热态与冷态都不构成收益**（冷态 7% 落在 ±40% 方差内），而它要多吃 6 MiB ——
 *    这个项目堆长期饱和（116 份直接 OOM），为噪声级别的差异占堆不划算。故中/高档回 524,288。
 *
 * 分档口径与 [stmtEntryBudgetFor] 同一判据（堆上限）：
 * - `< 384 MiB` → 524,288；
 * - `≥ 384 MiB`（含 512 MiB 挡 / 576 MB largeHeap / 大堆档）→ 524,288（**不再抬档**）。
 *
 * 注意：这是**上界**不是常驻 —— 节点块只在真解码到的工作集上分配，堆压回收闸
 * （[com.kotera.port.core.code.Program.releaseRuntimeCodeCaches]）仍是最后一道兜底。
 */
internal fun nodeEntryBudgetFor(maxMiB: Long): Int =
    if (maxMiB < TIER_MID_MIN_MIB) TIER_BASE_NODES else TIER_MID_NODES

/** 节点表基线档上界（条）：与核心侧 `RUNTIME_NODE_ENTRY_BUDGET` 同值。 */
private const val TIER_BASE_NODES = 1 shl 19

/** 节点表中/高档上界（条）：已撤回抬档，与基线同值（理由见 [nodeEntryBudgetFor] §6）。 */
private const val TIER_MID_NODES = 1 shl 19

/** 中档（含 512 MiB 挡）的堆下限（MiB）。 */
private const val TIER_MID_MIN_MIB = 384L

/** 高档的堆下限（MiB）。 */
private const val TIER_HIGH_MIN_MIB = 768L

/** 基线档条目上界（条）：与核心侧 `RUNTIME_STMT_ENTRY_BUDGET` 同值，131,072 条 ≈ 34.6 MiB。 */
private const val TIER_BASE_ENTRIES = 1 shl 17

/** 中档条目上界（条）：131,072 条 ≈ 36 MiB —— 节点表抬到 2M 之后重测回到本档最优（见 [stmtEntryBudgetFor]）。 */
private const val TIER_MID_ENTRIES = 1 shl 17

/** 高档条目上界（条）：131,072 条 ≈ 36 MiB（原基线；大堆档才有富余装下）。 */
private const val TIER_HIGH_ENTRIES = 1 shl 17
