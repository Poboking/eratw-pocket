package com.eratw.port.android.narr

/**
 * 叙事翻译器 SPI（NARR-1 批次 2b = CONTRACT-NARR1-FAMILY 批次 2）。
 *
 * 译文数据源的**唯一**抽象缝：宿主（app 壳层）持有本接口的实现并喂给 [NarrOverlay]；
 * 模型不可用/未配置时用 [OfflineTranslator]（恒 miss）——BOARD NARR-1 口径「模型不可用时
 * 静默回退原文」的落点就是这一条。外部 LLM 服务的具体绑定属主人单裁项（BOARD 在册），
 * 单裁落地前线上恒走离线档。
 *
 * ## 批量语义
 *
 * [translate] 收一批已插值原文、回「原文 → 译文」的**部分映射**：只含能译的条目，
 * 缺席键 = 该条 miss（叠层放行原文）。禁止返回 null 映射或抛异常表达「服务不可用」——
 * 服务不可用就回空映射（静默回退，不惊动打印热路径）。
 */
fun interface NarrTranslator {

    /**
     * 批量翻译一批已插值原文（[LineBufferConsoleSink.print] 口径的片段）。
     *
     * @return 只含译出的条目；缺席键 = miss（原文回退）。
     */
    fun translate(originals: Set<String>): Map<String, String>

    /** 离线档：恒 miss（空映射）——静默回退链的缺省实现，无任何外部依赖。 */
    class Offline : NarrTranslator {
        override fun translate(originals: Set<String>): Map<String, String> = emptyMap()
    }
}
