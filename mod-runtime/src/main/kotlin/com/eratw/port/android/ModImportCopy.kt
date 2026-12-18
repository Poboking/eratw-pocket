/** C 档：依赖同模块 jvmMain 的 SettingsLanguage（其依赖未上移的 core-vm config.ConfigClampLanguage）。 */
package com.eratw.port.android

/**
 * 补丁（MOD）导入域的玩家面文案表（三语，A-8/T-2c 收口）。
 *
 * ## 为什么单独一张表而不并进 SettingsStrings
 *
 * 照 [UpdateCopy] 的同款理由：导入是一条链路（入口卡 → 覆盖层 → 成功 / 报错 / 报告页 →
 * 控制器的失败消息原话），改判读时整组一起动；并进配置页那张 1100+ 行的大表两边都越长越难读。
 * 说明句与选文件按钮这两条早在 [SettingsStrings.modImportIntro] / [SettingsStrings.modImportPickButton]
 * 里（2026-11 接的三语），本表**不重复收**（口径唯一，避免两处权威）。
 *
 * ## 三条硬规矩（照 UpdateCopy，同口径）
 *
 * 1. **取语言只有一条路**：[of] 只吃 [SettingsLanguage]；壳层用 `ModImportCopy.of(language)`
 *    一次取好往里传（本域的判读多在后台线程跑，语言随调用进线程；纯层不碰
 *    SharedPreferences、不判系统 Locale）。
 * 2. **中文逐字搬运**：[ZH] 的每一个值与收口前的硬编码**逐字相同**（含 `…`、全角括号/冒号、
 *     `——` 两侧空格）。既有定向用例（ModImportUiStateTest / ModImportControllerTest）钉中文
 *     原文，中文动一个字就是把别人的用例打红。
 * 3. **缺省参数只为所有权外的既有单测留**（对拍 ZH 档的兼容口）；生产调用点必须显式传本表。
 *
 * ## 句式里的 `{0}`..`{3}`
 *
 * 带读数的句子存成模板，由 [fill] 一次替换（与 `SettingsStrings.fill` 同口径：花括号走字符类
 * 而不是反斜杠转义，Android 的 ICU 正则会把转义写法直接抛掉，真机一点就崩）。
 * 判读结构（哪个状态出哪句、读数怎么摆）留在纯层函数与 Compose 里，本表只放词。
 *
 * ## 留在表外的共用面（取证面与玩家面同吃一句的，不收）
 *
 * 控制器往失败消息里拼的异常原话（`e.message ?: 类名`）与底层抛出的异常 detailMessage
 * （产物缺失、mods 目录建不出、落盘读回不符等）同时服务报错页上屏与取证定位，保持原样
 * 不进表（收了就把取证面翻掉，I7 可定位纪律作废）；侧车灌装告警同理（带 文件:行 + 原文）。
 *
 * @property lang 这一组对应的设置页语言
 */
