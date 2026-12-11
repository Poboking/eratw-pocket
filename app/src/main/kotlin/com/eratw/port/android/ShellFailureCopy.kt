package com.eratw.port.android

/**
 * 失败屏 / 崩溃面 / 启动加载域的玩家面文案表（三语，T-2a 收口）。
 *
 * ## 为什么 MainActivity 失败域、UiFault 失败屏与 GameHost 失败面同表
 *
 * 这三处是**同一条「开局 → 失败屏」链路**上的同一批句子：`FAILURE_PREFIX` 早已是跨两文件的
 * 共享常量，`FailureScreenKind` 的分族话术写在 UiFault、由 MainActivity 上屏、而分族的置位
 * 在 GameHost。拆两张表的唯一候选切法是「线程模型不同」（GameHost 的 `failure` 由 VM/装载
 * 线程写、MainActivity 各点在 UI 线程现取），但取用差异只是**调用点写法**（见下节），
 * 表本体没有第二条语义需要分开管 —— 拆开反而把「启动失败」一族的措辞权威劈成两处。
 *
 * ## 取语言的两种口径（照 UpdateCopy + ModImportController 先例）
 *
 * - **UI 线程点位**（MainActivity 全部收口点、UiFault 三函数的生产调用点）：渲染期现取
 *   `ShellFailureCopy.of(UiPrefs.settingsLanguage(context))` —— 与 ShellUi 的
 *   `PortraitShellCopy.of(...)` 同口径，标签渲染期现取不吃旧值；
 * - **VM/装载线程点位**（GameHost 的 `failure` 写点）：[GameHost] 构造期（UI 线程）取好
 *   一次存进实例，VM 线程只用这份快照 —— 与 ModImportController「起线程前一次取好进线程、
 *   纯层不吃 context、不判 Locale」同口径。会话生命周期内语言冻结是接受代价（同一会话的
 *   失败屏与装载进度本就同批产生）。
 *
 * ## 三条硬规矩（照 UpdateCopy / ModImportCopy，同口径）
 *
 * 1. **取语言只有一条路**：[of] 只吃 [SettingsLanguage]；壳层不许再判系统 Locale。
 * 2. **中文逐字搬运**：[ZH] 的每一个值与收口前的硬编码**逐字相同**（含 `…`、全角括号/冒号、
 *     `——` 与 `: ` 的写法）。既有定向用例（UiFaultTest / HeapFailureCopyTest）逐字钉中文
 *     原文，中文动一个字就是把别人的用例打红。
 * 3. **缺省参数只为所有权外的既有单测留**（对拍 ZH 档的兼容口）：`UiFault.kt` 三函数与
 *     `heapPreflightStoppedText` / `heapOomText` 的 `copy` 形参缺省 [ZH]；生产调用点必须显式传本表。
 *
 * ## 留在表外的共用面（不收）
 *
 * 异常原话（`t.message`、`blocker.message`、解包器 label）是取证面与玩家面同吃一句的：
 * 只当 `fill` 实参进模板，不进表、不翻（照 ModImportCopy 的「原话不翻」规矩）。
 * `Log.x` 各行、`writeErrorReport` 的报告标题与补充现场行（取证面）、`renderBootstrapFailure`
 * （在 CrashForensics.kt，物理归另一文件）本波都不收。
 *
 * @property lang 这一组对应的设置页语言
 */
