package com.eratw.port.android

/**
 * 素材包（背景图 / BGM）导入域的玩家面文案表（三语，本波新增）。
 *
 * ## 为什么单独一张表
 *
 * 照 [ModImportCopy] / [UpdateCopy] 的同款理由：素材导入是一条链路（选包 → 逐包投放 →
 * 汇总成功 / 部分成功 / 全失败 → 跳过与结构体检明细 → 重启按钮），判读时整组一起动；
 * 并进配置页那张一千多行的大表只会让两边都更难读。入口卡的标题、说明、按钮仍在
 * Settings 的既有表里，本表不重复收（口径唯一，避免两处权威）。
 *
 * ## 三条硬规矩（与 [ModImportCopy] 同口径）
 *
 * 1. **取语言只有一条路**：[of] 只吃 [SettingsLanguage]；壳层取好一次往里传，导入线程在
 *    后台跑，语言随调用进线程——本表不碰 SharedPreferences、不判系统 Locale。
 * 2. **玩家面不内联中文**：壳层拼句一律 `copy.fill(模板, 实参)`；本表之外不许再出现
 *    素材导入的玩家句字面量。
 * 3. **结构体检只映射 kind**：`ResourcePackStore` 的 `StructureNote` 带的是路径原话
 *    （取证面），玩家句子按 kind 映射到本表的 [structureBgmOutsideFormat] /
 *    [structureImagesNoIndexFormat] / [structureEmptyCsvFormat] /
 *    [structureUnrecognizedText]，取证原话只作为 `{0}` 实参灌进去。
 *
 * ## 句式里的 `{0}`..`{3}`
 *
 * 带读数的句子存成模板，由 [fill] 一次替换（与 [ModImportCopy.fill] 同口径：花括号走
 * 字符类而不是反斜杠转义，Android 的 ICU 正则会把转义写法直接抛掉，真机一点就崩）。
 * 三档的槽位**序列**必须一致（`fill` 按下标灌数），语序可以按各语言调整实参位置之外
 * 的措辞，但 `{n}` 的先后不许挪。
 *
 * @property lang 这一组对应的设置页语言
 */
