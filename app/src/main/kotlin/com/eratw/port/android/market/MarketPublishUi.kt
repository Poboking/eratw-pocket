package com.eratw.port.android.market

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.eratw.port.android.SettingsLanguage
import com.eratw.port.android.market.MarketPackBuilder.DraftProblem
import com.eratw.port.android.ui.EratwButtonRow
import com.eratw.port.android.ui.EratwDialogCard
import com.eratw.port.android.ui.EratwFilledButton
import com.eratw.port.android.ui.EratwGhostButton
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.EratwText
import com.eratw.port.android.ui.EratwTextTone
import com.eratw.port.android.ui.design.ShellField
import com.eratw.port.android.ui.design.ShellFilterChip
import com.eratw.port.android.ui.design.ShellProgress
import com.eratw.port.android.ui.design.ShellShape
import com.eratw.port.android.ui.design.ShellSpace
import com.eratw.port.android.ui.design.ShellTint
import com.eratw.port.android.ui.design.ShellType

/**
 * 发布面的三语文案（与 [MarketCopy] 分开一张表：发布是作者面，安装是玩家面，两组词不会同时改）。
 *
 * 规矩照既有域表：`of(lang)` 是唯一取语言的路；ZH 是中文底稿；带读数的句子存模板由 [fill]
 * 替换；值里不许出现 `=`（`CopyShapeGate` 靠它计数对账）与花括号（只允许 `{0}`..`{1}`）。
 */
