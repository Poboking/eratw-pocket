package com.eratw.port.platform.image

/**
 * native 位图生命周期的计数面（MEMBUDGET-1 / W1 第二批）。
 *
 * ## 它回答什么
 *
 * 主人 2026-12-01 第四条审计要求：「一张图片加载后实际被哪些缓存持有、逐出后 native 是否
 * 真正释放、重复加载同一文件是否产生重复分配」。这三问都不是预算问题，而是**生命周期**问题，
 * 光看 `cacheBytes()`（登记在册的字节）答不出来 —— 那只是「账上有多少」，不是「实际有几份」。
 *
 * 本类只记**事件**，不做判式、不碰 Android API：
 *
 * | 计数 | 含义 | 采集点 |
 * |---|---|---|
 * | `decodeAttempts` | 真正走到解码的次数 | 两条解码路径（按名 / 按路径） |
 * | `repeatDecodes` | 同一 key 第 2 次及以后解码的次数 | 同上，靠 [remember] 的键集 |
 * | `sheetEvictions` | 工作表缓存逐出（含同键替换）条数 | `sheetCache.entryRemoved` |
 * | `demotedEvictions` | 降级位图缓存逐出条数 | `demotedCache.entryRemoved` |
 * | `recycles` | 宽限期后真正 `recycle()` 的位图数 | `recycleSheetBitmap` |
 * | `recycleSkipped` | 出队时发现已回收/解不出（不重复回收） | 同上 |
 * | `crossTableHolds` | 同一 key 同时被两张表持有的次数 | `cacheFile` 的两支写入 |
 *
 * ## 为什么「跨表双持」要单独数
 *
 * 它是三个问题里唯一一个**确定性缺陷**（不是取舍）：同一个文件在 `sheetCache` 与 `fileCache`
 * 各留一份 native 位图，等于同屏像素翻倍。W1 只观测不改法（主人口径：资源身份统一属后续
 * 结构性改造）；这个计数就是那条改造的**量化依据** —— 真机上它是 0，那这条就先不立项。
 *
 * ## 线程与内存
 *
 * 解码在 worker / UI / VM 线程都会走到，所以计数全在一把锁里做 `Long++`；
 * 去重键集封顶 [DEFAULT_KEY_MEMORY] 条（按插入序剔旧），不给「玩十几个小时」留无界增长。
 */
class LifecycleCounters(private val keyMemory: Int = DEFAULT_KEY_MEMORY) {

    init {
        require(keyMemory > 0) { "keyMemory 必须 > 0（实际 $keyMemory）" }
    }

    private val lock = Any()
    private var decodeAttempts = 0L
    private var repeatDecodes = 0L
    private var sheetEvictions = 0L
    private var demotedEvictions = 0L
    private var recycles = 0L
    private var recycleSkipped = 0L
    private var crossTableHolds = 0L

    /** 见过的解码键（插入序，超 [keyMemory] 剔最旧）。只在 [lock] 内动。 */
    private val seen = LinkedHashMap<String, Unit>(INITIAL_KEY_CAPACITY)

    /** 一次解码请求；同键第二次起计 [repeatDecodes]。 */
    fun onDecode(key: String) {
        synchronized(lock) {
            decodeAttempts++
            if (seen.put(key, Unit) != null) repeatDecodes++
            while (seen.size > keyMemory) {
                val eldest = seen.keys.firstOrNull() ?: break
                seen.remove(eldest)
            }
        }
    }

    /** 工作表缓存逐出一条（含同键替换：旧图作废也是「又解了一份」的证据）。 */
    fun onSheetEvict() {
        synchronized(lock) { sheetEvictions++ }
    }

    /** 降级位图缓存逐出一条。 */
    fun onDemotedEvict() {
        synchronized(lock) { demotedEvictions++ }
    }

    /**
     * 排干队列里的一张。
     *
     * @param alreadyRecycled 出队时发现已是回收态（跳过，不重复 `recycle`）
     */
    fun onRecycle(alreadyRecycled: Boolean) {
        synchronized(lock) {
            if (alreadyRecycled) recycleSkipped++ else recycles++
        }
    }

    /** 同一 key 同时被两张表持有（各自一份 native 位图）。 */
    fun onCrossTableHold() {
        synchronized(lock) { crossTableHolds++ }
    }

    /** 只读快照（诊断 / 报告用，低频）。 */
    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            decodeAttempts = decodeAttempts,
            repeatDecodes = repeatDecodes,
            sheetEvictions = sheetEvictions,
            demotedEvictions = demotedEvictions,
            recycles = recycles,
            recycleSkipped = recycleSkipped,
            crossTableHolds = crossTableHolds,
            trackedKeys = seen.size,
        )
    }

    /**
     * 一行诊断（并进既有 graphics 报行 / 快照）。
     *
     * @param pendingRecycle 宽限期队列里还没排干的张数（`sheetRecycle.size`）
     */
    fun describe(pendingRecycle: Int): String {
        val s = snapshot()
        return "lifecycle dec=${s.decodeAttempts} rep=${s.repeatDecodes} " +
            "evict=${s.sheetEvictions}+${s.demotedEvictions} rec=${s.recycles}/${s.recycleSkipped} " +
            "xhold=${s.crossTableHolds} pend=$pendingRecycle keys=${s.trackedKeys}"
    }

    /** 计数的只读快照。字段全为 `Long`（诊断口径，不做单位换算）。 */
    data class Snapshot(
        val decodeAttempts: Long,
        val repeatDecodes: Long,
        val sheetEvictions: Long,
        val demotedEvictions: Long,
        val recycles: Long,
        val recycleSkipped: Long,
        val crossTableHolds: Long,
        val trackedKeys: Int,
    )

    private companion object {
        /** 去重键集上限：4,096 个资源名 ≈ 200 KB 量级，覆盖一局全部图片绰绰有余。 */
        const val DEFAULT_KEY_MEMORY = 4_096

        /** 键集初始容量（常见一局用几百张图，一次分配够用）。 */
        const val INITIAL_KEY_CAPACITY = 64
    }
}
