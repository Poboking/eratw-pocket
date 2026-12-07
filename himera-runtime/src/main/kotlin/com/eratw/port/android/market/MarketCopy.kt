package com.eratw.port.android.market

import com.eratw.port.android.SettingsLanguage

/**
 * 市场域（MKM 系列）的玩家面三语文案表（CONTRACT-MKM-W1 §2 mkm-ui 判据 1）。
 *
 * ## 为什么单独一张表
 * 照 [com.eratw.port.android.ModImportCopy] / [com.eratw.port.android.UpdateCopy] 的同款理由：
 * 市场是一条链路（入口卡 → 覆盖层 → 行卡片 → 已装区 → 端点行 → 拒因表），改判读时整组一起动。
 *
 * ## 语义锚（作者面纪律）
 * 拒因人话表锚 kojo-editor `packages/plugins/ui-market/src/market-view.ts` 的 REJECT_TEXT
 * （:77-114）与 REJECT_PREFIX（:147）：**机器词不上主行**——`kind` / `id` / `manifest` /
 * `sha256` / `schema` 这类词在本表里只说「类型 / 编号 / 说明 / 核对码 / 清单格式」的人话形态，
 * 机器原话只进日志与取证面。穷尽映射的判定在 [MarketViewModel]（rejectPhrase 的 when 全臂），
 * 本表只放词。更新提示照 updatePhrase（market-view.ts:451-468）的口径「只说事实不催动作」。
 *
 * ## 三条硬规矩（与既有域表同口径）
 * 1. **取语言只有一条路**：[of] 只吃 [SettingsLanguage]；壳层用 `MarketCopy.of(language)`
 *    一次取好往里传（市场取数在后台线程跑，语言随调用进线程；本域纯层不碰
 *    SharedPreferences、不判系统 Locale，照 AGENTS 文案表约定 6.3）。
 * 2. **中文底稿**：[ZH] 是中文底稿；EN/JA 措辞另写，不逐字复述中文。
 * 3. **带读数的句子存模板**，由 [fill] 一次替换（与既有域表同一写法：花括号走字符类，
 *    不用反斜杠转义——Android 的 ICU 正则会把转义写法直接抛掉）。
 *
 * 值里不许出现 `=`（[com.eratw.port.android.CopyShapeGate.assertKeyCount] 靠 `toString`
 * 的 `=` 计数对账）与 `{`/`}`（只允许 `{0}`..`{2}` 槽位）。
 *
 * @property lang 这一组对应的设置页语言
 */