data class MarketPublishCopy(
    val lang: SettingsLanguage,
    val title: String,
    val intro: String,
    val fieldId: String,
    val fieldVersion: String,
    val fieldName: String,
    val fieldAuthor: String,
    val fieldLicense: String,
    val fieldSummary: String,
    val fieldSourceUrl: String,
    val kindLabel: String,
    val kindKojo: String,
    val kindDict: String,
    val kindTemplate: String,
    val kindMod: String,
    val kindHint: String,
    val hintId: String,
    val hintVersion: String,
    val versionBumpedFormat: String,
    val hintLicense: String,
    val pickFiles: String,
    val rescanFiles: String,
    val filesChosenFormat: String,
    val filesMoreFormat: String,
    val noFiles: String,
    val submit: String,
    val uploading: String,
    val uploadingFormat: String,
    val uploadingProgressFormat: String,
    val packing: String,
    val cancelling: String,
    val cancelUpload: String,
    val cancelledTitle: String,
    val cancelledBody: String,
    val doneTitle: String,
    val doneBody: String,
    val doneReusedBody: String,
    val prPendingNote: String,
    val openPr: String,
    val failedTitle: String,
    val closeButton: String,
    val offlineNote: String,
    val problemBlankField: String,
    val problemControlChars: String,
    val problemTooLong: String,
    val problemKind: String,
    val problemId: String,
    val problemVersion: String,
    val problemSourceUrl: String,
    val problemNoFiles: String,
    val problemDuplicateFile: String,
    val problemPathInvalid: String,
    val problemTotalTooBig: String,
    val problemZipTooBig: String,
    val problemBusy: String,
    val problemEndpointInvalid: String,
    val problemNetwork: String,
    val problemServer: String,
    val problemReceipt: String,
    val problemHttp: String,
    val problemVersionExists: String,
    val problemForbidden: String,
    val problemPublisherOffline: String,
    val problemServerBusy: String,
    val problemManifestMismatch: String,
    val problemManifestInvalid: String,
    val problemPathRejected: String,
    val problemContainerInvalid: String,
    val problemReadFailed: String,
    val problemFileTooBig: String,
    val problemMultiZip: String,
    val problemMixedZip: String,
    val problemGeneric: String,
) {
    /** 单槽位/双槽位填充（只认 `{0}` `{1}`，见本表头部规矩）。 */
    fun fill(template: String, vararg args: Any): String {
        var out = template
        args.forEachIndexed { i, v -> out = out.replace("{$i}", v.toString()) }
        return out
    }

    companion object {
        fun of(lang: SettingsLanguage): MarketPublishCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        val ZH = MarketPublishCopy(
            lang = SettingsLanguage.ZH,
            title = "发布到市场",
            intro = "填好这页就能上传。上传后会开一条待审 PR，我审核合并之后大家就能在市场里看到它。",
            fieldId = "包编号",
            fieldVersion = "版本号",
            fieldName = "显示名称",
            fieldAuthor = "署名",
            fieldLicense = "许可标注",
            fieldSummary = "一句话简介（可不填）",
            fieldSourceUrl = "来源链接（可不填）",
            kindLabel = "包类型",
            kindKojo = "口上包",
            kindDict = "辞书·资料包",
            kindTemplate = "模板包",
            kindMod = "素材包",
            kindHint = "类型要与内容一致：口上是 ERB 脚本，素材是图或音资源；选错会被审退回。",
            hintId = "小写字母、数字、点、下划线、连字符，如 my.kojo.pack",
            hintVersion = "三段数字，如 1.0.0；改了内容就升版本",
            versionBumpedFormat = "上一版是 {0}，这里已经先 +1；内容没改就改回去",
            hintLicense = "原文照录，例如「禁止无名转载」",
            pickFiles = "选择文件",
            rescanFiles = "重新选择",
            filesChosenFormat = "已选 {0} 个文件，共 {1}",
            filesMoreFormat = "…另有 {0} 个未列出",
            noFiles = "还没有选择文件。可以多选 .ERB / .ERH，也可以选一个已有的 zip。",
            submit = "上传并提交审核",
            uploading = "正在上传…",
            uploadingFormat = "正在上传（共 {0}）…",
            uploadingProgressFormat = "已上传 {0} / 共 {1}…",
            packing = "正在打包…",
            cancelling = "正在取消…",
            cancelUpload = "取消上传",
            cancelledTitle = "已取消",
            cancelledBody = "一个字节都没上传。改好再点一次上传就行。",
            doneTitle = "已提交，等我审核",
            doneBody = "已经开好待审 PR。合入之后，这一版就会出现在市场里；需要改内容请升版本号再发一次。",
            doneReusedBody = "这一版本来就有待审 PR，本次内容并进了那条 PR。合并前还要改内容的话请升版本号另发。",
            prPendingNote = "包已保存在服务端暂存区（30 天内有效），稍后可原样重试发布。",
            openPr = "在浏览器查看",
            failedTitle = "这次没传上去",
            closeButton = "关闭",
            offlineNote = "这个安装包没有配置服务器地址，一键上传用不了；换正式版客户端再试。",
            problemBlankField = "「{0}」不能为空",
            problemControlChars = "「{0}」不能包含换行或控制字符",
            problemTooLong = "「{0}」最多 {1} 个字符（现在 {2} 个）",
            problemKind = "包类型不在可选范围内",
            problemId = "包编号只能用小写字母、数字、点、下划线、连字符（如 my.kojo.pack）",
            problemVersion = "版本号要写成 1.0.0 这样三段数字",
            problemSourceUrl = "来源链接必须是 https:// 开头的地址",
            problemNoFiles = "还没有选择文件：至少要选一个文件",
            problemDuplicateFile = "同一个文件选了两次：{0}",
            problemPathInvalid = "文件路径不合规：{0}",
            problemTotalTooBig = "解压后总量 {0}，超过上限 {1}，请拆成几个包分别发布",
            problemZipTooBig = "打包后超过单次上传上限：请拆成几个包，或先删掉不必要的大素材",
            problemBusy = "上一次上传还没结束，请稍等",
            problemEndpointInvalid = "服务器地址不合法，无法上传",
            problemNetwork = "上传中断：可以检查网络后再重试",
            problemServer = "服务器暂时不可用，请稍后重试",
            problemReceipt = "端点回执不完整。请稍后在 GitHub 上确认是否已开出 PR，避免重复提交",
            problemHttp = "上传被拒（HTTP {0}）：{1}",
            problemVersionExists = "这一版已经发布过了：已发布内容不可变，请把版本号升一级再发",
            problemForbidden = "凭据不符：请更新到最新版客户端再试",
            problemPublisherOffline = "发布通道尚未配置（维护者侧问题），请稍后再试",
            problemServerBusy = "服务端侧暂时不可用（维护者侧），请稍后再试",
            problemManifestMismatch = "包内容与清单对不上：{0}",
            problemManifestInvalid = "元数据没过端点校验：{0}",
            problemPathRejected = "端点拒了文件路径：{0}",
            problemContainerInvalid = "容器没过端点校验：{0}",
            problemReadFailed = "读不到 {0}（可能已被移动或没有读权限）",
            problemFileTooBig = "{0} 超过单文件上限 {1}",
            problemMultiZip = "一次只能发布一个 zip：现在选了 {0} 个",
            problemMixedZip = "不要同时选 zip 和其它文件：要么只选一个 zip，要么只选散文件",
            problemGeneric = "上传失败：{0}",
        )

        val EN = MarketPublishCopy(
            lang = SettingsLanguage.EN,
            title = "Publish to market",
            intro = "Fill this in and upload. A pull request opens for review; once merged it shows up in the market.",
            fieldId = "Package id",
            fieldVersion = "Version",
            fieldName = "Display name",
            fieldAuthor = "Author",
            fieldLicense = "License",
            fieldSummary = "One-line summary (optional)",
            fieldSourceUrl = "Source URL (optional)",
            kindLabel = "Pack type",
            kindKojo = "Scenario",
            kindDict = "Reference pack",
            kindTemplate = "Template",
            kindMod = "Asset pack",
            kindHint = "Type must match content: scenario is ERB scripts, assets are images or sounds. "
                + "Mismatches get rejected in review.",
            hintId = "lowercase, digits, dot, underscore, hyphen — e.g. my.kojo.pack",
            hintVersion = "Three numbers, e.g. 1.0.0; bump when content changes",
            versionBumpedFormat = "Last published as {0}; bumped one step here — set it back if nothing changed",
            hintLicense = "As written by the original author, e.g. no reposts without credit",
            pickFiles = "Choose files",
            rescanFiles = "Choose again",
            filesChosenFormat = "{0} files selected, {1}",
            filesMoreFormat = "{0} more not listed",
            noFiles = "Nothing selected yet. Pick several .ERB / .ERH files, or an existing zip.",
            submit = "Upload for review",
            uploading = "Uploading…",
            uploadingFormat = "Uploading ({0} total)…",
            uploadingProgressFormat = "Uploaded {0} of {1}…",
            packing = "Packing…",
            cancelling = "Cancelling…",
            cancelUpload = "Cancel upload",
            cancelledTitle = "Cancelled",
            cancelledBody = "Nothing was uploaded. Tap upload again when you are ready.",
            doneTitle = "Submitted",
            doneBody = "The review pull request is open. Once merged it appears in the market. " +
                "Bump the version to change content.",
            doneReusedBody = "This version already had an open pull request; this upload was pushed onto it. " +
                "Bump the version if you need to change content before it merges.",
            prPendingNote = "The pack is stored on the server staging area (kept for 30 days); "
                + "you can retry the same upload later.",
            openPr = "Open in browser",
            failedTitle = "Upload failed",
            closeButton = "Close",
            offlineNote = "This build has no server address configured, so one-tap upload is unavailable. " +
                "Try the release build.",
            problemBlankField = "field {0} cannot be empty",
            problemControlChars = "field {0} cannot contain line breaks or control characters",
            problemTooLong = "field {0} allows at most {1} characters (now {2})",
            problemKind = "Pack type is not one of the valid options",
            problemId = "Package id only allows lowercase letters, digits, dot, underscore, hyphen (e.g. my.kojo.pack)",
            problemVersion = "Version must be three numbers, like 1.0.0",
            problemSourceUrl = "Source URL must start with https://",
            problemNoFiles = "No files selected: pick at least one file",
            problemDuplicateFile = "The same file was picked twice: {0}",
            problemPathInvalid = "File path is not allowed: {0}",
            problemTotalTooBig = "Unpacked total {0} exceeds the limit {1}; split into several packs",
            problemZipTooBig = "Packed size exceeds the upload limit: split into several packs or drop large assets",
            problemBusy = "The previous upload is still running; please wait",
            problemEndpointInvalid = "The server address is invalid; upload is not possible",
            problemNetwork = "Upload interrupted: check the network and try again",
            problemServer = "The server is temporarily unavailable; try again later",
            problemReceipt = "The server reply was incomplete. Check GitHub later for the pull request before retrying",
            problemHttp = "Upload refused (HTTP {0}): {1}",
            problemVersionExists = "This version is already published: published content is immutable; "
                + "bump the version",
            problemForbidden = "Credentials mismatch: update to the latest client and retry",
            problemPublisherOffline = "Publishing is not configured yet (maintainer side); try again later",
            problemServerBusy = "The maintainer-side service is temporarily unavailable; try again later",
            problemManifestMismatch = "Pack contents do not match the manifest: {0}",
            problemManifestInvalid = "Metadata failed the endpoint check: {0}",
            problemPathRejected = "The endpoint rejected a file path: {0}",
            problemContainerInvalid = "The container failed the endpoint check: {0}",
            problemReadFailed = "Cannot read {0} (it may have been moved, or read permission is missing)",
            problemFileTooBig = "{0} exceeds the per-file limit {1}",
            problemMultiZip = "Only one zip per upload: you picked {0}",
            problemMixedZip = "Do not mix a zip with loose files: pick one zip, or only loose files",
            problemGeneric = "Upload failed: {0}",
        )

        val JA = MarketPublishCopy(
            lang = SettingsLanguage.JA,
            title = "マーケットへ公開",
            intro = "このページを埋めて送信すると、レビュー用の PR が作られます。マージ後にマーケットへ並びます。",
            fieldId = "パッケージ ID",
            fieldVersion = "バージョン",
            fieldName = "表示名",
            fieldAuthor = "作者名",
            fieldLicense = "ライセンス表記",
            fieldSummary = "一言紹介（任意）",
            fieldSourceUrl = "ソース URL（任意）",
            kindLabel = "パック種別",
            kindKojo = "口上パック",
            kindDict = "辞書・資料",
            kindTemplate = "テンプレート",
            kindMod = "素材パック",
            kindHint = "種別は内容と一致させること：口上は ERB スクリプト、素材は画像や音声。不一致はレビューで差し戻されます。",
            hintId = "英小文字・数字・ドット・アンダースコア・ハイフン。例 my.kojo.pack",
            hintVersion = "三桁の数字。例 1.0.0（内容を変えたら上げる）",
            versionBumpedFormat = "前回は {0}。ここでは +1 済み（内容が同じなら戻してください）",
            hintLicense = "原文のまま。例「無断転載禁止」",
            pickFiles = "ファイルを選ぶ",
            rescanFiles = "選び直す",
            filesChosenFormat = "{0} 件選択、合計 {1}",
            filesMoreFormat = "ほか {0} 件は省略",
            noFiles = "まだ何も選ばれていません。.ERB / .ERH を複数、または既存の zip を選べます。",
            submit = "送信してレビューへ",
            uploading = "送信中…",
            uploadingFormat = "送信中（合計 {0}）…",
            uploadingProgressFormat = "{0} / {1} 送信済み…",
            packing = "パック中…",
            cancelling = "中止中…",
            cancelUpload = "送信を中止",
            cancelledTitle = "中止しました",
            cancelledBody = "何も送信していません。準備ができたらもう一度送信してください。",
            doneTitle = "送信しました",
            doneBody = "レビュー用 PR を作成しました。マージされるとマーケットに並びます。内容を変える場合はバージョンを上げてください。",
            doneReusedBody = "このバージョンには既にレビュー用 PR があり、今回の内容はそこへ反映されました。マージ前にさらに変える場合はバージョンを上げて再送してください。",
            prPendingNote = "パックはサーバーの staging に保存されています（30 日間）。同じ内容を後で再送できます。",
            openPr = "ブラウザで開く",
            failedTitle = "送信できませんでした",
            closeButton = "閉じる",
            offlineNote = "このビルドにサーバーアドレスが設定されていないため、ワンタップ送信は使えません。正式版でお試しください。",
            problemBlankField = "「{0}」は空にできません",
            problemControlChars = "「{0}」に改行や制御文字は使えません",
            problemTooLong = "「{0}」は最大 {1} 文字です（現在 {2} 文字）",
            problemKind = "パック種別が不正です",
            problemId = "パッケージ ID は英小文字・数字・ドット・アンダースコア・ハイフンのみ（例 my.kojo.pack）",
            problemVersion = "バージョンは 1.0.0 のような三桁の数字で",
            problemSourceUrl = "ソース URL は https:// で始まる必要があります",
            problemNoFiles = "ファイルが未選択です：少なくとも 1 つ選んでください",
            problemDuplicateFile = "同じファイルが 2 回選ばれています：{0}",
            problemPathInvalid = "ファイルパスが不正：{0}",
            problemTotalTooBig = "展開後合計 {0} は上限 {1} を超えます。複数のパックに分けてください",
            problemZipTooBig = "パック後のサイズがアップロード上限を超えました：分割するか大きな素材を外してください",
            problemBusy = "前の送信がまだ終わっていません。お待ちください",
            problemEndpointInvalid = "サーバーアドレスが不正なため送信できません",
            problemNetwork = "送信が中断されました：ネットワークを確認して再試行してください",
            problemServer = "サーバーが一時的に利用できません。後でお試しください",
            problemReceipt = "サーバーの応答が不完全です。再試行の前に GitHub で PR の有無を確認してください",
            problemHttp = "送信を拒否されました（HTTP {0}）：{1}",
            problemVersionExists = "このバージョンは既に公開済みです：公開済み内容は不変。バージョンを上げてください",
            problemForbidden = "認証情報が一致しません：最新版クライアントで再試行してください",
            problemPublisherOffline = "公開チャネルが未設定です（管理者側の設定）。後でお試しください",
            problemServerBusy = "サーバー側が一時的に利用できません。後でお試しください",
            problemManifestMismatch = "内容が manifest と一致しません：{0}",
            problemManifestInvalid = "メタデータがエンドポイントの検証を通過しませんでした：{0}",
            problemPathRejected = "エンドポイントがファイルパスを拒否しました：{0}",
            problemContainerInvalid = "コンテナがエンドポイントの検証を通過しませんでした：{0}",
            problemReadFailed = "{0} を読めません（移動されたか読み取り権限がない可能性）",
            problemFileTooBig = "{0} が 1 ファイルの上限 {1} を超えています",
            problemMultiZip = "一度に送れる zip は 1 つです：{0} 件選ばれています",
            problemMixedZip = "zip と他のファイルを同時に選ばないでください：zip 1 つか、散ファイルのみかどちらかに",
            problemGeneric = "送信できませんでした：{0}",
        )
    }
}

