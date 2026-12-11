package com.eratw.port.android

import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ShellFailureCopy]（失败屏 / 崩溃面 / 启动加载域三语表，T-2a 收口）的形状闸——
 * 断言本体全在共享工具 [CopyShapeGate]（T-3），这里只留本表的显式键清单与**逐字对拍**。
 *
 * 逐字对拍的三条右轴（ZH 档零漂移的锚）：
 * 1. `FAILURE_PREFIX` 文件级常量（HeapFailureCopyTest 在钉它）；
 * 2. `UiFault` 三函数的缺省档输出 == 收口前的硬编码（UiFaultTest 逐字钉那批串）；
 * 3. `heapPreflightStoppedText` / `heapOomText` 缺省档输出 == 收口前的硬编码
 *    （HeapFailureCopyTest 逐字钉那批串）。
 */
class ShellFailureCopyTest {

    private val copies = listOf(ShellFailureCopy.ZH, ShellFailureCopy.EN, ShellFailureCopy.JA)

    /** 全部键的显式清单（改名必须跟着改这里——形状闸只认列出来的键）。 */
    private val keys: Map<String, KProperty1<ShellFailureCopy, String>> = mapOf(
        "failureTitleStartup" to ShellFailureCopy::failureTitleStartup,
        "failureTitleInGame" to ShellFailureCopy::failureTitleInGame,
        "failurePrefix" to ShellFailureCopy::failurePrefix,
        "artifactRootLineFormat" to ShellFailureCopy::artifactRootLineFormat,
        "artifactCauseLine" to ShellFailureCopy::artifactCauseLine,
        "artifactAdbLine" to ShellFailureCopy::artifactAdbLine,
        "noteBackToTitle" to ShellFailureCopy::noteBackToTitle,
        "noteInGame" to ShellFailureCopy::noteInGame,
        "noteLoad" to ShellFailureCopy::noteLoad,
        "heapPreflightFormat" to ShellFailureCopy::heapPreflightFormat,
        "heapOomWhereFormat" to ShellFailureCopy::heapOomWhereFormat,
        "oomDetailPrefixFormat" to ShellFailureCopy::oomDetailPrefixFormat,
        "heapOomFormat" to ShellFailureCopy::heapOomFormat,
        "consoleNotLaidOut" to ShellFailureCopy::consoleNotLaidOut,
        "unpackFailedFormat" to ShellFailureCopy::unpackFailedFormat,
        "engineStampInvalidFormat" to ShellFailureCopy::engineStampInvalidFormat,
        "scriptAbortFormat" to ShellFailureCopy::scriptAbortFormat,
        "stateMachineHaltFormat" to ShellFailureCopy::stateMachineHaltFormat,
        "stateMachineUnknownBlocker" to ShellFailureCopy::stateMachineUnknownBlocker,
        "stateMachineNoEvidence" to ShellFailureCopy::stateMachineNoEvidence,
        "backToTitleFailedFormat" to ShellFailureCopy::backToTitleFailedFormat,
        "scriptLocationLineFormat" to ShellFailureCopy::scriptLocationLineFormat,
        "scriptLocationWrapFormat" to ShellFailureCopy::scriptLocationWrapFormat,
        "staleSessionHeapFormat" to ShellFailureCopy::staleSessionHeapFormat,
        "missingArtifactsFormat" to ShellFailureCopy::missingArtifactsFormat,
        "artifactDirsSeparator" to ShellFailureCopy::artifactDirsSeparator,
        "restartingLine" to ShellFailureCopy::restartingLine,
        "restartFailedFormat" to ShellFailureCopy::restartFailedFormat,
        "detailSeparator" to ShellFailureCopy::detailSeparator,
        "oldSessionWaiting" to ShellFailureCopy::oldSessionWaiting,
        "restartStuckFormat" to ShellFailureCopy::restartStuckFormat,
        "restartStuckLabel" to ShellFailureCopy::restartStuckLabel,
        "checkingApkLine" to ShellFailureCopy::checkingApkLine,
        "checkingDataLine" to ShellFailureCopy::checkingDataLine,
        "unpackingApkLine" to ShellFailureCopy::unpackingApkLine,
        "unpackingDataLine" to ShellFailureCopy::unpackingDataLine,
        "loadingGameLine" to ShellFailureCopy::loadingGameLine,
        "progressUnpackedFormat" to ShellFailureCopy::progressUnpackedFormat,
        "progressLandedFormat" to ShellFailureCopy::progressLandedFormat,
        "progressCounting" to ShellFailureCopy::progressCounting,
        "loadPhaseProgramLine" to ShellFailureCopy::loadPhaseProgramLine,
        "loadPhaseMetaLine" to ShellFailureCopy::loadPhaseMetaLine,
        "loadPhaseSessionLine" to ShellFailureCopy::loadPhaseSessionLine,
        "loadPhaseStartingLine" to ShellFailureCopy::loadPhaseStartingLine,
        "inventoryNone" to ShellFailureCopy::inventoryNone,
        "inventorySummaryFormat" to ShellFailureCopy::inventorySummaryFormat,
        "finalTitleLagFormat" to ShellFailureCopy::finalTitleLagFormat,
        "finalTitleCachedFormat" to ShellFailureCopy::finalTitleCachedFormat,
        "finalTitleUnpackedFormat" to ShellFailureCopy::finalTitleUnpackedFormat,
        "spaceShortFormat" to ShellFailureCopy::spaceShortFormat,
        "startupFaultFormat" to ShellFailureCopy::startupFaultFormat,
        "hintNotRunning" to ShellFailureCopy::hintNotRunning,
        "displaySizeDialogTitle" to ShellFailureCopy::displaySizeDialogTitle,
        "displaySizeDialogBody" to ShellFailureCopy::displaySizeDialogBody,
        "orientationDialogTitle" to ShellFailureCopy::orientationDialogTitle,
        "orientationPortrait" to ShellFailureCopy::orientationPortrait,
        "orientationLandscape" to ShellFailureCopy::orientationLandscape,
        "orientationDialogBodyFormat" to ShellFailureCopy::orientationDialogBodyFormat,
        "restoreDefaultsDialogTitle" to ShellFailureCopy::restoreDefaultsDialogTitle,
        "restoreDefaultsDialogBody" to ShellFailureCopy::restoreDefaultsDialogBody,
        "modChangedDialogTitle" to ShellFailureCopy::modChangedDialogTitle,
        "modChangedDialogBody" to ShellFailureCopy::modChangedDialogBody,
        "dialogRestartNow" to ShellFailureCopy::dialogRestartNow,
        "dialogApplyNextLaunch" to ShellFailureCopy::dialogApplyNextLaunch,
        "toastNoReportFile" to ShellFailureCopy::toastNoReportFile,
        "toastCopyFailed" to ShellFailureCopy::toastCopyFailed,
        "toastCopyOk" to ShellFailureCopy::toastCopyOk,
        "toastSharePanelFailed" to ShellFailureCopy::toastSharePanelFailed,
        "toastNoShareEntry" to ShellFailureCopy::toastNoShareEntry,
        "shareChooserTitle" to ShellFailureCopy::shareChooserTitle,
        "bootstrapTitleLine" to ShellFailureCopy::bootstrapTitleLine,
        "bootstrapNoMessage" to ShellFailureCopy::bootstrapNoMessage,
        "bootstrapReassure" to ShellFailureCopy::bootstrapReassure,
        "bootstrapInstruction" to ShellFailureCopy::bootstrapInstruction,
        "bootstrapRestartButton" to ShellFailureCopy::bootstrapRestartButton,
        "versionLineFormat" to ShellFailureCopy::versionLineFormat,
    )

