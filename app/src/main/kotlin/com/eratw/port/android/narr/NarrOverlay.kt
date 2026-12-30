package com.eratw.port.android.narr

import com.kotera.port.core.host.NarrTextTransform

/**
 * 叙事译文叠层（NARR-1 批次 2b/2c）：把 [NarrTranslationCache] 接上引擎的
 * [NarrTextTransform] 缝。
 *
 * ## 查询策略（打印热路径，禁重活）
 *
 * 命中 → 返回译文；miss → `null`（放行原串引用，零分配）。**运行期不做任何同步翻译
 * 调用**——译文只来自导入期批量预译的填充（[NarrPretranslation]）；模型不可用/缓存
 * 没有条目时静默回退原文（BOARD NARR-1 口径），实时译写等 MOD-OWN-1-A 的交互可挂起
 * （本波只留缝，不实现）。
 *
 * 查询走缓存的**合并视图**（[NarrTranslationCache.lookupAny]，O(1)）：[original] 不携带
 * 来源信息（print 口径只有片段文本），「这句要不要翻」由缓存内容隐式表达——预译只填口上
 * 包的键，官方文本自然 miss 放行。键是完整原文片段 ⇒ 跨包同文本套同一译文在语义上无歧义。
 */
class NarrOverlay(
    private val cache: NarrTranslationCache,
) : NarrTextTransform {

    override fun apply(original: String): String? = cache.lookupAny(original)
}

/**
 * 导入期批量预译的服务缝（NARR-1 批次 2b）。
 *
 * 两个动作拆开：**枚举**（从导入产物取出待译文本集）与**翻译**（[NarrTranslator] 批量
 * 出译文）。本批落填充/回退链路，枚举器暂缺——串池枚举需要 ErbcReader 深读导入产物，
 * 且真实翻译器本身就是主人单裁项（BOARD 在册）⇒ 两者绑定立卡：翻译器单裁落地时同波
 * 接枚举器（TODO(verify)： ErbcReader 串池面 API 待核）。离线档（[NarrTranslator.Offline]）
 * 下本服务是显式 no-op——预译流程通电但恒零填充，链路可测、线上零行为。
 */
object NarrPretranslation {

    /**
     * 批量预译：[originals] 经 [translator] 出译文后整批入缓存。
     *
     * @return 实际填充条数（miss 不入缓存）。
     */
    fun fill(
        cache: NarrTranslationCache,
        packageId: String,
        originals: Set<String>,
        translator: NarrTranslator,
    ): Int {
        val translated = translator.translate(originals)
        val usable = translated.filterValues { it.isNotEmpty() }
        cache.fill(packageId, usable)
        return usable.size
    }
}