/** 发布流程的五态（表单输入不进这里：那是纯 UI 局部状态，没必要进状态机）。 */
sealed interface MarketPublishState {
    data object Idle : MarketPublishState

    /**
     * 上传中。[sentBytes]/[totalBytes] 是上传段的字节读数（进度带按比例画）；
     * [PROGRESS_UNKNOWN] = 还没进字节段（打包 / 取消中），进度带给扫描带而不是比例。
     */
    data class Uploading(
        val note: String,
        val sentBytes: Long = PROGRESS_UNKNOWN,
        val totalBytes: Long = PROGRESS_UNKNOWN,
    ) : MarketPublishState

    /** [reused] = 这个包版本本来就有 open PR，本次是把提交推上去（话术与首次开 PR 分开）。 */
    data class Done(val prUrl: String, val reused: Boolean = false) : MarketPublishState

    /**
     * 失败：[code] 是封闭拒因码（UI 按它出三语；未知码回退 [message] 原话——那句话是
     * 判定层给的中文兜底，EN/JA 作者此时看到中文，好过看到裸机器码）。
     * [args] 给映射模板灌读数；[pendingKey] 只在「包已暂存但 PR 没开成」时非空。
     */
    data class Failed(
        val message: String,
        val code: String? = null,
        val args: List<String> = emptyList(),
        val pendingKey: String? = null,
    ) : MarketPublishState

