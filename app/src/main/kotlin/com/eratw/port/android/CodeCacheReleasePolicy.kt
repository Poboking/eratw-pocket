package com.eratw.port.android

/**
 * 代码缓存堆压回收的水位线（used/max 百分比，两个调用点共用）。
 *
 * 为什么需要这条自救：代码缓存**有上界 ≠ 上界够小**。2026-11-26 真机报告（512 MiB 堆、
 * 崩溃时 used 461 MiB）里账面点名只有 149 MiB；桌面浸泡的类直方图把差额指到解码结点簇
 * （结点对象 + 字面串 + 容器，约 120~150 MiB）—— 那是「丢了重解即可」的缓存，不是活数据。
 * 上界收小会把正常推进拖进逐条重解码，所以走**压力触发**：稳态零成本，堆吃紧时整块还回去。
 *
 * 为什么从 88% 提到 95%：88% 是按「一次 40 B 分配就可能判死」的 OOM 现场反推的，但它同时
 * 落进了**常态水位**。0.2.490 起组合池的缓存三件套才真的能还（`Program.releaseRuntimeCodeCaches`
 * 递归 base 段，见 `UPSTREAM-BUG-PR.md` 的 P26），真机读数随即显示这条自救在长页中途常态开火：
 * `代码缓存：语句缓存 块 0/逐出 341150`、`cache.code where=midpage 节点块 232`，同一份报告里
 * `turn.end ms=21172` —— 一次日结算长页被整块清掉缓存，后半程每句都从 400 MiB 产物冷读重物化，
 * 玩家面上的观感就是「睁开眼睛要好久」。
 *
 * 95%（512 MiB 档 ≈486 MiB、余 26 MiB）只留给真临界：真 OOM 现场在 480/512（93%）就已判死，
 * 但那时靠的是图形 / 串池 / 进程档回收与 GC；代码缓存这一刀放在 95%、再叠长页负判据，
 * 才不会把每一个长页都拖慢。
 */
internal const val CODE_CACHE_RELEASE_HEAP_PERCENT = 95L

/**
 * 页中回收的**长页负判据**：页已经跑了这么久就不再还。
 *
 * 页中回收的代价与回合边界不同：页已结束时清缓存只影响**下一页**起步；页中清掉则让本页剩下
 * 的每一条语句都冷读重物化 —— 长页越跑到后面越不该动它（还了也马上被重新物化，纯亏）。
 * 8 s 是「一次日结算 / 跳日期」与「对话、单次行动」的分界量级：短页从容还，
 * 长页一律留到回合边界再还。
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

/** 页中回收的分块分母：只还最冷的 1/4 块（回合边界整块还）。 */
internal const val CODE_CACHE_RELEASE_MIDPAGE_DIVISOR = 4

/** 百分比判据的基数（`used * 100 / max` 的整数口径），单列一条免吃 MagicNumber。 */
private const val PERCENT_BASE = 100L

/**
 * 现在该不该做这一发堆压回收。
 *
 * **纯函数**：宿主 `GameHost.releaseCodeCachesIfHeapHigh` 只负责取数、调用与记账，判据本身
 * 在这里单测（`CodeCacheReleasePolicyTest`），不必为一个 if 拉起整个宿主。
 *
 * 五条闸（全过才动手）：
 * 1. 堆上限可读（`maxMiB > 0`，宿主拿不到读数时不动手）；
 * 2. 冷却已过（`sinceLastReleaseMs < 0` = 从未回收过，等价于旧的「冷却已过」）；
 * 3. 页中不重复清同一页（`releasedInThisPage`）；
 * 4. 页中只对短页动手（`pageMs < [CODE_CACHE_RELEASE_MIDPAGE_MAX_PAGE_MS]`）；
 * 5. 水位到 [CODE_CACHE_RELEASE_HEAP_PERCENT]。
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
 * `RUNTIME_STMT_ENTRY_BUDGET` 的 131,072 条（≈34.6 MiB）是按 512 MiB 挡「不挤变量与渲染临时」
 * 定的死数；大堆档有富余，把条目预算抬上去，长页工作集才留得住：
 *
 * - `< 384 MiB`（兼容/低内存档，含 256 MiB 档）→ 131,072（基线上界，不动）；
 * - `384 ~ 767 MiB`（含 512 MiB 挡）→ 262,144（≈69 MiB）；
 * - `≥ 768 MiB`（768 / 1024 / 放开档）→ 524,288（≈138 MiB）。
 *
 * 判据是**堆上限**而不是「当前可用」：武装发生在装载收尾，那时还没跑起来，可用堆不代表
 * 峰值可用；按上限分档与 `MemoryBudget` 的档位口径一致，也避免同一台机器两次装载取到不同值。
 *
 * 注意：这是**上界**不是常驻 —— 条目缓存只在真正物化到的工作集上分配，长页跑不到的工作集
 * 不会凭空占掉这几十 MiB。所以大堆档抬高上界不等于抬高稳态占用，只抬高「极端长页」的峰值。
 */
internal fun stmtEntryBudgetFor(maxMiB: Long): Int = when {
    maxMiB < TIER_MID_MIN_MIB -> TIER_BASE_ENTRIES
    maxMiB < TIER_HIGH_MIN_MIB -> TIER_MID_ENTRIES
    else -> TIER_HIGH_ENTRIES
}

/** 中档（含 512 MiB 挡）的堆下限（MiB）。 */
private const val TIER_MID_MIN_MIB = 384L

/** 高档的堆下限（MiB）。 */
private const val TIER_HIGH_MIN_MIB = 768L

/** 基线档条目上界（条）：与核心侧 `RUNTIME_STMT_ENTRY_BUDGET` 同值，131,072 条 ≈ 34.6 MiB。 */
private const val TIER_BASE_ENTRIES = 1 shl 17

/** 中档条目上界（条）：262,144 条 ≈ 69 MiB。 */
private const val TIER_MID_ENTRIES = 1 shl 18

/** 高档条目上界（条）：524,288 条 ≈ 138 MiB。 */
private const val TIER_HIGH_ENTRIES = 1 shl 19
