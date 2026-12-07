package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第五种 kind 的契约闸（CONTRACT-ASSETVAULT §2 要求 1/2）：
 * resource-pack 必须进 KINDS（否则索引解析在 MarketVerifierImpl:137 与 MarketFields:211 拒条），
 * 但绝不进 PUBLISH_KINDS（作者面与本地 draft check 的可上传四项）。
 */
class MarketResourceKindTest {

    private val verifier = MarketVerifierImpl()

    @Test
    fun `资源包kind进KINDS且不进可上传的四项`() {
        assertTrue(MarketContract.KIND_RESOURCE in MarketContract.KINDS)
        assertFalse(MarketContract.KIND_RESOURCE in MarketContract.PUBLISH_KINDS)
        assertEquals(4, MarketContract.PUBLISH_KINDS.size)
        assertEquals(5, MarketContract.KINDS.size)
    }

    private fun draft(kind: String): MarketPackBuilder.Draft = MarketPackBuilder.Draft(
        id = "tw-background-pack",
        version = "1.0.0",
        name = "TW背景图资源包（260807）",
        author = "eratw",
        license = "see-pack",
        minAppVersion = "0.2.489",
        kind = kind,
    )

    @Test
    fun `资源包草稿在本地draft check就被拒`() {
        // 本地 draft check 与发布面同为 PUBLISH_KINDS 四项：即使有人绕过表单构造出
        // resource-pack 草稿，kind 闸也在动盘/上传前当场拒（CONTRACT-ASSETVAULT §2 要求 2）。
        val problem = MarketDraftCheck.checkDraft(draft(MarketContract.KIND_RESOURCE))

        assertEquals(MarketRejectCodes.KIND_INVALID, problem?.code)
        assertEquals(MarketPackBuilder.DraftProblem.Reason.KIND, problem?.reason)
        assertEquals(MarketPackBuilder.DraftProblem.Field.KIND, problem?.field)
        assertTrue("拒因只列可上传四项", problem!!.detail.contains(MarketContract.PUBLISH_KINDS.joinToString(" / ")))
        assertFalse("拒因不许把资源包列成可选项", problem.detail.contains(MarketContract.KIND_RESOURCE))
        assertTrue("currentProblem 同一份判定", MarketDraftCheck.currentProblem(
            draft(MarketContract.KIND_RESOURCE),
            listOf(MarketPackBuilder.SourceFile("resources/a.png", byteArrayOf(1))),
        )?.code == MarketRejectCodes.KIND_INVALID)

        // 四项可上传种类仍放行：只换 kind，其余栏位都合法。
        MarketContract.PUBLISH_KINDS.forEach { kind ->
            assertEquals("可上传种类 $kind 不该被 draft check 拒", null, MarketDraftCheck.checkDraft(draft(kind)))
        }
    }

    @Test
    fun `校验器放行官方资源包外链条目`() {
        // 真值抄自契约 §1（背景图包），URL 为 ASCII 资产名，可直接拼。
        val entry = """
            {"kind":"resource-pack","id":"tw-background-pack","version":"1.0.0",
             "name":"TW背景图资源包（260807）","author":"eratw","license":"see-pack",
             "summary":"官方背景图素材包","minAppVersion":"0.2.489","gameId":null,
             "sourceUrl":"https://github.com/Poboking/eratw-vault",
             "zip":{"url":"https://github.com/Poboking/eratw-vault/releases/download/v1.0.0/tw-background-20260807.zip",
                    "sha256":"f7c3f4161b120ccb6160038ea63da52e5919d77edd00205dd774b83e73d06f57",
                    "bytes":220262363},
             "fileCount":1107,"unpackedBytes":268435456}
        """.trimIndent()
        val json = "{\"schema\":1,\"generatedAt\":\"2026-12-01T00:00:00.000Z\",\"packs\":[$entry]}"

        val parsed = verifier.parseIndex(json, 1_729_000_000_000L)

        assertTrue("resource-pack 应当过 kind 闸", parsed is MarketParseResult.Ok)
        val index = (parsed as MarketParseResult.Ok).value
        assertEquals(0, index.dropped)
        assertEquals(1, index.packs.size)
        assertEquals(MarketContract.KIND_RESOURCE, index.packs.single().kind)
        assertEquals("tw-background-pack", index.packs.single().id)
    }
}
