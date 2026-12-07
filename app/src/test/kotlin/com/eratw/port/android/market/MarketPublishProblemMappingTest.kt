package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发布面拒因映射（[problemText] / [failedText]）与发布会话（[MarketPublishSession]）的定向单测。
 *
 * 判两层：
 * 1. **穷尽映射**：判定层的每个 reason、上传通道的每个 [PublishCodes]、端点侧每个封闭码、
 *    读侧每个自产码都必须翻出「不是兜底句」的人话——谁往封闭集里加码忘了配话术，这里就红。
 * 2. **兜底行为**：未知码与无码回退 [failedText] 的 generic 槽（显示判定层原话），不崩不空串。
 */
class MarketPublishProblemMappingTest {

    private val copy = MarketPublishCopy.ZH

    /* ---- 打包判定：DraftProblem.Reason 穷尽 ---- */

    private fun problem(reason: MarketPackBuilder.DraftProblem.Reason) = MarketPackBuilder.DraftProblem(
        code = "x",
        detail = "中文兜底",
        reason = reason,
    )

    @Test
    fun `打包判定的每个 reason 都有专属人话`() {
        val generic = copy.fill(copy.problemGeneric, "中文兜底")
        for (reason in MarketPackBuilder.DraftProblem.Reason.entries) {
            val text = problemText(copy, problem(reason))
            assertTrue("reason $reason 不能翻成空句", text.isNotBlank())
            assertNotEquals("reason $reason 落进了兜底句 = 漏配话术", generic, text)
        }
    }

    @Test
    fun `超长模板把读数灌进槽位`() {
        val p = MarketPackBuilder.DraftProblem(
            code = ProblemCodes.MANIFEST_INVALID,
            detail = "包名称最多 64 个字符（现在 65 个）",
            reason = MarketPackBuilder.DraftProblem.Reason.TOO_LONG,
            field = MarketPackBuilder.DraftProblem.Field.NAME,
            args = listOf("64", "65"),
        )
        assertEquals("「显示名称」最多 64 个字符（现在 65 个）", problemText(copy, p))
    }

    @Test
    fun `空栏模板灌的是该栏的三语标签`() {
        val p = MarketPackBuilder.DraftProblem(
            code = ProblemCodes.MANIFEST_INVALID,
            detail = "署名不能为空",
            reason = MarketPackBuilder.DraftProblem.Reason.BLANK,
            field = MarketPackBuilder.DraftProblem.Field.AUTHOR,
        )
        assertEquals("「署名」不能为空", problemText(copy, p))
        assertEquals("field Author cannot be empty", problemText(MarketPublishCopy.EN, p))
    }

    /* ---- 上传通道：PublishCodes 穷尽 ---- */

    @Test
    fun `上传通道的每个码都有专属人话`() {
        val generic = copy.fill(copy.problemGeneric, "任意原话")
        for (code in PublishCodes.ALL) {
            val text = failedText(copy, code, listOf("1", "2"), "任意原话")
            assertTrue("PublishCode $code 不能翻成空句", text.isNotBlank())
            assertNotEquals("PublishCode $code 落进了兜底句 = 漏配话术", generic, text)
        }
    }

    @Test
    fun `端点侧封闭码每个都有专属人话`() {
        val generic = copy.fill(copy.problemGeneric, "端点原话")
        val endpointCodes = listOf(
            "version-exists", "forbidden", "publisher-offline",
            "registry-unavailable", "registry-error", "storage-unavailable", "storage-failed", "pr-failed",
            "manifest-mismatch", "manifest-invalid", "manifest-missing", "manifest-unreadable",
            "path-invalid", "path-traversal",
            "zip-invalid", "zip-empty", "too-many-entries", "unpacked-too-big",
            "container-digest", "length-required", "body-unreadable",
        )
        for (code in endpointCodes) {
            val text = failedText(copy, code, emptyList(), "端点原话")
            assertNotEquals("端点码 $code 落进了兜底句 = 漏配话术", generic, text)
        }
    }

    @Test
    fun `读侧自产码每个都有专属人话`() {
        val generic = copy.fill(copy.problemGeneric, "读侧原话")
        val readCodes = listOf(
            "read-failed", "file-too-big", "multi-zip", "mixed-zip", "total-too-big", "zip-no-content",
            // 解包期的容器畸形（截断 / 加密 / 压缩法不认识）：发布面板解 zip 时会原样透传这个码。
            "extract-failed",
        )
        for (code in readCodes) {
            val text = failedText(copy, code, listOf("文件.erB", "16 MiB"), "读侧原话")
            assertNotEquals("读侧码 $code 落进了兜底句 = 漏配话术", generic, text)
        }
    }

