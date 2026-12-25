package com.eratw.port.android.market

import com.eratw.port.android.CopyShapeGate
import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MarketPublishCopy]（发布面三语表）的形状闸 —— 照 `MarketCopyShapeTest` 的模式，断言复用
 * [CopyShapeGate]：
 *
 * 1. **三档同一张键表**：钉构造属性总数，谁加键不三档一起加就红。
 * 2. **每条非空、三档两两不同**：防「先占坑后补翻」的空串 / 直接复述中文的假翻译。
 * 3. **带读数的句子三档同形**：`{n}` 槽位序列与换行数逐条对齐（`fill` 按下标灌数，语序不能挪）。
 * 4. **灌满读数后不留槽位**。
 * 5. **语言自证**：EN 不混汉字、ZH 每条有汉字、JA 每条有假名或汉字。
 *
 * 另钉本表特有的事：版本自增提示、文件省略、上传进度三句必须带槽位；拒因模板的槽位数
 * 与 [failedText] / [problemText] 灌词个数对上（模板少槽 = 读数静默丢失）。
 */
class MarketPublishCopyShapeTest {

    private val copies = listOf(MarketPublishCopy.ZH, MarketPublishCopy.EN, MarketPublishCopy.JA)

    /** 全部键的显式清单（改名必须跟着改这里——形状闸只认列出来的键）。 */
    private val keys: Map<String, KProperty1<MarketPublishCopy, String>> = mapOf(
        "title" to MarketPublishCopy::title,
        "intro" to MarketPublishCopy::intro,
        "fieldId" to MarketPublishCopy::fieldId,
        "fieldVersion" to MarketPublishCopy::fieldVersion,
        "fieldName" to MarketPublishCopy::fieldName,
        "fieldAuthor" to MarketPublishCopy::fieldAuthor,
        "fieldLicense" to MarketPublishCopy::fieldLicense,
        "fieldSummary" to MarketPublishCopy::fieldSummary,
        "hintSummary" to MarketPublishCopy::hintSummary,
        "summaryCountFormat" to MarketPublishCopy::summaryCountFormat,
        "fieldSourceUrl" to MarketPublishCopy::fieldSourceUrl,
        "kindLabel" to MarketPublishCopy::kindLabel,
        "kindHint" to MarketPublishCopy::kindHint,
        "kindKojoLabel" to MarketPublishCopy::kindKojoLabel,
        "defaultLicense" to MarketPublishCopy::defaultLicense,
        "sectionFiles" to MarketPublishCopy::sectionFiles,
        "sectionBasics" to MarketPublishCopy::sectionBasics,
        "prefillNoteFormat" to MarketPublishCopy::prefillNoteFormat,
        "hintId" to MarketPublishCopy::hintId,
        "hintVersion" to MarketPublishCopy::hintVersion,
        "versionBumpedFormat" to MarketPublishCopy::versionBumpedFormat,
        "hintLicense" to MarketPublishCopy::hintLicense,
        "pickFiles" to MarketPublishCopy::pickFiles,
        "rescanFiles" to MarketPublishCopy::rescanFiles,
        "filesChosenFormat" to MarketPublishCopy::filesChosenFormat,
        "filesMoreFormat" to MarketPublishCopy::filesMoreFormat,
        "noFiles" to MarketPublishCopy::noFiles,
        "readingFiles" to MarketPublishCopy::readingFiles,
        "submit" to MarketPublishCopy::submit,
        "uploading" to MarketPublishCopy::uploading,
        "uploadingFormat" to MarketPublishCopy::uploadingFormat,
        "uploadingProgressFormat" to MarketPublishCopy::uploadingProgressFormat,
        "packing" to MarketPublishCopy::packing,
        "cancelling" to MarketPublishCopy::cancelling,
        "cancelUpload" to MarketPublishCopy::cancelUpload,
        "cancelledTitle" to MarketPublishCopy::cancelledTitle,
        "cancelledBody" to MarketPublishCopy::cancelledBody,
        "doneTitle" to MarketPublishCopy::doneTitle,
        "doneBody" to MarketPublishCopy::doneBody,
        "doneReusedBody" to MarketPublishCopy::doneReusedBody,
        "prPendingNote" to MarketPublishCopy::prPendingNote,
        "openPr" to MarketPublishCopy::openPr,
        "failedTitle" to MarketPublishCopy::failedTitle,
        "closeButton" to MarketPublishCopy::closeButton,
        "offlineNote" to MarketPublishCopy::offlineNote,
        "problemBlankField" to MarketPublishCopy::problemBlankField,
        "problemControlChars" to MarketPublishCopy::problemControlChars,
        "problemTooLong" to MarketPublishCopy::problemTooLong,
        "problemKind" to MarketPublishCopy::problemKind,
        "problemId" to MarketPublishCopy::problemId,
        "problemVersion" to MarketPublishCopy::problemVersion,
        "problemSourceUrl" to MarketPublishCopy::problemSourceUrl,
        "problemNoFiles" to MarketPublishCopy::problemNoFiles,
        "problemDuplicateFile" to MarketPublishCopy::problemDuplicateFile,
        "problemPathInvalid" to MarketPublishCopy::problemPathInvalid,
        "problemModPackShape" to MarketPublishCopy::problemModPackShape,
        "problemTotalTooBig" to MarketPublishCopy::problemTotalTooBig,
        "problemZipTooBig" to MarketPublishCopy::problemZipTooBig,
        "problemBusy" to MarketPublishCopy::problemBusy,
        "problemEndpointInvalid" to MarketPublishCopy::problemEndpointInvalid,
        "problemEndpointInsecure" to MarketPublishCopy::problemEndpointInsecure,
        "problemNetwork" to MarketPublishCopy::problemNetwork,
        "problemServer" to MarketPublishCopy::problemServer,
        "problemReceipt" to MarketPublishCopy::problemReceipt,
        "problemHttp" to MarketPublishCopy::problemHttp,
        "problemVersionExists" to MarketPublishCopy::problemVersionExists,
        "problemForbidden" to MarketPublishCopy::problemForbidden,
        "problemPublisherOffline" to MarketPublishCopy::problemPublisherOffline,
        "problemServerBusy" to MarketPublishCopy::problemServerBusy,
        "problemManifestMismatch" to MarketPublishCopy::problemManifestMismatch,
        "problemManifestInvalid" to MarketPublishCopy::problemManifestInvalid,
        "problemPathRejected" to MarketPublishCopy::problemPathRejected,
        "problemContainerInvalid" to MarketPublishCopy::problemContainerInvalid,
        "problemReadFailed" to MarketPublishCopy::problemReadFailed,
        "problemFileTooBig" to MarketPublishCopy::problemFileTooBig,
        "problemMultiZip" to MarketPublishCopy::problemMultiZip,
        "problemMixedZip" to MarketPublishCopy::problemMixedZip,
        "problemGeneric" to MarketPublishCopy::problemGeneric,
    )