data class ModImportCopy(
    val lang: SettingsLanguage,

    // ---------------------------------------------------------------- 入口卡与覆盖层骨架
    /** 入口卡标题与覆盖层头部共用的那一句（单源：两处不许各写各的）。 */
    val cardTitle: String,
    /** 入口卡的打开按钮。 */
    val cardOpenButton: String,
    /** 覆盖层右下角的关闭按钮。 */
    val closeButton: String,

    // ---------------------------------------------------------------- 关闭确认（B1）
    /**
     * 导入中关覆盖层时的「让它在后台继续」：覆盖层收起、导入线程一个字节都不动。
     *
     * 与 [closePromptCancelImport] 成对出现（[ModImportCloseGate] 的两颗键）：只关覆盖层、
     * 不停导入，完成后由既有成功 / 失败面在设置页上屏。
     */
    val closePromptKeepRunning: String,
    /** 导入中关覆盖层时的「取消导入」：请求协作式取消，导入在下一个可停点停下。 */
    val closePromptCancelImport: String,
    /**
     * 已进入写盘段（[ModImportCancellation.isSealed]）时取消键的明确提示。
     *
     * 为什么必须有这一句：过了写盘边界请求取消**必然无效**（盘上已有新产物，停下只会得到
     * 「报了取消但包已装好」的假面）。此时把取消键置灰、旁边写明原因，不许出现「点了没反应」
     * ——那与假成功是同一类欺骗。
     */
    val closePromptCancelBlocked: String,

    // ---------------------------------------------------------------- 进行中
    /** 导入线程跑起来后状态机写进进行态的那句（起线程前唯一的进度说法）。 */
    val importingStageText: String,
    /** 进行中的一行：{0} 进行中那句、{1} 源文件数。入口卡摘要与覆盖层同用这一条。 */
    val importingFilesFormat: String,

    // ---------------------------------------------------------------- 进度条四段（玩家面）
    // 与 [ModImportStage] 的内部相位是「多对一」：内部按性能取证切十段，玩家只看这四句。
    /** 进度条：读取与解包源。 */
    val stageReading: String,
    /** 进度条：编译补丁。 */
    val stageCompiling: String,
    /** 进度条：写入补丁产物。 */
    val stageWriting: String,
    /** 进度条：校验与收尾。 */
    val stageFinishing: String,

    // ---------------------------------------------------------------- 头部状态签（一句话）
    /** 覆盖层头部状态签：导入进行中。 */
    val stateTagImporting: String,
    /** 覆盖层头部状态签：本次已完成（单包成功 / 批量有成功）。 */
    val stateTagSucceeded: String,
    /** 覆盖层头部状态签：本次失败（单包失败 / 批次有失败）。 */
    val stateTagFailed: String,

    // ---------------------------------------------------------------- 入口卡摘要
    /** 最近一次导入成功的摘要行：{0} 补丁产物名。 */
    val cardSucceededFormat: String,
    /** 最近一次导入失败的摘要行：{0} 报错页标题。 */
    val cardFailedFormat: String,

    // ---------------------------------------------------------------- 报错页标题（I6/I3/存储的人话分类）
    val failureTitleCompile: String,
    val failureTitleIdentity: String,
    val failureTitleStorage: String,
    /**
     * 加密 zip 需要密码（玩家可修复，不是「包坏了」）。
     *
     * 单列一条的理由：报错页标题是玩家对失败的第一眼定性；把它混进
     * [failureTitleStorage] 会让「输入密码就能导入」的包看起来像文件损坏。
     */
    val failureTitlePassword: String,
    /** 非 zip 容器（RAR / 7z …）解不开：玩家可修复，标题不能写成「文件损坏」。 */
    val failureTitleArchive: String,
    val failureTitleUnexpected: String,

    // ---------------------------------------------------------------- 成功页
    /** 成功详情行：{0} 产物名、{1} 函数数、{2} 指令数、{3} 入口函数。 */
    val succeededDetailFormat: String,
    /**
     * 纯资源包成功详情行（MODDX3-A3）：{0} manifest 名、{1} 资源条目数。
     *
     * 纯资源包没有函数 / 指令 / 入口三个读数，既有 [succeededDetailFormat] 的槽位对它全是噪声；
     * [ImportedPatchDetail.successDetailText] 按 [ImportedPatchDetail.assetPackOnly] 选本模板。
     * 三语 ZH/EN/JA 同加（AGENTS §6）。
     */
    val assetPackSucceededDetailFormat: String,
    /**
     * 成品包成功详情行（ERAFIN-C3）：{0} 容器名、{1} 函数数、{2} 指令数。
     *
     * 成品包是编译产物态（zip 自带两件套，跳过编译链直接落盘）：有函数/指令读数但没有
     * 「入口函数」（入口是补丁的定位信息，成品包是零基线模块本体），
     * [ImportedPatchDetail.successDetailText] 按 [ImportedPatchDetail.packagedModuleOnly] 选本模板。
     * 三语 ZH/EN/JA 同加（AGENTS §6）。
     */
    val packagedSucceededDetailFormat: String,
    /**
     * 纯 DEX 代码包成功详情行（Wave 3C）：{0} 代码产物文件名。
     *
     * 纯 DEX 包是整模块本体（只有 `code.mod` + `<pkg>.manifest`，无 ERB 源、无 `.erbm`），
     * 函数数 / 指令数 / 入口三个读数都没有 —— 函数与指令要等装载期从 dex 里读，入口是补丁的
     * 定位信息。`ModImportController.ImportedPatchDetail.successDetailText` 按
     * `ImportedPatchDetail.codePackOnly` 选本模板。三语 ZH/EN/JA 同加（AGENTS §6）。
     */
    val codePackSucceededDetailFormat: String,
    /** 编译告警行：{0} 告警原话。 */
    val warningLineFormat: String,
    /** 源文件留档行：{0} 已按 [nameListSeparator] 连好的文件名串。 */
    val savedSourcesFormat: String,
    /** 文件名清单的分隔符（EN 用逗号加空格，中日用顿号）。 */
    val nameListSeparator: String,
    /** 成功页的重启按钮。 */
    val restartButton: String,

    // ---------------------------------------------------------------- 报告页
    val reportTitle: String,
    /** 覆盖层刚开还没刷过报告的那行。 */
    val reportNotRefreshed: String,
    /** 报告状态本身读不出来（存储事故）：{0} 原话。 */
    val reportReadFailedFormat: String,
    /** 装载整体回退（I5 的 UI 面）。 */
    val reportRolledBackLine: String,
    /** 会话没装载任何补丁。 */
    val reportNoneLoaded: String,
    /** 已装载行：{0} 补丁名、{1} 函数数、{2} 指令数。 */
    val reportLoadedFormat: String,
    /** 装载失败行：{0} 失败原话（会话侧 I7 读数）。 */
    val reportLoadFailedFormat: String,
    /** 装载告警行：{0} 告警原话。 */
    val reportLoadWarningFormat: String,
    /** mods 目录里还没有补丁产物。 */
    val reportNoStoredFiles: String,
    /** mods 静态清单行：{0} 已连好的文件名串。 */
    val reportStoredFilesFormat: String,

    // ---------------------------------------------------------------- 控制器失败消息（折成 Failed 上屏的原话）
    /** 一个源文件都没选上。 */
    val noFilesPicked: String,
    /** 口上 zip 解包失败：{0} zip 名、{1} 异常原话。 */
    val zipUnpackFailedFormat: String,
    /**
     * 加密 zip 需要解压密码：{0} zip 名。
     *
     * 与 [zipUnpackFailedFormat] 分开的理由：这是**玩家可修复**的失败（输入密码即可），
     * 壳层据此弹密码框重试；塞进泛化失败面玩家只会以为包坏了。加密族判定与解密见
     * [ModZipCrypto]（WinZip AES-128/192/256 与传统 ZipCrypto）。
     */
    val zipNeedPasswordFormat: String,
    /** 加密 zip 密码不对或包体校验不过：{0} zip 名、{1} 加密族说明。 */
    val zipWrongPasswordFormat: String,
    /**
     * 选中的是非 zip 容器（[ModArchiveFormats] 认得的 RAR / 7z / tar.gz …）：{0} 文件名、
     * {1} 容器族名。
     *
     * 容器族名（RAR / 7z / TAR …）**不翻译**：那是玩家在压缩软件和发布页上看到的名字，
     * 译成「RAR 格式压缩包」反而多一层猜测。文案只负责说清「本机解不开 + 怎么改」。
     */
    val archiveUnsupportedFormat: String,
    /** zip 里没有可导入条目：{0} zip 名。 */
    val zipNoEntriesFormat: String,
    /**
     * 素材包被选进补丁导入卡（跨卡指路）：{0} zip 名。
     * 判据见 [ModZip.looksLikeAssetPack]；文案必须点名「素材导入」卡，让玩家一步找对地方。
     */
    val zipLooksLikeAssetPackFormat: String,
    /**
     * 条目数越过 [ModZipGuard.MAX_ENTRIES]（疑似条目洪泛）：{0} zip 名、{1} 上限条目数。
     * 判据与常量见 [ModZipGuard]。
     */
    val zipTooManyEntriesFormat: String,
    /** 单条目解压体积越过 [ModZipGuard.MAX_ENTRY_BYTES]（疑似压缩炸弹）：{0} zip 名、{1} 条目名、{2} 上限 MiB。 */
    val zipEntryTooLargeFormat: String,
    /** 整包解压体积越过 [ModZipGuard.MAX_TOTAL_BYTES]（疑似压缩炸弹）：{0} zip 名、{1} 上限 MiB。 */
    val zipTotalTooLargeFormat: String,
    /** 压缩比越过 [ModZipGuard.MAX_COMPRESSION_RATIO]（疑似压缩炸弹）：{0} zip 名。 */
    val zipBombSuspectFormat: String,
    /** zip 内条目重名（同名覆盖语义不明确）：{0} zip 名、{1} 条目名。 */
    val zipDuplicateEntryFormat: String,
    /** 落盘名去重告警（同名取先）：{0} 条目名、{1} 落盘名。 */
    val dedupSkippedWarningFormat: String,
    /**
     * 混合选择里被跳过的非 zip 容器：{0} 文件名、{1} 容器族名。
     *
     * 必须是可见告警、不是静默跳过：玩家一次选了多个文件时，「少的那一个去哪了」只能靠这行答。
     */
    val archiveSkippedWarningFormat: String,
    /** 源留档失败：{0} 异常原话。 */
    val saveSourceFailedFormat: String,
    /** base 编译上下文读取失败：{0} 异常原话。 */
    val readBaseFailedFormat: String,
    /** 读已留档源失败：{0} 文件名、{1} 异常原话。 */
    val readArchivedFailedFormat: String,
    /** 并集里没有可用入口：{0} 源文件数。 */
    val noEntryFunctionFormat: String,
    /** 编译异常没有原话时的兜底句。 */
    val compileFailedFallback: String,
    /** 编译发生未预期异常：{0} 异常类名、{1} 异常原话。 */
    val compileUnexpectedFormat: String,
    /** 产物编码失败：{0} 异常原话。 */
    val artifactEncodeFailedFormat: String,
    /** 身份预检异常没有原话时的兜底句。 */
    val identityFailedFallback: String,
    /** 产物落盘失败：{0} 异常原话。 */
    val artifactSaveFailedFormat: String,
    /** 写读往返校验失败（I8）：{0} 异常原话（原话是取证面，尾巴的标签是给报错页的）。 */
    val verifyWrittenFailedFormat: String,
    /** 代码产物暂存校验失败：{0} 异常原话（失败面 kind 随异常自带，本句只拼原话）。 */
    val codeArtifactStageFailedFormat: String,
    /** 代码产物落盘（内容寻址目录）失败：{0} 异常原话。 */
    val codeArtifactCommitFailedFormat: String,
    /** Mod 运行总闸未开时的成功页状态说明（无占位符）。 */
    val modRuntimeOffHint: String,
    /**
     * 成功页的代码态说明：{0} 包名、{1} 原因句（见下方三个原因键）。
     *
     * 只在本次导入**带了代码产物、且下次装载不会运行它**时上屏（判据在
     * [modCodeGateHintText]）：普通口上包零提示，已生效的代码包也零提示。
     */
    val modCodeGateHintFormat: String,
    /** 代码态原因：运行总闸关着（不是这个包的问题，一开总闸就恢复）。 */
    val modCodeGateReasonGateOff: String,
    /** 代码态原因：玩家还没信任这个代码包（信任后下次装载才运行）。 */
    val modCodeGateReasonUntrusted: String,
    /** 代码态原因：代码身份信息损坏（只能重新导入，改开关 / 补信任都没用）。 */
    val modCodeGateReasonCorrupt: String,
    /** 代码态原因：盘上还留着多份代码版本（装载端拒绝猜版本，重新导入会自动清成只留最新的一份）。 */
    val modCodeGateReasonMultipleVersions: String,
    /**
     * 本包按覆盖装载的函数数（R7-①，成功页一行；0 时整行不出）。
     *
     * 存在理由：口上的本职就是改写游戏原有行为，「导入成功 966 个函数」不告诉玩家其中
     * 有多少顶掉了原函数，等于把一次行为变更报成一次纯新增。原版这条是装载期 level 1
     * 告警（spec: ErbLoader.cs:466-475），到这里升级为一句明说。{0} 个数。
     */
    val overrideSummaryFormat: String,

    // ---------------------------------------------------------------- 版本读数（BU：新增 / 重装 / 版本变化）
    /**
     * 成功页的「重装」读数行：{0} 原始 version 字符串（`v` 前缀写在本串里）。
     *
     * 只在盘上同包旧 manifest 的 version 与本次相等时上屏；行内直接
     * 明说「设置与数据保留」——替换只动四件套与资源面，`mods/rt2/<packageId>.settings` 与
     * 存档段按 packageId 各自保存，不会因重装丢失。
     */
    val reinstallSummaryFormat: String,
    /** 版本号缺失时的「重装」读数行（不带版本槽位，对应 [ImportVersionChange.Reinstall] 的空版本）。 */
    val reinstallNoVersionSummaryFormat: String,
    /**
     * 成功页的「版本变化」读数行：{0} 旧版本、{1} 新版本（`v` 前缀写在本串里）。
     *
     * 只做字符串相等比较（不发明 semver 排序）：降级同样落这一行，原样显示「旧 → 新」不拦。
     * 行内同样明说「设置与数据保留」。
     */
    val versionChangedSummaryFormat: String,
    /**
     * 包元数据自相矛盾的成功页 WARN（CH）：{0} 元数据声明的包名、{1} 包内资源目录、{2} 本次
     * 回落的版本读数。
     *
     * 触发判据 = [packMetaOf] 的 `PackMetaIgnore.PACKAGE_ID_PREFIX`（自述包名不在包内
     * `<prefix>.assets/` 前缀集里，例如误塞了别包的元数据）。此时本次**仍按内容安装、不拦导入**，
     * 只回退版本读数——玩家该知道「这个包自述的包名与它自己的资源目录对不上」。
     * 其余未采信原因（缺失 / 坏档 / schema 不认识 / 版本形态非法）是作者侧问题、玩家无可行动，
     * 不配文案、保持静默。文案不暴露内部枚举名。
     */
    val packMetaPackageIdMismatchFormat: String,
    /**
     * 成功页的「引擎 API 下限」告警（DC）：{0} 该包要求的最低引擎 API 版本、{1} 当前引擎 API 版本。
     *
     * 触发判据 = [packMetaOf] 采信了元数据且 `minApi > ModApi.VERSION`（与装配期整链拒载同一条
     * 判据）：本次**照常导入、不拦**，但要提前告诉玩家「装上后进入游戏时会被拒载、不会生效」，
     * 免得进了游戏才发现包没起作用。句子必须三件事齐全（要求版本 / 当前版本 / 会被拒载），
     * 且不暴露内部字段名（min-api、VERSION、manifest 之类），也不写「去升级引擎」这类指令。
     * min-api 缺失 / 为 0 / 低于当前引擎时不出这一行；元数据整体未采信时同样静默（见
     * [engineApiGateWarning]）。
     */
    val engineApiGateWarningFormat: String,
    /**
     * 成功页的「本包要求更新引擎」提示（本 lane）：{0} 该包编译期要求的引擎版本、{1} 本机引擎版本。
     *
     * 触发判据 = 包元数据声明的编译期面高于本机 `ModApi.VERSION`（[PackMeta.compiledSurface] >
     * [ModApi.VERSION]）——与装载期 ABI 闸 `ModDexGate.verdict` **同一条判据**，本表只做投影、
     * 不重算、不改任何判性（投影点 = `ImportedPatchDetail.engineTooOldLine`）。句子必须讲人话：
     * 这个包要求什么版本、本机是什么版本、本机会不会装载它；不暴露 ABI / surface / API 之类实现词，
     * 也不写「去升级引擎」这类指令（玩家唯一的行动是更新应用）。
     *
     * 包未声明编译期面 / 要求不高于本机时整行不出（普通口上包零噪声）。
     */
    val engineTooOldWarningFormat: String,

    // ---------------------------------------------------------------- 资源面（导入包携带 "<packageId>.assets/" 资源，Lane BH）
    // ---------------------------------------------------------------- 资源面（导入包携带 "<来源目录名>.assets/" 资源、重挂到本包，Lane BH）
    /**
     * 成功页的「资源 N 条」行：{0} 本次落盘的资源条目数。
     *
     * 只在 N > 0 时上屏（[ImportedPatchDetail.resourceSummaryLine] 的判据）：普通口上包没有
     * 资源面，给它们也加一行「资源 0 条」纯属噪声。
     */
    val resourceSummaryFormat: String,
    /** 资源条目名非法（跳过）：{0} zip 条目名。 */
    val resourceEntryInvalidNameFormat: String,
    /** 资源条目重名（跳过）：{0} zip 条目名。 */
    val resourceEntryDuplicateFormat: String,
    /** 单文件超上限、整面不导入：{0} 上限 MiB、{1} 条目名、{2} 字节数。 */
    val resourceFileTooLargeFormat: String,
    /** 资源总量超上限、整面不导入：{0} 上限 MiB、{1} 已累计字节数。 */
    val resourceTotalTooLargeFormat: String,
    /** 来源目录名被重挂到本包（仍导入）：{0} 条数、{1} 来源目录名样例串。 */
    val resourcePrefixRebasedFormat: String,
    /** 重挂后跨来源同名冲突、整包拒导：{0} 相对资源名、{1} 冲突的两个来源目录名串。 */
    val resourcePrefixConflictFormat: String,
    /** 资源面临时落盘失败（整面不导入）：{0} 异常原话（取证面）。 */
    val resourceStageFailedFormat: String,
    /** 资源面正式名替换失败（本次未生效）：{0} 异常原话（取证面）。 */
    val resourceCommitFailedFormat: String,

    // ---- 旁挂媒体资源面（ADR-014 S4）：resources/mod/<dir>/ 与 sound/mod/<dir>/ ----
    /** 跨包同名旁挂目录、整包拒导：{0} 目录名、{1} 已声明该目录的包、{2} 本次导入的包。 */
    val mediaDirConflictFormat: String,
    /**
     * C1 跨包同名源文件、整包拒导：{0} 源文件名、{1} 已留档该源的包。
     *
     * 为什么拦：`mods/` 是扁平目录，两个包提供同名源时后导的会覆盖先前留档的源，
     * 先前那个包的重编就会拿别人的源编译出产物（B-1）。拒导时盘上零改动。
     */
    val sourceNameConflictFormat: String,
    /** 元数据声明的旁挂目录名非法（本次不导入资源）：{0} 目录名。 */
    val mediaDirInvalidFormat: String,
    /** 媒体条目相对名非法（跳过）：{0} zip 条目名。 */
    val mediaEntryInvalidNameFormat: String,
    /** 媒体条目重名（跳过）：{0} zip 条目名。 */
    val mediaEntryDuplicateFormat: String,
    /** 扩展名不在白名单、整面不导入：{0} zip 条目名、{1} 允许的扩展名串。 */
    val mediaExtensionRejectedFormat: String,
    /** 媒体单文件超上限、整面不导入：{0} 上限 MiB、{1} zip 条目名、{2} 字节数。 */
    val mediaFileTooLargeFormat: String,
    /** 图/文树累计超上限、整面不导入：{0} 上限 MiB、{1} 已累计字节数。 */
    val mediaResourceTotalTooLargeFormat: String,
    /** 音频树累计超上限、整面不导入：{0} 上限 MiB、{1} 已累计字节数。 */
    val mediaSoundTotalTooLargeFormat: String,
    /** 两树合计超上限、整面不导入：{0} 上限 MiB、{1} 已累计字节数。 */
    val mediaCombinedTooLargeFormat: String,
    /** 媒体面临时落盘失败（整面不导入）：{0} 异常原话（取证面）。 */
    val mediaStageFailedFormat: String,
    /** 媒体面正式落盘失败（本次未生效）：{0} 异常原话（取证面）。 */
    val mediaCommitFailedFormat: String,

    // ---- 导入预览面（只读预览，见 [ModImportPreview]；限额预警只提示不拦截） ----
    /** 预览块的小标题。 */
    val previewTitle: String,
    /** 代码面源文件行：{0} 源文件数、{1} .erb 数、{2} .erh 数。 */
    val previewCodeSourcesFormat: String,
    /** 代码面已编译模块行（有 .erbm 才出）：{0} 已编译模块数。 */
    val previewCodeCompiledFormat: String,
    /**
     * 预览代码面包身份行（Wave 3C，纯 DEX 代码包才出）：{0} 包身份。
     *
     * 纯 DEX 包没有源文件可数（zip 里只有 `code.mod` + `<pkg>.manifest`），源文件行对它全是
     * 0；改用本行直接给出包身份，让玩家在导入前确认「认下的是哪个包」。取用点 =
     * `ModImportPreview.PreviewLineRenderer.faceLines`。
     */
    val previewCodeDexPackFormat: String,
    /** 资源面行：{0} `.assets` 条目数、{1} 累计 MiB（一位小数）。 */
    val previewAssetsFormat: String,
    /**
     * 媒体面行：{0} 声明的 `<dir>`、{1} 图/文条目数、{2} 图/文字节 MiB、{3} 音频条目数、
     * {4} 音频字节 MiB。只在包声明了 `resources` 时出。
     */
    val previewMediaFormat: String,
    /** 媒体面没有声明 `<dir>` 的那行（无槽位）。 */
    val previewMediaNoneLine: String,
    /** 媒体扩展名汇总行的外壳：{0} 已按 [nameListSeparator] 连好的「扩展名 条目数」串。 */
    val previewExtensionsFormat: String,
    /** 单个扩展名的条目数：{0} 扩展名、{1} 条目数。 */
    val previewExtensionCountFormat: String,
    /**
     * 跨包目录冲突预警：{0} 目录名、{1} 已声明该目录的包。
     * 只提示不拦截（强校验仍在 S4 的 `stage` 入口，会整包拒导）。
     */
    val previewConflictFormat: String,
    /**
     * 限额预警：{0} 超额物（条目名 / 树路径）、{1} 上限 MiB、{2} 实际 MiB。
     * **只提示不拦截**：导入时仍由 S4 的 `stage` 入口按实际字节判。
     */
    val previewLimitFormat: String,
    /** 两树合计限额预警：{0} 上限 MiB、{1} 实际 MiB。只提示不拦截（同 [previewLimitFormat]）。 */
    val previewLimitCombinedFormat: String,
    /** 预览算不出来（zip 坏 / 认不出元数据等）：{0} reason。导入仍可继续。 */
    val previewUnavailableFormat: String,
    /** 一批多个包的计数行：{0} 本批包数（≥2 才出；单包走 [previewPackageCountSingleLine]）。 */
    val previewPackageCountFormat: String,
    /** 本批只有一个包的那句措辞（无槽位；整批面行已经把它描述清楚，不再逐条摘要）。 */
    val previewPackageCountSingleLine: String,
    /** 逐包摘要行：{0} 显示名、{1} 包身份、{2} 版本、{3} 源文件数、{4} 资源条目数。 */
    val previewPackageRowFormat: String,
    /** 版本读不出来时的占位（无槽位）。 */
    val previewPackageVersionUnknown: String,
    /** 包身份算不出来时的占位（无槽位）。 */
    val previewPackageIdUnknown: String,
    /** 同批两个包声明同一资源目录的预警：{0} 先声明的包、{1} 后声明的包、{2} 目录名。 */
    val previewBatchDirConflictFormat: String,
    /** 批导入逐包体积行（B7）：{0} 显示名、{1} 选中文件体积 MiB。单包也出（fileBytes/1MiB）。 */
    val previewSelectedFileFormat: String,
    /**
     * 混装包里随包却不会被导入的 .erbm 编译模块预警（B6）：{0} 被忽略的模块数。
     *
     * `ModZip.unpack` 只收源文件（.erb/.erh），混装包里的 .erbm 会被静默丢弃；
     * 只提示不拦截。出行条件用 `compiledModuleCount - ignoredCompiledModules` 防重复误导。
     */
    val previewIgnoredCompiledFormat: String,

    /**
     * D4 源面预算预警：源文件合计会超过**导入侧源预算**
     * （[ModImportLimits.SOURCE_TOTAL_BYTES]）。{0} 实际 MiB、{1} 上限 MiB。
     *
     * 导入侧在去重之后、编译之前硬拒（控制器 ⓪″）；预览必须提前做**同一判断**，
     * 否则「预览说能导、导入被拒」就是 B4「预览判据 == 导入判据」在这道新闸上开的洞。
     */
    val previewSourceBudgetOverFormat: String,

    /** 重编拒绝（老包源合计超预算）：{0} 实际 MiB、{1} 上限 MiB；盘上旧产物原样保留。 */
    val recompileSourceBudgetOverFormat: String,

    /** C2 预览预警：缺前置包（{0} = 缺失包名清单）；导入侧同一判据会拒绝。 */
    val previewMissingRequiresFormat: String,

    /** C2 预览预警：`requires` 声明无法解析（{0} = 原条目/形态原因）；导入侧同一判据会拒绝。 */
    val previewRequiresInvalidFormat: String,

    /** C2 导入拒绝：缺前置包（{0} = 缺失包名清单）；什么都没落盘。 */
    val importMissingRequiresFormat: String,

    /** C2 导入拒绝：`requires` 声明无法解析（{0} = 原条目/形态原因）；什么都没落盘。 */
    val importRequiresInvalidFormat: String,

    /** C2 失败页标题：缺前置依赖（与编译/存储失败区分：问题在依赖面，不在代码或盘面）。 */
    val failureTitleDependency: String,

    /** C2 报错页导向：缺前置依赖时玩家可行动的那一句（先装前置再重导）。 */
    val failureGuidanceDependencyFormat: String,

    // ---------------------------------------------------------------- 批导入结果面（task-178：逐包结果 + 坏包隔离）
    /** 批导入总体计数行：{0} 成功项数、{1} 失败项数。 */
    val batchResultSummaryFormat: String,
    /** 批导入逐项成功行：{0} 项名（zip 文件名 / 散装源名清单）。 */
    val batchResultRowSucceededFormat: String,
    /** 批导入逐项失败行首行：{0} 项名、{1} 失败归类标题。 */
    val batchResultRowFailedFormat: String,
    /** 卡片摘要（浮层关掉后的「上次批量导入」一行）：{0} 成功项数、{1} 失败项数。 */
    val batchCardSummaryFormat: String,
    /** 成功明细超上限时的折叠行（点按展开）：{0} 未显示的成功项数。 */
    val batchResultOverflowSucceededFormat: String,
    /** 失败明细超上限时的折叠行（点按展开）：{0} 未显示的失败项数。 */
    val batchResultOverflowFailedFormat: String,
    /** 折叠行展开后的收起开关（无槽位；一个开关管本类明细整体的展开态）。 */
    val batchResultCollapse: String,
    /**
     * 批导入进行中的**批次级进度**：{0} 当前第几项（1 起）、{1} 共几项（B2）。
     *
     * 与逐项进度条并存：逐项进度答「这一包走到哪」，这一行答「整批还剩几包」。
     * 壳层注入（[ModImportChromeText.batchProgressText] 为 null 即不渲染这一行）。
     */
    val batchProgressFormat: String,
    /** 批导入结果面里「重试这一项」的按钮（B2；只对失败项出现，成功项没有入口）。 */
    val batchRetryLabel: String,

    // ---------------------------------------------------------------- 宿主响应链（SettingsActivity 的导入段）
    /** 单个 SAF 文件读不出：{0} 文件名或 uri 段。 */
    val sourceReadFailedFormat: String,
    /** 全部源文件都没读出来：{0} 已按换行连好的逐条原话。 */
    val allReadsFailedFormat: String,
    /** 导入线程兜底（报错页照上屏）：{0} 异常类名、{1} 异常原话。 */
    val unexpectedFormat: String,
    /** 报告快照读取失败且异常连类名都没有时的最后一档。 */
    val unknownStorageError: String,
    /**
     * 重新编译被 mods/rt2 写闸挡下时的玩家面说明（A3 第三入口）：{0} 包名。
     *
     * 这不是失败、是没开始——闸被别的入口占着时重编一个字节都不动，旧产物原样；
     * 不许拼进「重新编译失败（已保留旧版本）」那句（把“没开始”说成“失败”是误导）。
     * 取用点在 `ModManageDetailUi` 的重编出口，由 A3 第二段接线。
     */
    val recompileSkippedRt2BusyFormat: String,
    /**
     * SAF 导入被 mods/rt2 写闸挡下时的玩家面说明（A3 第二入口）：{0} 包名。
     * 与市场侧 `bridgeRejectedRt2BusyFormat` 同形（同槽位），但分属两张表，不共用键。
     * 取用点在 `runModImport` 的 onBusy，由 A3 第二段接线。
     */
    val runImportRejectedRt2BusyFormat: String,

    // ---------------------------------------------------------------- B5 失败台账回看（设置页）
    /** 失败台账回看卡标题（无槽位）。 */
    val failureHistoryTitle: String,
    /** 失败台账一行：{0} kind 标题、{1} 阶段、{2} 时间。 */
    val failureHistoryLineFormat: String,
    /** 失败台账为空时的占位（无槽位）。 */
    val failureHistoryEmpty: String,
    /** 点开一条失败看全文的标题（无槽位）。 */
    val failureHistoryDetailTitle: String,

    // ---------------------------------------------------------------- 报错专页（KI-4：免责导向 + 一键复制）
    /**
     * 报错页导向行（编译 / 身份两类 = 口上包自身的问题）：指明该找口上作者，移植版修不了它。
     * 无槽位。
     */
    val failureGuidanceAuthorFormat: String,
    /** 报错页导向行（存储类 = 本机存储问题）：先自查空间 / 权限，仍失败反馈移植版。无槽位。 */
    val failureGuidanceStorageFormat: String,
    /**
     * 报错页导向行（加密包 = 缺密码或密码不对）：密码在口上作者的发布页，玩家自己能修。
     * 无槽位。
     */
    val failureGuidancePasswordFormat: String,
    /**
     * 报错页导向行（非 zip 容器 = 格式不对，玩家自己能修）：先解压再选 `.ERB`，或重打成 zip。
     * 无槽位。
     */
    val failureGuidanceArchiveFormat: String,
    /** 报错页导向行（未预期 = 内部问题）：带报告反馈移植版。无槽位。 */
    val failureGuidanceUnexpectedFormat: String,
    /** 报错页「复制错误报告」按钮（KI-4：报告拼装见 [modImportErrorReportText]）。 */
    val copyErrorReportButton: String,
    /** 加密包的密码输入框标签（[ModImportFailureKind.PASSWORD] 才出）。 */
    val zipPasswordFieldLabel: String,
    /** 加密包「用这个密码重试」按钮（输入框旁那颗）。 */
    val zipPasswordRetryButton: String,
    /** 成功页「复制告警清单」按钮（隔离 / 降级 / 告警清单非空才出）。 */
    val copyWarningsButton: String,
    /** 错误报告首行标题（玩家转给口上作者 / 移植版的正文头）。 */
    val errorReportTitle: String,
    /** 错误报告类别行：{0} 归类标题（与报错页同一条 [failureTitle*]，不另造分类）。 */
    val errorReportKindFormat: String,
    /** 错误报告时间行：{0} 已格式化的本地时间（ISO 形，与设备语言无关）。 */
    val errorReportTimeFormat: String,
    /** 错误报告来源行（预览态有包名才出）：{0} 已连好的包显示名串。 */
    val errorReportSourcesFormat: String,
    /** 复制成功的 Toast（剪贴板写入路径的玩家确认词）。 */
    val copyDoneToast: String,

    // ---------------------------------------------------------------- 预览替换提示（KI-8：月更重复导入）
    /**
     * 预览替换行（KI-8 ①）：{0} 已装旧版本号、{1} 旧版导入时间（旧 manifest 的 mtime）。
     * 盘上有同包旧 manifest 才出这一行；月更包重导前玩家先看到「装了会替换什么」。
     */
    val previewReplaceFormat: String,
    /** 预览替换行（旧版导入时间读不到，mtime 为 0 等）：{0} 已装旧版本号。 */
    val previewReplaceNoTimeFormat: String,
) {

    /**
     * 句式占位符 `{0}`..`{3}`：单趟替换，参数本身带 `{n}`（例如异常原话）不会被二次展开。
     *
     * **花括号必须走字符类而不是反斜杠转义**：Android 的正则是 ICU 引擎，转义写法直接抛
     * `PatternSyntaxException`（OpenJDK 却容忍）—— 本表照抄 `SettingsStrings` / `UpdateCopy`
     * 的同一写法，真机实测过的坑不踩第二遍。
     */
    fun fill(template: String, vararg args: Any): String =
        SLOT.replace(template) { match ->
            val arg = match.groupValues[1].toIntOrNull()?.let { args.getOrNull(it) }
            arg?.toString() ?: match.value
        }

    companion object {
        private val SLOT = Regex("[{](\\d+)[}]")

        /** 与设置页同源取语言：不许在导入侧再造一套语言判定。 */
        fun of(lang: SettingsLanguage): ModImportCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        /** 简体中文：每个值都与收口前的硬编码逐字相同（中文零漂移的对拍右轴）。 */
        val ZH: ModImportCopy = ModImportCopy(
            lang = SettingsLanguage.ZH,
            cardTitle = "口上与 Mod 导入",
            cardOpenButton = "打开导入页面",
            closeButton = "关闭",
            closePromptKeepRunning = "在后台继续导入",
            closePromptCancelImport = "取消导入",
            closePromptCancelBlocked = "文件已经开始写入，当前无法取消。",
            importingStageText = "正在处理并保存补丁…",
            importingFilesFormat = "{0}（{1} 个文件）",
            stageReading = "正在读取口上源文件…",
            stageCompiling = "正在生成可运行的补丁…",
            stageWriting = "正在保存补丁文件…",
            stageFinishing = "正在检查文件并完成导入…",
            stateTagImporting = "进行中",
            stateTagSucceeded = "已完成",
            stateTagFailed = "未完成",
            cardSucceededFormat = "上次导入成功：{0}（重新启动游戏后生效）",
            cardFailedFormat = "上次导入失败：{0}",
            failureTitleCompile = "补丁处理失败（文件尚未保存）",
            failureTitleIdentity = "补丁与当前游戏版本不匹配",
            failureTitleStorage = "手机存储操作失败",
            failureTitlePassword = "压缩包需要密码才能解压",
            failureTitleArchive = "无法在本机打开此压缩包",
            failureTitleUnexpected = "发生意外错误",
            succeededDetailFormat = "导入成功：{0}（{1} 个函数 / {2} 条指令，入口：{3}）",
            assetPackSucceededDetailFormat = "素材包导入成功：{0}（{1} 项素材）",
            packagedSucceededDetailFormat = "完整补丁包导入成功：{0}（{1} 个函数 / {2} 条指令）",
            codePackSucceededDetailFormat = "代码包导入成功：{0}",
            warningLineFormat = "注意：{0}",
            savedSourcesFormat = "口上源文件已保存：{0}",
            nameListSeparator = "、",
            restartButton = "重启游戏生效",
            reportTitle = "补丁状态",
            reportNotRefreshed = "尚未刷新（打开本页时自动读取）",
            reportReadFailedFormat = "无法读取补丁状态：{0}",
            reportRolledBackLine = "补丁装载失败，已撤销本次全部补丁。游戏将以不加载补丁的方式运行。",
            reportNoneLoaded = "当前这一局没有装载任何补丁。",
            reportLoadedFormat = "已装载：{0}（{1} 个函数 / {2} 条指令）",
            reportLoadFailedFormat = "装载失败：{0}",
            reportLoadWarningFormat = "装载告警：{0}",
            reportNoStoredFiles = "mods 目录中还没有已生成的补丁文件。",
            reportStoredFilesFormat = "mods 里的补丁产物：{0}",
            noFilesPicked = "没有选择任何文件",
            zipUnpackFailedFormat = "无法解压口上压缩包（{0}）：文件可能已加密或损坏 —— {1}",
            zipNeedPasswordFormat = "口上压缩包「{0}」已加密，请输入解压密码后重新导入。",
            zipWrongPasswordFormat = "口上压缩包的密码不正确，或文件已损坏（{0}）：{1}",
            archiveUnsupportedFormat =
                "「{0}」是 {1} 格式的压缩包，当前版本无法直接打开。请先在其他工具中解压，再导入其中的口上源文件。",
            zipNoEntriesFormat = "口上压缩包中没有可导入的口上源文件：{0}（其他文件已跳过）",
            zipLooksLikeAssetPackFormat = "这个压缩包看起来是素材包，请前往素材导入页面处理：{0}",
            zipTooManyEntriesFormat = "口上压缩包中的文件数量超过上限（{0}，最多 {1} 项），已拒绝导入。",
            zipEntryTooLargeFormat = "口上压缩包中的文件解压后超过大小限制（{0}：{1} 超过 {2} MiB），已拒绝导入，以避免异常文件占满存储空间。",
            zipTotalTooLargeFormat = "口上压缩包解压后的总大小超过上限（{0}：超过 {1} MiB），已拒绝导入。",
            zipBombSuspectFormat = "口上压缩包的压缩比例异常（{0}），可能包含危险内容，已拒绝导入。",
            zipDuplicateEntryFormat = "口上压缩包中存在重名文件（{0}：{1} 出现多次），为避免文件互相覆盖，已拒绝导入。",
            dedupSkippedWarningFormat = "发现同名口上源文件，已保留先读取的文件：{0}（目标文件名 {1} 已被占用，本项跳过）",
            archiveSkippedWarningFormat = "「{0}」是 {1} 格式的压缩包，当前版本无法打开，已跳过；其他文件仍会正常导入。",
            saveSourceFailedFormat = "无法将口上源文件保存到 mods 目录：{0}",
            readBaseFailedFormat = "无法读取游戏文件：{0}",
            readArchivedFailedFormat = "无法读取已保存的口上源文件（{0}）：{1}",
            noEntryFunctionFormat = "补丁中没有可用的函数定义（{0} 个源文件都没有找到有效的函数声明）",
            compileFailedFallback = "补丁处理失败。",
            compileUnexpectedFormat = "处理补丁时发生意外错误：{0}：{1}",
            artifactEncodeFailedFormat = "无法生成补丁文件：{0}",
            identityFailedFallback = "补丁与当前游戏版本不匹配。",
            artifactSaveFailedFormat = "保存补丁文件失败：{0}",
            verifyWrittenFailedFormat = "{0}（保存后的文件检查未通过）",
            codeArtifactStageFailedFormat = "代码包检查失败，没有安装到游戏中：{0}",
            codeArtifactCommitFailedFormat = "无法保存代码包，没有安装到游戏中：{0}",
            modRuntimeOffHint = "Mod 总开关目前处于关闭状态。导入后，请先开启总开关并重新开始一局游戏，相关内容才会生效。",
            modCodeGateHintFormat =
                "第三方代码包「{0}」下次启动时不会运行：{1}。请前往设置页的「已安装的 Mod」查看并处理。",
            modCodeGateReasonGateOff = "第三方代码总开关尚未开启",
            modCodeGateReasonUntrusted = "此代码包尚未获得信任",
            modCodeGateReasonCorrupt = "代码包信息已损坏，请重新导入",
            modCodeGateReasonMultipleVersions = "本机保留了同一代码包的多个版本。重新导入后会自动只保留最新版本。",
            overrideSummaryFormat = "其中有 {0} 个函数与游戏原有函数同名，导入后将优先使用本包中的版本。",
            reinstallSummaryFormat = "重装 v{0}：设置与数据保留",
            reinstallNoVersionSummaryFormat = "重装：设置与数据保留",
            versionChangedSummaryFormat = "版本 v{0} → v{1}：设置与数据保留",
            packMetaPackageIdMismatchFormat =
                "包信息中声明的包名 {0} 与资源目录名 {1} 不一致。本次仍按包内内容安装，版本信息将显示为 {2}。",
            engineApiGateWarningFormat =
                "此包需要引擎 API v{0} 或更高版本，当前引擎为 v{1}。导入后仍无法运行，需要更新到支持 API v{0} 的应用版本。",
            engineTooOldWarningFormat =
                "此包需要引擎 v{0}，当前版本为 v{1}，无法装载。请更新应用后重新导入。",
            resourceSummaryFormat = "素材共 {0} 项",
            resourceEntryInvalidNameFormat = "素材名称不符合要求，已跳过：{0}",
            resourceEntryDuplicateFormat = "发现重名素材，已跳过：{0}",
            resourceFileTooLargeFormat =
                "单个素材超过大小上限（{0} MiB）：{1}（{2} 字节），本次素材内容未导入。",
            resourceTotalTooLargeFormat =
                "素材总大小超过上限（{0} MiB）：已累计 {1} 字节，本次素材内容未导入。",
            resourcePrefixRebasedFormat =
                "有 {0} 项素材的原目录名称与包名不一致，已自动调整到此包的目录中：{1}",
            resourcePrefixConflictFormat =
                "调整素材目录后出现重名文件。为避免互相覆盖，已拒绝导入全部素材：{0}（原目录名：{1}）",
            resourceStageFailedFormat = "无法暂存素材文件，本次没有导入素材：{0}",
            resourceCommitFailedFormat = "无法替换素材目录，本次导入的素材没有生效：{0}",
            mediaDirConflictFormat =
                "附加素材目录 {0} 已被包 {1} 使用，当前包 {2} 无法使用同一目录。为避免文件互相覆盖，已拒绝导入。",
            sourceNameConflictFormat =
                "源文件 {0} 已由包 {1} 保存。不同包不能使用同名源文件，以免互相覆盖；本次导入已拒绝。",
            mediaDirInvalidFormat = "包中声明的附加素材目录名称无效，本次没有导入媒体内容：{0}",
            mediaEntryInvalidNameFormat = "媒体文件名称不符合要求，已跳过：{0}",
            mediaEntryDuplicateFormat = "发现重名媒体文件，已跳过：{0}",
            mediaExtensionRejectedFormat = "媒体文件 {0} 的扩展名不受支持（{1}），本次媒体内容未导入。",
            mediaFileTooLargeFormat =
                "单个媒体文件超过大小上限（{0} MiB）：{1}（{2} 字节），本次媒体内容未导入。",
            mediaResourceTotalTooLargeFormat =
                "图片和文本素材总大小超过上限（{0} MiB）：已累计 {1} 字节，本次媒体内容未导入。",
            mediaSoundTotalTooLargeFormat =
                "音频素材总大小超过上限（{0} MiB）：已累计 {1} 字节，本次媒体内容未导入。",
            mediaCombinedTooLargeFormat =
                "图片、文本和音频素材的总大小超过上限（{0} MiB）：已累计 {1} 字节，本次媒体内容未导入。",
            mediaStageFailedFormat = "无法暂存媒体文件，本次没有导入媒体内容：{0}",
            mediaCommitFailedFormat = "无法保存媒体文件，本次导入的媒体内容没有生效：{0}",
            previewTitle = "导入预览",
            previewCodeSourcesFormat = "脚本内容：{0} 个源文件（脚本文件 {1} 个 / 头文件 {2} 个）",
            previewCodeCompiledFormat = "脚本内容：另包含 {0} 个可直接运行的编译模块",
            previewCodeDexPackFormat = "代码包：{0}（仅含 DEX 文件，需要先信任并开启代码加载）",
            previewAssetsFormat = "资源内容：{0} 项，共 {1} MiB",
            previewMediaFormat = "媒体内容：{0} 项 —— 图片和文本 {1} 项、{2} MiB；音频 {3} 项、{4} MiB",
            previewMediaNoneLine = "媒体内容：没有声明附加素材目录（包中未提供 resources 信息）",
            previewExtensionsFormat = "媒体扩展名：{0}",
            previewExtensionCountFormat = "{0} 共 {1} 条",
            previewConflictFormat = "注意：附加素材目录 {0} 已被包 {1} 使用，导入时会因目录冲突而被拒绝。",
            previewLimitFormat = "注意：{0} 超过 {1} MiB 的大小限制（当前为 {2} MiB）。此处仅作提示，最终以导入时的检查结果为准。",
            previewLimitCombinedFormat =
                "注意：媒体文件总大小超过 {0} MiB 的限制（当前为 {1} MiB）。此处仅作提示，最终以导入时的检查结果为准。",
            previewUnavailableFormat = "暂时无法生成预览：{0}（不影响导入，文件仍会在导入时接受完整检查）",
            previewPackageCountFormat = "共 {0} 个包",
            previewPackageCountSingleLine = "本批只有 1 个包",
            previewPackageRowFormat = "{0} · {1} · 版本 {2} · 源 {3} / 资源 {4}",
            previewPackageVersionUnknown = "版本未知",
            previewPackageIdUnknown = "包名未知",
            previewBatchDirConflictFormat =
                "注意：本次选择的 {0} 和 {1} 都声明使用素材目录 {2}，一起导入时会合并为一个包并共用该目录。",
            previewSelectedFileFormat = "已选：{0}（{1} MiB）",
            previewIgnoredCompiledFormat = "注意：压缩包中有 {0} 个已编译模块不会参与本次导入；混合包只会导入源文件。",
            previewSourceBudgetOverFormat =
                "注意：源文件总大小为 {0} MiB，超过 {1} MiB 的限制。导入会失败，请拆分后再试。",
            recompileSourceBudgetOverFormat =
                "已停止重新编译：源文件总大小为 {0} MiB，超过 {1} MiB 的限制。原有补丁文件已保留。",
            previewMissingRequiresFormat = "注意：缺少依赖包 {0}，安装这些依赖后才能导入。",
            previewRequiresInvalidFormat = "注意：无法读取依赖包声明（{0}），因此无法导入。",
            importMissingRequiresFormat = "缺少依赖包：{0}。导入已取消，没有保存任何文件。",
            importRequiresInvalidFormat = "无法读取依赖包声明：{0}。导入已取消，没有保存任何文件。",
            failureTitleDependency = "缺少所需的依赖包（文件尚未保存）",
            failureGuidanceDependencyFormat =
                "此包需要其他扩展包才能使用，但本机尚未安装。请先安装提示中的依赖包，再重新导入。",
            batchResultSummaryFormat = "{0} 个成功 / {1} 个失败",
            batchResultRowSucceededFormat = "{0} · 成功",
            batchResultRowFailedFormat = "{0} · 失败：{1}",
            batchCardSummaryFormat = "上次批量导入：{0} 个成功 / {1} 个失败",
            batchResultOverflowSucceededFormat = "还有 {0} 个成功结果未显示（点此展开）",
            batchResultOverflowFailedFormat = "还有 {0} 个失败结果未显示（点此展开）",
            batchResultCollapse = "收起",
            batchProgressFormat = "第 {0}/{1} 个包",
            batchRetryLabel = "重试这一项",
            sourceReadFailedFormat = "{0}：无法读取文件内容，文件可能已被移动或删除。",
            allReadsFailedFormat = "所选文件都无法读取：\n{0}",
            unexpectedFormat = "导入时发生意外错误：{0}：{1}",
            unknownStorageError = "未知存储错误",
            recompileSkippedRt2BusyFormat = "「{0}」暂时无法重新编译：另一项导入正在保存补丁，本次操作没有开始，原有版本保持不变。",
            runImportRejectedRt2BusyFormat = "「{0}」暂时无法导入：另一项导入正在保存补丁，本次操作没有开始，原有版本保持不变。",
            failureHistoryTitle = "上次导入失败",
            failureHistoryLineFormat = "{0} · {1} · 时间 {2}",
            failureHistoryEmpty = "暂无失败记录",
            failureHistoryDetailTitle = "失败详情",
            failureGuidanceAuthorFormat = "问题来自口上包本身，而不是移植版。请将下方报告发送给该口上包的作者。",
            failureGuidanceStorageFormat = "这是手机存储问题。请检查剩余空间和应用存储权限后重试；如果仍然失败，请将报告反馈给移植版开发者。",
            failureGuidancePasswordFormat = "这个压缩包设置了解压密码。请查看口上作者发布页面中的密码说明，输入密码后点击「用这个密码重试」。",
            failureGuidanceArchiveFormat = "请先使用其他解压工具解开压缩包，再选择其中的口上源文件导入；也可以重新打包后再试。",
            failureGuidanceUnexpectedFormat = "发生了未预期的内部错误。请复制下方的报告并反馈给移植版开发者。",
            copyErrorReportButton = "复制错误报告",
            zipPasswordFieldLabel = "解压密码",
            zipPasswordRetryButton = "用这个密码重试",
            copyWarningsButton = "复制告警清单",
            errorReportTitle = "口上导入错误报告",
            errorReportKindFormat = "类别：{0}",
            errorReportTimeFormat = "时间：{0}",
            errorReportSourcesFormat = "来源：{0}",
            copyDoneToast = "已复制",
            previewReplaceFormat = "将替换本机已安装的 v{0}（安装时间：{1}）；原有设置和数据会保留。",
            previewReplaceNoTimeFormat = "将替换本机已安装的 v{0}；原有设置和数据会保留。",
        )

        /** English：结构与 [ZH] 逐条同形（同样几行、同样几个读数），措辞另写，不抄中文。 */
        val EN: ModImportCopy = ModImportCopy(
            lang = SettingsLanguage.EN,
            cardTitle = "Kojo and Mod import",
            cardOpenButton = "Open the import page",
            closeButton = "Close",
            closePromptKeepRunning = "Keep running",
            closePromptCancelImport = "Cancel import",
            closePromptCancelBlocked = "Writing has started; this import can no longer be cancelled",
            importingStageText = "Processing and saving the patch...",
            importingFilesFormat = "{0} ({1} files)",
            stageReading = "Reading and unpacking the kojo sources...",
            stageCompiling = "Generating the runnable patch...",
            stageWriting = "Saving the patch files...",
            stageFinishing = "Checking the files and finishing the import...",
            stateTagImporting = "Running",
            stateTagSucceeded = "Done",
            stateTagFailed = "Failed",
            cardSucceededFormat = "Last import succeeded: {0} (takes effect after the game restarts)",
            cardFailedFormat = "Last import failed: {0}",
            failureTitleCompile = "Patch processing failed (no files saved yet)",
            failureTitleIdentity = "The patch does not match this game version",
            failureTitleStorage = "A storage operation on this phone failed",
            failureTitlePassword = "The archive needs an extract password",
            failureTitleArchive = "This archive format cannot be opened here",
            failureTitleUnexpected = "An unexpected error occurred",
            succeededDetailFormat = "Import succeeded: {0} ({1} functions / {2} instructions, entry {3})",
            assetPackSucceededDetailFormat = "Asset-only pack imported: {0} ({1} resource files)",
            packagedSucceededDetailFormat = "Prebuilt pack imported: {0} ({1} functions / {2} instructions)",
            codePackSucceededDetailFormat = "Code pack imported: {0}",
            warningLineFormat = "Warning: {0}",
            savedSourcesFormat = "Source files saved: {0}",
            nameListSeparator = ", ",
            restartButton = "Restart the game to apply",
            reportTitle = "Patch status",
            reportNotRefreshed = "Not refreshed yet (read automatically when this page opens)",
            reportReadFailedFormat = "Reading patch status failed: {0}",
            reportRolledBackLine =
                "Patch loading failed; all patches from this import were rolled back. " +
                    "The game will run without patches.",
            reportNoneLoaded = "No patches were loaded in this session",
            reportLoadedFormat = "Loaded: {0} ({1} functions / {2} instructions)",
            reportLoadFailedFormat = "Failed to load: {0}",
            reportLoadWarningFormat = "Load warning: {0}",
            reportNoStoredFiles = "No generated patch files in the mods directory yet",
            reportStoredFilesFormat = "Patch artifacts in mods: {0}",
            noFilesPicked = "No files were selected",
            zipUnpackFailedFormat = "Failed to unpack the kojo zip ({0}): it may be encrypted or corrupted - {1}",
            zipNeedPasswordFormat =
                "The kojo zip is encrypted ({0}); a password is required. Enter it and the import will retry",
            zipWrongPasswordFormat = "The kojo zip password is wrong, or the file is corrupted ({0}): {1}",
            archiveUnsupportedFormat =
                "\"{0}\" is a {1} archive, which this version cannot open directly. Unpack it with " +
                    "another tool first, then import the kojo source files inside.",
            zipNoEntriesFormat =
                "The kojo zip contains no importable kojo source files: {0} (other files were skipped)",
            zipLooksLikeAssetPackFormat =
                "This looks like an asset pack - pick it on the asset import card instead: {0}",
            zipTooManyEntriesFormat =
                "The kojo zip has too many entries ({0}: at most {1} entries); " +
                    "the import was rejected",
            zipEntryTooLargeFormat =
                "An entry in the kojo zip is over the size limit after unpacking ({0}: {1} is over " +
                    "{2} MiB); the import was rejected so abnormal files cannot fill up the device storage",
            zipTotalTooLargeFormat =
                "The kojo zip is over the total size limit after unpacking ({0}: over {1} MiB); " +
                    "the import was rejected",
            zipBombSuspectFormat =
                "The kojo zip has an abnormal compression ratio ({0}); it may contain unsafe content, " +
                    "so the import was rejected",
            zipDuplicateEntryFormat =
                "The kojo zip has duplicate entries ({0}: {1} appears more than once) - " +
                    "import rejected so the files cannot overwrite each other",
            dedupSkippedWarningFormat =
                "Kept the first of the same-named sources: {0} (disk name {1} was already taken by an earlier " +
                    "entry, so this one was skipped)",
            archiveSkippedWarningFormat =
                "\"{0}\" is a {1} archive that this version cannot open, so it was skipped " +
                    "(the other files will still be imported as usual).",
            saveSourceFailedFormat = "Saving the source files into mods failed: {0}",
            readBaseFailedFormat = "Reading the game build failed: {0}",
            readArchivedFailedFormat = "Reading an archived kojo source failed ({0}): {1}",
            noEntryFunctionFormat =
                "The patch contains no @ function definitions (none of the {0} source files has a usable " +
                    "function header)",
            compileFailedFallback = "Patch processing failed",
            compileUnexpectedFormat = "Unexpected error while processing the patch: {0}: {1}",
            artifactEncodeFailedFormat = "Could not generate the patch file: {0}",
            identityFailedFallback = "The patch does not match the current game version.",
            artifactSaveFailedFormat = "Writing the patch artifact failed: {0}",
            verifyWrittenFailedFormat = "{0} (the saved file failed its check)",
            codeArtifactStageFailedFormat =
                "The packaged code artifact could not be validated; nothing was installed: {0}",
            codeArtifactCommitFailedFormat =
                "Could not save the code pack; nothing was installed: {0}",
            modRuntimeOffHint =
                "The Mod master switch is currently off. After importing, turn the master switch on " +
                    "and start a new game before the content takes effect.",
            modCodeGateHintFormat =
                "Third-party code pack {0} will not take effect on the next load: {1}. " +
                    "Fix it in Settings, under installed mods.",
            modCodeGateReasonGateOff = "the third-party code master switch is not enabled",
            modCodeGateReasonUntrusted = "this code pack has not been trusted yet",
            modCodeGateReasonCorrupt = "the code pack information is damaged, so import this pack again",
            modCodeGateReasonMultipleVersions =
                "several versions of the same code pack are still on this device, so import it again " +
                    "and only the newest version will stay",
            overrideSummaryFormat =
                "{0} of these functions share a name with an existing game function; the imported " +
                    "pack now defines them.",
            reinstallSummaryFormat = "Reinstalled v{0} — settings and data preserved",
            reinstallNoVersionSummaryFormat = "Reinstalled — settings and data preserved",
            versionChangedSummaryFormat = "Version v{0} → v{1} — settings and data preserved",
            packMetaPackageIdMismatchFormat =
                "The package name {0} declared in the pack metadata does not match the package's " +
                    "resource directory {1}; this import uses the content-based identity and the " +
                    "version falls back to {2}.",
            engineApiGateWarningFormat =
                "This pack requires engine API v{0} or newer, but the current engine is API v{1}: " +
                    "after installation, loading will reject this pack because the engine is too old " +
                    "(it will not take effect). Please update the app to a version that supports API v{0}.",
            engineTooOldWarningFormat =
                "This pack requires engine v{0}, but this device has v{1}: it will not be loaded " +
                    "here. Update the app and import the pack again.",
            resourceSummaryFormat = "{0} resource files",
            resourceEntryInvalidNameFormat = "Skipped a resource entry with an invalid name: {0}",
            resourceEntryDuplicateFormat = "Skipped a duplicate resource entry: {0}",
            resourceFileTooLargeFormat =
                "A single asset file is over the size limit ({0} MiB): {1} ({2} bytes), so no assets " +
                    "were imported this time",
            resourceTotalTooLargeFormat =
                "The total asset size exceeds the limit ({0} MiB): accumulated {1} bytes, so no " +
                    "assets were imported this time",
            resourcePrefixRebasedFormat =
                "The import pack has {0} resource entries whose source directory is not this package; " +
                    "reattached them to this package's resource directory: {1}",
            resourcePrefixConflictFormat =
                "Files collide after the resource directories are adjusted, so all resource entries " +
                    "were rejected to avoid overwriting each other: {0} (source directory names: {1})",
            resourceStageFailedFormat =
                "Could not write the resource staging area, so no resources were imported: {0}",
            resourceCommitFailedFormat =
                "Replacing the resource directory failed, so this import's resources are not in effect: {0}",
            mediaDirConflictFormat =
                "The media resource directory {0} is already declared by pack {1}, so pack {2} cannot " +
                    "reuse it; the import was rejected to avoid overwriting each other",
            sourceNameConflictFormat =
                "The source file {0} is already kept by pack {1}; two packs cannot provide same-named " +
                    "sources (they would overwrite each other), so the import was rejected",
            mediaDirInvalidFormat =
                "The pack metadata declares an invalid extra media directory, so no media content was " +
                    "imported this time: {0}",
            mediaEntryInvalidNameFormat = "Skipped a media resource entry with an invalid name: {0}",
            mediaEntryDuplicateFormat = "Skipped a duplicate media resource entry: {0}",
            mediaExtensionRejectedFormat =
                "The media file {0} has an unsupported extension ({1}), so no media content was " +
                    "imported this time",
            mediaFileTooLargeFormat =
                "A single media file is over the size limit ({0} MiB): {1} ({2} bytes), so no " +
                    "media content was imported this time",
            mediaResourceTotalTooLargeFormat =
                "The total size of image and text media exceeds the limit ({0} MiB): " +
                    "accumulated {1} bytes, so no media content was imported this time",
            mediaSoundTotalTooLargeFormat =
                "The total size of audio media exceeds the limit ({0} MiB): " +
                    "accumulated {1} bytes, so no media content was imported this time",
            mediaCombinedTooLargeFormat =
                "The combined size of image, text and audio media exceeds the limit ({0} MiB): " +
                    "accumulated {1} bytes, so no media content was imported this time",
            mediaStageFailedFormat =
                "Could not write the media staging area, so no media content was imported: {0}",
            mediaCommitFailedFormat =
                "Writing the media files failed, so the media content from this import is not in effect: {0}",
            previewTitle = "Import preview",
            previewCodeSourcesFormat = "Scripts: {0} source files ({1} script files / {2} header files)",
            previewCodeCompiledFormat = "Code: plus {0} compiled modules that run as-is",
            previewCodeDexPackFormat = "Code pack: {0} (pure DEX, requires trust & loader enabled)",
            previewAssetsFormat = "Assets: {0} entries, {1} MiB in total",
            previewMediaFormat =
                "Media: {0} - {1} image/text entries ({2} MiB), {3} audio entries ({4} MiB)",
            previewMediaNoneLine = "Media: no side directory declared (the pack has no resources field)",
            previewExtensionsFormat = "Media extensions: {0}",
            previewExtensionCountFormat = "{0} x{1}",
            previewConflictFormat =
                "Warning: side directory {0} is already declared by pack {1}; the import will be " +
                    "rejected as a directory conflict",
            previewLimitFormat =
                "Warning: {0} is over the size limit of {1} MiB (currently {2} MiB) - shown for " +
                    "information only; the real check runs on import",
            previewLimitCombinedFormat =
                "Warning: the total size of the media files is over the limit of {0} MiB (current " +
                    "{1} MiB) - shown for information only; the real check runs on import",
            previewUnavailableFormat =
                "The preview could not be generated right now: {0} (the import is unaffected; the " +
                    "files still get a full check on import)",
            previewPackageCountFormat = "{0} packages selected",
            previewPackageCountSingleLine = "Single package in this batch",
            previewPackageRowFormat = "{0} · {1} · version {2} · sources {3} / assets {4}",
            previewPackageVersionUnknown = "version unknown",
            previewPackageIdUnknown = "package name unknown",
            previewBatchDirConflictFormat =
                "Warning: {0} and {1} both declare resource dir {2} in this batch; they are merged " +
                    "into one package and share that dir",
            previewSelectedFileFormat = "Selected: {0} ({1} MiB)",
            previewIgnoredCompiledFormat =
                "Warning: {0} precompiled module(s) in the pack will not be imported " +
                    "(mixed packs import sources only)",
            previewSourceBudgetOverFormat =
                "Warning: source files total {0} MiB, over the {1} MiB limit — " +
                    "the import will fail; split the pack and try again",
            recompileSourceBudgetOverFormat =
                "Recompile aborted: source files total {0} MiB, over the {1} MiB limit; the existing " +
                    "patch files were kept",
            previewMissingRequiresFormat =
                "Warning: the dependency packs {0} are missing; this can be imported only once they " +
                    "are installed",
            previewRequiresInvalidFormat =
                "Warning: the dependency declaration cannot be read ({0}), so the import is not possible",
            importMissingRequiresFormat =
                "Missing dependencies: {0}; the import was cancelled and no files were saved",
            importRequiresInvalidFormat =
                "The dependency declaration could not be read: {0}; the import was cancelled and no " +
                    "files were saved",
            failureTitleDependency = "Required dependencies are missing (no files were saved yet)",
            failureGuidanceDependencyFormat =
                "This pack declares dependencies that are not installed. Install them first, " +
                    "then import the pack again.",
            batchResultSummaryFormat = "{0} succeeded / {1} failed",
            batchResultRowSucceededFormat = "{0} · succeeded",
            batchResultRowFailedFormat = "{0} · failed: {1}",
            batchCardSummaryFormat = "Last batch import: {0} succeeded / {1} failed",
            batchResultOverflowSucceededFormat = "{0} more succeeded results are hidden (tap to expand)",
            batchResultOverflowFailedFormat = "{0} more failed results are hidden (tap to expand)",
            batchResultCollapse = "Collapse",
            batchProgressFormat = "Package {0} of {1}",
            batchRetryLabel = "Retry this item",
            sourceReadFailedFormat = "{0}: could not read the file contents (it may have been moved or deleted)",
            allReadsFailedFormat = "None of the selected files could be read:\n{0}",
            unexpectedFormat = "Unexpected error during import: {0}: {1}",
            unknownStorageError = "Unknown storage error",
            recompileSkippedRt2BusyFormat =
                "\"{0}\" was not recompiled: another import is writing patches, so this one did not " +
                    "start (the old version is unchanged).",
            runImportRejectedRt2BusyFormat =
                "\"{0}\" was not imported: another import is writing patches, so this one did not " +
                    "start (the old version is unchanged).",
            failureHistoryTitle = "Last import failure",
            failureHistoryLineFormat = "{0} / {1} / {2}",
            failureHistoryEmpty = "No failure records",
            failureHistoryDetailTitle = "Failure details",
            failureGuidanceAuthorFormat =
                "This error comes from the kojo pack itself (not a porting bug): " +
                "send the report below to the pack's author.",
            failureGuidanceStorageFormat =
                "This is a local storage problem: check free space or storage permission and retry; " +
                "if it still fails, report it to the port.",
            failureGuidanceUnexpectedFormat =
                "An unexpected internal error occurred: copy the report below and send it " +
                "to the port developers.",
            failureGuidancePasswordFormat =
                "This archive has an extract password; the kojo author publishes it on the release " +
                    "page. Enter it below and tap \"Retry with this password\".",
            failureGuidanceArchiveFormat =
                "Unpack it with another archive tool first, then import the kojo source files inside; " +
                    "you can also repack the files and try again.",
            copyErrorReportButton = "Copy error report",
            zipPasswordFieldLabel = "Extract password",
            zipPasswordRetryButton = "Retry with this password",
            copyWarningsButton = "Copy warnings",
            errorReportTitle = "Kojo import error report",
            errorReportKindFormat = "Kind: {0}",
            errorReportTimeFormat = "Time: {0}",
            errorReportSourcesFormat = "Source: {0}",
            copyDoneToast = "Copied",
            previewReplaceFormat = "Will replace installed v{0} (imported at {1}); settings and data are kept",
            previewReplaceNoTimeFormat = "Will replace installed v{0}; settings and data are kept",
        )

        /** 日本語：结构与 [ZH] 逐条同形。 */
        val JA: ModImportCopy = ModImportCopy(
            lang = SettingsLanguage.JA,
            cardTitle = "口上と Mod の導入",
            cardOpenButton = "導入ページを開く",
            closeButton = "閉じる",
            closePromptKeepRunning = "バックグラウンドで続行",
            closePromptCancelImport = "導入を中止",
            closePromptCancelBlocked = "書き込み段階に入ったため、今回は中止できません",
            importingStageText = "パッチを処理して保存しています…",
            importingFilesFormat = "{0}（{1} ファイル）",
            stageReading = "口上ソースを読み込んで展開しています…",
            stageCompiling = "動作するパッチを生成しています…",
            stageWriting = "パッチファイルを保存しています…",
            stageFinishing = "ファイルを確認して導入を完了しています…",
            stateTagImporting = "実行中",
            stateTagSucceeded = "完了",
            stateTagFailed = "失敗",
            cardSucceededFormat = "前回の導入は成功：{0}（ゲーム再起動後に有効）",
            cardFailedFormat = "前回の導入は失敗：{0}",
            failureTitleCompile = "パッチの処理に失敗しました（ファイル未保存）",
            failureTitleIdentity = "パッチが現在のゲーム版と一致しません",
            failureTitleStorage = "端末のストレージ操作に失敗しました",
            failureTitlePassword = "書庫に展開パスワードが必要です",
            failureTitleArchive = "この圧縮形式は本端末では開けません",
            failureTitleUnexpected = "予期しないエラーが発生しました",
            succeededDetailFormat = "導入成功：{0}（{1} 個の関数 / {2} 命令、エントリ {3}）",
            assetPackSucceededDetailFormat = "リソースのみパックを導入しました：{0}（リソース {1} 件）",
            packagedSucceededDetailFormat = "ビルド済みパックを導入しました：{0}（{1} 個の関数 / {2} 命令）",
            codePackSucceededDetailFormat = "コードパックを導入しました：{0}",
            warningLineFormat = "警告：{0}",
            savedSourcesFormat = "ソースファイルを保存しました：{0}",
            nameListSeparator = "、",
            restartButton = "ゲームを再起動して有効化",
            reportTitle = "パッチの状態",
            reportNotRefreshed = "まだ取得していません（このページを開くと自動的に読み込みます）",
            reportReadFailedFormat = "パッチ状態の読み取りに失敗：{0}",
            reportRolledBackLine =
                "パッチの読み込みに失敗したため、今回のパッチはすべて取り消されました。" +
                    "ゲームはパッチなしで動作します。",
            reportNoneLoaded = "このセッションで読み込んだパッチはありません",
            reportLoadedFormat = "読み込み済み：{0}（{1} 個の関数 / {2} 命令）",
            reportLoadFailedFormat = "読み込み失敗：{0}",
            reportLoadWarningFormat = "読み込み警告：{0}",
            reportNoStoredFiles = "mods ディレクトリに生成済みのパッチファイルはまだありません",
            reportStoredFilesFormat = "mods のパッチ成果物：{0}",
            noFilesPicked = "ファイルが選択されていません",
            zipUnpackFailedFormat = "口上 zip の展開に失敗しました（{0}）：暗号化または破損の可能性があります —— {1}",
            zipNeedPasswordFormat = "口上 zip は暗号化されています（{0}）。展開パスワードが必要です。入力すると再取り込みします",
            zipWrongPasswordFormat = "口上 zip のパスワードが正しくないか、ファイルが壊れています（{0}）：{1}",
            archiveUnsupportedFormat =
                "「{0}」は {1} 形式の圧縮ファイルで、現在の版では直接開けません。他のツールで先に展開し、" +
                    "中の口上ソースファイルを導入してください。",
            zipNoEntriesFormat = "口上 zip に導入できる口上ソースファイルがありません：{0}（その他のファイルはスキップしました）",
            zipLooksLikeAssetPackFormat =
                "これは素材パックのようです。素材の導入カードで選んでください：{0}",
            zipTooManyEntriesFormat =
                "口上 zip のエントリ数が上限を超えています（{0}：最大 {1} 個）。導入を拒否しました",
            zipEntryTooLargeFormat =
                "口上 zip 内のエントリが展開後に上限を超えています（{0}：{1} が {2} MiB 超）。" +
                    "異常なファイルが保存領域を圧迫しないよう、導入を拒否しました",
            zipTotalTooLargeFormat =
                "口上 zip 全体の展開後サイズが上限を超えています（{0}：{1} MiB 超）。導入を拒否しました",
            zipBombSuspectFormat =
                "口上 zip の圧縮比率が異常です（{0}）。危険な内容を含む可能性があるため、導入を拒否しました",
            zipDuplicateEntryFormat =
                "口上 zip に同名のエントリがあります（{0}：{1} が複数回出現）。ファイル同士が上書きする" +
                    "のを避けるため、導入を拒否しました",
            dedupSkippedWarningFormat =
                "同名ソースは先のものを採用：{0}（保存名 {1} は前のエントリが使用済みのため、これをスキップしました）",
            archiveSkippedWarningFormat =
                "「{0}」は {1} 形式の圧縮ファイルで現在の版は開けないため、スキップしました" +
                    "（残りのファイルは通常どおり導入されます）。",
            saveSourceFailedFormat = "ソースファイルの mods への保存に失敗：{0}",
            readBaseFailedFormat = "ゲーム成果物の読み取りに失敗：{0}",
            readArchivedFailedFormat = "保存済みの口上ソースの読み取りに失敗（{0}）：{1}",
            noEntryFunctionFormat =
                "パッチに @関数定義が1つもありません（{0} 個のソースファイルのどれにも使える関数ヘッダがありません）",
            compileFailedFallback = "パッチの処理に失敗しました",
            compileUnexpectedFormat = "パッチの処理中に予期しないエラーが発生：{0}：{1}",
            artifactEncodeFailedFormat = "パッチファイルを生成できませんでした：{0}",
            identityFailedFallback = "パッチが現在のゲーム版と一致しません。",
            artifactSaveFailedFormat = "パッチ成果物の書き込みに失敗：{0}",
            verifyWrittenFailedFormat = "{0}（保存後のファイルの確認に失敗しました）",
            codeArtifactStageFailedFormat =
                "コード成果物の検証に失敗しました。ゲームにはインストールされていません：{0}",
            codeArtifactCommitFailedFormat =
                "コードパックを保存できませんでした。ゲームにはインストールされていません：{0}",
            modRuntimeOffHint =
                "Mod の総スイッチが現在オフです。導入後、総スイッチをオンにして新しいセッションを" +
                    "開始すると、内容が反映されます。",
            modCodeGateHintFormat =
                "サードパーティ製コードパック {0} は次回の読み込みで有効になりません：{1}。" +
                    "設定の「インストール済み Mod」で対処してください。",
            modCodeGateReasonGateOff = "サードパーティ製コードの総スイッチがオンになっていません",
            modCodeGateReasonUntrusted = "このコードパックはまだ信頼されていません",
            modCodeGateReasonCorrupt = "コードパックの情報が壊れているため、このパックの再導入が必要です",
            modCodeGateReasonMultipleVersions =
                "同じコードパックの複数のバージョンが端末に残っています。再導入すると最新の 1 つだけが" +
                    "残ります",
            overrideSummaryFormat = "うち{0}個の関数はゲーム既存の関数と同じ名前で、導入したパックの方が優先されます。",
            reinstallSummaryFormat = "再インストール v{0}：設定とデータは保持されます",
            reinstallNoVersionSummaryFormat = "再インストール：設定とデータは保持されます",
            versionChangedSummaryFormat = "バージョン v{0} → v{1}：設定とデータは保持されます",
            packMetaPackageIdMismatchFormat =
                "パッケージのメタデータが宣言するパッケージ名 {0} は、同梱のリソースディレクトリ {1} と" +
                    "一致しません。今回は内容ベースでインストールし、バージョン表記は {2} にフォールバックします。",
            engineApiGateWarningFormat =
                "このパックはエンジン API v{0} 以上を要求しますが、現在のエンジンは API v{1} です：" +
                    "インストール後、読み込み時にエンジンが古いため拒否され、このパックは有効になりません。" +
                    "API v{0} に対応したアプリのバージョンへ更新してください。",
            engineTooOldWarningFormat =
                "このパックはエンジン v{0} を要求しますが、本機は v{1} です：本機では読み込まれません。" +
                    "アプリを更新してから、もう一度インポートしてください。",
            resourceSummaryFormat = "リソース {0} 件",
            resourceEntryInvalidNameFormat = "リソース項目名が不正のためスキップしました：{0}",
            resourceEntryDuplicateFormat = "リソース項目が重複しているためスキップしました：{0}",
            resourceFileTooLargeFormat =
                "単一の素材が上限（{0} MiB）を超えています：{1}（{2} バイト）。今回の素材は導入しません",
            resourceTotalTooLargeFormat =
                "素材の総量が上限（{0} MiB）を超えています：累計 {1} バイト。今回の素材は導入しません",
            resourcePrefixRebasedFormat =
                "導入パックのリソース {0} 件は元のディレクトリ名がこのパッケージと異なるため、" +
                    "このパッケージのリソースディレクトリに付け替えました：{1}",
            resourcePrefixConflictFormat =
                "素材ディレクトリを調整した結果、同名のファイルが生じました。互いに上書きすることを避けるため、" +
                    "素材全体の導入を拒否しました：{0}（元のディレクトリ名：{1}）",
            resourceStageFailedFormat = "リソースの一時保存に失敗したため、今回リソースは導入しません：{0}",
            resourceCommitFailedFormat = "リソースディレクトリの置き換えに失敗したため、今回のリソースは反映されていません：{0}",
            mediaDirConflictFormat =
                "メディアリソースディレクトリ {0} は既にパッケージ {1} が宣言しているため、今回の " +
                    "パッケージ {2} では同じディレクトリを使用できません。上書きを避けて導入を拒否しました",
            sourceNameConflictFormat =
                "ソースファイル {0} は既にパッケージ {1} が保存しているため、同名ソースを提供することはできません" +
                    "（上書きしてしまうため、導入を拒否しました）",
            mediaDirInvalidFormat =
                "パッケージのメタデータが宣言する追加メディアディレクトリ名が不正のため、今回のメディア内容は導入しません：{0}",
            mediaEntryInvalidNameFormat = "メディアリソース項目名が不正のためスキップしました：{0}",
            mediaEntryDuplicateFormat = "メディアリソース項目が重複しているためスキップしました：{0}",
            mediaExtensionRejectedFormat =
                "メディアファイル {0} の拡張子は許可範囲（{1}）外のため、今回のメディア内容は導入しません",
            mediaFileTooLargeFormat =
                "単一のメディアファイルが上限（{0} MiB）を超えています：{1}（{2} バイト）。" +
                    "今回のメディア内容は導入しません",
            mediaResourceTotalTooLargeFormat =
                "画像・テキスト素材の総量が上限（{0} MiB）を超えています：累計 {1} バイト。今回のメディア内容は導入しません",
            mediaSoundTotalTooLargeFormat =
                "音声素材の総量が上限（{0} MiB）を超えています：累計 {1} バイト。今回のメディア内容は導入しません",
            mediaCombinedTooLargeFormat =
                "画像・テキスト・音声素材の合計が上限（{0} MiB）を超えています：累計 {1} バイト。" +
                    "今回のメディア内容は導入しません",
            mediaStageFailedFormat = "メディアファイルの一時保存に失敗したため、今回のメディア内容は導入しません：{0}",
            mediaCommitFailedFormat = "メディアファイルの書き込みに失敗したため、今回のメディア内容は反映されていません：{0}",
            previewTitle = "導入プレビュー",
            previewCodeSourcesFormat = "スクリプト内容：ソース {0} 件（スクリプトファイル {1} 件 / ヘッダーファイル {2} 件）",
            previewCodeCompiledFormat = "コード面：そのまま実行できるコンパイル済みモジュールを {0} 件含みます",
            previewCodeDexPackFormat = "コードパック：{0}（純 DEX、信頼と読み込み有効化後に反映）",
            previewAssetsFormat = "リソース面：{0} 件、合計 {1} MiB",
            previewMediaFormat = "メディア面：{0} —— 画像/テキスト {1} 件 {2} MiB、音声 {3} 件 {4} MiB",
            previewMediaNoneLine = "メディア面：紐付けディレクトリの宣言なし（resources フィールドがありません）",
            previewExtensionsFormat = "メディアの拡張子：{0}",
            previewExtensionCountFormat = "{0} は {1} 件",
            previewConflictFormat =
                "警告：紐付けディレクトリ {0} は既にパッケージ {1} が宣言しているため、" +
                    "今回の導入はディレクトリ競合で拒否されます",
            previewLimitFormat =
                "警告：{0} がサイズ上限 {1} MiB を超えています（現在 {2} MiB）—— 表示のみで、" +
                    "導入時の実際の検証はそのまま行われます",
            previewLimitCombinedFormat =
                "警告：メディアファイルの合計サイズが上限 {0} MiB を超えています（現在 {1} MiB）—— " +
                    "表示のみで、導入時の実際の検証はそのまま行われます",
            previewUnavailableFormat =
                "しばらくプレビューを生成できません：{0}（導入には影響しません。ファイルは導入時に" +
                    "完全に確認されます）",
            previewPackageCountFormat = "パッケージ {0} 件を選択",
            previewPackageCountSingleLine = "このバッチのパッケージは 1 件",
            previewPackageRowFormat = "{0} · {1} · バージョン {2} · ソース {3} / リソース {4}",
            previewPackageVersionUnknown = "バージョン不明",
            previewPackageIdUnknown = "パッケージ名不明",
            previewBatchDirConflictFormat =
                "警告：このバッチの {0} と {1} が同じリソースディレクトリ {2} を宣言しています。" +
                    "1 つのパッケージにまとめられ、このディレクトリを共用します",
            previewSelectedFileFormat = "選択：{0}（{1} MiB）",
            previewIgnoredCompiledFormat =
                "警告：コンパイル済みモジュール {0} 件はインポートされません（混在パックはソースのみ）",
            previewSourceBudgetOverFormat =
                "警告：ソースファイル合計 {0} MiB がソース上限 {1} MiB を超えています。" +
                    "インポート時に拒否されます。分割して再試行してください",
            recompileSourceBudgetOverFormat =
                "再コンパイルを中止しました：ソースファイル合計 {0} MiB が上限 {1} MiB を超えています。" +
                    "既存のパッチファイルはそのまま残っています",
            previewMissingRequiresFormat =
                "警告：依存パッケージ {0} がありません。これらの依存をインストールしてから導入してください",
            previewRequiresInvalidFormat =
                "警告：依存パッケージの宣言を読み取れません（{0}）。そのため導入できません",
            importMissingRequiresFormat =
                "依存パッケージがありません：{0}。導入を中止し、ファイルは一切保存されていません",
            importRequiresInvalidFormat =
                "依存パッケージの宣言を読み取れません：{0}。導入を中止し、ファイルは一切保存されていません",
            failureTitleDependency = "必要な依存パッケージがありません（ファイル未保存）",
            failureGuidanceDependencyFormat =
                "このパックは前提パッケージを宣言していますが、本機には入っていません。" +
                    "先にそれらをインストールしてから再インポートしてください。",
            batchResultSummaryFormat = "{0} 件成功 / {1} 件失敗",
            batchResultRowSucceededFormat = "{0} · 成功しました",
            batchResultRowFailedFormat = "{0} · 失敗：{1}",
            batchCardSummaryFormat = "前回の一括導入：{0} 件成功 / {1} 件失敗",
            batchResultOverflowSucceededFormat = "成功 {0} 件を省略しています（タップで展開）",
            batchResultOverflowFailedFormat = "失敗 {0} 件を省略しています（タップで展開）",
            batchResultCollapse = "折りたたむ",
            batchProgressFormat = "パッケージ {0}/{1}",
            batchRetryLabel = "この項目を再試行",
            sourceReadFailedFormat = "{0}：ファイルの内容を読み込めませんでした（移動または削除された可能性があります）",
            allReadsFailedFormat = "選択されたファイルを1つも読み込めませんでした：\n{0}",
            unexpectedFormat = "導入中に予期しないエラーが発生しました：{0}：{1}",
            unknownStorageError = "不明な保存エラー",
            recompileSkippedRt2BusyFormat = "「{0}」は今回再コンパイルされませんでした：別の導入がパッチを書き込み中のため、今回は開始しませんでした（旧版はそのままです）。",
            runImportRejectedRt2BusyFormat = "「{0}」は今回インポートされませんでした：別の導入がパッチを書き込み中のため、今回は開始しませんでした（旧版はそのままです）。",
            failureHistoryTitle = "前回のインポート失敗",
            failureHistoryLineFormat = "{0} ・ {1} ・ {2}",
            failureHistoryEmpty = "失敗記録はありません",
            failureHistoryDetailTitle = "失敗の詳細",
            failureGuidanceAuthorFormat = "このエラーは口上パック自身の問題です（移植版の不具合ではありません）。下のレポートを口上の作者へお送りください。",
            failureGuidanceStorageFormat = "端末の保存領域の問題です。空き容量や保存権限を確認して再試行し、それでも失敗する場合は移植版へ報告してください。",
            failureGuidanceUnexpectedFormat = "予期しない内部エラーが発生しました。下のレポートをコピーして移植版へ報告してください。",
            failureGuidancePasswordFormat =
                "この書庫には展開パスワードが設定されています。口上の作者の公開ページにあるパスワードの" +
                    "説明を確認し、下に入力して「このパスワードで再試行」を押してください。",
            failureGuidanceArchiveFormat =
                "他の解凍ツールで先に書庫を展開し、中の口上ソースファイルを選んで導入してください。" +
                    "詰め直してから再試行しても構いません。",
            copyErrorReportButton = "エラーレポートをコピー",
            zipPasswordFieldLabel = "展開パスワード",
            zipPasswordRetryButton = "このパスワードで再試行",
            copyWarningsButton = "警告一覧をコピー",
            errorReportTitle = "口上インポートエラーレポート",
            errorReportKindFormat = "種別：{0}",
            errorReportTimeFormat = "日時：{0}",
            errorReportSourcesFormat = "ソース：{0}",
            copyDoneToast = "コピーしました",
            previewReplaceFormat = "インストール済みの旧版 v{0} を置き換えます（旧版の導入日時：{1}）。設定とデータは残ります",
            previewReplaceNoTimeFormat = "インストール済みの旧版 v{0} を置き換えます。設定とデータは残ります",
        )
    }
}