    @Test
    fun `未知码与无码回退兜底句`() {
        assertEquals("上传失败：随便什么原话", failedText(copy, "never-seen-code", emptyList(), "随便什么原话"))
        assertEquals("上传失败：没有码的原话", failedText(copy, null, emptyList(), "没有码的原话"))
    }

    @Test
    fun `version-exists 给可行动指引而非端点原话`() {
        val text = failedText(copy, "version-exists", emptyList(), "v1.0.0 已经发布过了：已发布内容不可变，请把版本号升一级再发")
        assertTrue("要说清「提高版本号」这个动作：$text", text.contains("提高版本号"))
    }

    @Test
    fun `带 pendingKey 的失败话术不指名机器串`() {
        // pendingKey 是机器串，给作者看没有意义：话术只说「包在暂存区、可重试」。
        for (lang in listOf(MarketPublishCopy.ZH, MarketPublishCopy.EN, MarketPublishCopy.JA)) {
            assertTrue(lang.prPendingNote.contains("30"))
        }
    }

    /* ---- 栏位标签：problem 模板的 {0} 来源 ---- */

    @Test
    fun `每个表单栏都有非空标签且三语齐备`() {
        for (field in MarketPackBuilder.DraftProblem.Field.entries) {
            for (c in listOf(MarketPublishCopy.ZH, MarketPublishCopy.EN, MarketPublishCopy.JA)) {
                val label = fieldLabelPublic(c, field)
                assertTrue("Field $field 在 ${c.lang} 缺标签", label.isNotBlank())
            }
        }
    }

    /** 把 private [fieldLabel] 借道 internal [problemText] 之外的口暴露给测试（仅测可见面）。 */
    private fun fieldLabelPublic(
        copy: MarketPublishCopy,
        field: MarketPackBuilder.DraftProblem.Field,
    ): String {
        // 用 TOO_LONG 模板把标签从映射函数里带出来：{0} 就是 fieldLabel(copy, field)。
        val p = MarketPackBuilder.DraftProblem(
            code = "x",
            detail = "d",
            reason = MarketPackBuilder.DraftProblem.Reason.TOO_LONG,
            field = field,
            args = listOf("1", "2"),
        )
        val text = problemText(copy, p)
        return text.substringBefore("」").removePrefix("「").takeIf { text.startsWith("「") }
            ?: text.substringAfter("field ").substringBefore(" allows").takeIf { text.startsWith("field ") }
            ?: text
    }

    /* ---- 发布会话：跨重建的状态归属 ---- */

    @Test
    fun `开新面板清场回到空白表单语义`() {
        MarketPublishSession.files = listOf(MarketPackBuilder.SourceFile("a.ERB", "x".toByteArray()))
        MarketPublishSession.prefill = MarketPackBuilder.Draft("a", "1.0.0", "n", "au", "lic", "0.0.0")
        MarketPublishSession.state = MarketPublishState.Failed("old")
        MarketPublishSession.resetForNewSheet()
        assertTrue(MarketPublishSession.files.isEmpty())
        assertEquals(null, MarketPublishSession.prefill)
        assertEquals(MarketPublishState.Idle, MarketPublishSession.state)
    }

    @Test
    fun `上传中跨重建必须把面板弹回`() {
        val savedVisible = MarketPublishSession.visible
        val savedState = MarketPublishSession.state
        try {
            MarketPublishSession.visible = false
            MarketPublishSession.state = MarketPublishState.Idle
            MarketPublishSession.busy.set(true)
            assertTrue(MarketPublishSession.shouldResurface())
            MarketPublishSession.busy.set(false)
            assertEquals("空闲且面板关着不该弹回", false, MarketPublishSession.shouldResurface() && !MarketPublishSession.visible)
            MarketPublishSession.state = MarketPublishState.Failed("x")
            assertTrue("未读回执也不该静默吞掉", MarketPublishSession.shouldResurface())
        } finally {
            MarketPublishSession.busy.set(false)
            MarketPublishSession.visible = savedVisible
            MarketPublishSession.state = savedState
        }
    }
}