    @Test
    fun `三档键数一致且与清单对账`() {
        // 2026-12-04 RAW-KIND：kind 名四键 + 说明四键移除（类型卡只写契约原始值），80→72、79→71。
        // 2026-12-04 PUBLISH-READ：+readingFiles（选完文件的读取期），72→73、71→72。
        // 2026-12-05 PUBLISH-POLISH：+kindKojoLabel / defaultLicense / summaryCountFormat / hintSummary，
        // 73→77、72→76（口上包中文标签、许可默认值、简介 500 字计数与占位）。
        // 2026-12-26：+problemModPackShape / problemEndpointInsecure，77→79、76→78。
        CopyShapeGate.assertKeyCount("MarketPublishCopy", copies, keys, expectedPerCopy = 79)
        assertEquals("键清单要覆盖全部文案（78 条）", 78, keys.size)
    }

    @Test
    fun `每条非空且三档互不相同`() {
        CopyShapeGate.assertNonEmptyAndDistinct(copies, keys)
    }

    @Test
    fun `带读数的句子三档同形`() {
        CopyShapeGate.assertSlotsAndNewlinesAligned(copies, keys)
    }

    @Test
    fun `灌满读数后不留槽位`() {
        CopyShapeGate.assertNoSlotResidue(copies, keys) { copy, template, n ->
            copy.fill(template, *Array(n) { "x" })
        }
    }

    @Test
    fun `语言自证`() {
        CopyShapeGate.assertLanguageSelfEvident(copies, keys)
    }

    @Test
    fun `版本自增与文件省略两句话都带同一个槽位`() {
        // 三档槽位序列的对齐由 CopyShapeGate 覆盖；这里钉的是「这一条本身有槽位」——
        // 三档一起漏掉槽位时对齐判据仍然全绿，提示句却会静默丢掉读数。
        for (copy in copies) {
            assertEquals(
                "versionBumpedFormat 必须带一个 {0}（上一版号码）：${copy.lang}",
                1,
                slotCount(copy.versionBumpedFormat),
            )
            assertEquals(
                "filesMoreFormat 必须带一个 {0}（未列出的个数）：${copy.lang}",
                1,
                slotCount(copy.filesMoreFormat),
            )
        }
    }

