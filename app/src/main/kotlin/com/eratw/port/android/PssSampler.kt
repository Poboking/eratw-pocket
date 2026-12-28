package com.eratw.port.android

import android.os.Debug
import android.os.SystemClock

/**
 * 进程级内存采样（MEMBUDGET-1 / W1 第二批）：PSS 四列 + 节流。
 *
 * ## 为什么要它
 *
 * 审计结论：运行期**没有任何** PSS / native 采样 —— `Debug.getMemoryInfo` 只在崩溃报告里
 * 采一次（`ErrorReportCollector`），于是六个资源池一直在「看不见整个进程」的状态下各自做
 * 决定。本类是那条缺口的读数面：`totalPss` / `dalvikPss` / `nativePss` / `otherPss` 四列
 * 原样采下，单位统一 KiB → 字节。
 *
 * ## 三条纪律（主人 2026-12-01 裁定）
 *
 * 1. **不把 `memoryClass` 当 PSS 分母**：那是设备给应用的「内存等级」提示，不是进程上限；
 *    本类不产出任何分母，`processCeiling` 由后续真机校准给出（当前 = 未校准）。
 * 2. **未校准 ⇒ 压力判定不吃 PSS 分支**：这是 `MemoryBudget.Reading.pssCalibrated` 的事，
 *    本类只负责如实报 `false`，不许在这里拍一个「看起来合理」的分母。
 * 3. **低频**：`Debug.getMemoryInfo` 要走 binder / 读 `/proc`，官方也提示不要高频轮询；
 *    这里 1 s 节流 + 复用同一个 [Debug.MemoryInfo] 实例（该对象内部有 native 数组，
 *    每次新建都是白花的分配）。
 *
 * 线程：本对象自身跨线程安全（四列读数与时刻在同一把锁里取，取完即放），但**调用线程有约定**：
 * 只许由 `RunWatch.snapshot`（走后台快照车道，见 `SnapshotDispatchLane`）或崩溃报告路径调用，
 * **不许**在 UI 线程（`onTrimMemory` / `onPause` / `pinSlowUi`）同步调 —— 0.2.490 真机报告
 * `eratw-report-20261227-141522.txt` 里 `onTrimMemory → forceSample → snapshot → sample` 把
 * 主线程卡在 `Debug.getMemoryInfo` 达 1894ms（哨兵判 ui-stalled）。
 * 失败一律返回 `null`（不编读数）——调用方按「这一拍没采到」处理。
 */
internal object PssSampler {

    /** 两次真正采样之间的最小间隔（毫秒）。 */
    const val MIN_INTERVAL_MS = 1_000L

    private const val KIB = 1024L

    /** 字节 → MiB 的除数（诊断行用）。 */
    private const val BYTES_PER_MIB = 1024L * 1024L

    private val lock = Any()

    /** 复用实例：`Debug.MemoryInfo` 的字段是 native 侧填的，重建没有意义。 */
    private val info = Debug.MemoryInfo()

    private var lastAtMs = -1L
    private var last: Sample? = null

    /**
     * 一次采样（字节）。
     *
     * @property totalBytes `totalPss`
     * @property dalvikBytes `dalvikPss`（Java 堆 + ART 内部）
     * @property nativeBytes `nativePss`
     * @property otherBytes `otherPss`（代码、栈、共享页摊销等）
     * @property atMs 采样时刻（`SystemClock.elapsedRealtime` 口径）
     */
    data class Sample(
        val totalBytes: Long,
        val dalvikBytes: Long,
        val nativeBytes: Long,
        val otherBytes: Long,
        val atMs: Long,
    )

    /**
     * 取一拍（节流）。
     *
     * @return 本次新采到的读数；`null` = 间隔未到（读 [lastSample]）或采样失败
     */
    fun sample(nowMs: Long = SystemClock.elapsedRealtime()): Sample? = synchronized(lock) {
        if (lastAtMs >= 0L && nowMs - lastAtMs < MIN_INTERVAL_MS) return null
        val fresh = runCatching {
            synchronized(info) { Debug.getMemoryInfo(info) }
            Sample(
                totalBytes = info.totalPss.toLong() * KIB,
                dalvikBytes = info.dalvikPss.toLong() * KIB,
                nativeBytes = info.nativePss.toLong() * KIB,
                otherBytes = info.otherPss.toLong() * KIB,
                atMs = nowMs,
            )
        }.getOrNull()
        if (fresh != null) {
            lastAtMs = nowMs
            last = fresh
        }
        fresh
    }

    /** 最近一次采到的读数（可能已过期）；从没采到过 = `null`。 */
    fun lastSample(): Sample? = synchronized(lock) { last }

    /** 诊断一行：`pss=690/437/99/154MiB`（total/dalvik/native/other）；没采到写 `pss=?`。 */
    fun describe(): String {
        val s = lastSample() ?: return "pss=? (uncal)"
        return "pss=${mib(s.totalBytes)}/${mib(s.dalvikBytes)}/${mib(s.nativeBytes)}/${mib(s.otherBytes)}MiB (uncal)"
    }

    private fun mib(bytes: Long): String = (bytes / BYTES_PER_MIB).toString()
}
