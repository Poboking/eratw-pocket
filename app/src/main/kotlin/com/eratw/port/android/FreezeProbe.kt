package com.eratw.port.android

import android.os.Debug

/**
 * DAY4-FREEZE 的薄采集口：只负责「把系统读数变成几行文本」，判式与组装都在 [FreezeReport]。
 *
 * 三条纪律：
 * 1. **每一项都 `runCatching`**：取证线程上任何一次读取失败都只让那一节写 `?`，绝不抛；
 * 2. **不做热路径工作**：只在哨兵钉发（≥30 s 一发）时调，不在帧循环里碰；
 * 3. **不缓存、不改全局**：本对象无状态（core 层禁静态可变全局的口径，app 层也不另造例子）。
 */
internal object FreezeProbe {

    /** 线程快照上限：超过就按线程名截断并在首行标 `+N more`。 */
    const val MAX_THREADS = 40

    /** 每条线程保留的栈帧数。 */
    const val MAX_FRAMES_PER_THREAD = 3

    /**
     * ART GC 读数（次数 / 累计耗时 / 阻塞型 GC 次数与耗时）。
     *
     * `Debug.getRuntimeStat` 的键是 ART 的稳定统计名（Android 7+）；读不到就写 `?`。
     * 单位：`*-count` 为次，`*-time` 为毫秒（ART 口径）。
     */
    fun gcLines(): List<String> = runCatching {
        val count = stat("art.gc.gc-count")
        val timeMs = stat("art.gc.gc-time")
        val blocking = stat("art.gc.blocking-gc-count")
        val blockingMs = stat("art.gc.blocking-gc-time")
        listOf(
            "gc count=$count timeMs=$timeMs blocking=$blocking blockingMs=$blockingMs",
        )
    }.getOrElse { listOf("?") }

    private fun stat(key: String): String =
        runCatching { Debug.getRuntimeStat(key) }.getOrNull() ?: "?"

    /**
     * 全进程线程快照：`name(prio) state | frame1 <- frame2 <- frame3`。
     *
     * 为什么按名字排序而不按 CPU：`Thread.getAllStackTraces` 不提供 CPU 时间，
     * 取 CPU 要读 `/proc/<tid>/stat` 并对每个线程 stat 一次（40 个线程 = 40 次 open），
     * 在冻结现场做这件事本身就可能把取证拖成第二次卡顿。名字排序虽不「按热排」，
     * 但稳定、可比、零额外 IO —— 现场的价值在「有哪些线程停在哪」，不在精确排行。
     */
    fun threadLines(max: Int = MAX_THREADS): List<String> = runCatching {
        val traces = Thread.getAllStackTraces()
        val names = traces.keys.mapNotNull { it.name }.sorted()
        val lines = ArrayList<String>(minOf(names.size, max) + 1)
        for (name in names.take(max)) {
            val thread = traces.keys.firstOrNull { it.name == name } ?: continue
            val frames = traces[thread].orEmpty().take(MAX_FRAMES_PER_THREAD)
                .joinToString(" <- ") { it.toString() }
            lines += "${thread.name} state=${thread.state} | ${frames.ifEmpty { "-" }}"
        }
        if (names.size > max) lines += "+${names.size - max} more"
        lines
    }.getOrElse { listOf("?") }

    /** 解码面读数：把调用方给的一行读数原样带过来，缺就读 `?`。 */
    fun decodeLines(readout: () -> String?): List<String> = runCatching {
        listOfNotNull(readout()?.takeIf { it.isNotBlank() }).ifEmpty { listOf("?") }
    }.getOrElse { listOf("?") }
}
