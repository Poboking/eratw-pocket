package com.eratw.port.android.narr

import java.util.concurrent.ConcurrentHashMap

/**
 * 叙事译文叠层缓存（NARR-1 批次 2b/2c）。
 *
 * 按包隔离的「已插值原文 → 译文」内存表：[lookup] 是按包查询口，[lookupAny] 是打印热路径
 * 的全局查询口（miss 返回 null = 放行原串，零分配），[fill] 是批量预译的填充口（导入期预译
 * 服务用，见 [NarrPretranslation]）。译文是叠层——**不进存档、不写盘**（BOARD NARR-1 口径；
 * 持久化等真实翻译器落地后随主人单裁另议），随进程生命周期，卸载包即清对应分片。
 *
 * 键 = 已插值后的打印片段原文（`LineBufferConsoleSink.print` 口径）。源 ERB 字面量里
 * 不含插值的行，运行期片段与字面量逐字相同 ⇒ 导入期按字面量预译可直接命中；含插值
 * 的行运行期 miss 回退原文（模板级翻译归后续波，不在本批承诺内）。
 *
 * ## 合并视图（为什么 lookupAny 不是遍历各包）
 *
 * 打印热路径每片段查一次，遍历所有包分片是 O(包数)；且同一原文片段跨包撞键时译文语义
 * 相同（键是完整原文，不存在「甲包的译文套到乙包不同文本」）。故填充/摘除时同步维护一张
 * 合并表：fill 写分片 + 合并表，evict 摘分片并把**仅本包持有**的键从合并表摘掉
 * （仍被其它包持有的键保留），lookupAny 只查合并表 O(1)。包隔离语义不变：按包查询
 * [lookup]/[sizeOf]/[evict] 照旧。
 */
class NarrTranslationCache {

    /** 按包分片；包卸载时整片摘除。线程安全：打印与导入分属 VM 线程与导入线程。 */
    private val byPackage = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    /** 合并查询视图（供打印热路径 O(1) 命中；与分片同步维护）。 */
    private val merged = ConcurrentHashMap<String, String>()

    /** 按包查询：命中返回译文；miss 返回 null。 */
    fun lookup(packageId: String, original: String): String? =
        byPackage[packageId]?.get(original)

    /** 全局查询（打印热路径）：命中返回译文；miss 返回 null（无分配）。 */
    fun lookupAny(original: String): String? = merged[original]

    /** 批量填充（导入期预译的写口）；同键后写覆盖。 */
    fun fill(packageId: String, translations: Map<String, String>) {
        if (translations.isEmpty()) return
        byPackage.getOrPut(packageId) { ConcurrentHashMap() }.putAll(translations)
        merged.putAll(translations)
    }

    /**
     * 摘除一个包的全部译文（包卸载 / 禁用翻译时）：分片整片摘，合并表只摘「本包是最后
     * 持有者」的键（仍被其它包持有的键保留）。
     */
    fun evict(packageId: String) {
        val shard = byPackage.remove(packageId) ?: return
        for (key in shard.keys) {
            val stillHeld = byPackage.values.any { it.containsKey(key) }
            if (!stillHeld) merged.remove(key)
        }
    }

    /** 清空（关闭翻译总开关时）。 */
    fun clear() {
        byPackage.clear()
        merged.clear()
    }

    /** 只读快照（诊断/测试用）：包 → 译文条目数。 */
    fun sizeOf(packageId: String): Int = byPackage[packageId]?.size ?: 0
}
