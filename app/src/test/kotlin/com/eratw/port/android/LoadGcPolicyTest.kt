package com.eratw.port.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 段边界自动回收的判据（[LoadGcPolicy.collectOnGrowth]）真值表。
 *
 * 只钉两件事：**普通装载白拿**（无 mod 峰值 225 MiB 一次都不多收）与
 * **带 mod 的超量段收在 70% 水位上**（512 MiB 档 ⇒ 358 MiB，而不是让峰值顶到 444）。
 * 剩下的行为归真机 `load.peak` 的 `series` 与 `gc.auto.*` 读数，不在 JVM 里假装。
 */
class LoadGcPolicyTest {

    @Test
    fun `水线之上且间隔够才收`() {
        // 512 MiB 档的水位 = 358 MiB（70%）
        assertFalse(LoadGcPolicy.collectOnGrowth(usedMiB = 357, maxMiB = 512, sinceCollectedMiB = 400))
        assertTrue(LoadGcPolicy.collectOnGrowth(usedMiB = 358, maxMiB = 512, sinceCollectedMiB = 24))
        // 上一轮刚收过：水线之上也不再白付一刀
        assertFalse(LoadGcPolicy.collectOnGrowth(usedMiB = 444, maxMiB = 512, sinceCollectedMiB = 23))
    }

    @Test
    fun `普通装载即便累计分配很多也不多收`() {
        // 无 mod 装载峰值 225 MiB（报告 0x2026-12-12 的常驻面读数），净增长再大也压在水线下
        assertFalse(LoadGcPolicy.collectOnGrowth(usedMiB = 225, maxMiB = 512, sinceCollectedMiB = 500))
    }
}