    /** 中文与日文共用同一写法是正字法事实、不是漏翻的键（全角冒号分隔符、全角括号包装）。 */
    private val zhJaMayShare = setOf("detailSeparator", "scriptLocationWrapFormat")

    @Test
    fun `三档条目数相等且与显式键清单对账`() {
        assertEquals(76, keys.size)
        CopyShapeGate.assertKeyCount("ShellFailureCopy", copies, keys, expectedPerCopy = 83)
    }

    @Test
    fun `每条非空且三档两两不同`() {
        CopyShapeGate.assertNonEmptyAndDistinct(copies, keys, zhJaMayShare)
    }

    @Test
    fun `带读数的句子三档同形（槽位序列与换行数对齐）`() {
        CopyShapeGate.assertSlotsAndNewlinesAligned(copies, keys)
    }

    @Test
    fun `灌满读数后不留任何槽位`() {
        CopyShapeGate.assertNoSlotResidue(copies, keys) { copy, template, n ->
            copy.fill(template, *Array(n) { "S$it" })
        }
    }

    @Test
    fun `语言自证（EN 无汉字、ZH 每条有汉字或标点、JA 每条有假名或汉字）`() {
        CopyShapeGate.assertLanguageSelfEvident(copies, keys, zhJaMayShare)
    }

    @Test
    fun `of 按设置页语言三枚举各归各位`() {
        assertEquals(ShellFailureCopy.ZH, ShellFailureCopy.of(SettingsLanguage.ZH))
        assertEquals(ShellFailureCopy.EN, ShellFailureCopy.of(SettingsLanguage.EN))
        assertEquals(ShellFailureCopy.JA, ShellFailureCopy.of(SettingsLanguage.JA))
    }

    @Test
    fun `FAILURE_PREFIX 文件级常量与 ZH 档 failurePrefix 同文`() {
        assertEquals(FAILURE_PREFIX, ShellFailureCopy.ZH.failurePrefix)
    }