    /** 作者主动取消：话术与失败分开（「我自己停的」说成「传失败了」，作者会去查网络）。 */
    data object Cancelled : MarketPublishState

    companion object {
        /** 进度读数缺席标记：打包与取消中两个阶段没有「已传几字节」可言。 */
        const val PROGRESS_UNKNOWN = -1L
    }
}

/** 发布面板要宿主做的事。 */
internal data class MarketPublishActions(
    val onPickFiles: () -> Unit,
    val onSubmit: (MarketPackBuilder.Draft) -> Unit,
    /** 上传中那颗「取消上传」：断了连接，宿主侧把状态收回 [MarketPublishState.Failed]。 */
    val onCancelUpload: () -> Unit,
    val onDismiss: () -> Unit,
    val onOpenPr: (String) -> Unit,
)

/** 表单局部状态。不进 [MarketPublishState]：它们只在点「上传」那一下被读一次。 */
internal class PublishForm(prefill: MarketPackBuilder.Draft?) {
    var id by mutableStateOf(prefill?.id.orEmpty())
    var version by mutableStateOf(prefill?.version?.let(::bumpedPatch) ?: DEFAULT_VERSION)
    var name by mutableStateOf(prefill?.name.orEmpty())
    var author by mutableStateOf(prefill?.author.orEmpty())
    var license by mutableStateOf(prefill?.license.orEmpty())
    var summary by mutableStateOf(prefill?.summary.orEmpty())
    var sourceUrl by mutableStateOf(prefill?.sourceUrl.orEmpty())

