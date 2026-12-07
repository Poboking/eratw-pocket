package com.eratw.port.android.narr

/**
 * 叙事译文叠层的进程级运行时（NARR-1 批次 2c 装配帮助口）。
 *
 * 持有唯一一份 [NarrTranslationCache]（内存、不进存档；见该类 KDoc 的落盘裁定）与全局
 * 叠层 [overlay]。GameHost 在会话装配期按开关取用：
 * - 开关关 → 不给 console 挂变换（`narrTextTransform = null`，逐字节零漂移）；
 * - 开关开 → `console.narrTextTransform = overlay`，打印先查缓存、miss 放行原文。
 *
 * 预译填充走 [cache] 的 `fill(packageId, …)`（按包隔离入库，同时进合并查询视图；翻译源
 * 接入波只需调用它，不改本对象形状）；`overlay` 用 [NarrTranslationCache.lookupAny] 的
 * 全局视图查询（O(1) 打印热路径）。
 *
 * 线程：cache 线程安全；[overlay] 惰性构造一次后只读引用。
 */
object NarrOverlayRuntime {

    /** 唯一一份叠层缓存（进程生命周期；包卸载走 [NarrTranslationCache.evict]）。 */
    val cache: NarrTranslationCache = NarrTranslationCache()

    /** 全局叠层（GameHost 装配期挂给 console；miss 放行原文）。 */
    val overlay: NarrOverlay by lazy { NarrOverlay(cache) }
}