    @Test
    fun `UiFault 三函数缺省档与收口前的硬编码逐字一致`() {
        assertEquals("启动失败", failureScreenTitle(FailureScreenKind.LOAD))
        assertEquals("启动失败", failureScreenTitle(FailureScreenKind.ARTIFACT))
        assertEquals("游戏出错", failureScreenTitle(FailureScreenKind.IN_GAME))
        val dir = "/x/erbc.v1"
        assertEquals(
            listOf("文件所在目录：/x/erbc.v1"),
            failureScreenArtifactLines(FailureScreenKind.LOAD, dir),
        )
        assertEquals(emptyList<String>(), failureScreenArtifactLines(FailureScreenKind.IN_GAME, dir))
        assertEquals(
            listOf(
                "文件所在目录：/x/erbc.v1",
                "正常安装的版本不应出现此问题。可能原因包括存储空间不足、应用资源损坏，或游戏数据不匹配。",
                "只有开发调试时才需要使用 adb。开发者可通过调试脚本将游戏数据推送到上方目录。",
            ),
            failureScreenArtifactLines(FailureScreenKind.ARTIFACT, dir),
        )
        assertEquals(
            "「回到标题」会在当前游戏会话中重置并返回标题画面，不会删除存档或重新装载游戏。" +
                "「重试」会关闭当前会话，再重新装载游戏。",
            failureScreenNote(FailureScreenKind.IN_GAME, canBackToTitle = true),
        )
        assertEquals(
            "点击「重试」会关闭当前游戏并重新装载。存档已保存在手机中，不会因此丢失。",
            failureScreenNote(FailureScreenKind.IN_GAME, canBackToTitle = false),
        )
        assertEquals(
            "点击「重试」会关闭当前游戏并重新装载。如果反复失败，请检查游戏文件是否完整。",
            failureScreenNote(FailureScreenKind.LOAD, canBackToTitle = false),
        )
    }

    @Test
    fun `heap 两函数缺省档与润色后的表值逐字一致`() {
        assertEquals(
            "启动失败：手机可分配给游戏的内存不足，无法装入当前版本。设备最多可分配 512 MB，" +
                "当前版本需要 622 MB，还差 110 MB；本次装载前已使用 42 MB。你可以尝试下方的「少占内存再试」，" +
                "它会用更长时间换取较低的内存占用，但当前版本仍可能超过设备上限。建议使用可分配更多内存的设备。",
            heapPreflightStoppedText(maxMiB = 512, requiredMiB = 622, usedMiB = 42),
        )
        assertEquals(
            "启动失败：装载过程中内存不足，游戏未能启动（最高使用 432 MB / 设备可分配上限 512 MB，" +
                "停在「解码」这一步；OOM 原话：OutOfMemoryError: pthread_create failed）。" +
                "可以换用内存更充足的设备，或点击下方「少占内存再试」。后者装载速度较慢，但占用内存更少。",
            heapOomText(
                peakMiB = 432,
                maxMiB = 512,
                stage = "解码",
                oomDetail = "；OOM 原话：OutOfMemoryError: pthread_create failed",
            ),
        )
        // stage 缺席 = 从句整段不占位（防御分支口径不变）。
        assertEquals(
            "启动失败：装载过程中内存不足，游戏未能启动（最高使用 432 MB / 设备可分配上限 512 MB）。" +
                "可以换用内存更充足的设备，或点击下方「少占内存再试」。后者装载速度较慢，但占用内存更少。",
            heapOomText(peakMiB = 432, maxMiB = 512, stage = null, oomDetail = ""),
        )
    }

    @Test
    fun `fill 的槽位按位置灌数且参数花括号不二次展开`() {
        val copy = ShellFailureCopy.ZH
        assertEquals(
            "重新启动失败：RuntimeException：坏了 {2}。存档仍保存在手机中，不会丢失。请先重试；如果仍然失败，请完全退出应用后再打开。",
            copy.fill(copy.restartFailedFormat, "RuntimeException", copy.detailSeparator + "坏了 {2}"),
        )
    }

    @Test
    fun `报错页版本号行三语各按本族写法填版本名与构建号`() {
        assertEquals("版本 2.2.47（build 23）", ShellFailureCopy.ZH.versionLine("2.2.47", 23))
        assertEquals("Version 2.2.47 (build 23)", ShellFailureCopy.EN.versionLine("2.2.47", 23))
        assertEquals("バージョン 2.2.47（ビルド 23）", ShellFailureCopy.JA.versionLine("2.2.47", 23))
    }

    @Test
    fun `mod 变更确认框三语齐备且正文说清生效条件与进度代价`() {
        // ModDX-4 A+ 新增的第四枚确认框：标题逐字 + 正文必须说清「重开一局才生效」与
        // 「未存档进度会丢」两件事（与其余三枚确认框同口径，淡化任何一件在这里红）。
        assertEquals("Mod 已变更", ShellFailureCopy.ZH.modChangedDialogTitle)
        assertEquals("Mods changed", ShellFailureCopy.EN.modChangedDialogTitle)
        assertEquals("Mod が変更されました", ShellFailureCopy.JA.modChangedDialogTitle)
        listOf(
            ShellFailureCopy.ZH.modChangedDialogBody to listOf("重新开始一局游戏", "尚未保存"),
            ShellFailureCopy.EN.modChangedDialogBody to listOf("Restart now", "Unsaved progress"),
            ShellFailureCopy.JA.modChangedDialogBody to listOf("再起動", "未保存"),
        ).forEach { (body, needles) ->
            needles.forEach { needle ->
                assertTrue("正文缺「$needle」：$body", body.contains(needle))
            }
        }
    }
}