    /** 包类型：预填沿用清单声明；新建默认口上包（最常见的发布物）。 */
    var kind by mutableStateOf(prefill?.kind?.takeIf { it in MarketContract.KINDS } ?: MarketContract.KIND_KOJO)

    /** 预填来源的原始版本号（只用于把「已经 +1」这件事说清楚）。 */
    val previousVersion: String? = prefill?.version?.takeIf { bumpedPatch(it) != it }

    /**
     * 旧清单声明的最低客户端版本。作者改版重发时**必须沿用**：静默降到 [MIN_APP_VERSION]
     * 等于把「这包要求 0.2.480」放宽成「谁都能装」，老客户端会装上跑不动的包。
     * 旧值形态不合规（手工改过清单）才退回缺省。
     */
    private val minAppVersion: String = prefill?.minAppVersion
        ?.takeIf { MarketPackBuilder.isVersionLiteral(it) }
        ?: MIN_APP_VERSION

    /** 组成发布元数据（空串按缺省处理）。 */
    fun toDraft(): MarketPackBuilder.Draft = MarketPackBuilder.Draft(
        id = id.trim(),
        version = version.trim(),
        name = name.trim(),
        author = author.trim(),
        license = license.trim(),
        minAppVersion = minAppVersion,
        kind = kind,
        summary = summary.trim().ifBlank { null },
        sourceUrl = sourceUrl.trim().ifBlank { null },
    )
}

/**
 * 发布面板（作者面）。
 *
 * 与市场主体的关系：它是**叠在市场覆盖层上的一张卡**，不参与 [MarketViewModel] 的安装状态机
 * ——发布不占 `installingKey` 那把互斥锁，安装也可以照常进行。
 *
 * 三条交互口径：
 * 1. **上传中锁输入、但不锁窗**：参数会进 `pack.json`，传的过程中还能改会让人以为改了就生效；
 *    所以表单置灰，但底栏留一颗「取消上传」——弱网下几十 MB 可能传几分钟，没有出口等于卡死。
 * 2. **点上传先校验**：判定与 [MarketPackBuilder.build] 同源（[MarketDraftCheck.currentProblem]），
 *    有问题的第一条直接显示在底栏上方，而不是等端点回一句 `manifest-invalid`。
 * 3. **通道未启用时先说清楚**：底栏上方直接给 [MarketPublishCopy.offlineNote] 并禁掉上传，
 *    免得上传按钮点了只回一句「未启用」。
 *
 * 卡高跟着屏幕走（横屏可用高只有 320~420dp）：正文独占滚动、底栏钉在卡底，长错误也顶不掉按钮。
 */
@Composable
internal fun MarketPublishSheet(
    copy: MarketPublishCopy,
    files: List<MarketPackBuilder.SourceFile>,
    state: MarketPublishState,
    /** 构建期是否配了发布端点与口令；false = 一键上传不可用（调试包 / 未注入）。 */
    channelReady: Boolean,
    /** 已有 zip 解包时用来预填（作者从旧包改版发布是最常见的路径）。 */
    prefill: MarketPackBuilder.Draft? = null,
    actions: MarketPublishActions,
) {
    val form = remember(prefill) { PublishForm(prefill) }
    val busy = state is MarketPublishState.Uploading
    // 校验是纯函数且很便宜（几条正则 + 长度），随每次输入重算即可，不需要记住上一次结果。
    // 表单与文件集两份判定同一来源（builder），谁有问题都算这条发布现在过不去。
    val draft = form.toDraft()
    val problem = MarketDraftCheck.currentProblem(draft, files)
    // 换了一批文件（prefill 变）就把「试过一次」重置：上一批的未填提示不该跟到新表单上。
    var submitAttempted by remember(prefill) { mutableStateOf(false) }
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val cardMaxHeight = min(PUBLISH_CARD_MAX_HEIGHT, screenHeight * PUBLISH_CARD_HEIGHT_FRACTION)

    EratwDialogCard(
        onDismissRequest = { if (!busy) actions.onDismiss() },
        dismissOnClickOutside = false,
        maxWidth = PUBLISH_CARD_MAX_WIDTH,
        maxHeight = cardMaxHeight,
        scrollable = false,
        immersive = false,
    ) {
        EratwText(text = copy.title, tone = EratwTextTone.HEADLINE)
        EratwText(text = copy.intro, tone = EratwTextTone.NOTE)
        Spacer(Modifier.height(ShellSpace.DialogRowGap))
        // 表头与表单之间一条发丝线：这卡有七栏，不给一条缝，标题区和表单糊成一片。
        Box(Modifier.fillMaxWidth().height(ShellSpace.Hairline).background(EratwInk.border()))
        Spacer(Modifier.height(ShellSpace.CardGap))
        // `fill = false`：内容短时卡体就短，内容长时吃满剩余高度并内部滚动。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            PublishFields(
                copy = copy,
                form = form,
                busy = busy,
                fieldError = if (submitAttempted && problem != null) problemText(copy, problem) else null,
                errorField = problem?.field,
            )
            PublishFilesBlock(copy, files)
            Spacer(Modifier.height(FIELD_GAP))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EratwGhostButton(
                    text = if (files.isEmpty()) copy.pickFiles else copy.rescanFiles,
                    onClick = actions.onPickFiles,
                    enabled = !busy,
                )
            }
            PublishResultBlock(copy, state)
        }
        PublishGateLine(
            copy = copy,
            problem = problem,
            channelReady = channelReady,
            // 只在「点过一次上传」之后提示未填项：一打开就红一片会劝退还没填的人。
            showProblem = submitAttempted && state is MarketPublishState.Idle,
        )
        Spacer(Modifier.height(ShellSpace.CardGap))
        PublishFooter(
            copy = copy,
            state = state,
            busy = busy,
            canSubmit = files.isNotEmpty() && channelReady,
            actions = actions,
            onSubmit = {
                if (problem != null) submitAttempted = true else actions.onSubmit(draft)
            },
        )
    }
}

