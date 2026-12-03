package com.eratw.port.android

import com.eratw.port.core.plugin.AiChatFailure
import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AiChatCopy]（`ai-chat` 插件专属三语表）的形状闸。
 *
 * 与 [PluginPolicyCopyShapeTest] 分工：通用表只放「有哪些插件 / 禁载了什么」，
 * 本表放插件自己的配置面与**全部错误码文案**。判据复用 [CopyShapeGate]：
 * 三档键数一致、每条非空、三档两两不同、槽位与换行对齐、语言自证。
 *
 * 另钉 [AiChatCopy.errorText]：core 的 [AiChatFailure] 每个枚举值都必须有非空文案 ——
 * 漏一条就是「玩家看到空白错误」。这是错误文案从 core 移到 app 之后的新契约。
 */
class AiChatCopyShapeTest {

    private val copies = listOf(AiChatCopy.ZH, AiChatCopy.EN, AiChatCopy.JA)

    /** 全部键的显式清单（改名必须跟着改这里——形状闸只认列出来的键）。 */
    private val keys: Map<String, KProperty1<AiChatCopy, String>> = mapOf(
        "name" to AiChatCopy::name,
        "configTitle" to AiChatCopy::configTitle,
        "configIntro" to AiChatCopy::configIntro,
        "presetLabel" to AiChatCopy::presetLabel,
        "presetCustom" to AiChatCopy::presetCustom,
        "needsAndroid6" to AiChatCopy::needsAndroid6,
        "fieldEndpoint" to AiChatCopy::fieldEndpoint,
        "endpointHint" to AiChatCopy::endpointHint,
        "fieldApiKey" to AiChatCopy::fieldApiKey,
        "fieldModel" to AiChatCopy::fieldModel,
        "keyWriteFailed" to AiChatCopy::keyWriteFailed,
        "keyUnreadable" to AiChatCopy::keyUnreadable,
        "saveKey" to AiChatCopy::saveKey,
        "keySaved" to AiChatCopy::keySaved,
        "keyCleared" to AiChatCopy::keyCleared,
        "keyStoredHint" to AiChatCopy::keyStoredHint,
        "promptLabel" to AiChatCopy::promptLabel,
        "promptHint" to AiChatCopy::promptHint,
        "testButton" to AiChatCopy::testButton,
        "needConfig" to AiChatCopy::needConfig,
        "testing" to AiChatCopy::testing,
        "testOk" to AiChatCopy::testOk,
        "testFailedPrefix" to AiChatCopy::testFailedPrefix,
        "inGameHint" to AiChatCopy::inGameHint,
        "slowHint" to AiChatCopy::slowHint,
        // 错误码文案：每个 AiChatFailure 一条（HTTP_STATUS 按状态码细分到 5 条）。
        "errNotConfigured" to AiChatCopy::errNotConfigured,
        "errBadArgument" to AiChatCopy::errBadArgument,
        "errEmptyPrompt" to AiChatCopy::errEmptyPrompt,
        "errInvalidConfig" to AiChatCopy::errInvalidConfig,
        "errTimeout" to AiChatCopy::errTimeout,
        "errCancelled" to AiChatCopy::errCancelled,
        "errBusy" to AiChatCopy::errBusy,
        "errNetwork" to AiChatCopy::errNetwork,
        "errUnauthorized" to AiChatCopy::errUnauthorized,
        "errNotFound" to AiChatCopy::errNotFound,
        "errRateLimited" to AiChatCopy::errRateLimited,
        "errServer" to AiChatCopy::errServer,
        "errHttpOther" to AiChatCopy::errHttpOther,
        "errRedirect" to AiChatCopy::errRedirect,
        "errTooLarge" to AiChatCopy::errTooLarge,
        "errEmptyResponse" to AiChatCopy::errEmptyResponse,
        "errBadResponse" to AiChatCopy::errBadResponse,
        "errUnknown" to AiChatCopy::errUnknown,
    )

    @Test
    fun `三档条目数相等且与显式键清单对账`() {
        // 1 个 lang + 43 条键 = 44 个 '='。
        assertEquals(43, keys.size)
        CopyShapeGate.assertKeyCount("AiChatCopy", copies, keys, expectedPerCopy = 44)
    }

    @Test
    fun `每条非空且三档两两不同`() {
        CopyShapeGate.assertNonEmptyAndDistinct(copies, keys)
    }

    @Test
    fun `带读数的句子三档同形（槽位序列与换行数对齐）`() {
        CopyShapeGate.assertSlotsAndNewlinesAligned(copies, keys)
    }

    @Test
    fun `灌满读数后不留任何槽位`() {
        CopyShapeGate.assertNoSlotResidue(copies, keys) { _, template, _ -> template }
    }

    @Test
    fun `语言自证（EN 无汉字、ZH 每条有汉字、JA 每条有假名或汉字）`() {
        CopyShapeGate.assertLanguageSelfEvident(copies, keys)
    }

    @Test
    fun `of 只按设置语言取单例且不串档`() {
        assertEquals(AiChatCopy.ZH, AiChatCopy.of(SettingsLanguage.ZH))
        assertEquals(AiChatCopy.EN, AiChatCopy.of(SettingsLanguage.EN))
        assertEquals(AiChatCopy.JA, AiChatCopy.of(SettingsLanguage.JA))
        assertEquals(SettingsLanguage.ZH, AiChatCopy.ZH.lang)
        assertEquals(SettingsLanguage.EN, AiChatCopy.EN.lang)
        assertEquals(SettingsLanguage.JA, AiChatCopy.JA.lang)
    }

    @Test
    fun `每个失败码都有非空文案 HTTP 状态码细分到具体句子`() {
        for (lang in SettingsLanguage.entries) {
            val copy = AiChatCopy.of(lang)
            for (failure in AiChatFailure.entries) {
                assertTrue("$lang 档 $failure 缺文案", copy.errorText(failure).isNotBlank())
            }
            // 401/403 与 404、429、5xx、其他非 2xx 必须是不同句子，不许全都落到同一句。
            val unauthorized = copy.errorText(AiChatFailure.HTTP_STATUS, 401)
            val notFound = copy.errorText(AiChatFailure.HTTP_STATUS, 404)
            val rateLimited = copy.errorText(AiChatFailure.HTTP_STATUS, 429)
            val server = copy.errorText(AiChatFailure.HTTP_STATUS, 503)
            val other = copy.errorText(AiChatFailure.HTTP_STATUS, 418)
            assertEquals("401 语 $lang", copy.errUnauthorized, unauthorized)
            assertEquals("404 语 $lang", copy.errNotFound, notFound)
            assertEquals("429 语 $lang", copy.errRateLimited, rateLimited)
            assertEquals("503 语 $lang", copy.errServer, server)
            assertTrue("418 必须落到「其他非 2xx」并带状态码：$other", other.contains("418"))
            assertEquals(
                "403 与 401 同句（凭据无效的两种说法）",
                copy.errUnauthorized,
                copy.errorText(AiChatFailure.HTTP_STATUS, 403),
            )
        }
    }

    @Test
    fun `字段标签三语全映射 且清单字段齐备`() {
        for (lang in SettingsLanguage.entries) {
            val copy = AiChatCopy.of(lang)
            assertEquals("endpoint 标签空", copy.fieldEndpoint, copy.fieldLabel("endpoint"))
            assertEquals("apiKey 标签空", copy.fieldApiKey, copy.fieldLabel("apiKey"))
            assertEquals("model 标签空", copy.fieldModel, copy.fieldLabel("model"))
        }
    }
}