data class ShellFailureCopy(
    val lang: SettingsLanguage,

    // ---------------------------------------------------------------- 失败屏（UiFault 三函数 + GameHost 前缀）
    /** 装载两族（产物/装载）的失败屏大标题。 */
    val failureTitleStartup: String,
    /** 中局终局（游戏跑起来之后中止）的失败屏大标题。 */
    val failureTitleInGame: String,
    /** 第三方内容族（归因坐实）的失败屏大标题（CONTRACT-THIRDPARTY-FAULT §4.6）。 */
    val failureTitleThirdParty: String,
    /** 装载/运行期失败的既有标题前缀（GameHost `FAILURE_PREFIX` 的同源位，含尾冒号）。 */
    val failurePrefix: String,
    /** 产物根行：{0} 产物目录路径。 */
    val artifactRootLineFormat: String,
    /** 产物族成因清单行（那一整句就是成因，不许再拆）。 */
    val artifactCauseLine: String,
    /** 产物族的 adb 提示行（只对产物族讲）。 */
    val artifactAdbLine: String,
    /** 能回标题时三族同形的说明句。 */
    val noteBackToTitle: String,
    /** 中局终局且不能回标题的说明句。 */
    val noteInGame: String,
    /** 装载两族且不能回标题的说明句。 */
    val noteLoad: String,
    /** 第三方内容族且不能回标题的说明句（契约 §4.6「失败屏正文」定稿）。 */
    val noteThirdParty: String,
    /** 第三方内容族主按钮：写 `.pending-uninstall` 标记后走既有重启。 */
    val thirdPartyUninstallButton: String,
    /** 第三方内容族次按钮：直接写 `.off` 停用标记（不删数据，可在设置页恢复）。 */
    val thirdPartyDisableButton: String,
    /** 弱证据场景按钮：全部写 `.off`（可恢复），不做真卸载。 */
    val thirdPartyDisableAllButton: String,
    /** 弱证据场景的说明句（契约 §4.6 定稿，界面明示不删数据）。 */
    val thirdPartyWeakNote: String,

    // ---------------------------------------------------------------- 「内存不够」两族（HeapFailureStage 甲/乙）
    /** 甲族（预检拒载）：{0} 上限、{1} 需求、{2} 还差、{3} 装载前已用。 */
    val heapPreflightFormat: String,
    /** 乙族有阶段读数时的从句：{0} 阶段名。 */
    val heapOomWhereFormat: String,
    /** 乙族（装载中真 OOM）：{0} 峰值、{1} 上限、{2} 阶段从句或空、{3} OOM 原话从句或空。 */
    val heapOomFormat: String,
    /** 乙族 OOM 异常原话从句：{0} 异常类名与首行原话（原话不翻）。 */
    val oomDetailPrefixFormat: String,

    // ---------------------------------------------------------------- GameHost 装载/运行失败面
    /** 控制台还没布局（列宽解不出）。 */
    val consoleNotLaidOut: String,
    /** 首启解包失败：{0} 异常原话（前缀 [failurePrefix] 由调用点拼）。 */
    val unpackFailedFormat: String,
    /**
     * 构建期引擎印章非法：{0} 原样值（超长由调用点截断）与解析理由。
     *
     * 这一族只可能由**出包通道**造出来（未知档 / 换档漏改引擎串 / 手改产物），玩家侧
     * 无法触发，但失败屏仍要按三语给出一句能转述的话（D13：设置页不暴露档位，失败面
     * 是唯一会见到「引擎档」字样的地方）。
     */
    val engineStampInvalidFormat: String,
    /** 脚本错误终局（会话保留）：{0} 脚本原话。 */
    val scriptAbortFormat: String,
    /** 状态机终局：{0} 停在哪个态、{1} 阻塞原话、{2} 证据原话。 */
    val stateMachineHaltFormat: String,
    /** 状态机终局阻塞原话缺席时的占位词。 */
    val stateMachineUnknownBlocker: String,
    /** 状态机终局证据缺席时的占位词。 */
    val stateMachineNoEvidence: String,
    /** 回到标题失败：{0} 异常原话。 */
    val backToTitleFailedFormat: String,
    /** 脚本位置行号：{0} 行号。 */
    val scriptLocationLineFormat: String,
    /** 脚本位置包装：{0} 函数名与行号的并列串。 */
    val scriptLocationWrapFormat: String,
    /** 上一局内存未释放：{0} 已用、{1} 上限。 */
    val staleSessionHeapFormat: String,
    /** 缺产物：{0} 候选目录并列串、{1} program 文件名、{2} meta 文件名。 */
    val missingArtifactsFormat: String,
    /** 候选目录并列时的连接词。 */
    val artifactDirsSeparator: String,

    // ---------------------------------------------------------------- 重启与收尾等待（MainActivity）
    /** 按新配置重启时同步给覆盖层与快照的那句。 */
    val restartingLine: String,
    /** 重启失败：{0} 异常类名、{1} 明细从句（[detailSeparator] + 原话）或空串。 */
    val restartFailedFormat: String,
    /** 异常明细接在类名后的分隔符（无明细时调用点不拼它）。 */
    val detailSeparator: String,
    /** 旧会话还没退出的等待行。 */
    val oldSessionWaiting: String,
    /** 重启停止：{0} 硬等待秒数。 */
    val restartStuckFormat: String,
    /** 重启停止时提交给控制台快照的标签行。 */
    val restartStuckLabel: String,

    // ---------------------------------------------------------------- 解包与装载进度（MainActivity）
    /** 快照首行：检查随包数据（清点出数之前）。 */
    val checkingApkLine: String,
    /** 覆盖层：检查游戏数据。 */
    val checkingDataLine: String,
    /** 快照首行：解包进行中。 */
    val unpackingApkLine: String,
    /** 覆盖层：解包进行中。 */
    val unpackingDataLine: String,
    /** 覆盖层：装载进行中。 */
    val loadingGameLine: String,
    /** 解包进度行：{0} 已解包条数、{1} 总条数、{2} 解包器 label。 */
    val progressUnpackedFormat: String,
    /** 落盘读数行：{0} 汇总串。 */
    val progressLandedFormat: String,
    /** 清点还没出数时的占位行。 */
    val progressCounting: String,
    /** 装载分段明细：解码脚本产物（CONTRACT-BOOTPHASE）。 */
    val loadPhaseProgramLine: String,
    /** 装载分段明细：读取元数据侧车。 */
    val loadPhaseMetaLine: String,
    /** 装载分段明细：装配游戏会话。 */
    val loadPhaseSessionLine: String,
    /** 装载分段明细：进入标题脚本。 */
    val loadPhaseStartingLine: String,
    /** 清点读数：一条都没有。 */
    val inventoryNone: String,
    /** 清点读数：{0} 条目数、{1} MiB 数。 */
    val inventorySummaryFormat: String,
    /** 解包器说成功但落盘追不上：{0} 落盘汇总、{1} 随包汇总。 */
    val finalTitleLagFormat: String,
    /** 命中已解包目录：{0} 落盘汇总。 */
    val finalTitleCachedFormat: String,
    /** 本次真解包：{0} 落盘汇总。 */
    val finalTitleUnpackedFormat: String,

    // ---------------------------------------------------------------- 空间不足与启动失败消息
    /** 解包前空间预检不过：{0} 还需写入的 MiB。 */
    val spaceShortFormat: String,
    /** 启动期异常的失败屏消息：{0} 异常类名、{1} 明细从句或空串。 */
    val startupFaultFormat: String,

    // ---------------------------------------------------------------- 输入条与确认框
    /** 宿主不在/VM 已停时输入条的 hint。 */
    val hintNotRunning: String,
    /** 显示大小重开确认框标题。 */
    val displaySizeDialogTitle: String,
    /** 显示大小重开确认框正文。 */
    val displaySizeDialogBody: String,
    /** 方向重开确认框标题。 */
    val orientationDialogTitle: String,
    /** 方向确认框正文里的「竖屏」。 */
    val orientationPortrait: String,
    /** 方向确认框正文里的「横屏」。 */
    val orientationLandscape: String,
    /** 方向重开确认框正文：{0} 切到的方向。 */
    val orientationDialogBodyFormat: String,
    /** 恢复默认设置后「重开生效」确认框标题。 */
    val restoreDefaultsDialogTitle: String,
    /** 恢复默认设置后「重开生效」确认框正文。 */
    val restoreDefaultsDialogBody: String,
    /** mod 面变更（启停 / 导入成功）后「重开生效」确认框标题。 */
    val modChangedDialogTitle: String,
    /** mod 面变更（启停 / 导入成功）后「重开生效」确认框正文。 */
    val modChangedDialogBody: String,
    /** 四枚确认框共用的「现在重开」。 */
    val dialogRestartNow: String,
    /** 四枚确认框共用的「下次启动生效」。 */
    val dialogApplyNextLaunch: String,

    // ---------------------------------------------------------------- 报告复制 / 分享 Toast 组
    /** 报告文件不在（复制与分享共用）。 */
    val toastNoReportFile: String,
    /** 读失败或剪贴板写入失败。 */
    val toastCopyFailed: String,
    /** 复制成功。 */
    val toastCopyOk: String,
    /** 分享面板没能启动。 */
    val toastSharePanelFailed: String,
    /** 没有可用的分享入口。 */
    val toastNoShareEntry: String,
    /** 系统分享面板的标题。 */
    val shareChooserTitle: String,

    // ---- 建壳失败最后一屏（CrashForensics.renderBootstrapFailure，接线②入表）----

    /** 建壳失败最后一屏：标题行（含尾随空行，换行进键值保证跨档对齐）。 */
    val bootstrapTitleLine: String,
    /** 建壳失败最后一屏：异常消息缺席时的兜底词。 */
    val bootstrapNoMessage: String,
    /** 建壳失败最后一屏：存档安抚句（含尾随空行）。 */
    val bootstrapReassure: String,
    /** 建壳失败最后一屏：操作指引句。 */
    val bootstrapInstruction: String,
    /** 建壳失败最后一屏：「重启应用」按钮。 */
    val bootstrapRestartButton: String,

    /** 报错页版本号小字：{0} 版本名、{1} versionCode。截图反馈要带上，别让玩家再来回问版本。 */
    val versionLineFormat: String,
) {

    /**
     * 句式占位符 `{0}`..`{3}`：单趟替换，参数本身带 `{n}`（例如异常原话）不会被二次展开。
     *
     * **花括号必须走字符类而不是反斜杠转义**：Android 的正则是 ICU 引擎，转义写法直接抛
     * `PatternSyntaxException`（OpenJDK 却容忍）—— 本表照抄 `SettingsStrings` / `UpdateCopy` /
     * `ModImportCopy` 的同一写法。
     */
    fun fill(template: String, vararg args: Any?): String =
        SLOT.replace(template) { match ->
            val arg = match.groupValues[1].toIntOrNull()?.let { args.getOrNull(it) }
            arg?.toString() ?: match.value
        }

    /** 报错页版本号小字（{0} 版本名、{1} versionCode）。 */
    fun versionLine(versionName: String, versionCode: Int): String =
        fill(versionLineFormat, versionName, versionCode)

    companion object {
        private val SLOT = Regex("[{](\\d+)[}]")

        /** 与设置页同源取语言：不许在失败面再造一套语言判定。 */
        fun of(lang: SettingsLanguage): ShellFailureCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        /** 简体中文：每个值都与收口前的硬编码逐字相同（中文零漂移的对拍右轴）。 */
        val ZH: ShellFailureCopy = ShellFailureCopy(
            lang = SettingsLanguage.ZH,
            failureTitleStartup = "启动失败",
            failureTitleInGame = "游戏出错",
            failureTitleThirdParty = "第三方内容导致启动失败",
            failurePrefix = "启动失败：",
            artifactRootLineFormat = "文件所在目录：{0}",
            artifactCauseLine =
                "正常安装的版本不应出现此问题。可能原因包括存储空间不足、应用资源损坏，或游戏数据不匹配。",
            artifactAdbLine =
                "只有开发调试时才需要使用 adb。开发者可通过调试脚本将游戏数据推送到上方目录。",
            noteBackToTitle =
                "「回到标题」会在当前游戏会话中重置并返回标题画面，不会删除存档或重新装载游戏。「重试」会关闭当前会话，再重新装载游戏。",
            noteInGame = "点击「重试」会关闭当前游戏并重新装载。存档已保存在手机中，不会因此丢失。",
            noteLoad = "点击「重试」会关闭当前游戏并重新装载。如果反复失败，请检查游戏文件是否完整。",
            noteThirdParty =
                "检测到已安装的附加内容可能导致本次故障。卸载该内容不会删除您的游戏存档；" +
                    "该内容的独立设置将被移除，原始文件仍保留在设备中，可随时重新导入。",
            thirdPartyUninstallButton = "卸载相关附加内容并重新启动",
            thirdPartyDisableButton = "仅本次停用（保留数据）",
            thirdPartyDisableAllButton = "停用全部附加内容并重启",
            thirdPartyWeakNote =
                "未能确定具体附加内容。建议暂时停用全部附加内容后重新启动；此操作不会删除数据。",
            heapPreflightFormat =
                "启动失败：手机可分配给游戏的内存不足，无法装入当前版本。设备最多可分配 {0} MB，当前版本需要 {1} MB，还差 {2} MB；本次装载前已使用 {3} MB。你可以尝试下方的「少占内存" +
                    "再试」，它会用更长时间换取较低的内存占用，但当前版本仍可能超过设备上限。建议使用可分配更多内存的设备。",
            heapOomWhereFormat = "，停在「{0}」这一步",
            oomDetailPrefixFormat = "；内存不足时的原始报错：{0}",
            heapOomFormat =
                "启动失败：装载过程中内存不足，游戏未能启动（最高使用 {0} MB / 设备可分配上限 {1} MB{2}{3}）。可以换用内存更充足的设备，或点击下方「少占内存再试」。后者装载速度较慢，但占" +
                    "用内存更少。",
            consoleNotLaidOut = "游戏画面尚未完成布局，暂时无法确定每行可显示的列数。",
            unpackFailedFormat = "首次解压游戏文件失败：{0}",
            engineStampInvalidFormat =
                "启动失败：引擎文件校验不通过（{0}）。请重新安装官方安装包；如果仍然失败，请将此提示反馈给开发者。",
            scriptAbortFormat = "脚本错误，当前回合已中止：{0}",
            stateMachineHaltFormat = "游戏运行流程停在 {0}：{1}（{2}）",
            stateMachineUnknownBlocker = "无法确定阻塞原因",
            stateMachineNoEvidence = "没有找到相关记录",
            backToTitleFailedFormat = "无法返回标题画面：{0}",
            scriptLocationLineFormat = "行{0}",
            scriptLocationWrapFormat = "（{0}）",
            staleSessionHeapFormat =
                "启动失败：上一局占用的内存尚未释放（已使用 {0} MiB / 上限 {1} MiB）。请点击下方「重启应用」。应用会由系统重新启动，存档仍保存在手机中，不会丢失。",
            missingArtifactsFormat = "缺少目录 {0} 中的文件 {1} / {2}",
            artifactDirsSeparator = " 或 ",
            restartingLine = "正在按新设置重新启动游戏…",
            restartFailedFormat = "重新启动失败：{0}{1}。存档仍保存在手机中，不会丢失。请先重试；如果仍然失败，请完全退出应用后再打开。",
            detailSeparator = "：",
            oldSessionWaiting = "上一局游戏仍在结束过程中（脚本还没有运行到等待输入的位置），请稍候…",
            restartStuckFormat =
                "上一局在 {0} 秒内仍未进入等待输入状态。为避免同时运行两个游戏进程，已取消重启；存档已经保存在手机中，不会丢失。",
            restartStuckLabel = "已停止重启",
            checkingApkLine = "正在检查安装包内的游戏文件…",
            checkingDataLine = "正在检查游戏数据…",
            unpackingApkLine = "正在解压安装包内的资源（立绘和音效）…",
            unpackingDataLine = "正在解压游戏资源…",
            loadingGameLine = "正在载入游戏内容…",
            progressUnpackedFormat = "已解压 {0}/{1} 项（{2}）",
            progressLandedFormat = "已保存：{0}",
            progressCounting = "正在检查安装包内的文件…",
            loadPhaseProgramLine = "正在载入脚本和资源…",
            loadPhaseMetaLine = "正在读取游戏资料…",
            loadPhaseSessionLine = "正在准备游戏…",
            loadPhaseStartingLine = "正在启动游戏…",
            inventoryNone = "（安装包中没有可用文件）",
            inventorySummaryFormat = "{0} 项 · 共 {1} MiB",
            finalTitleLagFormat = "本机已保存 {0} 项，但安装包中有 {1} 项：可能是安装包缺少文件，或部分文件采用了压缩格式。",
            finalTitleCachedFormat = "游戏文件已准备好（使用本机已有文件，{0}），正在载入游戏脚本…",
            finalTitleUnpackedFormat = "文件解压完成（{0}），正在载入游戏脚本…",
            spaceShortFormat = "启动失败：手机存储空间不足，还需要 {0} MiB。请清理空间后重试。",
            startupFaultFormat = "启动失败：{0}{1}。存档保存在手机中，不会丢失。请先重试；如果仍然失败，请将此提示反馈给开发者。",
            hintNotRunning = "游戏当前没有运行，无法提交输入。",
            displaySizeDialogTitle = "显示设置已更改",
            displaySizeDialogBody =
                "字号、每行列数、画面留白和窗口变化时的自动排版，都需要重新开始一局游戏才能生效。现在重新开始吗？尚未保存的游戏进度会丢失。",
            orientationDialogTitle = "屏幕方向已更改",
            orientationPortrait = "竖屏",
            orientationLandscape = "横屏",
            orientationDialogBodyFormat = "屏幕方向已切换为{0}。需要重新开始游戏才能生效。现在重启吗？尚未保存的游戏进度会丢失。",
            restoreDefaultsDialogTitle = "设置已恢复默认",
            restoreDefaultsDialogBody =
                "默认设置已保存。字号和显示大小等项目需要重新开始一局游戏才能生效。现在重启吗？尚未保存的游戏进度会丢失。",
            modChangedDialogTitle = "Mod 已变更",
            modChangedDialogBody =
                "Mod 的启用状态或内容已经改变，需要重新开始一局游戏才能生效。现在重启吗？尚未保存的游戏进度会丢失。",
            dialogRestartNow = "现在重开",
            dialogApplyNextLaunch = "下次启动生效",
            toastNoReportFile = "没有可用的报告文件",
            toastCopyFailed = "复制失败，请改用「分享报告」。",
            toastCopyOk = "错误报告已复制，可以粘贴给开发者。",
            toastSharePanelFailed = "无法打开分享面板，请改用「复制报告」。",
            toastNoShareEntry = "当前没有可用的分享方式，请改用「复制报告」。",
            shareChooserTitle = "分享 eratw 错误报告",
            bootstrapTitleLine = "启动失败：游戏界面无法正常显示。\n\n",
            bootstrapNoMessage = "（无消息）",
            bootstrapReassure = "存档保存在手机中，不会丢失。\n\n",
            bootstrapInstruction = "请先点击下方的「重启应用」。如果重启后仍停留在此页面，请截图并将这段提示发给开发者，方便排查。",
            bootstrapRestartButton = "重启应用",
            versionLineFormat = "版本 {0}（build {1}）",
        )

        /** English：结构与 [ZH] 逐条同形（槽位序列一致），措辞另写，不抄中文。 */
        val EN: ShellFailureCopy = ShellFailureCopy(
            lang = SettingsLanguage.EN,
            failureTitleStartup = "Startup failed",
            failureTitleInGame = "Game error",
            failureTitleThirdParty = "Startup failed due to installed add-on content",
            failurePrefix = "Startup failed: ",
            artifactRootLineFormat = "File location: {0}",
            artifactCauseLine =
                "A normally installed version should never hit this. Possible causes: not enough " +
                    "free storage, damaged app resources, or game data that does not match.",
            artifactAdbLine =
                "adb is only needed on the development channel: tools/apkpack/push_game_data.ps1 -Dev " +
                    "pushes the data straight into the directory above.",
            noteBackToTitle =
                "\"Back to title\" resets on the original session and re-enters the title " +
                    "(saves are kept, nothing is reloaded); \"Retry\" closes the current session and loads again.",
            noteInGame = "Retry closes the current session and loads again; saves are on disk and are not lost.",
            noteLoad = "Retry closes the current game and loads it again; if it keeps failing, " +
                "check that the game files are complete.",
            noteThirdParty =
                "Installed add-on content may have caused this failure. Uninstalling it does not " +
                    "delete your saved games; its own settings are removed, the original files stay " +
                    "on this device and can be imported again at any time.",
            thirdPartyUninstallButton = "Uninstall the related add-on content and restart",
            thirdPartyDisableButton = "Disable this time only (data kept)",
            thirdPartyDisableAllButton = "Disable all add-on content and restart",
            thirdPartyWeakNote =
                "The specific add-on content could not be identified. It is recommended to " +
                    "temporarily disable all add-on content and restart; this action does not " +
                    "delete any data.",
            heapPreflightFormat =
                "Startup failed: not enough memory to load this version " +
                    "(this phone allows the game at most {0} MB, this version needs {1} MB, " +
                    "still short {2} MB; {3} MB was already in use before this load started). " +
                    "\"Use less memory and retry\" below loads slower and uses less, but this version needs " +
                    "more than the limit, so it may still fail; the surest fix is a phone with more memory.",
            heapOomWhereFormat = ", stopped at the \"{0}\" step",
            oomDetailPrefixFormat = "; what the out-of-memory error said: {0}",
            heapOomFormat =
                "Startup failed: not enough memory, it broke partway through loading " +
                    "(peak {0} MB / this phone allows the game at most {1} MB{2}{3}). " +
                    "Switch to a phone with more memory, or tap \"Use less memory and retry\" below to try once " +
                    "more - it loads slower and uses less.",
            consoleNotLaidOut =
                "The game screen has not finished laying out, so the number of columns per line " +
                    "cannot be worked out yet",
            unpackFailedFormat = "first-launch unpacking failed: {0}",
            engineStampInvalidFormat =
                "Startup failed: the engine profile stamp is invalid ({0}). " +
                    "Please reinstall the official package; if it still fails, report this sentence to the developer.",
            scriptAbortFormat = "A script error ended this turn: {0}",
            stateMachineHaltFormat = "The system state machine stopped at {0}: {1} ({2})",
            stateMachineUnknownBlocker = "cannot tell what is blocking it",
            stateMachineNoEvidence = "no evidence",
            backToTitleFailedFormat = "Returning to the title failed: {0}",
            scriptLocationLineFormat = "line {0}",
            scriptLocationWrapFormat = "({0})",
            staleSessionHeapFormat =
                "Startup failed: the previous session's memory has not been released " +
                    "({0} MiB used / {1} MiB limit). Tap \"Restart app\" below - it ends this process and " +
                    "the system brings it right back; saves are on disk and are not lost.",
            missingArtifactsFormat = "Under {0}, missing {1} / {2}",
            artifactDirsSeparator = " or ",
            restartingLine = "Restarting the game with the new settings...",
            restartFailedFormat = "Restart failed: {0}{1}. Saves are on disk and are not lost; try again first, " +
                "and if it still fails, close the app and reopen it.",
            detailSeparator = ": ",
            oldSessionWaiting =
                "The previous session is still winding down (a script is running a long chain; " +
                    "waiting for it to reach an input point)...",
            restartStuckFormat =
                "The previous session did not reach an input point within {0} seconds; to avoid " +
                    "running two game processes at once, the restart was cancelled (saves are " +
                    "already on disk and are not lost).",
            restartStuckLabel = "Restart stopped",
            checkingApkLine = "Checking bundled APK data...",
            checkingDataLine = "Checking game data...",
            unpackingApkLine = "Unpacking bundled APK resources (art and sound together)...",
            unpackingDataLine = "Unpacking game resources...",
            loadingGameLine = "Loading game content...",
            progressUnpackedFormat = "Unpacked {0}/{1} entries ({2})",
            progressLandedFormat = "On disk: {0}",
            progressCounting = "Counting bundled data...",
            loadPhaseProgramLine = "Loading scripts and resources...",
            loadPhaseMetaLine = "Reading game data...",
            loadPhaseSessionLine = "Preparing the game session...",
            loadPhaseStartingLine = "Starting the game...",
            inventoryNone = "(no bundled entries)",
            inventorySummaryFormat = "{0} entries / {1} MiB",
            finalTitleLagFormat =
                "Saved {0} files on this device, but the bundled APK has {1}: the APK may be " +
                    "missing files, or some of them are stored compressed",
            finalTitleCachedFormat =
                "The game files are ready (this launch reuses files already on this device, {0}); " +
                    "loading the game scripts...",
            finalTitleUnpackedFormat = "Unpacking finished ({0}); loading the game scripts...",
            spaceShortFormat = "Startup failed: not enough storage, {0} MiB more to write; free up space and retry.",
            startupFaultFormat = "Startup failed: {0}{1}. Saves are on disk and are not lost; try again first, " +
                "and if it still fails, please report this sentence to the developer.",
            hintNotRunning = "The game is not running; cannot submit",
            displaySizeDialogTitle = "Display settings changed",
            displaySizeDialogBody =
                "Font size, column count, screen side margins and \"reflow when the window resizes\" " +
                    "only take effect after restarting the game. Restart now? Unsaved progress will be lost.",
            orientationDialogTitle = "Screen orientation changed",
            orientationPortrait = "portrait",
            orientationLandscape = "landscape",
            orientationDialogBodyFormat =
                "Switched to {0}. Orientation only takes effect after restarting the game. " +
                    "Restart now? Unsaved progress will be lost.",
            restoreDefaultsDialogTitle = "Defaults restored",
            restoreDefaultsDialogBody =
                "The restored settings are on disk. Some of them (font size, display options and more) " +
                    "only take effect after restarting the game. Restart now? Unsaved progress will be lost.",
            modChangedDialogTitle = "Mods changed",
            modChangedDialogBody =
                "A mod's enablement or content changed and only takes effect after restarting " +
                    "the game. Restart now? Unsaved progress will be lost.",
            dialogRestartNow = "Restart now",
            dialogApplyNextLaunch = "Next launch",
            toastNoReportFile = "No report file available",
            toastCopyFailed = "Copy failed; use \"Share report\" instead",
            toastCopyOk = "Error report copied; paste it to the developer",
            toastSharePanelFailed = "The share panel failed to start; use \"Copy report\" instead",
            toastNoShareEntry = "No share entry available; use \"Copy report\" instead",
            shareChooserTitle = "Share eratw error report",
            bootstrapTitleLine = "Startup failed: the game UI could not initialize.\n\n",
            bootstrapNoMessage = "(no message)",
            bootstrapReassure = "Your saves are kept on this phone and will not be lost.\n\n",
            bootstrapInstruction = "Tap \"Restart app\" below first; if it still stops on this screen, " +
                "screenshot this text and send it to the developer to pinpoint the cause.",
            bootstrapRestartButton = "Restart app",
            versionLineFormat = "Version {0} (build {1})",
        )

        /** 日本語：结构与 [ZH] 逐条同形。 */
        val JA: ShellFailureCopy = ShellFailureCopy(
            lang = SettingsLanguage.JA,
            failureTitleStartup = "起動に失敗しました",
            failureTitleInGame = "ゲームエラー",
            failureTitleThirdParty = "追加コンテンツが原因で起動に失敗しました",
            failurePrefix = "起動に失敗しました：",
            artifactRootLineFormat = "ファイルのあるディレクトリ: {0}",
            artifactCauseLine =
                "正常にインストールできた環境では起きないはずの問題です。考えられる原因は、" +
                    "空き容量の不足、アプリのリソースの破損、ゲームデータの不一致です。",
            artifactAdbLine =
                "adb が必要なのは開発経路だけです：tools/apkpack/push_game_data.ps1 -Dev で" +
                    "上のディレクトリへ直接データを送れます。",
            noteBackToTitle =
                "「タイトルへ戻る」は元のセッションのまま復位してタイトルへ戻ります（セーブは消えず、" +
                    "再読み込みもしません）；「再試行」は現在のセッションを閉じて再読み込みします。",
            noteInGame = "再試行すると現在のセッションを閉じて再読み込みします；セーブはディスク上にあり、消えません。",
            noteLoad = "再試行すると現在のゲームを閉じて再読み込みします；繰り返し失敗する場合は" +
                "ゲームのファイルが揃っているかを確認してください。",
            noteThirdParty =
                "インストール済みの追加コンテンツが今回の障害の原因である可能性があります。" +
                    "アンインストールしてもセーブデータは消えません；そのコンテンツ固有の設定は" +
                    "削除されますが、元のファイルは端末に残り、いつでも再インポートできます。",
            thirdPartyUninstallButton = "関連する追加コンテンツをアンインストールして再起動",
            thirdPartyDisableButton = "今回のみ無効化（データは保持）",
            thirdPartyDisableAllButton = "すべての追加コンテンツを無効化して再起動",
            thirdPartyWeakNote =
                "具体的な追加コンテンツを特定できませんでした。すべての追加コンテンツを一時的に" +
                    "無効化して再起動することをお勧めします；この操作はデータを削除しません。",
            heapPreflightFormat =
                "起動に失敗しました：メモリが足りず、この版を読み込めません" +
                    "（この端末はゲームに最大 {0} MB、この版は {1} MB 必要で、あと {2} MB 足りません；" +
                    "読み込み開始前にすでに {3} MB 使用）。" +
                    "下の「省メモリで再試行」はより遅く、より少ないメモリで読み込みますが、この版の要求は" +
                    "上限を超えているため、それでも読み込めないことがあります；最も確実なのは、" +
                    "より大容量メモリの端末に変えることです。",
            heapOomWhereFormat = "、「{0}」の段階で停止",
            oomDetailPrefixFormat = "；メモリ不足時のエラー原文：{0}",
            heapOomFormat =
                "起動に失敗しました：メモリが足りず、読み込みの途中で切れました" +
                    "（最高 {0} MB / この端末はゲームに最大 {1} MB{2}{3}）。" +
                    "より大容量メモリの端末に変えるか、下の「省メモリで再試行」でもう一度お試しください —— " +
                    "より遅く、より少ないメモリで読み込みます。",
            consoleNotLaidOut = "ゲーム画面のレイアウトがまだ完了していないため、1行に表示できる列数を確定できません",
            unpackFailedFormat = "初回展開に失敗しました：{0}",
            engineStampInvalidFormat =
                "起動に失敗しました：エンジン構成の印章が無効です（{0}）。公式パッケージを" +
                    "再インストールしてください。それでも失敗する場合はこの文を開発者へお知らせください。",
            scriptAbortFormat = "スクリプトエラーでこのターンを中断しました：{0}",
            stateMachineHaltFormat = "システム状態機械が {0} で停止しました：{1}（{2}）",
            stateMachineUnknownBlocker = "ブロックの原因を特定できません",
            stateMachineNoEvidence = "証拠なし",
            backToTitleFailedFormat = "タイトルへの復帰に失敗しました：{0}",
            scriptLocationLineFormat = "{0} 行目",
            scriptLocationWrapFormat = "（{0}）",
            staleSessionHeapFormat =
                "起動に失敗しました：前のセッションのメモリがまだ解放されていません" +
                    "（使用 {0} MiB / 上限 {1} MiB）。" +
                    "下の「アプリを再起動」を押してください —— このプロセスを終了し、システムがすぐに" +
                    "立ち上げ直します。セーブはディスク上にあり、消えません。",
            missingArtifactsFormat = "{0} の下に {1} / {2} がありません",
            artifactDirsSeparator = " または ",
            restartingLine = "新しい設定でゲームを再起動しています…",
            restartFailedFormat =
                "再起動に失敗しました：{0}{1}。セーブはディスク上にあり、消えません。まずは再試行し、" +
                    "それでも失敗する場合はアプリを終了して開き直してください。",
            detailSeparator = "：",
            oldSessionWaiting =
                "前のセッションはまだ終了処理中です（スクリプトが長い連鎖を実行中で、" +
                    "入力待ちの地点に届くのを待っています）…",
            restartStuckFormat =
                "前のセッションが {0} 秒以内に入力待ちの地点に届きませんでした。2つのゲームプロセスが" +
                    "同時に動かないよう、再起動を取り消しました（セーブはディスク上にあり、消えません）。",
            restartStuckLabel = "再起動を停止",
            checkingApkLine = "APK 同梱データを確認しています…",
            checkingDataLine = "ゲームデータを確認しています…",
            unpackingApkLine = "APK 同梱リソースを展開しています（立ち絵と効果音も一緒に）…",
            unpackingDataLine = "ゲームリソースを展開しています…",
            loadingGameLine = "ゲーム内容を読み込んでいます…",
            progressUnpackedFormat = "展開済み {0}/{1} 件（{2}）",
            progressLandedFormat = "書き込み済み：{0}",
            progressCounting = "同梱データを集計しています…",
            loadPhaseProgramLine = "スクリプトとリソースを読み込んでいます…",
            loadPhaseMetaLine = "ゲームデータを読み込んでいます…",
            loadPhaseSessionLine = "ゲームセッションを準備しています…",
            loadPhaseStartingLine = "ゲームを起動しています…",
            inventoryNone = "（同梱エントリなし）",
            inventorySummaryFormat = "{0} 件 / {1} MiB",
            finalTitleLagFormat =
                "端末への書き込みは {0} 件ですが、APK 同梱には {1} 件あります：同梱ファイルが" +
                    "欠けているか、一部が圧縮形式の可能性があります",
            finalTitleCachedFormat =
                "ゲームのファイルは揃っています（今回の起動は端末にある既存ファイルを使用、{0}）。" +
                    "ゲームスクリプトを読み込んでいます…",
            finalTitleUnpackedFormat = "展開が完了しました（{0}）。ゲームスクリプトを読み込んでいます…",
            spaceShortFormat =
                "起動に失敗しました：ストレージ空き容量が足りず、あと {0} MiB 書き込みが必要です。" +
                    "ストレージを整理してから再試行してください。",
            startupFaultFormat =
                "起動に失敗しました：{0}{1}。セーブはディスク上にあり、消えません。まずは再試行し、" +
                    "それでも失敗する場合はこの文を開発者へお知らせください。",
            hintNotRunning = "ゲームが起動していないため、送信できません",
            displaySizeDialogTitle = "表示設定が変更されました",
            displaySizeDialogBody =
                "文字サイズ・列数・画面左右の余白・「ウィンドウ幅変化時に再整形」はゲームを再起動しないと" +
                    "反映されません。今すぐ再起動しますか？未保存の進行状況は失われます。",
            orientationDialogTitle = "画面の向きが変更されました",
            orientationPortrait = "縦画面",
            orientationLandscape = "横画面",
            orientationDialogBodyFormat =
                "{0} に切り替えました。向きはゲームの再起動後に反映されます。今すぐ再起動しますか？" +
                    "未保存の進行状況は失われます。",
            restoreDefaultsDialogTitle = "既定値に戻しました",
            restoreDefaultsDialogBody =
                "復元した設定は保存済みです。文字サイズや表示設定などはゲームの再起動後に反映されます。" +
                    "今すぐ再起動しますか？未保存の進行状況は失われます。",
            modChangedDialogTitle = "Mod が変更されました",
            modChangedDialogBody =
                "Mod の有効状態または内容が変更されました。ゲームを再起動すると反映されます。" +
                    "今すぐ再起動しますか？未保存の進行状況は失われます。",
            dialogRestartNow = "今すぐ再起動",
            dialogApplyNextLaunch = "次回起動時に反映",
            toastNoReportFile = "利用できる報告ファイルがありません",
            toastCopyFailed = "コピーに失敗しました。「報告を共有」をご利用ください",
            toastCopyOk = "エラー報告をコピーしました。開発者に貼り付けてお送りください",
            toastSharePanelFailed = "共有パネルを開始できませんでした。「報告をコピー」をご利用ください",
            toastNoShareEntry = "共有できる入り口がありません。「報告をコピー」をご利用ください",
            shareChooserTitle = "eratw エラー報告を共有",
            bootstrapTitleLine = "起動に失敗しました：ゲーム画面を初期化できません。\n\n",
            bootstrapNoMessage = "（メッセージなし）",
            bootstrapReassure = "セーブデータは端末に保存されているため、失われることはありません。\n\n",
            bootstrapInstruction = "まず下の「アプリを再起動」をタップしてください。それでもこの画面のままなら、" +
                "この文章をスクリーンショットして開発者に送れば原因を特定できます。",
            bootstrapRestartButton = "アプリを再起動",
            versionLineFormat = "バージョン {0}（ビルド {1}）",
        )
    }
}