/**
 * 元数据栏 + 包类型选择（顺序 = `pack.json` 字段顺序）。
 *
 * 每栏支持把第一条问题钉到自己头上（[errorField] 命中谁谁标红）：错误离出错的地方最近，
 * 作者不用在底栏一句话里猜「到底是哪一栏」。
 */
@Composable
private fun PublishFields(
    copy: MarketPublishCopy,
    form: PublishForm,
    busy: Boolean,
    fieldError: String?,
    errorField: MarketPackBuilder.DraftProblem.Field?,
) {
    PublishKindRow(copy = copy, form = form, busy = busy)
    PublishField(
        copy.fieldId, form.id, copy.hintId, !busy,
        error = errorText(fieldError, errorField, DraftProblem.Field.ID),
    ) { form.id = it }
    // Decimal 而不是 Number：版本号要打两个点，纯数字键盘在多数输入法上打不出来
    val versionHint = form.previousVersion
        ?.let { copy.fill(copy.versionBumpedFormat, it) }
        ?: copy.hintVersion
    PublishField(
        copy.fieldVersion, form.version, versionHint, !busy, KeyboardType.Decimal,
        error = errorText(fieldError, errorField, DraftProblem.Field.VERSION),
    ) { form.version = it }
    PublishField(
        copy.fieldName, form.name, "", !busy,
        error = errorText(fieldError, errorField, DraftProblem.Field.NAME),
    ) { form.name = it }
    PublishField(
        copy.fieldAuthor, form.author, "", !busy,
        error = errorText(fieldError, errorField, DraftProblem.Field.AUTHOR),
    ) { form.author = it }
    PublishField(
        copy.fieldLicense, form.license, copy.hintLicense, !busy,
        error = errorText(fieldError, errorField, DraftProblem.Field.LICENSE),
    ) { form.license = it }
    PublishField(
        copy.fieldSummary, form.summary, "", !busy,
        error = errorText(fieldError, errorField, DraftProblem.Field.SUMMARY),
    ) { form.summary = it }
    PublishField(
        copy.fieldSourceUrl, form.sourceUrl, "", !busy,
        error = errorText(fieldError, errorField, DraftProblem.Field.SOURCE_URL),
    ) { form.sourceUrl = it }
}

/** 该栏是否命中第一条问题；命中返回 [fieldError]，否则 null（不发红）。 */
private fun errorText(
    fieldError: String?,
    errorField: MarketPackBuilder.DraftProblem.Field?,
    mine: MarketPackBuilder.DraftProblem.Field,
): String? = if (fieldError != null && errorField == mine) fieldError else null

/** 包类型行：四枚 chip 单选（本仓「筛选项」先例 [ShellFilterChip]；选中态语义由它管）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublishKindRow(copy: MarketPublishCopy, form: PublishForm, busy: Boolean) {
    EratwText(text = copy.kindLabel, tone = EratwTextTone.MUTED)
    // FlowRow 不是美观洁癖：EN 的 "Reference pack" + "Asset pack" 一排排不下，Row 会静默溢出裁字。
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(KIND_CHIP_GAP),
        verticalArrangement = Arrangement.spacedBy(KIND_CHIP_GAP),
    ) {
        val options = listOf(
            MarketContract.KIND_KOJO to copy.kindKojo,
            MarketContract.KIND_DICT to copy.kindDict,
            MarketContract.KIND_TEMPLATE to copy.kindTemplate,
            MarketContract.KIND_MOD to copy.kindMod,
        )
        options.forEach { (kind, label) ->
            ShellFilterChip(
                text = label,
                selected = form.kind == kind,
                onClick = { if (!busy) form.kind = kind },
            )
        }
    }
    EratwText(text = copy.kindHint, tone = EratwTextTone.MUTED)
    Spacer(Modifier.height(FIELD_GAP))
}

/** 已选文件：空选说明能选什么；有选包进一块内嵌面板（读数 + 前几个文件名，再多就数一下）。 */
@Composable
private fun PublishFilesBlock(copy: MarketPublishCopy, files: List<MarketPackBuilder.SourceFile>) {
    if (files.isEmpty()) {
        EratwText(text = copy.noFiles, tone = EratwTextTone.MUTED)
        return
    }
    InsetPanel {
        val total = MarketContract.humanBytes(files.sumOf { it.bytes.size.toLong() })
        EratwText(text = copy.fill(copy.filesChosenFormat, files.size, total), tone = EratwTextTone.NOTE)
        Spacer(Modifier.height(ShellSpace.DialogRowGap / 2))
        files.take(FILE_PREVIEW_MAX).forEach { f ->
            EratwText(text = "· ${f.path}", tone = EratwTextTone.MUTED)
        }
        if (files.size > FILE_PREVIEW_MAX) {
            EratwText(
                text = copy.fill(copy.filesMoreFormat, files.size - FILE_PREVIEW_MAX),
                tone = EratwTextTone.MUTED,
            )
        }
    }
}

