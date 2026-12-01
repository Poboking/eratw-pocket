package com.eratw.port.android

/**
 * 文件职责：导入链的**失败收口与包身份入口**——纯函数，不碰盘、不碰相位、不读配置。
 * 三处口子共用同一套「折成 [ModImportOutcome.Failed]」与「同集合重导 = 同 packageId」的口径，
 * 搬在一起是为了让这两条不变量只有一处可改。
 *
 * 可见性口径：`failed` 是 [ModImportController] 的 internal 扩展；`packageIdFor` 也是扩展，
 * 但**身份派生的实现**在 E3 语义去重时下沉到 :mod-host 的 [ModPackageIds]——本扩展只是让
 * 导入主链的调用点保持 `packageIdFor(...)` 原样的薄委托，不许在这里再写摘要逻辑。
 */


/**
 * 包身份稳定派生（M2-4 裁定 3）：`kojo-` + sha256(去重后 diskName 按 [ModStore.compareNames]
 * 排序、`\n` 连成整串) 前 8 位十六进制。同集合重导 = 同 packageId = 原地替换；
 * 稳定身份键归 M1-4，本函数不承担跨包身份语义。
 *
 * 唯一实现是 [ModPackageIds.forSourceNames]：预览与导入共用同一份，杜绝「预览按身份 A 读旧版、
 * 导入按身份 B 落盘」。本扩展保留只为让主链调用点零改动（结构闸 `ModImportCriteriaUnityTest` 钉住）。
 */
internal fun ModImportController.packageIdFor(diskNames: List<String>): String =
    ModPackageIds.forSourceNames(diskNames)

/** 失败的统一收口：消息上屏（I7 可定位），异常只进日志面（由调用方决定是否记 logcat）。 */
/**
 * 折成失败面。[cause] 可空：**预期内**的失败（加密包还没给密码）不发散栈——
 * 那是正常玩家流程，不是异常；其余一律带 cause 给取证。
 */
internal fun ModImportController.failed(
    kind: ModImportFailureKind,
    message: String,
    cause: Throwable? = null,
): ModImportOutcome.Failed {
    cause?.printStackTrace()
    return ModImportOutcome.Failed(kind, message)
}

