package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * 发布包构建侧（[MarketPackBuilder] + [MarketPackZip]）的定向单测。
 *
 * 三条主线：
 * 1. **确定性**：同一份内容无论打几次、文件勾选顺序如何，容器必须逐字节相同。这是幂等与
 *    「同内容重复发布」判定的地基——一旦漂移，同样一个包每次上传都是一个新哈希。
 * 2. **清单正确性**：路径前缀、bytes、sha256 逐项；zip 能被自家读侧（[MarketZip]）解出来，
 *    说明写侧不是「自己造了个只有自己能读的格式」。
 * 3. **拒绝面**：非法 id / 空文件集 / 套装外路径，必须给作者一句能行动的人话。
 */
class MarketPackBuilderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun draft(
        id: String = "demo.pack",
        version: String = "1.0.0",
        name: String = "演示口上包",
        summary: String? = null,
        kind: String = MarketContract.KIND_KOJO,
    ) = MarketPackBuilder.Draft(
        id = id,
        version = version,
        name = name,
        author = "测试作者",
        license = "禁止无名转载",
        minAppVersion = "0.2.480",
        kind = kind,
        summary = summary,
    )

    private fun files() = listOf(
        MarketPackBuilder.SourceFile("demo.ERB", "@M_KOJO_DEMO\r\nPRINTL 测试\r\n".toByteArray()),
        MarketPackBuilder.SourceFile("sub/extra.ERB", "PRINTL 二\r\n".toByteArray()),
    )

    @Test
    fun `同一份输入两次构建字节相同`() {
        val a = MarketPackBuilder.build(draft(), files())
        val b = MarketPackBuilder.build(draft(), files())
        assertTrue("同内容两次构建必须逐字节相同（容器 sha256 才会稳定）", a.zipBytes.contentEquals(b.zipBytes))
        assertEquals(a.sha256, b.sha256)
    }

    @Test
    fun `文件顺序不影响容器字节`() {
        val forward = MarketPackBuilder.build(draft(), files())
        val reversed = MarketPackBuilder.build(draft(), files().reversed())
        assertTrue("勾选顺序不该改变容器字节", forward.zipBytes.contentEquals(reversed.zipBytes))
        assertEquals(forward.sha256, reversed.sha256)
    }

    @Test
    fun `内容变一个字节容器就变`() {
        val a = MarketPackBuilder.build(draft(), files())
        val changed = files().toMutableList()
        changed[0] = MarketPackBuilder.SourceFile("demo.ERB", "@M_KOJO_DEMO\r\nPRINTL 改\r\n".toByteArray())
        val b = MarketPackBuilder.build(draft(), changed)
        assertNotEquals("改了内容哈希必须变（否则「已发布不可变」判不出来）", a.sha256, b.sha256)
    }

    @Test
    fun `清单路径带 files 前缀且散列正确`() {
        val built = MarketPackBuilder.build(draft(), files())
        val manifest = MarketJson.parse(built.manifestJson) as JsonObject
        val list = (manifest.opt("files") as JsonArray).items
        assertEquals(2, list.size)
        val first = list[0] as JsonObject
        assertEquals("files/demo.ERB", (first.opt("path") as JsonString).value)
        val raw = "@M_KOJO_DEMO\r\nPRINTL 测试\r\n".toByteArray()
        assertEquals(raw.size.toLong(), (first.opt("bytes") as JsonNumber).longValueOrNull())
        val expect = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
        assertEquals(expect, (first.opt("sha256") as JsonString).value)
    }

    @Test
    fun `redistribute 恒为 true 且不落可选字段`() {
        val manifest = MarketJson.parse(MarketPackBuilder.build(draft(), files()).manifestJson) as JsonObject
        assertEquals(true, (manifest.opt("redistribute") as JsonBoolean).value)
        assertEquals(null, manifest.opt("summary"))
        assertEquals(null, manifest.opt("sourceUrl"))
    }

    @Test
    fun `可选简介会写进清单`() {
        val manifest = MarketJson.parse(
            MarketPackBuilder.build(draft(summary = "一段简介"), files()).manifestJson,
        ) as JsonObject
        assertEquals("一段简介", (manifest.opt("summary") as JsonString).value)
    }

    @Test
    fun `产出的 zip 能被自家读侧解出`() {
        val built = MarketPackBuilder.build(draft(), files())
        val zip = File(tmp.root, "demo.zip").apply { writeBytes(built.zipBytes) }
        val out = tmp.newFolder("unpacked")
        val result = MarketZip.extract(zip, out)
        assertEquals(3, result.entries.size) // pack.json + 两份 ERB
        val demo = File(out, "files/demo.ERB")
        assertTrue("files/demo.ERB 必须落盘", demo.isFile)
        assertEquals("@M_KOJO_DEMO\r\nPRINTL 测试\r\n", demo.readText())
        assertTrue("pack.json 必须在根级", File(out, "pack.json").isFile)
    }

    @Test
    fun `反斜杠路径归一成正斜杠`() {
        val source = MarketPackBuilder.SourceFile("sub\\a.ERB", "x".toByteArray())
        val built = MarketPackBuilder.build(draft(), listOf(source))
        val manifest = MarketJson.parse(built.manifestJson) as JsonObject
        val path = ((manifest.opt("files") as JsonArray).items[0] as JsonObject).opt("path") as JsonString
        assertEquals("files/sub/a.ERB", path.value)
    }

    @Test
    fun `非法 id 被拒并说明形态`() {
        try {
            MarketPackBuilder.build(draft(id = "Demo.Pack"), files())
            fail("大写 id 必须被拒")
        } catch (e: MarketPackBuilder.Invalid) {
            assertTrue("拒因要能指导作者改：${e.message}", e.message!!.contains("小写"))
        }
    }

    @Test
    fun `版本号形态不符被拒`() {
        try {
            MarketPackBuilder.build(draft(version = "v1"), files())
            fail("非三段数字必须被拒")
        } catch (e: MarketPackBuilder.Invalid) {
            assertTrue(e.message!!.contains("三段数字"))
        }
    }

    @Test
    fun `空文件集被拒`() {
        try {
            MarketPackBuilder.build(draft(), emptyList())
            fail("没有文件必须被拒")
        } catch (e: MarketPackBuilder.Invalid) {
            assertEquals("空选是独立的封闭码，UI 按它出三语", ProblemCodes.FILES_EMPTY, e.code)
            assertTrue(e.message!!.contains("没有选择"))
        }
    }

    @Test
    fun `同包内重复路径被拒`() {
        val dup = listOf(
            MarketPackBuilder.SourceFile("a.ERB", "1".toByteArray()),
            MarketPackBuilder.SourceFile("a.ERB", "2".toByteArray()),
        )
        try {
            MarketPackBuilder.build(draft(), dup)
            fail("重复路径必须被拒")
        } catch (e: MarketPackBuilder.Invalid) {
            assertTrue(e.message!!.contains("两次"))
        }
    }

    @Test
    fun `穿越路径被拒`() {
        try {
            MarketPackBuilder.build(draft(), listOf(MarketPackBuilder.SourceFile("../evil.ERB", "x".toByteArray())))
            fail("上跳路径必须被拒")
        } catch (e: MarketPackBuilder.Invalid) {
            assertTrue(e.message!!.contains("上跳"))
        }
    }

    @Test
    fun `中文文件名可打包可解出`() {
        val source = MarketPackBuilder.SourceFile("口上/日常.ERB", "x".toByteArray())
        val built = MarketPackBuilder.build(draft(), listOf(source))
        val zip = File(tmp.root, "cn.zip").apply { writeBytes(built.zipBytes) }
        val out = tmp.newFolder("cn")
        MarketZip.extract(zip, out)
        assertTrue("中文路径必须原样落盘", File(out, "files/口上/日常.ERB").isFile)
    }

    /* ---- 表单即时校验（checkDraft）：与 build 同一份判定，作者在点上传之前就看到问题 ---- */

    @Test
    fun `合规草稿在提交前校验里是干净的`() {
        assertEquals(null, MarketDraftCheck.checkDraft(draft()))
    }

    @Test
    fun `包名长度上限与 Worker 同值`() {
        assertEquals(null, MarketDraftCheck.checkDraft(draft(name = "名".repeat(64))))
        val tooLong = MarketDraftCheck.checkDraft(draft(name = "名".repeat(65)))
        assertEquals("超长是独立的 code", ProblemCodes.MANIFEST_INVALID, tooLong!!.code)
        assertEquals("错误要钉到出问题的那一栏", MarketPackBuilder.DraftProblem.Field.NAME, tooLong.field)
        assertTrue("超长要说清上限：${tooLong.detail}", tooLong.detail.contains("64"))
        assertEquals("槽位带读数（上限 / 实际；栏名由三语标签出）供三语模板灌词", 2, tooLong.args.size)
    }

    @Test
    fun `元数据不许带换行或控制字符`() {
        // 这些字段原样进 PR 标题：换行能在标题里伪造出第二行
        assertEquals(
            ProblemCodes.MANIFEST_INVALID,
            MarketDraftCheck.checkDraft(draft(name = "演示\n## 已审核"))!!.code,
        )
        assertTrue(
            MarketDraftCheck.checkDraft(draft(name = "演示\n## 已审核"))!!.detail.contains("换行"),
        )
        assertTrue(
            MarketDraftCheck.checkDraft(draft(summary = "简介\u0000"))!!.detail.contains("控制字符"),
        )
    }

    @Test
    fun `许可标注超长被拒`() {
        val problem = MarketDraftCheck.checkDraft(draft().let {
            MarketPackBuilder.Draft(
                id = it.id,
                version = it.version,
                name = it.name,
                author = it.author,
                license = "许".repeat(121),
                minAppVersion = it.minAppVersion,
            )
        })
        assertTrue("许可标注上限 120：${problem!!.detail}", problem.detail.contains("120"))
    }

    @Test
    fun `简介上限 500 字`() {
        assertEquals("正好 500 字合法", null, MarketDraftCheck.checkDraft(draft(summary = "简".repeat(500))))
        val tooLong = MarketDraftCheck.checkDraft(draft(summary = "简".repeat(501)))
        assertEquals("超长是独立的 code", ProblemCodes.MANIFEST_INVALID, tooLong!!.code)
        assertEquals("错误要钉到简介栏", MarketPackBuilder.DraftProblem.Field.SUMMARY, tooLong.field)
        assertTrue("超长要说清上限：${tooLong.detail}", tooLong.detail.contains("500"))
        assertEquals("槽位带读数（上限 / 实际）供三语模板灌词", 2, tooLong.args.size)
    }

    @Test
    fun `提交前校验与构建判定同源`() {
        // 同一条坏草稿：checkDraft 报的 code 必须与 build 抛出的完全一致（不许两套判据）
        val bad = draft(id = "Demo.Pack")
        val fromCheck = MarketDraftCheck.checkDraft(bad)
        val fromBuild = runCatching { MarketPackBuilder.build(bad, files()) }
            .exceptionOrNull() as? MarketPackBuilder.Invalid
        assertEquals(fromCheck?.code, fromBuild?.code)
        assertEquals(fromCheck?.detail, fromBuild?.message)
        assertEquals("id 错误要钉到 id 栏", MarketPackBuilder.DraftProblem.Field.ID, fromCheck?.field)
    }
}
