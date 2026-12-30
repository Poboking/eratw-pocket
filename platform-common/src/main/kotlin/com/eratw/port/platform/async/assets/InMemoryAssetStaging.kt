package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import com.kotera.port.core.async.resource.AssetStaging
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 内存产物的「无盘暂存」实现（[AssetStaging] 的第二种形态）。
 *
 * ## 为什么需要它（2026-12-06 审计 A-1）
 *
 * [AssetFileStaging] 的提交语义是「解码产物先序列化成字节落暂存文件，提交时原子 rename 到正式根」。
 * 这条语义对**可序列化**产物（字节 / 文本 / 归档条目）成立；但 Android 侧的解码产物是
 * `android.graphics.Bitmap` —— 它既不在 [DefaultAssetStagingSerializer] 的支持面上（直接抛
 * `IllegalArgumentException`），也不该被序列化：
 *
 * - 位图的唯一用途是**挂进位图池再画出来**，正式根那份 PNG 副本没有任何读者；
 * - 一张 8000x4000 工作表编码成 PNG 是秒级 + 上百 MiB 临时字节（本仓已有多起此类 OOM 报告），
 *   为了一个没人读的文件付这笔代价，是把暂存从「事务保护」变成「每张图一次自杀式编码」。
 *
 * 于是内存产物用本实现：事务语义保留（[write] 发令牌、[commit] 认令牌、[discard] 丢令牌），
 * 但**不做任何 I/O**。「正式指针」在内存产物这一侧就是挂载目标里的那次 `put`
 * —— 它本身就是原子的，不需要磁盘上的中间态。
 *
 * ## 语义边界（与 [AssetFileStaging] 逐条对齐）
 *
 * - 同一 key 重复 [write] ⇒ 令牌换代，旧令牌 [commit] 一律 false（防止「迟到的提交」把
 *   新产物覆盖回旧值）；[discard] 只作废旧令牌，不影响新令牌；
 * - [commit] 是**一次性**的：同令牌提交两次，第二次 false（磁盘实现里第二次 rename 也因为
 *   暂存文件已删而失败，口径一致）；
 * - 令牌只在本实例内有意义，不含路径，故不存在目录穿越面。
 *
 * 线程口径：解码协程（compute 线程）写/提交，VM 线程或 compute 线程都可能提交
 * （取决于挂载目标的离线程能力，见 `AssetMountPort.mountsOffVmThread`），故用并发容器 + 原子序号。
 */
class InMemoryAssetStaging : AssetStaging {

    /** key.keyId → 当前有效令牌（换代即覆盖）。 */
    private val liveTokens = ConcurrentHashMap<String, String>()

    /** 令牌序号：只在同一进程内保证唯一，不参与任何身份判定。 */
    private val sequence = AtomicLong(0L)

    override fun write(key: AssetKey, value: Any): String {
        val token = "mem-" + sequence.incrementAndGet()
        liveTokens[key.keyId] = token
        return token
    }

    override fun commit(key: AssetKey, stagingToken: String): Boolean =
        liveTokens.remove(key.keyId, stagingToken)

    override fun discard(key: AssetKey, stagingToken: String) {
        // 只作废「仍是当前令牌」的那一枚；已换代的令牌什么也不做（不能把新产物一起丢掉）。
        liveTokens.remove(key.keyId, stagingToken)
    }

    /** 当前有效令牌数（诊断 / 单测用）。 */
    fun liveTokenCount(): Int = liveTokens.size
}
