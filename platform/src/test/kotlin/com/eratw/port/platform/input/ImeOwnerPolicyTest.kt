package com.eratw.port.platform.input

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [ImeOwnerPolicy.of] 的判据：接管优先于一切，其次才看是否有宿主。
 *
 * 缺省档（有宿主、无接管）必须等于 [ImeOwner.INPUT_BAR] —— 与 `ShellState.imeOwner`
 * 的初值一致，保证关态逐位回旧行为。
 */
class ImeOwnerPolicyTest {

    @Test
    fun `接管且已有宿主时归接管方`() {
        assertEquals(ImeOwner.TAKEOVER, ImeOwnerPolicy.of(hasHost = true, takeoverActive = true))
    }

    @Test
    fun `接管且没有宿主时仍归接管方`() {
        assertEquals(
            "接管优先于一切",
            ImeOwner.TAKEOVER,
            ImeOwnerPolicy.of(hasHost = false, takeoverActive = true),
        )
    }

    @Test
    fun `无接管且有宿主时归输入条`() {
        assertEquals(ImeOwner.INPUT_BAR, ImeOwnerPolicy.of(hasHost = true, takeoverActive = false))
    }

    @Test
    fun `无接管且无宿主时无输入主`() {
        assertEquals(ImeOwner.NONE, ImeOwnerPolicy.of(hasHost = false, takeoverActive = false))
    }

    @Test
    fun `枚举三档齐全`() {
        assertEquals(
            listOf(ImeOwner.NONE, ImeOwner.INPUT_BAR, ImeOwner.TAKEOVER),
            ImeOwner.values().toList(),
        )
    }
}