/** 上传中 / 完成 / 失败三个回执区：进行中给进度带，终态各进一块带色带的内嵌面板。 */
@Composable
private fun PublishResultBlock(copy: MarketPublishCopy, state: MarketPublishState) {
    when (state) {
        MarketPublishState.Idle -> Unit
        is MarketPublishState.Uploading -> {
            Spacer(Modifier.height(ShellSpace.CardGap))
            // 字节段给确定比例，打包 / 取消中给扫描带：作者分得清「在传」和「在准备」。
            val ratio =
                if (state.sentBytes >= 0 && state.totalBytes > 0) {
                    state.sentBytes.toFloat() / state.totalBytes
                } else {
                    null
                }
            ShellProgress(accent = EratwInk.accent(), progress = ratio)
            Spacer(Modifier.height(ShellSpace.DialogRowGap))
            EratwText(text = state.note, tone = EratwTextTone.NOTE, colorOverride = EratwInk.accent())
        }
        is MarketPublishState.Done -> ResultPanel(rule = EratwInk.accent()) {
            EratwText(text = copy.doneTitle, tone = EratwTextTone.HEADLINE)
            // reused = 本次是往已有 PR 上推提交，不是又开一条：不说清楚作者会以为重复发了。
            EratwText(
                text = if (state.reused) copy.doneReusedBody else copy.doneBody,
                tone = EratwTextTone.NOTE,
            )
            // PR 链接用主操作绿：它是这屏唯一「值得点」的地址，与底栏「在浏览器查看」同色呼应。
            EratwText(text = state.prUrl, tone = EratwTextTone.MUTED, colorOverride = EratwInk.accent())
        }
        is MarketPublishState.Failed -> ResultPanel(rule = EratwInk.danger()) {
            EratwText(text = copy.failedTitle, tone = EratwTextTone.HEADLINE)
            EratwText(
                text = failedText(copy, state.code, state.args, state.message),
                tone = EratwTextTone.NOTE,
                colorOverride = EratwInk.warn(),
            )
            // 包已暂存但 PR 没开成：作者此刻最需要知道的是「东西没丢，可以重试」。
            if (state.pendingKey != null) {
                EratwText(text = copy.prPendingNote, tone = EratwTextTone.NOTE)
            }
        }
        MarketPublishState.Cancelled -> ResultPanel(rule = EratwInk.textMuted()) {
            EratwText(text = copy.cancelledTitle, tone = EratwTextTone.HEADLINE)
            EratwText(text = copy.cancelledBody, tone = EratwTextTone.NOTE)
        }
    }
}

/**
 * 回执面板：壳层分节卡的同款语言（[ShellShape.Inset] 圆角 + [ShellSpace.AccentBar] 左色带）
 * 收进表单流里。色带按终态着色（绿 = 成事 / 红 = 挫败 / 灰 = 我自己停的），扫一眼就知道
 * 这块卡是哪一档结果，不用读字。
 */
@Composable
private fun ResultPanel(rule: Color, content: @Composable ColumnScope.() -> Unit) {
    Spacer(Modifier.height(ShellSpace.CardGap))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(ShellShape.Inset)
            .background(EratwInk.panelAlt())
            .border(ShellSpace.Hairline, ShellTint.hairline(rule), ShellShape.Inset),
    ) {
        Box(Modifier.width(ShellSpace.AccentBar).fillMaxHeight().background(rule))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(
                    start = ShellSpace.CardVertical,
                    end = ShellSpace.CardVertical,
                    top = ShellSpace.CardVertical,
                    bottom = ShellSpace.CardVertical,
                ),
            content = content,
        )
    }
}

/** 卡内嵌块（空态提示、已选文件清单这类「次级面板」）：暗一档底 + 发丝描边。 */
@Composable
private fun InsetPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ShellShape.Inset)
            .background(EratwInk.panelAlt())
            .border(ShellSpace.Hairline, EratwInk.border(), ShellShape.Inset)
            .padding(horizontal = ShellSpace.CardVertical, vertical = ShellSpace.CardVertical),
        content = content,
    )
}