    @Test
    fun `上传进度两句话各带自己的槽位`() {
        for (copy in copies) {
            assertEquals("uploadingFormat 带总量 {0}", 1, slotCount(copy.uploadingFormat))
            assertEquals(
                "uploadingProgressFormat 带已传 {0} 与总量 {1}",
                listOf("{0}", "{1}"),
                slotSequence(copy.uploadingProgressFormat),
            )
        }
    }

    @Test
    fun `拒因模板的槽位数与灌词个数对上`() {
        for (copy in copies) {
            assertEquals("problemBlankField 灌栏名", 1, slotCount(copy.problemBlankField))
            assertEquals("problemControlChars 灌栏名", 1, slotCount(copy.problemControlChars))
            assertEquals("problemTooLong 灌栏名 + 上限 + 实际", 3, slotCount(copy.problemTooLong))
            assertEquals("problemDuplicateFile 灌文件名", 1, slotCount(copy.problemDuplicateFile))
            assertEquals("problemPathInvalid 灌路径", 1, slotCount(copy.problemPathInvalid))
            assertEquals("problemTotalTooBig 灌总量与上限", 2, slotCount(copy.problemTotalTooBig))
            assertEquals("problemHttp 灌状态码与原文", 2, slotCount(copy.problemHttp))
            assertEquals("problemReadFailed 灌文件名", 1, slotCount(copy.problemReadFailed))
            assertEquals("problemFileTooBig 灌文件名与上限", 2, slotCount(copy.problemFileTooBig))
            assertEquals("problemMultiZip 灌个数", 1, slotCount(copy.problemMultiZip))
            assertEquals("problemGeneric 灌兜底原话", 1, slotCount(copy.problemGeneric))
            assertEquals("problemZipTooBig 不带槽位（读数在中文兜底里，模板只给方向）", 0, slotCount(copy.problemZipTooBig))
        }
    }

    @Test
    fun `版本自增提示灌进上一版号码就是整句人话`() {
        assertEquals(
            "上一版为 1.0.0，这里已自动加 1。",
            MarketPublishCopy.ZH.fill(MarketPublishCopy.ZH.versionBumpedFormat, "1.0.0"),
        )
    }

    @Test
    fun `进度句灌上读数就是整句人话`() {
        val copy = MarketPublishCopy.ZH
        assertEquals("正在上传（共 32 MiB）…", copy.fill(copy.uploadingFormat, "32 MiB"))
        assertEquals("已上传 8 MiB / 共 32 MiB…", copy.fill(copy.uploadingProgressFormat, "8 MiB", "32 MiB"))
    }

    @Test
    fun `kind 显示名只给 kojo-pack 中文标签`() {
        for (copy in copies) {
            assertTrue(
                "${copy.lang}：kojo-pack 必须是本地化标签，不能回退成机器值",
                copy.kindName(MarketContract.KIND_KOJO) != MarketContract.KIND_KOJO,
            )
            assertEquals(
                "${copy.lang}：其余 kind 仍原样显示契约机器值",
                MarketContract.KIND_DICT,
                copy.kindName(MarketContract.KIND_DICT),
            )
        }
        assertEquals("口上包", MarketPublishCopy.ZH.kindName(MarketContract.KIND_KOJO))
    }

    /** 槽位字面量 `{n}` 的出现个数（不能拿正则整体数：`{0}` 在正则里是量词，逐窗比对）。 */
    private fun slotCount(template: String): Int =
        template.windowed(SLOT_WIDTH).count { it in SLOT_LITERALS }

    /** 按出现顺序列出槽位字面量（`{0}{1}` 与 `{1}{0}` 语序不同，形状就该不同）。 */
    private fun slotSequence(template: String): List<String> =
        template.windowed(SLOT_WIDTH).filter { it == "{0}" || it == "{1}" || it == "{2}" }

    private companion object {
        /** `{0}` 的字面宽度。 */
        const val SLOT_WIDTH = 3

        /** 三个槽位字面量（本表最多 {2}）。 */
        val SLOT_LITERALS = setOf("{0}", "{1}", "{2}")
    }
}
