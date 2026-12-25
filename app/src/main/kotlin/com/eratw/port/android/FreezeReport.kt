package com.eratw.port.android

import java.io.File
import java.io.FileOutputStream

/**
 * 第四游戏日卡死（DAY4-FREEZE）的**独立取证报告**：把「同一时刻的一页纸」写到盘上。
 *
 * ## 它补的是哪条缝
 *
 * 现有取证是三条各管一段的线：`StallSentinel` 抓主线程/VM 两条栈（进程内存里）、
 * `StallSceneLog` 把栈跨进程落盘、`RunWatch.forceSample` 落一条 `mem.txt` 内存快照。
 * 玩家反馈的「第四个游戏日左右卡死退出」如果只靠这三条，回答不了「卡在哪一段」：
 * 栈能说「主线程停在 X」，内存能说「当时 PSS 多少」，但**同一时刻的解码队列深度、GC 停顿、
 * 游戏日/回合阶段**都没有落盘 ⇒ 归因只能靠猜，而主人明令不许默认归因内存。
 *
 * 本类只做一件事：把七节读数按同一个 timebase 拼成一页，**只写文件、不参与任何判式**。
 *
 * ## 七节与缺省纪律
 *
 * `[时间轴] [主线程] [VM] [解码] [内存] [GC] [线程]` —— 任何一节没有读数就写 `?`，
 * **不许留空行冒充已采**（空行读起来像「采到了但没内容」，比缺失更有害）。
 *
 * ## 体积与滚动
 *
 * 单份 ≤ [MAX_BYTES]（超了截断并显式标 `truncated`），目录内保留 [MAX_FILES] 份、
 * 按 mtime 删最旧；写用 `*.tmp` + rename，冷启/并发读不会读到半份。
 *
 * ## 线程
 *
 * 只由哨兵线程在钉发那一刻调（冷却 30 s ⇒ 最密 30 s 一发），不占主线程、不碰 VM 线程状态。
 */
internal object FreezeReport {

    /** `filesDir` 下的独立目录：与 `eratw-stall`、轨迹、mem 快照互不覆盖。 */
    const val DIR_NAME = "eratw-freeze"

    /** 目录内保留份数（超了删最旧）。 */
    const val MAX_FILES = 8

    /** 单份字节上限：七节齐全时约 20–40 KB，64 KB 是防「线程数爆炸」的硬帽。 */
    const val MAX_BYTES = 64 * 1024

    /** 字节 → MiB（调用方拼内存行用；只换算，不含任何预算语义）。 */
    const val MIB: Long = 1024L * 1024L

    /** 报告侧小节标题（与 `[主线程冻结现场]` 并列、不重复堆栈）。 */
    const val HEADER = "[第四游戏日卡死取证]"

    /** 七节名（顺序即文件顺序）。 */
    val SECTION_NAMES = listOf("时间轴", "主线程", "VM", "解码", "内存", "GC", "线程")

    /** 一份待写报告：七节正文，每节若干行。 */
    data class Sections(
        val timeline: List<String> = emptyList(),
        val mainThread: List<String> = emptyList(),
        val vm: List<String> = emptyList(),
        val decode: List<String> = emptyList(),
        val memory: List<String> = emptyList(),
        val gc: List<String> = emptyList(),
        val threads: List<String> = emptyList(),
    ) {
        /** 按 [SECTION_NAMES] 顺序取（越界即编程错误，构造期已由七参构造固定七项）。 */
        fun asList(): List<List<String>> = listOf(timeline, mainThread, vm, decode, memory, gc, threads)
    }

    /** 截断标记：一旦超帽，末行显式标出，避免读的人以为报告完整。 */
    const val TRUNCATED_MARKER = "truncated"

    /** 行数与文本的初始容量（纯预分配，不影响内容）。 */
    private const val INITIAL_LINE_CAPACITY = 64

    private const val INITIAL_TEXT_CAPACITY = 4096

    /**
     * 渲染成整份文本（纯函数，单测直接断言形状）。
     *
     * 少给一节就是 `emptyList`，那一节写 `?`，不许静默丢节。
     *
     * @param wallClockMs 墙钟（只在首行记一次，其余相对时刻统一 elapsed 口径）
     * @param atMs 钉发时刻（`SystemClock.elapsedRealtime`）
     * @param uiAgeMs 主线程心跳距今
     */
    fun render(wallClockMs: Long, atMs: Long, uiAgeMs: Long, sections: Sections): String {
        val lines = ArrayList<String>(INITIAL_LINE_CAPACITY)
        lines += HEADER
        lines += "wall=$wallClockMs atMs=$atMs uiFrozen=${uiAgeMs}ms"
        val bodies = sections.asList()
        for (i in SECTION_NAMES.indices) {
            lines += "[${SECTION_NAMES[i]}]"
            val body = bodies[i].filter { it.isNotBlank() }
            if (body.isEmpty()) lines += "?" else body.forEach { lines += it.trimEnd() }
        }
        // 体积按 **UTF-8 字节** 算，不按 char 算：线程行里带中文时 1 char 可能是 3 B，
        // 按 char 截会把「64 KB 上限」悄悄放大到 190 KB（契约 §3 的硬帽就形同虚设）。
        val markerBytes = byteLen(TRUNCATED_MARKER) + 1
        val cap = MAX_BYTES - markerBytes
        val out = StringBuilder(INITIAL_TEXT_CAPACITY)
        var used = 0
        for (line in lines) {
            val cost = byteLen(line) + 1
            if (used + cost > cap) {
                out.append(TRUNCATED_MARKER).append('\n')
                return out.toString()
            }
            out.append(line).append('\n')
            used += cost
        }
        return out.toString()
    }

    private fun byteLen(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    /**
     * 落盘一份（哨兵线程调）。
     *
     * @return 写出的文件；任何失败返回 `null`，**绝不抛**（取证不许拖累哨兵线程）
     */
    fun write(
        dir: File,
        text: String,
        wallClockMs: Long = System.currentTimeMillis(),
    ): File? = runCatching {
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val name = "freeze-$wallClockMs.txt"
        val target = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            return null
        }
        prune(dir)
        target
    }.getOrNull()

    /** 只留 mtime 最新的 [keep] 份（`*.tmp` 残留一并清掉）。 */
    fun prune(dir: File, keep: Int = MAX_FILES) {
        runCatching {
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            files.filter { it.name.endsWith(".tmp") }.forEach { it.delete() }
            val reports = files.filter { it.name.startsWith("freeze-") && it.name.endsWith(".txt") }
                .sortedByDescending { it.lastModified() }
            reports.drop(keep).forEach { it.delete() }
        }
    }

    /** 现有份数（诊断/单测用）。 */
    fun count(dir: File): Int = dir.listFiles()
        ?.count { it.isFile && it.name.startsWith("freeze-") && it.name.endsWith(".txt") } ?: 0
}
