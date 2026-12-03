package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「测试连接」凭据回写（[applyKeyOutcome]）的行为闸。
 *
 * 钉的是 2026-12-03 玩家实测反馈：测试连接无论成败都把输入框清空、且不挂任何「已保存」
 * 凭据 —— 玩家只能以为密钥被擦了；更糟的是空框状态下顺手点「保存密钥」（空草稿 = 清除
 * 语义）会把真密钥抹掉。三条纪律：
 * 1. 测试后草稿**保留**（框里掩码点就是刚落盘的钥匙，不清空、不回显存储明文）；
 * 2. 草稿落盘成功（无论测试请求成败）必须挂 [AiChatKeyNotice.SAVED] 并点亮 keyStored；
 * 3. 落盘失败不挂凭据，读不出态原样透传，空草稿不动存储指示。
 */
class AiChatKeyOutcomeTest {

    @Test
    fun `测试成功后草稿保留并挂已保存凭据`() {
        val state = AiChatCardState()
        state.keyDraft = "sk-test-123"
        applyKeyOutcome(
            state,
            "sk-test-123",
            AiChatProbe.Result(AiChatTestOutcome(true, "ok"), keySaved = true, keyUnreadable = false),
        )
        assertEquals("草稿不得被测试连接清空（2026-12-03 玩家实测反馈的主诉）", "sk-test-123", state.keyDraft)
        assertEquals(AiChatKeyNotice.SAVED, state.keyNotice)
        assertTrue(state.keyStored)
        assertFalse(state.keyWriteFailed)
        assertFalse(state.keyUnreadable)
    }

    @Test
    fun `测试失败也一样不清空`() {
        // 落盘发生在发请求之前：请求失败不影响「密钥已存」的事实，凭据照挂。
        val state = AiChatCardState()
        state.keyDraft = "sk-test-123"
        applyKeyOutcome(
            state,
            "sk-test-123",
            AiChatProbe.Result(
                AiChatTestOutcome(false, "连接失败：NETWORK"),
                keySaved = true,
                keyUnreadable = false,
            ),
        )
        assertEquals("sk-test-123", state.keyDraft)
        assertEquals(AiChatKeyNotice.SAVED, state.keyNotice)
        assertTrue(state.keyStored)
    }

    @Test
    fun `落盘失败不挂已保存凭据也不点亮存储指示`() {
        val state = AiChatCardState()
        state.keyDraft = "sk-test-123"
        applyKeyOutcome(
            state,
            "sk-test-123",
            AiChatProbe.Result(AiChatTestOutcome(false, "…"), keySaved = false, keyUnreadable = false),
        )
        assertTrue(state.keyWriteFailed)
        assertNull(state.keyNotice)
        assertFalse(state.keyStored)
        assertEquals("落盘失败不碰草稿", "sk-test-123", state.keyDraft)
    }

    @Test
    fun `空草稿测试用已存的钥匙 不动凭据与存储指示`() {
        val state = AiChatCardState()
        state.keyStored = true
        state.keyDraft = ""
        applyKeyOutcome(
            state,
            "",
            AiChatProbe.Result(AiChatTestOutcome(true, "ok"), keySaved = true, keyUnreadable = false),
        )
        assertNull("空草稿没有落盘动作，不该冒出「已保存」凭据", state.keyNotice)
        assertTrue("空草稿没有落盘动作，存储指示不得被改写", state.keyStored)
    }

    @Test
    fun `读不出态原样透传`() {
        val state = AiChatCardState()
        applyKeyOutcome(
            state,
            "sk-test-123",
            AiChatProbe.Result(AiChatTestOutcome(false, "…"), keySaved = true, keyUnreadable = true),
        )
        assertTrue(state.keyUnreadable)
    }
}