/** 底栏上方的拦截行：通道未启用 > 未填项（后者已在对应栏位上标红，这里只兜与栏无关的问题）。 */
@Composable
private fun PublishGateLine(
    copy: MarketPublishCopy,
    problem: MarketPackBuilder.DraftProblem?,
    channelReady: Boolean,
    showProblem: Boolean,
) {
    val text = when {
        !channelReady -> copy.offlineNote
        // 与栏无关的问题（空选 / 重复文件 / 总量超限）栏位上挂不住，落在这条；栏位问题
        // 已经由 isError + supportingText 钉在对应栏，这里再喊一遍就是重复噪音。
        showProblem && problem != null && problem.field == null -> problemText(copy, problem)
        else -> null
    }
    if (text != null) {
        Spacer(Modifier.height(ShellSpace.CardGap))
        EratwText(text = text, tone = EratwTextTone.NOTE, colorOverride = EratwInk.warn())
    }
}

/** 底栏：三态各两颗钮（永远不超过两颗，窄屏不会挤成两行）。 */
@Composable
private fun PublishFooter(
    copy: MarketPublishCopy,
    state: MarketPublishState,
    busy: Boolean,
    canSubmit: Boolean,
    actions: MarketPublishActions,
    onSubmit: () -> Unit,
) {
    EratwButtonRow {
        when (state) {
            is MarketPublishState.Uploading -> {
                Spacer(Modifier.weight(1f))
                // 取消在左、状态在右：正在发生的事贴着底边，能点的按钮靠外。
                EratwGhostButton(text = copy.cancelUpload, onClick = actions.onCancelUpload)
                EratwFilledButton(text = copy.uploading, onClick = {}, enabled = false)
            }
            is MarketPublishState.Done -> {
                EratwFilledButton(text = copy.openPr, onClick = { actions.onOpenPr(state.prUrl) })
                Spacer(Modifier.weight(1f))
                EratwGhostButton(text = copy.closeButton, onClick = actions.onDismiss)
            }
            else -> {
                EratwFilledButton(
                    text = copy.submit,
                    onClick = onSubmit,
                    enabled = !busy && canSubmit,
                )
                Spacer(Modifier.weight(1f))
                EratwGhostButton(text = copy.closeButton, onClick = actions.onDismiss, enabled = !busy)
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun PublishField(
    label: String,
    value: String,
    hint: String,
    enabled: Boolean,
    keyboard: KeyboardType = KeyboardType.Text,
    error: String? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        singleLine = true,
        label = { EratwText(text = label, tone = EratwTextTone.MUTED) },
        placeholder = if (hint.isEmpty()) null else {
            { EratwText(text = hint, tone = EratwTextTone.MUTED) }
        },
        textStyle = ShellType.Body,
        colors = ShellField.outlined(),
        // 错误不只靠红：supportingText 把人话钉在栏位下面，读屏也念得到。
        isError = error != null,
        supportingText = error?.let { msg ->
            { EratwText(text = msg, tone = EratwTextTone.MUTED, colorOverride = EratwInk.warn()) }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboard,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth().padding(bottom = FIELD_GAP),
    )
}

/**
 * 预填时的默认版本号：末段 +1。
 *
 * 预填的来源是「作者手里已有的市场包」，那条路最常走的是**改一版重发**；原样再发必然被端点
 * 以 `version-exists` 拒（已发布内容不可变）。先替作者 +1 省掉一轮来回，同时把这件事写在
 * 版本栏的提示里——不说清楚就成了「我明明写的是 1.0.0，为什么显示 1.0.1」。
 *
 * 形态不合规（手工改过的清单）或末段已到段长上限（再 +1 会炸段长闸）时原样返回。
 */
private fun bumpedPatch(version: String): String {
    val parts = version.split('.')
    val patch = parts.getOrNull(2)?.toIntOrNull() ?: return version
    return if (parts.size != VERSION_SEGMENTS || patch >= MAX_VERSION_SEGMENT) {
        version
    } else {
        "${parts[0]}.${parts[1]}.${patch + 1}"
    }
}



/**
 * 上传时声明的最低客户端版本。写 0.0.0 而不是当前版本号：作者在旧包上填表、新包才上线时，
 * 抬到「当前版本」会把一批本来能装的人挡在外面；真要限制由作者自己改 `pack.json` 后走人工 PR。
 */
internal const val MIN_APP_VERSION = "0.0.0"

/** 新建包的默认版本号（0.0.0 是占位，不是默认）。 */
private const val DEFAULT_VERSION = "1.0.0"

/** 版本号段数与单段上限（与 `isPackVersion` 同口径）。 */
private const val VERSION_SEGMENTS = 3
private const val MAX_VERSION_SEGMENT = 999_999_999

/** 列表里最多列几个文件名（再多给一句「另有 N 个」）。 */
private const val FILE_PREVIEW_MAX = 5

private val FIELD_GAP = 8.dp

/** kind 行四枚 chip 之间的缝（比栏间距窄一档：一排档位是一个语义组）。 */
private val KIND_CHIP_GAP = 6.dp

private val PUBLISH_CARD_MAX_WIDTH = 620.dp

/** 卡高硬上限；实际取 `min(它, 屏高 × [PUBLISH_CARD_HEIGHT_FRACTION])`（横屏可用高很小）。 */
private val PUBLISH_CARD_MAX_HEIGHT = 720.dp
private const val PUBLISH_CARD_HEIGHT_FRACTION = 0.92f
