package com.eratw.port.android.market

import com.eratw.port.android.market.MarketPackBuilder.DraftProblem

/**
 * 发布面拒因 → 三语人话的映射面（纯函数，无 Compose 依赖，定向单测穷尽）。
 *
 * 从 MarketPublishUi.kt 拆出来的理由：那边是组件与状态机，这边是封闭集到模板的查表；
 * 混在一个文件里会把两边的「为什么改」搅在一起（调 UI 动那边、加拒因动这边）。
 *
 * 两张封闭码表：
 * - 打包判定的 DraftProblem.Reason（客户端细档，比 Worker 码细一档，专供话术选型）
 *   → [problemText]；
 * - 上传回执的 `code`（PublishCodes + 端点侧封闭码 + 读侧自产码）→ [failedText]。
 * 未知码一律回退 generic 槽（显示判定层原话），不崩不空串——EN/JA 作者此时看到中文兜底，
 * 好过看到一句用错误语言现编的话术。
 */

/**
 * 打包判定层的问题 → 当前语言人话（纯函数，定向单测可穷尽）。
 * [MarketPackBuilder.DraftProblem.reason] 是客户端自己的细档（比 Worker 码细一档，专供话术选型），
 * `code` 仍与 Worker 对齐。未知 reason 回退中文 detail——EN/JA 作者此时看到中文，
 * 好过看到一句错误语言编造的话术。
 */
internal fun problemText(
    copy: MarketPublishCopy,
    problem: MarketPackBuilder.DraftProblem,
): String = when (problem.reason) {
    MarketPackBuilder.DraftProblem.Reason.KIND -> copy.problemKind
    MarketPackBuilder.DraftProblem.Reason.ID -> copy.problemId
    MarketPackBuilder.DraftProblem.Reason.VERSION -> copy.problemVersion
    MarketPackBuilder.DraftProblem.Reason.BLANK -> copy.fill(copy.problemBlankField, fieldLabel(copy, problem.field))
    DraftProblem.Reason.CONTROL_CHARS -> copy.fill(copy.problemControlChars, fieldLabel(copy, problem.field))
    MarketPackBuilder.DraftProblem.Reason.TOO_LONG -> copy.fill(
        copy.problemTooLong,
        fieldLabel(copy, problem.field),
        problem.args.getOrElse(0) { "" },
        problem.args.getOrElse(1) { "" },
    )
    MarketPackBuilder.DraftProblem.Reason.SOURCE_URL -> copy.problemSourceUrl
    MarketPackBuilder.DraftProblem.Reason.FILES_EMPTY -> copy.problemNoFiles
    DraftProblem.Reason.DUPLICATE -> copy.fill(copy.problemDuplicateFile, problem.args.getOrElse(0) { "" })
    MarketPackBuilder.DraftProblem.Reason.PATH -> copy.fill(copy.problemPathInvalid, problem.args.getOrElse(0) { "" })
    MarketPackBuilder.DraftProblem.Reason.TOTAL_TOO_BIG -> copy.fill(
        copy.problemTotalTooBig,
        problem.args.getOrElse(0) { "" },
        problem.args.getOrElse(1) { "" },
    )
    MarketPackBuilder.DraftProblem.Reason.MOD_PACK_SHAPE -> copy.problemModPackShape
}

/** 失败回执的拒因码 → 当前语言人话（纯函数）。[code] 为 null 或不在映射内回退 [fallback]。 */
internal fun failedText(
    copy: MarketPublishCopy,
    code: String?,
    args: List<String>,
    fallback: String,
): String = failedTextForChannel(copy, code, args)
    ?: failedTextForEndpoint(copy, code, fallback)
    ?: failedTextForReadSide(copy, code, args, fallback)
    ?: copy.fill(copy.problemGeneric, fallback)