data class MarketCopy(
    val lang: SettingsLanguage,

    // ---------------------------------------------------------------- 入口卡与覆盖层骨架
    /** 入口卡标题与覆盖层头部共用的那一句（单源：两处不许各写各的）。 */
    val cardTitle: String,
    /** 入口卡的打开按钮。 */
    val cardOpenButton: String,
    /** 入口卡说明行（覆盖层副题同用这一条）。 */
    val subtitle: String,
    /** 覆盖层右下角的关闭按钮。 */
    val closeButton: String,
    /** 工具条上的回源按钮（照 market-view.ts「拉取列表」那条既有说法）。 */
    val pullButton: String,
    /** 页脚「发布到市场」（作者面一键上传）；宿主未接线时按钮不出现。 */
    val publishButton: String,
    /** 服务未装配时覆盖层的诚实一句（照 market-source.ts NO_SERVICE_VIEW :144-149 口径）。 */
    val serviceMissing: String,

    // ---------------------------------------------------------------- 过滤 chips
    // kind 徽章与组标题默认显示契约里的原始值（kojo-pack 等），与索引 / pack.json / 台账
    // 同一串字符，玩家与作者对得上。唯一例外是 kojo-pack：它占玩家上传物的绝对多数
    // （2026-12-05 主人要求），给一个中文标签，降低「发错类型」的概率。
    /** `kojo-pack` 的中文标签（其余 kind 仍原样显示机器值，见 [kindName]）。 */
    val kindKojo: String,
    /** 过滤 chips 的「全部」档（filterKind = null）。 */
    val filterAll: String,
    /** 过滤 chips 的「收藏」档（收藏过滤 toggle，CONTRACT-MKM-STATS-UI §1 D2）。 */
    val filterFavorites: String,

    // ---------------------------------------------------------------- 下载量统计与本机收藏（CONTRACT-MKM-STATS-UI）
    /** 行卡统计行：下载量（{0} 真实计数；无数据显示「—」由 MarketReadouts 折，不进本表）。 */
    val downloadCountFormat: String,
    /** 行卡收藏按钮的未收藏态（toggle 到收藏）。 */
    val favoriteAdd: String,
    /** 行卡收藏按钮的已收藏态（toggle 到取消收藏）。 */
    val favoriteAdded: String,
    /** 入口卡概览行：本机收藏数（{0} 计数；这是本机收藏，不是全网数字）。 */
    val cardFavoritesFormat: String,
    /** 入口卡概览行：从未同步过注册表（索引缺席态）。 */
    val cardNotSynced: String,
    /** 入口卡概览统计格的包数标签（与 installedTitle/filterFavorites 同行三格）。 */
    val cardPacksLabel: String,

    // ---------------------------------------------------------------- 行卡片与详情展开
    /** 行卡片元信息行：{0} 作者、{1} 版本、{2} 体积读数。 */
    val rowMetaFormat: String,
    /** 详情展开区的小标题。 */
    val detailTitle: String,
    /** 详情行：{0} 许可。 */
    val detailLicenseFormat: String,
    /** 详情行：{0} 简介（summary 缺省时整行不出现）。 */
    val detailSummaryFormat: String,
    /** 详情行：{0} 来源主页。 */
    val detailSourceFormat: String,
    /** 详情行：{0} 文件数、{1} 解包后体积读数。 */
    val detailFilesFormat: String,
    /** 版本闸不过时行动作位置的那一句（market-view.ts appVersionRequirement :381-383，「编辑器」改「应用」）。 */
    val minAppVersionFormat: String,

    // ---------------------------------------------------------------- 行动作与更新提示
    /** 行动作按钮（market-view.ts ACTION_LABEL :401-405）。 */
    val actionInstall: String,
    /** 行动作按钮的忙态文案（别的包在装）：单飞闸禁用但要说出口，不演假可点（2026-12-05 玩家反馈）。 */
    val actionBusy: String,
    /** 行动作按钮（更新 = 覆盖装成新内容）。 */
    val actionUpdate: String,
    /** 更新提示（只说事实不催动作）：{0} 索引版本。 */
    val updateUpdatableFormat: String,
    /** 更新提示：本机比索引还新，{0} 本机版本（market-view.ts :458 `u.local.version`；CONTRACT-MKM-W6 缝 2）。 */
    val updateAheadFormat: String,
    /** 更新提示：同版本已装。 */
    val updateLatest: String,
    /** 更新提示：同版本已装但容器核对码与注册表不同，重装会覆盖（market-view.ts :460；CONTRACT-MKM-W6 缝 2）。 */
    val updateLatestDiverged: String,
    /** 更新检查失败的兜底句（market-view.ts :466 那一句）。 */
    val updateFailedFallback: String,
    /** 更新三态抬头一行（C3）：{0} 可更新数、{1} 已最新数、{2} 检查失败数。 */
    val updateTallyFormat: String,
    /** 抬头补一行「本机比注册表新」的计数：{0} 条（Ahead 不算可更新，但要上屏）。 */
    val updateAheadTallyFormat: String,
    /** 「全部更新」按钮：{0} 本次会处理几条。 */
    val updateAllButtonFormat: String,
    /** 批量更新汇报一行：{0} 成功数、{1} 失败数、{2} 尝试总数。 */
    val updateBatchDoneFormat: String,
    /** 批量更新失败项一行（可定位）：{0} 包名、{1} 版本、{2} 原因。 */
    val updateBatchFailedLineFormat: String,

    // ---------------------------------------------------------------- 安装进度（进度只在这一处显示）
    /** 安装进行中那一句：{0} 包名（market-view.ts installBusyNote :414-416）。 */
    val installBusyFormat: String,
    /** 更新进行中那一句：{0} 包名。 */
    val updateBusyFormat: String,
    /** 下载中（总数已知）：{0} 进行中那句、{1} 百分比（market-view.ts installProgressNote :423-434）。 */
    val progressPercentFormat: String,
    /** 下载中（总数未知，不编假百分比）：{0} 进行中那句、{1} 已收体积读数。 */
    val progressBytesFormat: String,
    /** 解压与核对段（CONTRACT-MKM-W6 缝 3：服务阶段回调 EXTRACT 到场时的那句；总量未知 = 不定态进度条）。 */
    val progressExtract: String,
    /** 搬运落盘段（CONTRACT-MKM-W6 缝 3：服务阶段回调 COMMIT 到场时的那句）。 */
    val progressCommit: String,
    /** 装成：{0} 包名、{1} 版本（market-view.ts installNote :440-442，版本取记账那条）。 */
    val installDoneFormat: String,
    /** 更新成（一键更新链的「只装库」完成形态）：{0} 包名、{1} 版本。 */
    val updateDoneFormat: String,
    /** 更新并装进游戏（一键更新链的「装库+装游戏」完成形态，CONTRACT-MKM-W4-UI3 裁定 1/5）：{0} 包名、{1} 版本。 */
    val updateChainDoneFormat: String,

    // ------------------------------------------------ 官方资源包（只下载不上传，专用安装链）
    /** 资源包行上的「下载并导入游戏」按钮（不进市场库、不走口上包桥）。 */
    val resourceInstallButton: String,
    /** 资源包行上的「重新下载并导入」按钮。 */
    val resourceUpdateButton: String,
    /** 资源包已装行的状态（已导入游戏，不是「已启用」——资源包没有游戏侧开关台账）。 */
    val resourceImported: String,
    /** 资源包下载段进行态：正在核对整包摘要（无百分比，不编假进度）。 */
    val resourceVerifying: String,
    /** 资源包导入段进行态：正在把素材投放到游戏根。 */
    val resourceImportingText: String,
    /** 下载并导入成功的汇总：{0} 包名 {1} 落盘文件数 {2} 覆盖数 {3} 跳过项数。 */
    val resourceImportDoneFormat: String,
    /** 导入报告为空（0 文件且无错误）：{0} 包名。 */
    val resourceImportEmptyFormat: String,
    /** 下载或导入失败：{0} 包名 {1} 通过封闭拒因映射给出的人话。 */
    val resourceImportFailedFormat: String,
    /** 不是 zip / 7z 资源包：{0} 包名。 */
    val resourceNotArchiveFormat: String,
    /** 口上包热启用成功：{0} packageId 短码；下一回合生效、无需重启。 */

    // ------------------------------------------------------------ 拒因人话表（穷尽骨架 18 码封闭集，market-view.ts :77-114）
    /** schema-version。 */
    val rejectSchemaVersion: String,
    /** kind-invalid。 */
    val rejectKindInvalid: String,
    /** id-invalid。 */
    val rejectIdInvalid: String,
    /** version-invalid。 */
    val rejectVersionInvalid: String,
    /** redistribute-false。 */
    val rejectRedistributeFalse: String,
    /** path-traversal。 */
    val rejectPathTraversal: String,
    /** path-invalid。 */
    val rejectPathInvalid: String,
    /** too-many-entries。 */
    val rejectTooManyEntries: String,
    /** unpacked-too-big。 */
    val rejectUnpackedTooBig: String,
    /** zip-too-big。 */
    val rejectZipTooBig: String,
    /** sha-mismatch。 */
    val rejectShaMismatch: String,
    /** manifest-mismatch。 */
    val rejectManifestMismatch: String,
    /** id-kind-conflict。 */
    val rejectIdKindConflict: String,
    /** app-version-unsupported。 */
    val rejectAppVersionUnsupported: String,
    /** endpoint-forbidden。 */
    val rejectEndpointForbidden: String,
    /** download-failed。 */
    val rejectDownloadFailed: String,
    /** extract-failed。 */
    val rejectExtractFailed: String,
    /** staging-failed。 */
    val rejectStagingFailed: String,
    /** 未知码兜底：{0} 机器码原样给出（不静默；market-view.ts rejectNote :163 的原话出口）。 */
    val rejectUnknownFormat: String,
    /** 拒因上屏行：{0} 包名、{1} 拒因人话（market-view.ts REJECT_PREFIX :147 那一处前缀）。 */
    val rejectNoteFormat: String,

    // ---------------------------------------------------------------- 已装管理
    /** 卸载确认框标题：{0} 包名（actions.ts runUninstall :237-244 的一次确认门）。 */
    val uninstallConfirmTitleFormat: String,
    /** 卸载确认框正文。 */
    val uninstallConfirmBody: String,
    /** 卸载确认框的确认键。 */
    val uninstallConfirmOk: String,
    /** 卸载确认框的取消键。 */
    val uninstallConfirmCancel: String,
    /** 卸载进行中：{0} 包名（market-panel.ts:290）。 */
    val uninstallRunningFormat: String,
    /** 卸成：{0} 包名（actions.ts :247）。 */
    val uninstalledFormat: String,
    /** 本机没有这个包（NotFound 态；market-view.ts REJECT_TEXT installed-missing 同口径）。 */
    val uninstallNotFound: String,
    /** 卸载失败：{0} 原话（actions.ts :252 不静默）。 */
    val uninstallFailedFormat: String,
    /** 卸载联动失败句（CONTRACT-MKM-W4-UNLINK 组长接线）：库已清但游戏产物/台账清理失败，缀在卸载成功句后；Cleaned/Kept 静默。 */
    val uninstallSyncFailedFormat: String,

    // ---------------------------------------------------------------- 已装区手动清扫（CONTRACT-MKM-W5-GC 余项 D3）
    /** 已装区的「清理旧版本」按钮（清掉库内被超越版本目录；只动市场库 packs 子树，mods 与导入台账零触碰）。 */
    val sweepButton: String,
    /** 清扫进行中那一句。 */
    val sweepBusy: String,
    /** 清扫回执：清掉 {0} 个旧版本（计数取 Swept 回执）。 */
    val sweepDoneFormat: String,
    /** 清扫回执：库内没有要清的旧版（实话不是失败，不给失败色）。 */
    val sweepNothing: String,
    /** 清扫失败：{0} 失败原话（不静默）。 */
    val sweepFailedFormat: String,

    // ---------------------------------------------------------------- 已装区
    /** 已装区小标题。 */
    val installedTitle: String,
    /** 已装区计数：{0} 条数、{1} 占用体积读数（market-view.ts installedCountPhrase :504-507）。 */
    val installedCountFormat: String,
    /** 已装区空态主句（market-view.ts INSTALLED_EMPTY :546-549）。 */
    val installedEmptyTitle: String,
    /** 已装区空态副句。 */
    val installedEmptyHint: String,
    /** 已装来源（有容器摘要 = 压缩包；market-view.ts :660）。 */
    val installedSourceContainer: String,
    /** 已装来源（目录源 = 本机文件夹）。 */
    val installedSourceFolder: String,
    /** 内容核对码前 8 位（机器读数只进展开层；market-view.ts digestPrefix :633）。 */
    val installedDigestFormat: String,
    /** 游戏侧生效态（C3 双状态）：本版本已在游戏里且产物在盘。 */
    val installedGameEffective: String,
    /** 游戏侧生效态（C3 双状态）：台账说装进过游戏，但本版本现在不在游戏里。 */
    val installedGameNotEffective: String,

    // ---------------------------------------------------------------- 索引三态与回执
    /** 覆盖层刚开、本地第一段还没回来（market-panel.ts:207-214 的本地段 busy）。 */
    val indexLoading: String,
    /** 索引缺席（从未成功取过）：一句人话 + 一条退路（market-view.ts STATUS_TEXT list-missing :51）。 */
    val statusAbsent: String,
    /** 索引非法：{0} 校验拒因（回源成功但校验拒，盘上旧列表原样保留）。 */
    val statusInvalidFormat: String,
    /** 索引正常但零条目（market-view.ts STATUS_TEXT no-packs :54）。 */
    val statusNoPacks: String,
    /** 回源回执（正常）：{0} 条数（market-view.ts refreshNote refreshed+ok :289-291）。 */
    val pullOkFormat: String,
    /** 回源回执（TTL 内没回源，用本机最近拉取的那份；market.ts cached「不该装作拉过」；CONTRACT-MKM-W6 缝 1 新键）。 */
    val pullCachedNote: String,
    /** 回源回执（本机这份读不出内容；refreshNote :291-292）。 */
    val pullInvalidNote: String,
    /** 被剔除条目出声：{0} 条数（market-view.ts droppedNotice :306-314；骨架只给计数，不给名单）。 */
    val droppedNoticeFormat: String,
    /** 封面不合规 ≠ 包不合规：{0} 条数（market-view.ts coverIgnoredNotice :321-328）。 */
    val coverIgnoredFormat: String,
    /** 数据时间短读数：{0} 时间（market-view.ts dataTimeSummary :365-369）。 */
    val syncTimeFormat: String,
    /** 还没有数据时间。 */
    val noDataTime: String,
    /** 服务读数本身失败（异常面原话照给，不静默；actions.ts failedSnapshot :99-113）。 */
    val readFailedFormat: String,

    // ---------------------------------------------------------------- 端点行（market-source.ts）
    /** 端点行小标题（market-source.ts「注册表来源」一条）。 */
    val endpointTitle: String,
    /** 端点行说明（无代理输入框的裁定口径：market-source.ts:9-13）。 */
    val endpointIntro: String,
    /** 保存按钮。 */
    val endpointSave: String,
    /** 恢复默认按钮（覆盖态才出现；sourceRowUi showReset :129）。 */
    val endpointReset: String,
    /** 状态主句：默认地址（sourceRowUi :130）。 */
    val endpointStatusDefault: String,
    /** 状态主句：自建地址。 */
    val endpointStatusOverridden: String,
    /** 与生效值一致 ⇒ 不写存储（market-source.ts planEndpointEdit :30-37 的 keep）。 */
    val endpointKept: String,
    /** 恢复默认的回执（market-source.ts :177-179）。 */
    val endpointResetDone: String,
    /** 换自建地址的回执（market-source.ts :178-180）。 */
    val endpointSetDone: String,
    /** 形态闸不过：{0} 拒因（market-source.ts :165）。 */
    val endpointInvalidFormat: String,

    // ---------------------------------------------------------------- 组与分组读数
    /** 组标题：{0} 组名、{1} 计数短语（market-view.ts groupCountPhrase :495-497）。 */
    val groupHeaderFormat: String,
    /** 组内计数：{0} 条数。 */
    val groupCountFormat: String,

    // ---------------------------------------------------------------- 装进游戏（桥五态，CONTRACT-MKM-W3-UI2）
    // 五态的形状权威 = MarketBridgeOutcome 的 KDoc（封闭密封族「五态不许加」）；本组只放词，
    // 判定半边在 MarketBridgeUi.bridgeNote 的 when 穷尽（由 MarketViewModelTest 钉死）。
    /** 已装行上的「装进游戏」按钮（装无确认门：W3-UI2 裁定 4）。 */
    val bridgeInstallButton: String,
    /** 装进游戏进行中：{0} 包名（桥无进度回调缝，一句进行中顶到底）。 */
    val bridgeBusyFormat: String,
    /** 忙拒：{0} 包名。`mods/rt2` 写闸被另一条入口（补丁导入 / 重新编译）占着，本次一个字节没动。 */
    val bridgeRejectedRt2BusyFormat: String,
    /** 装成：{0} 新产物 packageId 短码；只说已入 mods/rt2 与重启生效（裁定 5：总闸口径不进文案）。 */
    val bridgeOkFormat: String,
    /** 口上包热启用成功：{0} packageId 短码；下一回合生效、无需重启。 */
    val bridgeHotOkFormat: String,
    /** 空包指路：包里没有可导入的 .ERB/.ERH 条目（语义对齐 ModImportCopy.zipNoEntriesFormat :201 的空包口径）。 */
    val bridgeEmptyPack: String,
    /** 已装包不在位（多半刚被卸载）：没有任何写入发生（Outcome NotFound 的「零写入」要如实）。 */
    val bridgeNotFound: String,
    /** 导入链失败：{0} 包名、{1} 失败类别人话（复用既有导入失败句式 modImportFailureTitle；failure 原文不上屏，契约 §2.4）。 */
    val bridgeFailedFormat: String,
    /** 台账没记上：导入本体已落盘、只有记账没成（Outcome KDoc 要求人话交代这一点）。 */
    val bridgeLedgerFailed: String,

    // ---------------------------------------------------------------- 创意工坊整屏（WORKSHOP-1）
    /** 整屏页标题；与入口条/[cardTitle] 分开：入口条说「这是什么」，页头说「你在哪」。 */
    val workshopTitle: String,
    /** 顶部两档之一：浏览（索引 + 搜索 + 排序）。 */
    val workshopBrowseTab: String,
    /** 顶部两档之一：我的库（已装 / 占用 / 待启用 / 源地址）。 */
    val workshopLibraryTab: String,
    /** 整屏页返回设置页。 */
    val workshopBack: String,
    /** 浏览档搜索框的提示句（名字 / 作者 / 编号三路同框）。 */
    val workshopSearchHint: String,
    /** 排序条的引导词。 */
    val workshopSortLabel: String,
    /** 排序档：按下载量（无统计时回落名称序）。 */
    val workshopSortDownloads: String,
    /** 排序档：按名称码元序。 */
    val workshopSortName: String,
    /** 排序档：按压缩包体积从小到大。 */
    val workshopSortSize: String,
    /** 过滤 chips 的「已下载」档（本机市场库里有这份）。 */
    val filterDownloaded: String,
    /** 搜索无命中：{0} 当前搜索词。 */
    val workshopEmptySearchFormat: String,
    /** 入口条概览：{0} 索引包数、{1} 已装数、{2} 占用读数。 */
    val workshopEntrySummaryFormat: String,
    /** 已装区副读数：{0} 待启用条数（库里有、游戏里还没生效）。 */
    val workshopPendingFormat: String,
    /** 已装行状态：库内有这份、游戏侧尚未启用（不是「未生效」那种台账有旧版的情况）。 */
    val workshopGamePending: String,
    /** 浏览行尾的紧凑状态：这份已经装进游戏且当前版本生效（无按钮可点时的实话）。 */
    val workshopGameActive: String,
    /** 搜索框内的清空动作（也是读屏语义名：框里只有一个 ×，必须念得出它在做什么）。 */
    val workshopClearSearch: String,
    /** 空结果恢复面：撤掉 kind / 已下载 / 收藏这些筛选维度。 */
    val workshopClearFilters: String,
    /** 「我的库」空态的去处：切回浏览档（空态要说清下一步，而不是把玩家留在空白里）。 */
    val workshopLibraryEmptyAction: String,
) {
    /**
     * 句式占位符 `{0}`..`{2}`：单趟替换，参数本身带 `{n}`（例如异常原话）不会被二次展开。
     *
     * **花括号必须走字符类而不是反斜杠转义**：Android 的正则是 ICU 引擎，转义写法直接抛
     * `PatternSyntaxException`（OpenJDK 却容忍）——照既有域表的同一写法，真机实测过的坑不踩第二遍。
     */
    fun fill(template: String, vararg args: Any): String =
        SLOT.replace(template) { match ->
            val arg = match.groupValues[1].toIntOrNull()?.let { args.getOrNull(it) }
            arg?.toString() ?: match.value
        }

    /**
     * kind 的显示名：`kojo-pack` 给本地化标签，其余 kind 原样返回契约机器值。
     *
     * 徽章 / 组标题 / 过滤 chips 共用这一个入口，不许在 UI 里各拼一份映射。
     */
    fun kindName(kind: String): String =
        if (kind == MarketContract.KIND_KOJO) kindKojo else kind

    companion object {
        private val SLOT = Regex("[{](\\d+)[}]")

        /** 与设置页同源取语言：不许在市场侧再造一套语言判定。 */
        fun of(lang: SettingsLanguage): MarketCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        /** 简体中文：市场域的中文底稿（对拍右轴）。 */
        val ZH: MarketCopy = MarketCopy(
            lang = SettingsLanguage.ZH,
            cardTitle = "市场",
            cardOpenButton = "打开市场",
            subtitle = "浏览口上包、字典包、模板包、Mod 包和官方素材包。普通内容会下载到本机市场库，素材包可以直接导入游戏。",
            closeButton = "关闭",
            pullButton = "拉取列表",
            publishButton = "发布",
            serviceMissing = "市场服务暂时不可用，目前还不能获取或安装内容。",
            kindKojo = "口上包",
            filterAll = "全部",
            filterFavorites = "收藏",
            downloadCountFormat = "下载 {0}",
            favoriteAdd = "收藏",
            favoriteAdded = "已收藏",
            cardFavoritesFormat = "收藏 {0} 个",
            cardNotSynced = "尚未同步注册表",
            cardPacksLabel = "包",
            rowMetaFormat = "作者：{0} · 版本：{1} · {2}",
            detailTitle = "详情",
            detailLicenseFormat = "许可：{0}",
            detailSummaryFormat = "简介：{0}",
            detailSourceFormat = "来源主页：{0}",
            detailFilesFormat = "内容 {0} 个文件，共 {1}",
            minAppVersionFormat = "此内容需要应用版本 {0} 或更高版本。",
            actionInstall = "下载",
            actionBusy = "下载中…",
            actionUpdate = "更新",
            updateUpdatableFormat = "可更新到 {0}",
            updateAheadFormat = "本机已安装 {0}，版本高于市场记录",
            updateLatest = "已安装",
            updateLatestDiverged = "已安装（市场内容与本机版本不同，重新安装会覆盖本机内容）",
            updateFailedFallback = "无法检查此内容是否有更新，本机已安装的文件不会改变。",
            updateTallyFormat = "{0} 个可更新 · {1} 个已最新 · {2} 个检查失败",
            updateAheadTallyFormat = "本机还有 {0} 个比注册表新",
            updateAllButtonFormat = "全部更新（{0}）",
            updateBatchDoneFormat = "批量更新完成：{0} 个成功，{1} 个失败，共 {2} 个。",
            updateBatchFailedLineFormat = "{0} 版本 {1} 更新失败：{2}",
            installBusyFormat = "正在安装「{0}」…",
            updateBusyFormat = "正在更新「{0}」…",
            progressPercentFormat = "{0}（{1}%）",
            progressBytesFormat = "{0} · 已接收 {1}",
            progressExtract = "下载完成，正在解压并检查文件…",
            progressCommit = "正在保存到本机市场库…",
            installDoneFormat = "已安装「{0}」，版本：{1}",
            updateDoneFormat = "「{0}」已更新到版本 {1}",
            updateChainDoneFormat = "「{0}」已更新到版本 {1}，并已导入游戏。重新启动游戏后生效。",
            resourceInstallButton = "下载并导入",
            resourceUpdateButton = "重新下载并导入",
            resourceImported = "已导入游戏",
            resourceVerifying = "正在检查下载的文件…",
            resourceImportingText = "正在将素材导入游戏…",
            resourceImportDoneFormat = "「{0}」已导入：共 {1} 个文件，覆盖 {2} 个，跳过 {3} 项。",
            resourceImportEmptyFormat = "「{0}」没有可导入的素材：包中未找到可用的图片或音频。",
            resourceImportFailedFormat = "「{0}」导入游戏失败：{1}",
            resourceNotArchiveFormat = "「{0}」不是支持的素材压缩包，本机文件没有更改。",
            rejectSchemaVersion = "此内容使用了较新的包说明格式，请先更新应用。",
            rejectKindInvalid = "应用无法识别此内容的类型。",
            rejectIdInvalid = "此内容的编号格式不正确。",
            rejectVersionInvalid = "此内容的版本号格式不正确。",
            rejectRedistributeFalse = "作者没有允许再次分发此内容，因此无法安装。",
            rejectPathTraversal = "此内容包含不安全的文件路径，应用没有进行安装。",
            rejectPathInvalid = "此内容包含不符合要求的文件路径，应用没有进行安装。",
            rejectTooManyEntries = "此内容中的文件数量超过上限，没有安装。",
            rejectUnpackedTooBig = "此内容解压后的总大小超过上限，没有安装。",
            rejectZipTooBig = "此压缩包太大，超过允许的大小限制，没有安装。",
            rejectShaMismatch = "下载内容与市场记录不一致，没有安装。",
            rejectManifestMismatch = "压缩包中的文件与包说明不一致，没有安装。",
            rejectIdKindConflict = "本机已有另一个类型的包使用了相同编号。为避免互相覆盖，本次没有安装。",
            rejectAppVersionUnsupported = "此内容需要更新版本的应用，请先更新应用。",
            rejectEndpointForbidden = "下载地址不受支持（目前只允许使用 GitHub 相关网站），没有安装。",
            rejectDownloadFailed = "无法从市场下载此内容，可能是网络或下载地址问题。没有安装。",
            rejectExtractFailed = "无法安全解压此内容，可能是文件路径或大小不符合要求。没有安装。",
            rejectStagingFailed = "无法将文件保存到本机市场库，没有留下未完成的文件。",
            rejectUnknownFormat = "发生了无法识别的错误（{0}），本机内容没有改变。",
            rejectNoteFormat = "「{0}」安装失败：{1}",
            uninstallConfirmTitleFormat = "要卸掉「{0}」吗？",
            uninstallConfirmBody = "卸载后，此内容会从本机市场库中删除。确认之前不会删除任何文件。",
            uninstallConfirmOk = "卸载",
            uninstallConfirmCancel = "取消",
            uninstallRunningFormat = "正在卸载「{0}」…",
            uninstalledFormat = "已卸载「{0}」，相关安装记录和本机文件已清除。",
            uninstallNotFound = "本机没有安装此内容，无需卸载。",
            uninstallFailedFormat = "卸载失败：{0}",
            uninstallSyncFailedFormat = "内容已从市场库中移除，但游戏目录中的旧文件未能清理。可以再次卸载，或重新安装此内容后再试。",
            sweepButton = "清理旧版本",
            sweepBusy = "正在清理本机保存的旧版本…",
            sweepDoneFormat = "已清理 {0} 个旧版本。",
            sweepNothing = "没有需要清理的旧版本。每个包都只保留了最新版本。",
            sweepFailedFormat = "清理失败：{0}",
            installedTitle = "已安装",
            installedCountFormat = "{0} 个 · 占用空间 {1}",
            installedEmptyTitle = "本机还没有安装任何内容。",
            installedEmptyHint = "在上方选择内容并点击「下载」，完成后会显示在这里。",
            installedSourceContainer = "压缩包",
            installedSourceFolder = "本机文件夹",
            installedDigestFormat = "内容校验码前 8 位：{0}",
            installedGameEffective = "已在游戏中生效",
            installedGameNotEffective = "尚未在游戏中生效",
            indexLoading = "正在读取本机列表…",
            statusAbsent = "本机还没有市场列表。点击上方「拉取列表」获取最新内容。",
            statusInvalidFormat = "本机市场列表无法读取（{0}）。点击「拉取列表」重新获取并替换当前列表。",
            statusNoPacks = "当前市场列表中没有可显示的内容。",
            pullOkFormat = "已获取市场列表，共 {0} 个包。",
            pullCachedNote = "当前显示的是本机上次获取的列表，仍在有效期内，因此本次没有重新联网。",
            pullInvalidNote = "无法读取最新市场列表，本机保存的列表也已损坏。点击「拉取列表」重新获取。",
            droppedNoticeFormat = "市场列表中有 {0} 项内容损坏或相互冲突，已隐藏且无法安装。这是市场列表的问题，不代表你的本机文件有问题。",
            coverIgnoredFormat = "有 {0} 个包的封面地址无效，已按无封面显示；不影响包内容。",
            syncTimeFormat = "上次同步 {0}",
            noDataTime = "暂无同步记录",
            readFailedFormat = "读取市场列表失败：{0}",
            endpointTitle = "市场列表来源",
            endpointIntro = "默认使用官方列表地址，也可以改用自己的列表地址（仅支持 GitHub 相关网站）。清空地址并保存，即可恢复默认设置。",
            endpointSave = "保存",
            endpointReset = "恢复默认",
            endpointStatusDefault = "当前使用官方默认地址",
            endpointStatusOverridden = "当前使用自定义地址",
            endpointKept = "没有改动",
            endpointResetDone = "已恢复官方默认地址，下次刷新列表时生效。",
            endpointSetDone = "已改用自定义列表地址，下次刷新列表时生效（仅支持 GitHub 相关网站）。",
            endpointInvalidFormat = "保存失败：{0}",
            groupHeaderFormat = "{0}（{1}）",
            groupCountFormat = "{0} 个",
            bridgeInstallButton = "启用",
            bridgeBusyFormat = "正在将「{0}」导入游戏…",
            bridgeRejectedRt2BusyFormat = "另一项导入正在写入游戏，本次没有导入「{0}」。请稍后重试。",
            bridgeOkFormat = "「{0}」已导入游戏，文件已保存到 mods/rt2。重新启动游戏后生效。",
            bridgeHotOkFormat = "「{0}」已启用，将在下一个回合生效，无需重启。",
            bridgeEmptyPack =
                "此包中没有可导入的口上源文件，游戏内容没有改变。口上源文件需要放在包的 files/ 目录中；图片、音频等素材请使用素材导入功能。",
            bridgeNotFound = "本机市场库中已找不到此内容，可能刚刚已被卸载。本次没有进行任何操作。",
            bridgeFailedFormat = "「{0}」导入游戏失败：{1}",
            bridgeLedgerFailed =
                "内容已导入游戏，但导入记录保存失败。文件已放入 mods/rt2，重新启动游戏后生效。下次再次导入时，应用会将它视为首次导入。",
            workshopTitle = "创意工坊",
            workshopBrowseTab = "浏览",
            workshopLibraryTab = "我的库",
            workshopBack = "返回",
            workshopSearchHint = "搜索名称、作者或包编号",
            workshopSortLabel = "排序",
            workshopSortDownloads = "下载量",
            workshopSortName = "名称",
            workshopSortSize = "体积",
            filterDownloaded = "已下载",
            workshopEmptySearchFormat = "没有找到与「{0}」匹配的内容。",
            workshopEntrySummaryFormat = "共 {0} 个包 · 已安装 {1} 个 · 占用空间 {2}",
            workshopPendingFormat = "有 {0} 个包等待启用",
            workshopGamePending = "已下载到本机，但尚未在游戏中启用",
            workshopGameActive = "已启用",
            workshopClearSearch = "清空搜索",
            workshopClearFilters = "清空筛选",
            workshopLibraryEmptyAction = "去浏览市场",
        )

        /** English：结构与 [ZH] 逐条同形（同样几行、同样几个读数），措辞另写，不抄中文。 */
        val EN: MarketCopy = MarketCopy(
            lang = SettingsLanguage.EN,
            cardTitle = "Market",
            cardOpenButton = "Open market",
            subtitle = "Browse kojo / dict / template / mod packs and official asset packs from the registry: regular packs go into the local library, asset packs are imported into the game",
            closeButton = "Close",
            pullButton = "Fetch list",
            publishButton = "Publish",
            serviceMissing =
                "The market service is unavailable right now, so content can be neither " +
                "fetched nor installed",
            kindKojo = "Kojo pack",
            filterAll = "All",
            filterFavorites = "Favorites",
            downloadCountFormat = "Downloads: {0}",
            favoriteAdd = "Favorite",
            favoriteAdded = "Favorited",
            cardFavoritesFormat = "{0} favorites",
            cardNotSynced = "Not synced yet",
            cardPacksLabel = "Packs",
            rowMetaFormat = "By {0} - version {1} - {2}",
            detailTitle = "Details",
            detailLicenseFormat = "License: {0}",
            detailSummaryFormat = "Summary: {0}",
            detailSourceFormat = "Home page: {0}",
            detailFilesFormat = "{0} content files, {1} unpacked",
            minAppVersionFormat = "This pack needs app version {0} or newer",
            actionInstall = "Download",
            actionBusy = "Downloading…",
            actionUpdate = "Update",
            updateUpdatableFormat = "Update available: {0}",
            updateAheadFormat = "Local copy is {0} (newer than the registry entry)",
            updateLatest = "Installed",
            updateLatestDiverged =
                "Installed (the registry copy differs from this local one; reinstalling will overwrite it)",
            updateFailedFallback = "The update check for this entry could not be read (the local copy was not touched)",
            updateTallyFormat = "{0} update(s) · {1} up to date · {2} check failed",
            updateAheadTallyFormat = "{0} local copy/copies newer than the registry",
            updateAllButtonFormat = "Update all ({0})",
            updateBatchDoneFormat = "Update all finished: {0} done, {1} failed (of {2})",
            updateBatchFailedLineFormat = "{0} ({1}): {2}",
            installBusyFormat = "Installing \"{0}\"...",
            updateBusyFormat = "Updating \"{0}\"...",
            progressPercentFormat = "{0} ({1}%)",
            progressBytesFormat = "{0} received {1}",
            progressExtract = "Package fetched, extracting and verifying...",
            progressCommit = "Moving into the local market library...",
            installDoneFormat = "Installed \"{0}\" (version {1})",
            updateDoneFormat = "Updated \"{0}\" to version {1}",
            updateChainDoneFormat =
                "Updated \"{0}\" to version {1} and installed it into the game " +
                "(takes effect after restarting the game)",
            resourceInstallButton = "Download & import",
            resourceUpdateButton = "Re-download & import",
            resourceImported = "Imported into game",
            resourceVerifying = "Verifying the downloaded file...",
            resourceImportingText = "Importing the asset pack into the game...",
            resourceImportDoneFormat = "\"{0}\" imported: {1} files, {2} overwritten, {3} skipped.",
            resourceImportEmptyFormat = "\"{0}\" imported nothing: no placeable images or audio in the pack.",
            resourceImportFailedFormat = "\"{0}\" was not imported into the game: {1}",
            resourceNotArchiveFormat = "\"{0}\" is not a zip / 7z asset pack; nothing was changed.",
            rejectSchemaVersion = "This pack uses a newer manifest format; update the app first",
            rejectKindInvalid = "This pack has a type this app does not know",
            rejectIdInvalid = "This pack's identifier is not well-formed",
            rejectVersionInvalid = "This pack's version number is not well-formed",
            rejectRedistributeFalse = "The author did not allow redistribution, so this pack cannot be installed",
            rejectPathTraversal = "One file in this pack tries to escape its folder, nothing was touched",
            rejectPathInvalid = "One file in this pack sits in a location that breaks the rules, nothing was touched",
            rejectTooManyEntries = "This pack contains too many files, nothing was touched",
            rejectUnpackedTooBig = "This pack unpacks to more than the size limit, nothing was touched",
            rejectZipTooBig = "This archive is over the size limit, nothing was touched",
            rejectShaMismatch = "The downloaded content does not match the market record, nothing was touched",
            rejectManifestMismatch = "The pack contents do not match its manifest, nothing was touched",
            rejectIdKindConflict =
                "Another type of pack on this device already uses this identifier, so installing " +
                "it here would overwrite the other one; nothing was installed this time",
            rejectAppVersionUnsupported = "This pack needs a newer app version; update the app first",
            rejectEndpointForbidden = "This address is not on the allow list (GitHub hosts only), nothing was touched",
            rejectDownloadFailed =
                "This pack could not be fetched from the registry (network or address problem), " +
                "nothing was touched",
            rejectExtractFailed =
                "This pack could not be unpacked safely (file paths or sizes fail the rules), " +
                "nothing was touched",
            rejectStagingFailed =
                "The final move into the local library failed, " +
                "no half-written files were left behind",
            rejectUnknownFormat = "An unrecognized error occurred ({0}): nothing was touched",
            rejectNoteFormat = "\"{0}\" was not installed: {1}",
            uninstallConfirmTitleFormat = "Uninstall \"{0}\"?",
            uninstallConfirmBody =
                "This removes the pack from the local market library. " +
                "Nothing changes until you tap Uninstall.",
            uninstallConfirmOk = "Uninstall",
            uninstallConfirmCancel = "Cancel",
            uninstallRunningFormat = "Uninstalling \"{0}\"...",
            uninstalledFormat = "Uninstalled \"{0}\" (removed from the installed list and the market library)",
            uninstallNotFound = "This pack is not installed, nothing to remove",
            uninstallFailedFormat = "Uninstalling failed: {0}",
            uninstallSyncFailedFormat =
                "The pack was removed from the market library, but cleaning up its game-side " +
                "copy failed; uninstall once more or reinstall the pack to finish the cleanup",
            sweepButton = "Clean up old versions",
            sweepBusy = "Cleaning up old versions in the library...",
            sweepDoneFormat = "Cleaned up {0} old versions",
            sweepNothing = "No old versions to clean up (every pack is already at its newest version)",
            sweepFailedFormat = "Cleanup failed: {0}",
            installedTitle = "Installed",
            installedCountFormat = "{0} packs, {1} in use",
            installedEmptyTitle = "No packs installed yet",
            installedEmptyHint = "Pick one above and tap Download; finished packs will appear here",
            installedSourceContainer = "archive",
            installedSourceFolder = "local folder",
            installedDigestFormat = "Content digest (first 8): {0}",
            installedGameEffective = "Live in game",
            installedGameNotEffective = "Not live in game",
            indexLoading = "Reading the local list...",
            statusAbsent = "No local pack list yet: tap Fetch list above to sync from the registry",
            statusInvalidFormat =
                "The local pack list could not be read ({0}): tap Fetch list " +
                "to overwrite it with the registry copy",
            statusNoPacks = "The pack list has nothing to show right now",
            pullOkFormat = "Fetched the registry list ({0} packs)",
            pullCachedNote =
                "Showing the most recently fetched local list (still within its auto-refresh window; " +
                "no network request was made)",
            pullInvalidNote =
                "The registry list cannot be read right now and the local copy is unusable " +
                "too; tap Fetch list to overwrite it with the registry copy",
            droppedNoticeFormat =
                "{0} broken or conflicting entries in the list are not shown and cannot be installed " +
                "(a registry-side problem, not yours)",
            coverIgnoredFormat =
                "{0} packs have an invalid cover link and are listed without one " +
                "(the packs themselves are fine)",
            syncTimeFormat = "Last synced {0}",
            noDataTime = "No sync time yet",
            readFailedFormat = "Reading the list failed: {0}",
            endpointTitle = "List source",
            endpointIntro =
                "The official registry address is used by default; you can point it to your own " +
                "(GitHub hosts only). Save with an empty box to restore the default.",
            endpointSave = "Save",
            endpointReset = "Restore default",
            endpointStatusDefault = "Using the default address",
            endpointStatusOverridden = "Using a custom address",
            endpointKept = "No change",
            endpointResetDone = "Restored the default list address (takes effect on the next refresh)",
            endpointSetDone = "Switched to a custom list address (GitHub hosts only, takes effect on the next refresh)",
            endpointInvalidFormat = "Not saved: {0}",
            groupHeaderFormat = "{0} ({1})",
            groupCountFormat = "{0} packs",
            bridgeInstallButton = "Enable",
            bridgeBusyFormat = "Installing \"{0}\" into the game...",
            bridgeRejectedRt2BusyFormat =
                "Another import is writing the game right now, so \"{0}\" was not " +
                "installed this time. Try again in a moment.",
            bridgeOkFormat =
                "Installed into the game ({0}): the content is in mods/rt2 and " +
                "takes effect after restarting the game",
            bridgeHotOkFormat =
                "Enabled ({0}): active from the next turn, no restart needed",
            bridgeEmptyPack =
                "This pack has no importable kojo source files, so the game content was not " +
                "changed: kojo sources go in the pack's files/ directory; for images, audio and " +
                "other assets, use asset import instead",
            bridgeNotFound =
                "This pack is no longer in the local market library (probably just " +
                "uninstalled), nothing was touched",
            bridgeFailedFormat = "\"{0}\" was not installed into the game: {1}",
            bridgeLedgerFailed =
                "Installed into the game, but the import ledger was not updated: the new " +
                "content is in mods/rt2 and takes effect after restarting the game " +
                "(re-importing the same pack later will run as a first-time import)",
            workshopTitle = "Workshop",
            workshopBrowseTab = "Browse",
            workshopLibraryTab = "Library",
            workshopBack = "Back",
            workshopSearchHint = "Search name, author or ID",
            workshopSortLabel = "Sort",
            workshopSortDownloads = "Downloads",
            workshopSortName = "Name",
            workshopSortSize = "Size",
            filterDownloaded = "Downloaded",
            workshopEmptySearchFormat = "No packs match “{0}”",
            workshopEntrySummaryFormat = "{0} packs · {1} installed · {2} used",
            workshopPendingFormat = "{0} to enable",
            workshopGamePending = "In your library, not enabled in the game yet",
            workshopGameActive = "Enabled",
            workshopClearSearch = "Clear search",
            workshopClearFilters = "Clear filters",
            workshopLibraryEmptyAction = "Browse the market",
        )

        /** 日本語：结构与 [ZH] 逐条同形。 */
        val JA: MarketCopy = MarketCopy(
            lang = SettingsLanguage.JA,
            cardTitle = "マーケット",
            cardOpenButton = "マーケットを開く",
            subtitle = "登録の口上パック / 辞書パック / テンプレートパック / Mod パックと公式リソースパックを見ます。通常パックは端末の庫へ、リソースパックはゲームへ直接導入します",
            closeButton = "閉じる",
            pullButton = "一覧を取得",
            publishButton = "公開する",
            serviceMissing = "マーケットサービスは一時的に停止しています。現在は内容の取得もインストールもできません",
            kindKojo = "口上パック",
            filterAll = "全部",
            filterFavorites = "お気に入り",
            downloadCountFormat = "ダウンロード {0}",
            favoriteAdd = "お気に入り",
            favoriteAdded = "登録済み",
            cardFavoritesFormat = "お気に入り {0} 件",
            cardNotSynced = "まだ同期していません",
            cardPacksLabel = "パック",
            rowMetaFormat = "作者 {0} · バージョン {1} · {2}",
            detailTitle = "詳細",
            detailLicenseFormat = "ライセンス：{0}",
            detailSummaryFormat = "概要：{0}",
            detailSourceFormat = "配布元：{0}",
            detailFilesFormat = "内容 {0} ファイル、合計 {1}",
            minAppVersionFormat = "このパックにはアプリ バージョン {0} 以上が必要です",
            actionInstall = "ダウンロード",
            actionBusy = "ダウンロード中…",
            actionUpdate = "更新",
            updateUpdatableFormat = "{0} に更新できます",
            updateAheadFormat = "端末は {0}（登録のものより新しいです）",
            updateLatest = "インストール済み",
            updateLatestDiverged = "インストール済み（登録のものと端末の中身が異なります、再インストールすると上書きされます）",
            updateFailedFallback = "この項目の更新確認が読み出せません（端末側はそのままです）",
            updateTallyFormat = "更新 {0} 件 · 最新 {1} 件 · 確認失敗 {2} 件",
            updateAheadTallyFormat = "端末側が登録より新しいものが {0} 件",
            updateAllButtonFormat = "すべて更新（{0}）",
            updateBatchDoneFormat = "一括更新の完了：成功 {0} 件・失敗 {1} 件（全 {2} 件）",
            updateBatchFailedLineFormat = "{0}（{1}）：{2}",
            installBusyFormat = "「{0}」をインストールしています…",
            updateBusyFormat = "「{0}」を更新しています…",
            progressPercentFormat = "{0}（{1}%）",
            progressBytesFormat = "{0} {1} を受信済み",
            progressExtract = "パック取得済み、展開と照合をしています…",
            progressCommit = "マーケット庫へ移しています…",
            installDoneFormat = "「{0}」をインストールしました（バージョン {1}）",
            updateDoneFormat = "「{0}」をバージョン {1} に更新しました",
            updateChainDoneFormat = "「{0}」をバージョン {1} に更新し、ゲームへも導入しました（ゲーム再起動で有効）",
            resourceInstallButton = "ダウンロードしてゲームへ導入",
            resourceUpdateButton = "再ダウンロードして導入",
            resourceImported = "ゲームへ導入済み",
            resourceVerifying = "ダウンロードしたファイルを照合しています…",
            resourceImportingText = "リソースパックをゲームへ導入しています…",
            resourceImportDoneFormat = "「{0}」を導入しました：{1} ファイル、上書き {2}、スキップ {3}。",
            resourceImportEmptyFormat = "「{0}」は何も導入しませんでした：配置できる画像や音声がありません。",
            resourceImportFailedFormat = "「{0}」をゲームへ導入できませんでした：{1}",
            resourceNotArchiveFormat = "「{0}」は zip / 7z のリソースパックではありません。端末側はそのままです。",
            rejectSchemaVersion = "このパックの説明書式は端末より新しいため、先にアプリを更新してください",
            rejectKindInvalid = "このパックの種類を端末は認識できません",
            rejectIdInvalid = "このパックの識別子の書き方が規則に合っていません",
            rejectVersionInvalid = "このパックのバージョン番号の書き方が規則に合っていません",
            rejectRedistributeFalse = "作者が再配布を許可していないため、このパックは入れられません",
            rejectPathTraversal = "このパック内のあるファイルが上位フォルダへ脱出しようとしています、端末側はそのままです",
            rejectPathInvalid = "このパック内のあるファイルの置き場所が規則に合っていません、端末側はそのままです",
            rejectTooManyEntries = "このパックのファイル数が上限を超えています、端末側はそのままです",
            rejectUnpackedTooBig = "このパックの展開後の合計が上限を超えています、端末側はそのままです",
            rejectZipTooBig = "このアーカイブの容量が上限を超えています、端末側はそのままです",
            rejectShaMismatch = "取得した内容が市場の記録と一致しません、端末側はそのままです",
            rejectManifestMismatch = "パックの中身と説明が一致しません、端末側はそのままです",
            rejectIdKindConflict =
                "端末に別種類のパックが同じ識別子をすでに使っています。互いに上書きしないよう、" +
                "今回はインストールしていません",
            rejectAppVersionUnsupported = "このパックにはより新しいアプリ バージョンが必要です。先にアプリを更新してください",
            rejectEndpointForbidden = "このアドレスは許可リストにありません（GitHub 系のみ）、端末側はそのままです",
            rejectDownloadFailed = "このパックを登録から取得できませんでした（ネットワークかアドレスの問題）、端末側はそのままです",
            rejectExtractFailed = "このパックを安全に展開できませんでした（置き場所か容量が規則に合いません）、端末側はそのままです",
            rejectStagingFailed = "マーケット庫への保存に失敗しました。途中で切れたファイルは残っていません",
            rejectUnknownFormat = "認識できないエラーが発生しました（{0}）：端末側はそのままです",
            rejectNoteFormat = "「{0}」をインストールできませんでした：{1}",
            uninstallConfirmTitleFormat = "「{0}」をアンインストールしますか？",
            uninstallConfirmBody = "このパックをマーケット庫から削除します。「アンインストール」を押すまで何も変わりません。",
            uninstallConfirmOk = "アンインストール",
            uninstallConfirmCancel = "キャンセル",
            uninstallRunningFormat = "「{0}」をアンインストールしています…",
            uninstalledFormat = "「{0}」をアンインストールしました（インストール済み一覧とマーケット庫から削除）",
            uninstallNotFound = "このパックは端末に入っていないため、削除の必要はありません",
            uninstallFailedFormat = "アンインストールに失敗しました：{0}",
            uninstallSyncFailedFormat = "パックはマーケット庫から削除しましたが、ゲーム側の旧内容の掃除に失敗しました；もう一度アンインストールするか、パックを入れ直せば完了します",
            sweepButton = "旧バージョンを削除",
            sweepBusy = "ライブラリの旧バージョンを削除しています…",
            sweepDoneFormat = "旧バージョンを {0} 件削除しました",
            sweepNothing = "削除する旧バージョンはありません（どのパックも最新版のままです）",
            sweepFailedFormat = "削除に失敗しました：{0}",
            installedTitle = "インストール済み",
            installedCountFormat = "{0} 件 · 使用 {1}",
            installedEmptyTitle = "インストール済みのパックはまだありません",
            installedEmptyHint = "上で一つ選んで「ダウンロード」を押すと、ここに並びます",
            installedSourceContainer = "アーカイブ",
            installedSourceFolder = "端末フォルダ",
            installedDigestFormat = "内容照合コード上位 8 桁：{0}",
            installedGameEffective = "ゲームに反映済み",
            installedGameNotEffective = "ゲームには未反映",
            indexLoading = "端末の一覧を読み込んでいます…",
            statusAbsent = "端末にパック一覧がまだありません：上の「一覧を取得」で登録と同期してください",
            statusInvalidFormat = "パック一覧を読み出せません（{0}）：「一覧を取得」で登録のものに置き換えてください",
            statusNoPacks = "パック一覧に表示できるものが今はありません",
            pullOkFormat = "登録の一覧を取得しました（{0} パック）",
            pullCachedNote = "一覧は端末に最近取得したもののままです（自動更新の有効期内で、今回は通信していません）",
            pullInvalidNote = "登録の一覧は今読み出せません：端末のこの一覧も使えないので、「一覧を取得」で登録のコピーで上書きしてください",
            droppedNoticeFormat = "一覧に {0} 件の破損または競合する項目があり、表示もインストールもしていません（登録側の問題で、端末のファイルが壊れているわけではありません）",
            coverIgnoredFormat = "{0} 個のパックのカバー リンクが不正のため、カバーなしで表示しています（パック自体は問題ありません）",
            syncTimeFormat = "前回同期 {0}",
            noDataTime = "まだ同期の記録がありません",
            readFailedFormat = "一覧の読み取りに失敗しました：{0}",
            endpointTitle = "一覧の取得元",
            endpointIntro = "既定では公式の取得元アドレスを使います。自前のアドレスにも変えられます（GitHub 系のみ）。空で保存すると既定に戻ります。",
            endpointSave = "保存する",
            endpointReset = "既定に戻す",
            endpointStatusDefault = "既定のアドレスを使用中",
            endpointStatusOverridden = "自前のアドレスを使用中",
            endpointKept = "変更なし",
            endpointResetDone = "既定の取得元アドレスに戻しました（次の一覧更新から有効）",
            endpointSetDone = "自前の取得元アドレスに変更しました（GitHub 系のみ、次の一覧更新から有効）",
            endpointInvalidFormat = "保存できませんでした：{0}",
            groupHeaderFormat = "{0}（{1}）",
            groupCountFormat = "{0} 件",
            bridgeInstallButton = "有効化",
            bridgeBusyFormat = "「{0}」をゲームへ導入しています…",
            bridgeRejectedRt2BusyFormat =
                "別のインポートがゲームへ書き込み中のため、今回は「{0}」を導入していません。" +
                "少し待ってからもう一度お試しください。",
            bridgeOkFormat = "ゲームへ導入しました（{0}）：内容は mods/rt2 に入っています、ゲーム再起動で有効になります",
            bridgeHotOkFormat = "有効化しました（{0}）：次のターンから反映されます、再起動は不要です",
            bridgeEmptyPack =
                "このパックには導入できる口上ソースがありません、ゲームの内容は変わっていません：" +
                "口上ソースはパックの files/ ディレクトリに置いてください。画像や音声などの素材は" +
                "素材のインポートをお使いください",
            bridgeNotFound = "このパックはもう端末のマーケット庫にありません（アンインストールされた可能性が高いです）、何も変わっていません",
            bridgeFailedFormat = "「{0}」をゲームへ導入できませんでした：{1}",
            bridgeLedgerFailed =
                "ゲームへは導入しましたが、導入台帳に記録できませんでした：新しい内容は mods/rt2 にあり、" +
                "ゲーム再起動で有効になります（同じパックを再導入するときは初回導入として扱われます）",
            workshopTitle = "ワークショップ",
            workshopBrowseTab = "見る",
            workshopLibraryTab = "マイライブラリ",
            workshopBack = "戻る",
            workshopSearchHint = "名前・作者・番号で検索",
            workshopSortLabel = "並び順",
            workshopSortDownloads = "ダウンロード数",
            workshopSortName = "名前",
            workshopSortSize = "サイズ",
            filterDownloaded = "ダウンロード済み",
            workshopEmptySearchFormat = "「{0}」に一致するパックはありません",
            workshopEntrySummaryFormat = "{0} パック · 導入済み {1} · 使用 {2}",
            workshopPendingFormat = "有効化待ち {0}",
            workshopGamePending = "端末にダウンロード済みですが、ゲームではまだ有効化されていません",
            workshopGameActive = "有効",
            workshopClearSearch = "検索をクリア",
            workshopClearFilters = "絞り込みを解除",
            workshopLibraryEmptyAction = "マーケットを見る",
        )
    }
}