data class ResourcePackCopy(
    val lang: SettingsLanguage,

    // ---- 直投卡（背景图 / BGM）：玩家直接选文件或文件夹，不必先打包 ----

    /** 背景图直投卡标题。 */
    val backgroundTitle: String,
    /** 背景图直投卡说明：投放根、自动索引、重启生效。 */
    val backgroundIntro: String,
    /** 背景图卡「选图片」（多选）。 */
    val backgroundPickFiles: String,
    /** 背景图卡「选文件夹」。 */
    val backgroundPickFolder: String,
    /** BGM 直投卡标题。 */
    val bgmTitle: String,
    /** BGM 直投卡说明：投放根、自动编号、何时生效。 */
    val bgmIntro: String,
    /** BGM 卡「选音频」（多选）。 */
    val bgmPickFiles: String,
    /** BGM 卡「选文件夹」。 */
    val bgmPickFolder: String,
    /** BGM 卡地点名输入框的标签。 */
    val bgmLocationLabel: String,
    /** BGM 卡地点名输入框的说明（何时用、留空去哪）。 */
    val bgmLocationHint: String,

    // ---- 立绘面读数（ASSET-OWN-1 L4：立绘靠 resources 下的 XML `src` 声明消费，不是 CSV） ----

    /** 立绘现状读数：{0}=立绘图片张数 {1}=XML `src` 声明条数。 */
    val portraitStatusFormat: String,
    /** 有图无 XML 声明：{0}=张数（图放进去了也不会显示，必须替玩家点出来）。 */
    val portraitOrphanFormat: String,
    /** 本次导入落到立绘面并自动记进玩家资产清单的文件数：{0}=个数。 */
    val ownedRegisteredFormat: String,

    /** 导入线程跑起来后的进行态那句（选完包、还没出结果）。 */
    val importingStageText: String,
    /** 进度：正在枚举来源（还没开始写文件）。 */
    val progressScanningText: String,
    /** 进度：扫描阶段已发现的文件数：{0}=个数。 */
    val progressScanningCountFormat: String,
    /** 进度：正在逐条写入游戏根。 */
    val progressWritingText: String,
    /** 进度：已写文件数与字节：{0}=已写 {1}=计划 {2}=字节串。 */
    val progressCountFormat: String,
    /** 进度：正在写的那一条：{0}=文件名。 */
    val progressCurrentFormat: String,
    /** 进度：文件写完、正在收尾（生成索引）。 */
    val progressIndexingText: String,
    /**
     * 单飞闸拒绝（上一次导入 / 清理还在进行）：卡上照实说这次没开始。
     * 静默 return 会让玩家以为按钮点坏了——这条就是补那个洞。
     */
    val importBlockedText: String,
    /** 全部包成功的汇总：{0}=已装文件数 {1}=包数 {2}=覆盖数 {3}=跳过数。 */
    val importedSummaryFormat: String,
    /** 部分包成功的汇总：{0}=已装文件数 {1}=成功包数 {2}=失败包数。 */
    val importedPartialFormat: String,
    /** 一个包都没成功：{0}=失败/跳过明细（已按换行连好）。 */
    val importedNothingFormat: String,
    /** 选中的不是 zip / 7z：{0}=文件名。 */
    val failedNotZipFormat: String,
    /** 缓存压缩包读不出来或超过体积上限：{0}=文件名 {1}=上限 MiB。 */
    val failedReadFormat: String,
    /** 解包失败（加密 / 损坏 / 打不开）：{0}=文件名 {1}=异常原话。 */
    val failedUnzipFormat: String,
    /** 包里没有可投放的素材条目：{0}=文件名。 */
    val failedNoUsableEntriesFormat: String,
    /** 导入线程兜底异常：{0}=异常类名 {1}=异常原话。 */
    val unexpectedFormat: String,
    /** 跳过明细样本行：{0}=明细样本。 */
    val skippedLineFormat: String,
    /** 提示明细行（结构体检 / 说明）：{0}=明细。 */
    val noteLineFormat: String,
    /** 成功且有文件落盘时的重启按钮。 */
    val restartButton: String,
    /** 文件名清单的分隔符（EN 用逗号加空格，中日用顿号）。 */
    val nameListSeparator: String,
    /** 存储读数完全取不到且异常连类名都没有时的最后一档。 */
    val unknownStorageError: String,
    /** 结构体检：BGM 不在 游戏bgm 下：{0}=路径原话。 */
    val structureBgmOutsideFormat: String,
    /** 结构体检：图片目录没有 CSV 索引：{0}=目录路径原话。 */
    val structureImagesNoIndexFormat: String,
    /** 结构体检：CSV 是空文件：{0}=路径原话。 */
    val structureEmptyCsvFormat: String,
    /** 结构体检：整包结构认不出（无槽位）。 */
    val structureUnrecognizedText: String,
    /** 直投背景图自动生成了索引：{0}=索引路径。 */
    val autoIndexGeneratedFormat: String,
    /** 直投 BGM 自动把非 0-9 文件名编号：{0}=编号个数。 */
    val autoRenamedFormat: String,
    /** 直投 BGM 没有地点名，落进兜底目录：{0}=兜底目录名。 */
    val bgmFallbackLocationFormat: String,
    /** 某地点目录 0-9 已满，多出的音频被跳过：{0}=目录路径。 */
    val bgmTracksOverflowFormat: String,
    /** 选中的来源里没有可投放的文件：{0}=来源名。 */
    val materialNoUsableFilesFormat: String,
    /** 背景图文件名带逗号等无法进索引，已跳过该行：{0}=相对路径。 */
    val backgroundIndexRowSkippedFormat: String,
    /**
     * 来源里不是该目标素材的文件（说明 txt、0 字节目录占位、封面图等）折成一条读数：
     * {0}=文件个数。这类文件本来就不该投放，逐条算「跳过」会让正常导入看着像失败。
     */
    val materialIgnoredFilesFormat: String,
    /** 直投（文件 / 文件夹）失败：{0}=来源名 {1}=原因。 */
    val materialImportFailedFormat: String,
    /** 多选文件时没有来源目录名，结果行用它当来源名（无槽位）。 */
    val materialSelectionLabel: String,
    /** 玩家把口上包选进素材卡时的指路句（无槽位）。 */
    val hintLooksLikeKojoPack: String,
    /** 背景图已导入后，游戏内还要开的 DLC 开关（无槽位）。 */
    val backgroundEnabledHint: String,
    /** BGM 已导入后，游戏内还要开的 DLC 开关与文件夹模式（无槽位）。 */
    val bgmEnabledHint: String,
    /** 结果区「还差一步」小标题：有文件落盘时在重启按钮上方再顶一次启用步骤（无槽位）。 */
    val enableStepsTitle: String,

    // ---- 清理已导入素材（背景图卡 / BGM 卡各一个入口，两段范围分开出词） ----

    /** 背景图卡「清除已导入的背景图」按钮。 */
    val clearBackgroundButton: String,
    /** BGM 卡「清除已导入的 BGM」按钮。 */
    val clearBgmButton: String,
    /** 清理确认框标题。 */
    val clearConfirmTitle: String,
    /** 确认框正文（背景图范围）：点名投放根与自动生成的索引，并说明随包素材不动。 */
    val clearConfirmBackgroundBody: String,
    /** 确认框正文（BGM 范围）：点名 sound/ 与自动编号，并说明随包素材不动。 */
    val clearConfirmBgmBody: String,
    /** 确认框「清除」按钮（真正动手那一下）。 */
    val clearConfirmOk: String,
    /** 确认框「取消」按钮。 */
    val clearConfirmCancel: String,
    /** 清理线程跑起来后的进行态那句。 */
    val clearRunningText: String,
    /** 清理成功的汇总：{0}=删掉的导入文件数 {1}=顺手剪掉的空目录数。 */
    val clearSucceededFormat: String,
    /** 没有需要清理的导入素材（无槽位）。 */
    val clearNothingFormat: String,
    /** 有被导入覆盖的随包文件被还原：{0}=还原文件数。 */
    val clearRestoredFormat: String,
    /** 整批没做成：{0}=原因原话。 */
    val clearFailedFormat: String,
    /** 清理后要重启游戏才生效（无槽位）。 */
    val clearRestartHint: String,
) {

    /**
     * 句式占位符 `{0}`..`{3}`：单趟替换，参数本身带 `{n}`（例如异常原话）不会被二次展开。
     *
     * 花括号必须走字符类而不是反斜杠转义：Android 的正则是 ICU 引擎，转义写法直接抛
     * PatternSyntaxException（OpenJDK 却容忍）—— 与 [ModImportCopy.fill] 同一写法。
     */
    fun fill(template: String, vararg args: Any?): String =
        SLOT.replace(template) { match ->
            val arg = match.groupValues[1].toIntOrNull()?.let { args.getOrNull(it) }
            arg?.toString() ?: match.value
        }

    companion object {
        private val SLOT = Regex("[{](\\d+)[}]")

        /** 与设置页同源取语言：不许在素材导入侧再造一套语言判定。 */
        fun of(lang: SettingsLanguage): ResourcePackCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        /** 简体中文：玩家面底稿。 */
        val ZH: ResourcePackCopy = ResourcePackCopy(
            lang = SettingsLanguage.ZH,
            backgroundTitle = "导入背景图片",
            backgroundIntro =
                "可以直接选择多张图片，也可以选择整个文件夹，无需提前打包。图片会导入到 resources/背景图/ 目录。如果没有现成的 CSV 索引文件，应用会根据文件名自动生成「自动索引.csv」。导入" +
                    "官方背景图包时，请选择整个压缩包或完整文件夹；如果只选择其中的子文件夹，可能会漏掉 BGI.csv，自动生成的索引也可能与游戏需要的「地点_季节_时间」格式不一致，导致图片无法显示。选择包含 " +
                    "resources/背景图/ 目录的文件夹时，会保留原有目录结构。导入后需要重启游戏。",
            backgroundPickFiles = "选择图片",
            backgroundPickFolder = "选择文件夹",
            bgmTitle = "导入 BGM",
            bgmIntro =
                "可以直接选择多首 MP3 音频，也可以选择整个文件夹，无需提前打包。音频会导入到 sound/游戏bgm/ 对应的地点目录中。文件名不是 0～9 的曲目会自动编号。选择地点文件夹时，会使用文件" +
                    "夹名称作为地点名；选择合集文件夹时，会使用第一层子文件夹名称作为地点名。导入后，曲目会在下次播放时生效。",
            bgmPickFiles = "选择音频",
            bgmPickFolder = "选择文件夹",
            bgmLocationLabel = "地点名",
            bgmLocationHint = "直接选择音频文件时，使用这里填写的地点名称；留空则归入「自定义」。",
            portraitStatusFormat = "立绘：{0} 张图 / {1} 条 XML 声明",
            portraitOrphanFormat = "有 {0} 张立绘没有任何 XML 声明，放进去也不会显示（确认包里有 resources/ 下的 .xml）",
            ownedRegisteredFormat = "其中 {0} 个立绘文件已记入玩家资产清单，后续更新不会覆盖",
            importingStageText = "正在导入素材…",
            progressScanningText = "正在扫描来源…",
            progressScanningCountFormat = "已发现 {0} 个文件",
            progressWritingText = "正在写入…",
            progressCountFormat = "已写入 {0}/{1} 个文件 · {2}",
            progressCurrentFormat = "当前：{0}",
            progressIndexingText = "正在收尾（生成索引）…",
            importBlockedText = "上一次导入或清理操作尚未结束，本次没有开始。请等上一次操作完成后重试。",
            importedSummaryFormat = "已导入 {0} 个文件（共读取 {1} 个来源）；覆盖 {2} 个，跳过 {3} 项。",
            importedPartialFormat = "已导入 {0} 个文件；{1} 个来源导入成功，{2} 个来源导入失败。",
            importedNothingFormat = "没有导入任何素材。\n{0}",
            failedNotZipFormat = "{0}：不是支持的素材压缩包（仅支持常见压缩格式）",
            failedReadFormat = "{0}：无法读取，或文件超过 {1} MiB 的大小限制",
            failedUnzipFormat = "{0}：无法解压素材包 —— {1}",
            failedNoUsableEntriesFormat = "{0}：没有可用的素材条目",
            unexpectedFormat = "导入素材时发生意外错误：{0}：{1}",
            skippedLineFormat = "跳过：{0}",
            noteLineFormat = "提示：{0}",
            restartButton = "重启游戏生效",
            nameListSeparator = "、",
            unknownStorageError = "未知存储错误",
            structureBgmOutsideFormat = "BGM 文件不在游戏bgm目录下：{0}（游戏无法将其识别为地点曲目）",
            structureImagesNoIndexFormat = "图片目录缺少 CSV 索引文件：{0}（仅放入图片还无法在游戏中显示）",
            structureEmptyCsvFormat = "CSV 索引文件为空：{0}（没有可用的图片索引）",
            structureUnrecognizedText =
                "无法识别这个压缩包的目录结构，没有导入任何素材。请确认其中包含 resources/、sound/、背景图/ 或 游戏bgm/ 目录。",
            autoIndexGeneratedFormat = "已根据文件名生成索引：{0}。如果这是官方背景图包，请重新选择整个压缩包或完整" +
                "文件夹。只选择子文件夹可能会漏掉 BGI.csv，自动生成的索引也可能与游戏需要的「地点_季节_时间」格式不一致。",
            autoRenamedFormat = "有 {0} 个文件名不符合游戏要求，已自动编号。",
            bgmFallbackLocationFormat = "这些曲目没有指定地点文件夹，已统一放入「{0}」。",
            bgmTracksOverflowFormat = "该地点已经有 10 首曲目（编号 0～9），超出的曲目未导入：{0}",
            materialNoUsableFilesFormat = "{0}：没有找到可用的图片或 MP3 音频，没有导入任何文件。",
            backgroundIndexRowSkippedFormat = "文件名包含逗号，无法写入索引，已跳过：{0}",
            materialIgnoredFilesFormat = "另有 {0} 个非素材文件（例如说明文件或占位文件）未导入。",
            materialImportFailedFormat = "{0}：导入失败 —— {1}",
            materialSelectionLabel = "选中的文件",
            hintLooksLikeKojoPack =
                "这个压缩包看起来是口上包，不是素材包。请前往「补丁（Mod）导入」页面导入。",
            backgroundEnabledHint =
                "导入背景图后，还需要在游戏的 DLC 设置中开启「背景图补丁开关」，并重启游戏，才能显示背景图。",
            bgmEnabledHint =
                "导入 BGM 后，还需要在游戏的 DLC 设置中开启「音乐补丁开关」。如果曲目只按上午、下午和晚上分类，还需要在音乐设置中将目录模式切换为「差分模式」。",
            enableStepsTitle = "还差一步：在游戏里启用",
            clearBackgroundButton = "清除已导入的背景图",
            clearBgmButton = "清除已导入的 BGM",
            clearConfirmTitle = "清除已导入的素材",
            clearConfirmBackgroundBody = "只会删除你导入到 resources/背景图/ 目录中的图片和索引文件，包括自动生成的「自动索引.csv」。游戏自带的素材不会删除。清理后需要重启游戏。",
            clearConfirmBgmBody = "只会删除你导入到 sound/ 目录中的音频，包括自动编号后的曲目。游戏自带的音频不会删除。清理后需要重启游戏。",
            clearConfirmOk = "清除",
            clearConfirmCancel = "取消",
            clearRunningText = "正在清理…",
            clearSucceededFormat = "已清除 {0} 个导入文件，并清理了 {1} 个空目录。",
            clearNothingFormat = "没有找到需要清理的已导入素材。",
            clearRestoredFormat = "已还原 {0} 个被导入文件覆盖的游戏原有文件。",
            clearFailedFormat = "清理失败：{0}",
            clearRestartHint = "清理完成后，需要重启游戏才能生效。",
        )

        /** English：结构与 [ZH] 逐条同形（同样几个读数），措辞另写，不抄中文。 */
        val EN: ResourcePackCopy = ResourcePackCopy(
            lang = SettingsLanguage.EN,
            backgroundTitle = "Import background images",
            backgroundIntro =
                "Pick several images, or a whole folder - no need to pack them first. The images are " +
                    "imported into resources/背景图/. If there is no CSV index file, the app generates " +
                    "自动索引.csv from the file names. When importing an official background pack, choose " +
                    "the whole archive or the complete folder: choosing only a subfolder may drop BGI.csv, " +
                    "and the generated index may not match the 地点_季节_时间 format the game needs, so the " +
                    "images may not show. A folder that already contains resources/背景图/ keeps its " +
                    "directory structure. Restart the game after importing.",
            backgroundPickFiles = "Choose images",
            backgroundPickFolder = "Choose folder",
            bgmTitle = "Import BGM",
            bgmIntro = "Pick .mp3 files (multiple selection) or a whole folder - no packing needed. Tracks go into sound/游戏bgm/<location>/; names other than 0-9 are renumbered automatically. A selected location folder supplies the location name; for a collection folder the first-level folder name is used. BGM applies on the next playback.",
            bgmPickFiles = "Choose audio",
            bgmPickFolder = "Choose folder",
            bgmLocationLabel = "Location",
            bgmLocationHint = "Used as the location when picking audio files directly; empty means 自定义",
            portraitStatusFormat = "Portraits: {0} image(s) / {1} XML reference(s)",
            portraitOrphanFormat =
                "{0} portrait image(s) carry no XML reference, so they will not show up (make sure " +
                    "the .xml files under resources/ are included)",
            ownedRegisteredFormat = "{0} of them are recorded as player-owned, so updates will not overwrite them",
            importingStageText = "Importing assets...",
            progressScanningText = "Scanning the source...",
            progressScanningCountFormat = "Found {0} files",
            progressWritingText = "Writing files...",
            progressCountFormat = "Written {0}/{1} files · {2}",
            progressCurrentFormat = "Now: {0}",
            progressIndexingText = "Finishing up (writing the index)...",
            importBlockedText =
                "The previous import or clearing has not finished, so this one did not start. " +
                    "Try again once it completes.",
            importedSummaryFormat = "Imported {0} files from {1} source(s); {2} overwritten, {3} skipped.",
            importedPartialFormat = "Imported {0} files; {1} source(s) succeeded, {2} failed.",
            importedNothingFormat = "Nothing was imported.\n{0}",
            failedNotZipFormat = "{0}: not a supported asset archive (only common archive formats are supported)",
            failedReadFormat = "{0}: could not be read, or it exceeds the {1} MiB limit",
            failedUnzipFormat = "{0}: failed to unpack the asset pack - {1}",
            failedNoUsableEntriesFormat = "{0}: no usable asset entries",
            unexpectedFormat = "Unexpected error during asset import: {0}: {1}",
            skippedLineFormat = "Skipped: {0}",
            noteLineFormat = "Note: {0}",
            restartButton = "Restart to apply",
            nameListSeparator = ", ",
            unknownStorageError = "Unknown storage error",
            structureBgmOutsideFormat =
                "BGM is outside the game BGM folder: {0} (the game will not play it as a place track)",
            structureImagesNoIndexFormat =
                "The images folder has no CSV index: {0} (images alone will not show up)",
            structureEmptyCsvFormat =
                "The CSV file is empty: {0} (the index table is empty, same as no index)",
            structureUnrecognizedText =
                "The pack layout is not recognized, so nothing was imported. Make sure the pack has " +
                    "a resources/, sound/, 背景图/, or 游戏bgm/ folder.",
            autoIndexGeneratedFormat = "Wrote the index from file names: {0}. If this is an official background pack, re-import the whole pack or zip: picking only a subfolder drops BGI.csv, and the auto index names may not match the 地点_季节_时间 keys the game queries.",
            autoRenamedFormat = "{0} file name(s) were not 0-9 and were renumbered",
            bgmFallbackLocationFormat = "These tracks have no location folder, so they went into \"{0}\"",
            bgmTracksOverflowFormat = "This location already has 0-9 (10 tracks); the rest were skipped: {0}",
            materialNoUsableFilesFormat = "{0}: no usable images / mp3 files, nothing was imported",
            backgroundIndexRowSkippedFormat = "The file name cannot go into the index (comma), skipped: {0}",
            materialIgnoredFilesFormat = "{0} non-asset file(s) (readme / placeholder) were not imported",
            materialImportFailedFormat = "{0}: import failed - {1}",
            materialSelectionLabel = "selected files",
            hintLooksLikeKojoPack =
                "This looks like a kojo (dialogue) pack, not an asset pack. " +
                    "Please import it from the Patch (MOD) import card.",
            backgroundEnabledHint =
                "To see backgrounds in game, enable the background-image patch in DLC settings, " +
                    "then restart the game.",
            bgmEnabledHint =
                "To hear the imported BGM, enable the music patch in DLC settings; if tracks are only " +
                    "under morning/afternoon/evening folders, switch the music folder mode to differential.",
            enableStepsTitle = "One more step: enable it in game",
            clearBackgroundButton = "Clear imported background images",
            clearBgmButton = "Clear imported BGM",
            clearConfirmTitle = "Clear imported assets",
            clearConfirmBackgroundBody = "Only the images and index you imported under resources/背景图/ are deleted (including the auto-generated 自动索引.csv); the files that ship with the game are kept. Restart the game after clearing.",
            clearConfirmBgmBody = "Only the audio you imported under sound/ is deleted (including auto-numbered tracks); the files that ship with the game are kept. Just restart the game after clearing.",
            clearConfirmOk = "Clear",
            clearConfirmCancel = "Cancel",
            clearRunningText = "Clearing...",
            clearSucceededFormat = "Cleared {0} imported file(s) (and pruned {1} empty folder(s)).",
            clearNothingFormat = "No imported assets needed clearing.",
            clearRestoredFormat = "{0} game-provided file(s) that imports had overwritten were restored.",
            clearFailedFormat = "Clearing did not go through: {0}",
            clearRestartHint = "The clearing takes effect only after you restart the game.",
        )

        /** 日本語：结构与 [ZH] 逐条同形。 */
        val JA: ResourcePackCopy = ResourcePackCopy(
            lang = SettingsLanguage.JA,
            backgroundTitle = "背景画像を導入",
            backgroundIntro =
                "画像を複数選ぶ、またはフォルダをそのまま選べます。事前に固める必要はありません。画像は " +
                    "resources/背景图/ に導入します。既存の CSV 索引ファイルが無い場合は、ファイル名から " +
                    "自动索引.csv をアプリが自動生成します。公式の背景パックを導入するときは、アーカイブ" +
                    "全体またはフォルダ一式を選んでください。サブフォルダだけを選ぶと BGI.csv が欠ける" +
                    "ことがあり、自動生成した索引もゲームが必要とする「地点_季節_時間」の形式と一致せず、" +
                    "画像が表示されない場合があります。resources/背景图/ を含むフォルダを選んだ場合は" +
                    "元の階層構造を保ちます。導入後はゲームの再起動が必要です。",
            backgroundPickFiles = "画像を選択",
            backgroundPickFolder = "フォルダを選択",
            bgmTitle = "BGM を導入",
            bgmIntro = ".mp3（複数選択可）またはフォルダをそのまま選べます。固める必要はありません。sound/游戏bgm/＜地点＞/ に配置し、0-9 以外の名前は自動で番号を振ります。地点フォルダを選ぶとフォルダ名を地点名に、まとめフォルダでは第 1 階層のフォルダ名を地点名にします。BGM は次回の再生時に反映されます。",
            bgmPickFiles = "音声を選択",
            bgmPickFolder = "フォルダを選択",
            bgmLocationLabel = "地点名",
            bgmLocationHint = "音声を直接選ぶときの地点名。空欄なら「自定义」に入ります",
            portraitStatusFormat = "立ち絵：{0} 枚 / XML 宣言 {1} 件",
            portraitOrphanFormat =
                "XML 宣言の無い立ち絵が {0} 枚あり、導入しても表示されません（resources/ の .xml も含めてください）",
            ownedRegisteredFormat = "うち {0} 件はプレイヤー所有として記録し、更新でも上書きしません",
            importingStageText = "素材を導入しています…",
            progressScanningText = "ソースを走査しています…",
            progressScanningCountFormat = "{0} 個のファイルを検出",
            progressWritingText = "書き込み中…",
            progressCountFormat = "{0}/{1} ファイル書き込み済み · {2}",
            progressCurrentFormat = "現在：{0}",
            progressIndexingText = "仕上げ中（索引を書き込み）…",
            importBlockedText =
                "前回の導入または削除がまだ終わっていないため、今回は開始しませんでした。" +
                    "完了後にもう一度お試しください。",
            importedSummaryFormat = "導入済み：{0} ファイル（{1} 個のソース、上書き {2}、スキップ {3}）。",
            importedPartialFormat = "{0} ファイルを導入（成功 {1} ソース、失敗 {2} ソース）。",
            importedNothingFormat = "素材は1つも導入されませんでした。\n{0}",
            failedNotZipFormat = "{0}：対応している素材アーカイブではありません（一般的な圧縮形式のみサポート）",
            failedReadFormat = "{0}：読み取れないか、上限 {1} MiB を超えています",
            failedUnzipFormat = "{0}：素材パックの展開に失敗しました —— {1}",
            failedNoUsableEntriesFormat = "{0}：使用できる素材エントリがありません",
            unexpectedFormat = "素材の導入中に予期しない例外が発生：{0}: {1}",
            skippedLineFormat = "スキップ：{0}",
            noteLineFormat = "補足：{0}",
            restartButton = "再起動で反映",
            nameListSeparator = "、",
            unknownStorageError = "不明な保存エラー",
            structureBgmOutsideFormat = "BGM が ゲームBGM ディレクトリの外にあります：{0}（地点曲として再生されません）",
            structureImagesNoIndexFormat = "画像ディレクトリに CSV 索引がありません：{0}（画像だけでは反映されません）",
            structureEmptyCsvFormat = "CSV ファイルが空です：{0}（索引が空のため、索引なしと同じです）",
            structureUnrecognizedText =
                "パックの構成を判別できないため、素材は1つも導入されませんでした。パックに " +
                    "resources/、sound/、背景图/、游戏bgm/ のいずれかが入っているか確認してください。",
            autoIndexGeneratedFormat = "ファイル名から索引に書き込みました：{0}。公式の背景パックの場合は、パック全体または zip を選び直してください。サブフォルダだけを選ぶと BGI.csv が欠け、自動索引のファイル名もゲームの問い合わせる「地点_季節_時間」と一致しないことがあります。",
            autoRenamedFormat = "0-9 以外のファイル名 {0} 件に自動で番号を振りました",
            bgmFallbackLocationFormat = "これらの曲には地点フォルダが無いため「{0}」に入れました",
            bgmTracksOverflowFormat = "この地点は 0-9 の 10 曲が揃っているため、残りは導入しませんでした：{0}",
            materialNoUsableFilesFormat = "{0}：使える画像 / mp3 が無く、1 ファイルも導入しませんでした",
            backgroundIndexRowSkippedFormat = "索引に入れられないファイル名（カンマ入り）のためスキップ：{0}",
            materialIgnoredFilesFormat = "素材以外のファイル（説明・プレースホルダ）{0} 件は導入しませんでした",
            materialImportFailedFormat = "{0}：導入に失敗しました —— {1}",
            materialSelectionLabel = "選択したファイル",
            hintLooksLikeKojoPack =
                "これは口上パックのようです。素材パックではありません。" +
                    "「パッチ（MOD）導入」から導入してください。",
            backgroundEnabledHint =
                "ゲーム内で背景画像を表示するには、DLC 設定で「背景図パッチ」を有効にして再起動してください。",
            bgmEnabledHint =
                "BGM を再生するには、DLC 設定で「音楽パッチ」を有効にしてください。曲が 午前/午後/夜 " +
                    "のフォルダだけにある場合は、音楽設定で「音楽ディレクトリモード」を差分モードに切り替えてください。",
            enableStepsTitle = "あと 1 ステップ：ゲーム内で有効化",
            clearBackgroundButton = "導入済みの背景画像を削除",
            clearBgmButton = "導入済みの BGM を削除",
            clearConfirmTitle = "導入済みの素材を削除",
            clearConfirmBackgroundBody = "resources/背景图/ 以下に導入した画像と索引（自動生成された 自动索引.csv を含む）だけを削除します。ゲームに同梱の素材は消しません。削除後はゲームの再起動が必要です。",
            clearConfirmBgmBody = "sound/ 以下に導入した音声（自動で番号を振った曲を含む）だけを削除します。ゲームに同梱の素材は消しません。削除後はゲームを再起動すれば反映されます。",
            clearConfirmOk = "削除",
            clearConfirmCancel = "キャンセル",
            clearRunningText = "削除しています…",
            clearSucceededFormat = "導入した {0} ファイルを削除しました（空フォルダも {1} 件整理）。",
            clearNothingFormat = "削除が必要な導入素材は見つかりませんでした。",
            clearRestoredFormat = "導入で上書きされていた同梱ファイル {0} 件を元に戻しました。",
            clearFailedFormat = "削除できませんでした：{0}",
            clearRestartHint = "削除を反映するにはゲームの再起動が必要です。",
        )
    }
}