/** 通道前置拒因（本地三道闸，[PublishCodes] 封闭集）；不认的码回 null 交给下一段。 */
private fun failedTextForChannel(copy: MarketPublishCopy, code: String?, args: List<String>): String? {
    val a0 = args.getOrElse(0) { "" }
    val a1 = args.getOrElse(1) { "" }
    return when (code) {
        // 通道未启用与凭据缺失同语义：换正式版客户端。
        PublishCodes.CHANNEL_DISABLED, PublishCodes.CREDENTIAL_MISSING -> copy.offlineNote
        PublishCodes.BUSY -> copy.problemBusy
        PublishCodes.ZIP_TOO_BIG -> copy.problemZipTooBig
        PublishCodes.ENDPOINT_INVALID -> copy.problemEndpointInvalid
        PublishCodes.ENDPOINT_INSECURE -> copy.problemEndpointInsecure
        PublishCodes.NETWORK -> copy.problemNetwork
        PublishCodes.SERVER_UNAVAILABLE -> copy.problemServer
        PublishCodes.RECEIPT_INCOMPLETE -> copy.problemReceipt
        PublishCodes.HTTP_ERROR -> copy.fill(copy.problemHttp, a0, a1)
        else -> null
    }
}

/** 端点侧封闭码（与 Worker `rejected.code` 逐字同值）；不认的码回 null。 */
private fun failedTextForEndpoint(copy: MarketPublishCopy, code: String?, fallback: String): String? = when (code) {
    "version-exists" -> copy.problemVersionExists
    "forbidden" -> copy.problemForbidden
    "publisher-offline" -> copy.problemPublisherOffline
    "registry-unavailable", "registry-error", "storage-unavailable", "storage-failed", "pr-failed" ->
        copy.problemServerBusy
    "manifest-mismatch" -> copy.fill(copy.problemManifestMismatch, fallback)
    "manifest-invalid", "manifest-missing", "manifest-unreadable" -> copy.fill(copy.problemManifestInvalid, fallback)
    "path-invalid", "path-traversal" -> copy.fill(copy.problemPathRejected, fallback)
    "zip-invalid", "zip-empty", "too-many-entries", "unpacked-too-big",
    "container-digest", "length-required", "body-unreadable",
    -> copy.fill(copy.problemContainerInvalid, fallback)
    else -> null
}

/** 读侧（SAF 选取 / 解包 / 打包判定）客户端自产码；不认的码回 null。 */
private fun failedTextForReadSide(
    copy: MarketPublishCopy,
    code: String?,
    args: List<String>,
    fallback: String,
): String? {
    val a0 = args.getOrElse(0) { "" }
    val a1 = args.getOrElse(1) { "" }
    return when (code) {
        "read-failed" -> copy.fill(copy.problemReadFailed, a0)
        "file-too-big" -> copy.fill(copy.problemFileTooBig, a0, a1)
        "multi-zip" -> copy.fill(copy.problemMultiZip, a0)
        "mixed-zip" -> copy.problemMixedZip
        "total-too-big" -> copy.fill(copy.problemTotalTooBig, a0, a1)
        // 这三类读侧码的模板带 {0}，兜底灌判定层原话（中文明细），不留空槽上屏。
        "zip-no-content" -> copy.fill(copy.problemContainerInvalid, fallback)
        // 解包期的容器畸形（截断 / 加密 / 压缩法不认识 / 本地头不互指）：对人只有一句
        // 「这个压缩包读不动」，明细留给兜底串。
        "extract-failed" -> copy.fill(copy.problemContainerInvalid, fallback)
        "manifest-too-big" -> copy.fill(copy.problemManifestInvalid, fallback)
        "file-duplicate" -> copy.fill(copy.problemDuplicateFile, fallback)
        else -> null
    }
}

/** 栏位标签（problem 模板的 {0}）：复用表单既有的三语标签，不另开一张词表。 */
private fun fieldLabel(
    copy: MarketPublishCopy,
    field: MarketPackBuilder.DraftProblem.Field?,
): String = when (field) {
    MarketPackBuilder.DraftProblem.Field.KIND -> copy.kindLabel
    MarketPackBuilder.DraftProblem.Field.ID -> copy.fieldId
    MarketPackBuilder.DraftProblem.Field.VERSION -> copy.fieldVersion
    MarketPackBuilder.DraftProblem.Field.NAME -> copy.fieldName
    MarketPackBuilder.DraftProblem.Field.AUTHOR -> copy.fieldAuthor
    MarketPackBuilder.DraftProblem.Field.LICENSE -> copy.fieldLicense
    MarketPackBuilder.DraftProblem.Field.SUMMARY -> copy.fieldSummary
    MarketPackBuilder.DraftProblem.Field.SOURCE_URL -> copy.fieldSourceUrl
    null -> ""
}
