package com.eratw.port.android

import java.io.File

/**
 * 装载进度权重的**自标定**（LOADPROGRESS 波，2026-12-09）。
 *
 * ## 为什么要有它
 *
 * 进度条原来按桌面探针的分段时间定权重，而真机（ART + 512 MiB 挡 + 差し替え包）
 * 各段占比与桌面并不一样：「真机占比待采集」这条 TODO 没有设备就拿不到读数。
 * 本对象把这件事做成闭环：每次成功装载收尾把 `LoadTrace.stageMillis()`（本机实测毫秒）
 * 落盘，下次装载前读回来折成千分权重 —— 跑过一次就按这台机器的真实占比走。
 *
 * ## 口径
 *
 * - 只认**表内**阶段（`LoadPhaseProgress.defaultSlicesPm` 的键）：表外段（`gc.*` / `boot.*` /
 *   `start`）不进权重，它们本来也不推进条。
 * - 读数不足即拒绝（回落缺省表），宁可首启用缺省值，也不拿半张表把比例调歪：
 *   段数 < [MIN_STAGES]、总时长 < [MIN_TOTAL_MS]、或没有 `session.csv`（会话装配必走段）。
 * - 每段权重下限 [PM_FLOOR]：本次没跑到的段（如无注入计划时的 `session.csv.inject`）
 *   留一丁点份额，分母不至于因缺段而归一化失真。
 * - 读写都是 best-effort：落盘失败只降级成「下次仍用缺省值」，绝不影响装载。
 *
 * 无 Android 依赖（纯 `java.io.File` 读写 + 字符串编解码），定向单测直接钉编解码与折算。
 */
internal object LoadWeights {
    const val FILE_NAME = "load-weights.txt"

    /** 参与自标定的最少段数：少于此数的表通常是半路失败的装载，不可信。 */
    private const val MIN_STAGES = 6

    /** 总时长下限（毫秒）：低于它说明读数来自缓存命中/装置，不是真装载。 */
    private const val MIN_TOTAL_MS = 300L

    private const val PM_SCALE = 1000
    private const val PM_FLOOR = 1

    /** 读上次标定；文件缺失 / 坏行 / 读数不足 → null（调用方回落缺省表）。 */
    fun read(dir: File, base: Map<String, Int>): Map<String, Int>? {
        val file = File(dir, FILE_NAME)
        if (!file.isFile) return null
        return runCatching { decode(file.readText(Charsets.UTF_8)) }
            .getOrNull()
            ?.let { toPermille(it, base) }
    }

    /** 落本次实测；读数不足或写盘失败 → 静默跳过（下次仍用缺省/上次的表）。 */
    fun write(dir: File, measuredMs: Map<String, Long>, base: Map<String, Int>) {
        val usable = measuredMs.filterKeys { base.containsKey(it) }
        if (toPermille(usable, base) == null) return
        runCatching { File(dir, FILE_NAME).writeText(encode(usable), Charsets.UTF_8) }
    }

    /** 一行一段：`stage=ms`。 */
    fun encode(ms: Map<String, Long>): String = ms.entries
        .filter { it.value >= 0 }
        .joinToString("\n") { "${it.key}=${it.value}" }

    /** 坏行跳过（不抛）：文件可能是半截写坏，装载不许因此红。 */
    fun decode(text: String): Map<String, Long> = text.lineSequence()
        .mapNotNull { line ->
            val at = line.lastIndexOf('=')
            if (at <= 0) return@mapNotNull null
            val ms = line.substring(at + 1).trim().toLongOrNull() ?: return@mapNotNull null
            line.substring(0, at).trim() to ms
        }
        .toMap()

    /**
     * 实测毫秒 → 表内千分权重；读数不足返回 null。
     *
     * 表内每段都出一条（没测到的记 [PM_FLOOR]），保持返回表与缺省表键集一致 ——
     * `LoadPhaseProgress` 直接用返回值当权重表，缺键会让某个阶段变成「不认识」而停住。
     */
    fun toPermille(ms: Map<String, Long>, base: Map<String, Int>): Map<String, Int>? {
        val usable = ms.filter { base.containsKey(it.key) && it.value >= 0 }
        val total = usable.values.sum()
        val trusted = usable.size >= MIN_STAGES &&
            usable.containsKey("session.csv") &&
            total >= MIN_TOTAL_MS
        if (!trusted) return null
        val out = LinkedHashMap<String, Int>(base.size)
        for (key in base.keys) {
            val share = (usable[key] ?: 0L).toDouble() / total.toDouble()
            out[key] = maxOf(PM_FLOOR, (share * PM_SCALE).toInt())
        }
        return out
    }
}
