package com.eratw.port.android

import org.junit.Assume.assumeTrue

/**
 * 内置载体（`eratw.family` / `eratw.memory` / `eratw.lw.*`）用例的公共前提。
 *
 * HIMERA-H2（2026-12-03 主人令「内置 MOD 默认不随包」）起，缺省档 `:himera-runtime` 生成
 * 空表、`ModCarrierRegistry` 一个内置载体都不交。以内置载体为输入的用例此时没有输入可验：
 * 这里用 **skip** 明确表达「没跑」—— 既不让循环空转出一片假绿（资产没重生那类失败会静默
 * 消失），也不让整片用例因为产品口径变化而判红。
 *
 * 要真跑这批用例：`./gradlew :app:testDebugUnitTest -PhimeraSamples=1`。
 *
 * 用 JUnit4 的 `Assume`（app 的 test 源集只有 `libs.junit4`，没有 jupiter 运行器）。
 */
internal fun assumeBuiltinCarriers() {
    assumeTrue(
        "缺省档未装配内置载体（-PhimeraSamples=1 才有）；本用例以内置载体为输入",
        ModCarrierRegistry.versionDeclarations().isNotEmpty(),
    )
}
