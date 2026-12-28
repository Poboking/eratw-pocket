package com.eratw.port.android.market

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eratw.port.android.SettingsLanguage
import com.eratw.port.android.market.MarketPackBuilder.DraftProblem
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.EratwText
import com.eratw.port.android.ui.EratwTextTone
import com.eratw.port.android.ui.design.ShellField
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
    /** 简介栏的占位提示（不写在标签里：标签要干净，超限错误才能读成「「简介」最多…」）。 */
    val hintSummary: String,
    /** 简介字数读数（{0} 已写字数、{1} 上限）。 */
    val summaryCountFormat: String,
    val fieldSourceUrl: String,
    val kindLabel: String,
    val kindHint: String,
    /** `kojo-pack` 的本地化标签（玩家几乎只发这一类包，2026-12-05 主人要求）。 */
    val kindKojoLabel: String,
    /** 许可标注的默认输入：新建包时预填；改版发布沿用旧清单里的原文。 */
    val defaultLicense: String,
    /** 页内分节标题：工坊整屏把表单拆成「包内文件 / 基本信息」两段，Dialog 时代没有这两条。 */
    val sectionFiles: String,
    val sectionBasics: String,
    /** 从旧包改版发布时的预填提示（{0} = 旧包显示名）。 */
    val prefillNoteFormat: String,
    val hintId: String,
    val hintVersion: String,
    val versionBumpedFormat: String,
    val hintLicense: String,
    val pickFiles: String,
    val rescanFiles: String,
    val filesChosenFormat: String,
    val filesMoreFormat: String,
    val noFiles: String,
    /** 选完之后读字节 / 解包的短句：这一段可能几秒，不给字就是「点了没反应」。 */
    val readingFiles: String,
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
    val problemModPackShape: String,
    val problemTotalTooBig: String,
    val problemZipTooBig: String,
    val problemBusy: String,
    val problemEndpointInvalid: String,
    val problemEndpointInsecure: String,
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

    /**
     * kind 的显示名：`kojo-pack` 给本地化标签，其余仍原样显示契约机器值。
     *
     * 与 [MarketCopy.kindName] 同一口径：发布面与市场面看到的是同一个名字。
     */
    fun kindName(kind: String): String =
        if (kind == MarketContract.KIND_KOJO) kindKojoLabel else kind

    companion object {
        fun of(lang: SettingsLanguage): MarketPublishCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        val ZH = MarketPublishCopy(
            lang = SettingsLanguage.ZH,
            title = "发布到市场",
            intro = "提交后会进入审核流程；审核通过后，其他玩家就能在市场中找到并下载。",
            fieldId = "包编号",
            fieldVersion = "版本号",
            fieldName = "显示名称",
            fieldAuthor = "署名",
            fieldLicense = "许可标注",
            fieldSummary = "简介",
            hintSummary = "可不填",
            summaryCountFormat = "{0} / {1} 字",
            fieldSourceUrl = "来源链接（可不填）",
            kindLabel = "包类型",
            kindHint = "口上包放口上脚本，字典包放词条或文本字典，模板包放模板工程，Mod 包放图片和音频等扩展内容。类型与内容不符可能无法通过审核。",
            kindKojoLabel = "口上包",
            defaultLicense = "参见原README",
            sectionFiles = "包内文件",
            sectionBasics = "基本信息",
            prefillNoteFormat = "已从「{0}」带入元数据，版本已 +1",
            hintId = "使用小写字母、数字、点、下划线或连字符，例如 my.example.pack。",
            hintVersion = "三段数字，例如 1.0.0。",
            versionBumpedFormat = "上一版为 {0}，这里已自动加 1。",
            hintLicense = "请照录原作者提供的许可说明，例如「禁止无名转载」。",
            pickFiles = "选择文件",
            rescanFiles = "重新选择",
            filesChosenFormat = "已选 {0} 个文件，共 {1}",
            filesMoreFormat = "…另有 {0} 个未列出",
            noFiles = "尚未选择文件。可以选择多个口上源文件，也可以选择一个已有的压缩包。",
            readingFiles = "正在读取所选文件…",
            submit = "上传并提交审核",
            uploading = "正在上传…",
            uploadingFormat = "正在上传（共 {0}）…",
            uploadingProgressFormat = "已上传 {0} / 共 {1}…",
            packing = "正在整理发布文件…",
            cancelling = "正在取消…",
            cancelUpload = "取消上传",
            cancelledTitle = "已取消",
            cancelledBody = "尚未上传任何内容。",
            doneTitle = "提交成功，等待审核",
            doneBody = "审核通过后，这一版本会显示在市场中；之后修改内容请提高版本号重新发布。",
            doneReusedBody = "这个版本已有待审核的申请，本次内容已合并到原申请中。",
            prPendingNote = "发布文件已暂存在服务器，有效期 30 天。",
            openPr = "查看审核进度",
            failedTitle = "这次没传上去",
            closeButton = "关闭",
            offlineNote = "当前安装包没有配置发布服务器，暂不支持一键上传。请使用正式版客户端重试。",
            problemBlankField = "「{0}」不能为空",
            problemControlChars = "「{0}」不能包含换行或控制字符",
            problemTooLong = "「{0}」最多 {1} 个字符（现在 {2} 个）",
            problemKind = "包类型不在可选范围内",
            problemId = "包编号只能用小写字母、数字、点、下划线、连字符（如 my.example.pack）",
            problemVersion = "版本号要写成 1.0.0 这样三段数字",
            problemSourceUrl = "来源链接必须使用 https:// 开头。",
            problemNoFiles = "还没有选择文件：至少要选一个文件",
            problemDuplicateFile = "同一个文件选了两次：{0}",
            problemPathInvalid = "文件路径不合规：{0}",
            problemModPackShape = "mod-pack（成品包）要求文件根目录有同名 .manifest 和 .erbm 两个文件，" +
                "且不含 .ERB/.ERH 源码。源码补丁请把包类型改为 kojo-pack。",
            problemTotalTooBig = "文件解压后的总大小为 {0}，超过上限 {1}。请拆分成多个包发布。",
            problemZipTooBig = "发布文件超过单次上传大小限制。请拆分成多个包，或删除不必要的大文件。",
            problemBusy = "上一次上传尚未结束，请等待完成后再试。",
            problemEndpointInvalid = "发布服务器地址无效，无法上传。",
            problemEndpointInsecure = "发布地址必须使用 HTTPS（本机测试地址除外），请更换安全地址。",
            problemNetwork = "上传过程中网络连接中断，请检查网络后重试。",
            problemServer = "发布服务器暂时无法使用，请稍后重试。",
            problemReceipt = "服务器没有返回完整的提交结果。请先到 GitHub 确认是否已经创建审核申请，避免重复提交。",
            problemHttp = "上传被拒（HTTP {0}）：{1}",
            problemVersionExists = "这个版本已经发布过。已发布的版本不能修改，请提高版本号后重新发布。",
            problemForbidden = "当前客户端的发布凭据无效，请更新到最新版后重试。",
            problemPublisherOffline = "发布服务尚未配置，这是维护端的问题，请稍后重试。",
            problemServerBusy = "发布服务器暂时无法使用，这是维护端的问题，请稍后重试。",
            problemManifestMismatch = "包内文件与填写的信息不一致：{0}",
            problemManifestInvalid = "包信息未通过服务器检查：{0}",
            problemPathRejected = "服务器拒绝了这个文件路径：{0}",
            problemContainerInvalid = "上传文件格式未通过服务器检查：{0}",
            problemReadFailed = "无法读取 {0}，文件可能已被移动或当前应用没有读取权限。",
            problemFileTooBig = "{0} 超过单个文件的大小限制 {1}",
            problemMultiZip = "一次只能发布一个压缩包；当前选择了 {0} 个。",
            problemMixedZip = "请不要同时选择压缩包和其他文件。可以只选一个压缩包，或只选择普通文件。",
            problemGeneric = "上传失败：{0}",
        )

        val EN = MarketPublishCopy(
            lang = SettingsLanguage.EN,
            title = "Publish to market",
            intro = "Submissions enter review; once approved, other players can find it in the " +
                "market and download it.",
            fieldId = "Package id",
            fieldVersion = "Version",
            fieldName = "Display name",
            fieldAuthor = "Author",
            fieldLicense = "License",
            fieldSummary = "Summary",
            hintSummary = "Optional",
            summaryCountFormat = "{0} / {1} chars",
            fieldSourceUrl = "Source URL (optional)",
            kindLabel = "Pack type",
            kindHint = "A Kojo pack (kojo-pack) holds kojo scripts, a dictionary pack (dict-pack) holds "
                + "entries or text dictionaries, a template pack (template-pack) holds a template project, "
                + "a Mod pack (mod-pack) holds images, audio and other add-on content. A type that does "
                + "not match the content may not pass review.",
            kindKojoLabel = "Kojo pack",
            defaultLicense = "See the original README",
            sectionFiles = "Files in this pack",
            sectionBasics = "Details",
            prefillNoteFormat = "Prefilled from \"{0}\"; version bumped by one",
            hintId = "lowercase, digits, dot, underscore, hyphen — e.g. my.example.pack",
            hintVersion = "Three numbers, e.g. 1.0.0",
            versionBumpedFormat = "Last published as {0}; bumped one step here",
            hintLicense = "As written by the original author, e.g. no reposts without credit",
            pickFiles = "Choose files",
            rescanFiles = "Choose again",
            filesChosenFormat = "{0} files selected, {1}",
            filesMoreFormat = "{0} more not listed",
            noFiles = "Nothing selected yet. Pick several .ERB / .ERH files, or an existing zip.",
            readingFiles = "Reading the selected files…",
            submit = "Upload for review",
            uploading = "Uploading…",
            uploadingFormat = "Uploading ({0} total)…",
            uploadingProgressFormat = "Uploaded {0} of {1}…",
            packing = "Packing…",
            cancelling = "Cancelling…",
            cancelUpload = "Cancel upload",
            cancelledTitle = "Cancelled",
            cancelledBody = "Nothing was uploaded.",
            doneTitle = "Submitted, awaiting review",
            doneBody = "Once approved, this version will appear in the market; to change the content " +
                "later, raise the version number and publish again.",
            doneReusedBody = "This version already had a review request pending; this upload was merged " +
                "into that request.",
            prPendingNote = "The publish files are staged on the server, valid for 30 days.",
            openPr = "View review progress",
            failedTitle = "Upload failed",
            closeButton = "Close",
            offlineNote = "This build has no server address configured, so one-tap upload is unavailable. " +
                "Try the release build.",
            problemBlankField = "field {0} cannot be empty",
            problemControlChars = "field {0} cannot contain line breaks or control characters",
            problemTooLong = "field {0} allows at most {1} characters (now {2})",
            problemKind = "Pack type is not one of the valid options",
            problemId = "Package id only allows lowercase letters, digits, dot, underscore, hyphen " +
                "(e.g. my.example.pack)",
            problemVersion = "Version must be three numbers, like 1.0.0",
            problemSourceUrl = "Source URL must start with https://",
            problemNoFiles = "No files selected: pick at least one file",
            problemDuplicateFile = "The same file was picked twice: {0}",
            problemPathInvalid = "File path is not allowed: {0}",
            problemModPackShape = "mod-pack requires a root-level .manifest and .erbm pair with the same name " +
                "and no .ERB/.ERH sources. Choose kojo-pack for source patches.",
            problemTotalTooBig = "Unpacked total {0} exceeds the limit {1}; split into several packs",
            problemZipTooBig = "Packed size exceeds the upload limit: split into several packs or drop large assets",
            problemBusy = "The previous upload is still running; please wait",
            problemEndpointInvalid = "The server address is invalid; upload is not possible",
            problemEndpointInsecure = "The publish address must use HTTPS (except local test " +
                "addresses). Please use a secure address.",
            problemNetwork = "Upload interrupted: check the network and try again",
            problemServer = "The server is temporarily unavailable; try again later",
            problemReceipt = "The server did not return a complete submission result. Before retrying, check "
                + "on GitHub whether a review request was already created, so you do not submit twice",
            problemHttp = "Upload refused (HTTP {0}): {1}",
            problemVersionExists = "This version is already published: published content is immutable; "
                + "bump the version",
            problemForbidden = "Credentials mismatch: update to the latest client and retry",
            problemPublisherOffline = "Publishing is not configured yet (maintainer side); try again later",
            problemServerBusy = "The publish server is unavailable for now; this is a maintainer-side issue, "
                + "try again later",
            problemManifestMismatch = "The files in the pack do not match the information you entered: {0}",
            problemManifestInvalid = "The pack information did not pass the server check: {0}",
            problemPathRejected = "The server rejected a file path: {0}",
            problemContainerInvalid = "The upload file format did not pass the server check: {0}",
            problemReadFailed = "Cannot read {0} (it may have been moved, or read permission is missing)",
            problemFileTooBig = "{0} exceeds the per-file limit {1}",
            problemMultiZip = "Only one zip per upload: you picked {0}",
            problemMixedZip = "Do not mix a zip with loose files: pick one zip, or only loose files",
            problemGeneric = "Upload failed: {0}",
        )

        val JA = MarketPublishCopy(
            lang = SettingsLanguage.JA,
            title = "マーケットへ公開",
            intro = "送信後はレビューに進み、承認されると他のプレイヤーがマーケットで見つけてダウンロードできます。",
            fieldId = "パッケージ ID",
            fieldVersion = "バージョン",
            fieldName = "表示名",
            fieldAuthor = "作者名",
            fieldLicense = "ライセンス表記",
            fieldSummary = "紹介",
            hintSummary = "任意",
            summaryCountFormat = "{0} / {1} 文字",
            fieldSourceUrl = "ソース URL（任意）",
            kindLabel = "パック種別",
            kindHint = "口上パック（kojo-pack）はゲームの口上スクリプト、辞書パック（dict-pack）は項目や文章の辞書、" +
                "テンプレートパック（template-pack）はテンプレート用の工程、Mod パック（mod-pack）は画像や音声などの" +
                "追加コンテンツ。種別と中身が一致しない場合、レビューを通過できないことがあります。",
            kindKojoLabel = "口上パック",
            defaultLicense = "元の README を参照",
            sectionFiles = "パック内のファイル",
            sectionBasics = "基本情報",
            prefillNoteFormat = "「{0}」から引き継ぎ、バージョンを +1 しました",
            hintId = "英小文字・数字・ドット・アンダースコア・ハイフン。例 my.example.pack",
            hintVersion = "三桁の数字。例 1.0.0",
            versionBumpedFormat = "前回は {0}。ここでは +1 済み",
            hintLicense = "原文のまま。例「無断転載禁止」",
            pickFiles = "ファイルを選ぶ",
            rescanFiles = "選び直す",
            filesChosenFormat = "{0} 件選択、合計 {1}",
            filesMoreFormat = "ほか {0} 件は省略",
            noFiles = "まだ何も選ばれていません。.ERB / .ERH を複数、または既存の zip を選べます。",
            readingFiles = "選んだファイルを読み込んでいます…",
            submit = "送信してレビューへ",
            uploading = "送信中…",
            uploadingFormat = "送信中（合計 {0}）…",
            uploadingProgressFormat = "{0} / {1} 送信済み…",
            packing = "パック中…",
            cancelling = "中止中…",
            cancelUpload = "送信を中止",
            cancelledTitle = "中止しました",
            cancelledBody = "何も送信していません。",
            doneTitle = "送信しました（レビュー待ち）",
            doneBody = "承認されると、このバージョンがマーケットに表示されます。" +
                "後で内容を変更する場合は、バージョンを上げてから再公開してください。",
            doneReusedBody = "このバージョンには既にレビュー待ちの申請があり、今回の内容はそちらに統合されました。",
            prPendingNote = "公開ファイルはサーバーに一時保存され、有効期間は 30 日間です。",
            openPr = "レビューの状況を見る",
            failedTitle = "送信できませんでした",
            closeButton = "閉じる",
            offlineNote = "このビルドにサーバーアドレスが設定されていないため、ワンタップ送信は使えません。正式版でお試しください。",
            problemBlankField = "「{0}」は空にできません",
            problemControlChars = "「{0}」に改行や制御文字は使えません",
            problemTooLong = "「{0}」は最大 {1} 文字です（現在 {2} 文字）",
            problemKind = "パック種別が不正です",
            problemId = "パッケージ ID は英小文字・数字・ドット・アンダースコア・ハイフンのみ（例 my.example.pack）",
            problemVersion = "バージョンは 1.0.0 のような三桁の数字で",
            problemSourceUrl = "ソース URL は https:// で始まる必要があります",
            problemNoFiles = "ファイルが未選択です：少なくとも 1 つ選んでください",
            problemDuplicateFile = "同じファイルが 2 回選ばれています：{0}",
            problemPathInvalid = "ファイルパスが不正：{0}",
            problemModPackShape = "mod-pack（成品パッケージ）はルートに同名の .manifest と .erbm の2ファイルが必要で、" +
                ".ERB/.ERH ソースを含めません。ソース配布は kojo-pack を選んでください。",
            problemTotalTooBig = "展開後合計 {0} は上限 {1} を超えます。複数のパックに分けてください",
            problemZipTooBig = "パック後のサイズがアップロード上限を超えました：分割するか大きな素材を外してください",
            problemBusy = "前の送信がまだ終わっていません。お待ちください",
            problemEndpointInvalid = "サーバーアドレスが不正なため送信できません",
            problemEndpointInsecure = "送信先は HTTPS である必要があります（ローカルテスト用アドレスを除く）。安全なアドレスに変更してください。",
            problemNetwork = "送信が中断されました：ネットワークを確認して再試行してください",
            problemServer = "サーバーが一時的に利用できません。後でお試しください",
            problemReceipt = "サーバーから完全な送信結果が返されませんでした。二重に送信しないよう、再試行の前に " +
                "GitHub でレビュー申請が作成済みかどうかをご確認ください",
            problemHttp = "送信を拒否されました（HTTP {0}）：{1}",
            problemVersionExists = "このバージョンは既に公開済みです：公開済み内容は不変。バージョンを上げてください",
            problemForbidden = "認証情報が一致しません：最新版クライアントで再試行してください",
            problemPublisherOffline = "公開チャネルが未設定です（管理者側の設定）。後でお試しください",
            problemServerBusy = "公開サーバーが一時的に利用できません（メンテナンス側の問題です）。後でお試しください",
            problemManifestMismatch = "パック内のファイルが入力した情報と一致しません：{0}",
            problemManifestInvalid = "パック情報がサーバーのチェックを通過しませんでした：{0}",
            problemPathRejected = "サーバーがファイルパスを拒否しました：{0}",
            problemContainerInvalid = "アップロードファイルの形式がサーバーのチェックを通過しませんでした：{0}",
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
internal class PublishForm(
    prefill: MarketPackBuilder.Draft?,
    /**
     * 许可标注的默认输入（当前语言的 [MarketPublishCopy.defaultLicense]）：
     * 新建包时省掉一栏必填；改版发布仍以旧清单原文为准。
     */
    defaultLicense: String,
) {
    var id by mutableStateOf(prefill?.id.orEmpty())
    var version by mutableStateOf(prefill?.version?.let(::bumpedPatch) ?: DEFAULT_VERSION)
    var name by mutableStateOf(prefill?.name.orEmpty())
    var author by mutableStateOf(prefill?.author.orEmpty())
    var license by mutableStateOf(
        prefill?.license?.takeIf { it.isNotBlank() } ?: defaultLicense,
    )
    var summary by mutableStateOf(prefill?.summary.orEmpty())
    var sourceUrl by mutableStateOf(prefill?.sourceUrl.orEmpty())

    /**
     * 包类型：预填沿用清单声明；新建默认口上包（最常见的发布物）。
     *
     * 只认 [MarketContract.PUBLISH_KINDS] 四项——官方资源包（KIND_RESOURCE）是只下载不上传的
     * 第五种 kind，即使有人构造出它的预填草稿，这里也当场归一回口上包，不让它进发布面。
     */
    var kind by mutableStateOf(
        prefill?.kind?.takeIf { it in MarketContract.PUBLISH_KINDS } ?: MarketContract.KIND_KOJO,
    )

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
        // kind 归一到可上传四项的单点：form.kind 被外部改写成资源包时也产不出资源包草稿。
        kind = kind.takeIf { it in MarketContract.PUBLISH_KINDS } ?: MarketContract.KIND_KOJO,
        summary = summary.trim().ifBlank { null },
        sourceUrl = sourceUrl.trim().ifBlank { null },
    )
}

/** 该栏是否命中第一条问题；命中返回 [fieldError]，否则 null（不发红）。 */
internal fun errorText(
    fieldError: String?,
    errorField: MarketPackBuilder.DraftProblem.Field?,
    mine: MarketPackBuilder.DraftProblem.Field,
): String? = if (fieldError != null && errorField == mine) fieldError else null

/** 已选文件：空选说明能选什么；有选包进一块内嵌面板（读数 + 前几个文件名与体积，再多就数一下）。 */
@Composable
internal fun PublishFilesBlock(copy: MarketPublishCopy, files: List<MarketPackBuilder.SourceFile>) {
    if (files.isEmpty()) {
        EratwText(text = copy.noFiles, tone = EratwTextTone.MUTED)
        return
    }
    InsetPanel {
        val total = MarketContract.humanBytes(files.sumOf { it.bytes.size.toLong() })
        EratwText(text = copy.fill(copy.filesChosenFormat, files.size, total), tone = EratwTextTone.NOTE)
        Spacer(Modifier.height(ShellSpace.DialogRowGap / 2))
        // 文件名左对齐、体积右对齐成一列：作者要核的是「这几件里哪件特别大」，一串纯路径读不出来。
        files.take(FILE_PREVIEW_MAX).forEach { f ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "· ${f.path}",
                    color = EratwInk.textMuted(),
                    style = ShellType.Label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = MarketContract.humanBytes(f.bytes.size.toLong()),
                    color = EratwInk.textDim(),
                    style = ShellType.Label,
                    maxLines = 1,
                )
            }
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
internal fun PublishResultBlock(copy: MarketPublishCopy, state: MarketPublishState) {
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
    // 左色带按面板实际高度自绘，不用 `height(IntrinsicSize.Min)`：结果面板位于 verticalScroll
    // 的 Column 内，内在高度按 minWidth=0 量（每个字独占一行），失败文案一长就会顶穿 Compose
    // 262143px 的约束上限（真机 0.2.486 崩溃 `ca3cc3bd` 同型，SettingsActivity/ModImportUi 已
    // 按同法消除）。
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ShellShape.Inset)
            .background(EratwInk.panelAlt())
            .border(ShellSpace.Hairline, ShellTint.hairline(rule), ShellShape.Inset)
            .drawBehind {
                drawRect(rule, size = Size(ShellSpace.AccentBar.toPx(), size.height))
            },
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(
                    start = ShellSpace.AccentBar + ShellSpace.CardVertical,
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
internal fun InsetPanel(content: @Composable ColumnScope.() -> Unit) {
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

@Composable
@Suppress("LongParameterList")
internal fun PublishField(
    label: String,
    value: String,
    hint: String,
    enabled: Boolean,
    keyboard: KeyboardType = KeyboardType.Text,
    error: String? = null,
    /** 常驻辅助行（如简介字数计）；[error] 同时存在时两条都显示，错误在上。 */
    supporting: String? = null,
    /** 辅助行是否转警示色（简介超限时字数计的读数先变红，不必等提交）。 */
    supportingWarn: Boolean = false,
    modifier: Modifier = Modifier,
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
        supportingText = if (error == null && supporting == null) {
            null
        } else {
            {
                Column {
                    error?.let { msg ->
                        EratwText(text = msg, tone = EratwTextTone.MUTED, colorOverride = EratwInk.warn())
                    }
                    supporting?.let { msg ->
                        EratwText(
                            text = msg,
                            tone = EratwTextTone.MUTED,
                            colorOverride = if (supportingWarn) EratwInk.warn() else null,
                        )
                    }
                }
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboard,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
        ),
        modifier = modifier.fillMaxWidth().padding(bottom = FIELD_GAP),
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
