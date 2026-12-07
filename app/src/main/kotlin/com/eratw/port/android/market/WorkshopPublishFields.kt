package com.eratw.port.android.market

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.eratw.port.android.market.MarketPackBuilder.DraftProblem

/**
 * 发布表单的元数据字段（WORKSHOP-2）。单独一件的理由是「版面」与「流程」分开：
 * 页面只管三段怎么排，字段组只管每个栏位长什么样、错误钉在哪一栏。
 *
 * 顺序 = `pack.json` 的字段顺序，也是作者填表的自然顺序：先是谁的包（名称 / 署名），
 * 再是机器标识（编号 / 版本），最后是可选信息（许可 / 来源 / 简介）。
 * 宽屏（≥ [PUBLISH_TWO_COLUMN_MIN]）两列并排，窄屏一列到底——同一个字段组，不是两套表单。
 */
@Composable
internal fun PublishFieldGrid(
    copy: MarketPublishCopy,
    form: PublishForm,
    busy: Boolean,
    fieldError: String?,
    errorField: DraftProblem.Field?,
) {
    val issue = FieldIssue(fieldError, errorField)
    BoxWithConstraints {
        val twoColumns = maxWidth >= PUBLISH_TWO_COLUMN_MIN
        // 必须收进 Column：Box 的子项都叠在同一角，字段组直接并列会互相压字。
        // 组间距跟 FieldPair 的列间距取同一档（10dp），宽窄屏读起来是同一种呼吸。
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            IdentityFields(copy, form, busy, twoColumns, issue)
            MachineFields(copy, form, busy, twoColumns, issue)
            MetaFields(copy, form, busy, twoColumns, issue)
            PublishField(
                label = copy.fieldSummary,
                value = form.summary,
                hint = copy.hintSummary,
                enabled = !busy,
                error = errorText(issue.message, issue.field, DraftProblem.Field.SUMMARY),
                // 500 字上限是硬闸，光靠提交后的报错太晚：字数计常驻在栏下，超了先变红。
                supporting = copy.fill(
                    copy.summaryCountFormat,
                    form.summary.length,
                    MarketDraftCheck.MAX_SUMMARY_CHARS,
                ),
                supportingWarn = form.summary.length > MarketDraftCheck.MAX_SUMMARY_CHARS,
            ) { form.summary = it }
        }
    }
}

/** 第一条问题的「人话 + 栏位」：两个值总是一起出现，合成一枚进函数，调用点不用各背两份。 */
private class FieldIssue(val message: String?, val field: DraftProblem.Field?)

/** 第一组：显示名与署名（玩家在列表里看到的那两行）。 */
@Composable
private fun IdentityFields(
    copy: MarketPublishCopy,
    form: PublishForm,
    busy: Boolean,
    twoColumns: Boolean,
    issue: FieldIssue,
) {
    FieldPair(
        twoColumns = twoColumns,
        first = { slot ->
            PublishField(
                label = copy.fieldName,
                value = form.name,
                hint = "",
                enabled = !busy,
                error = errorText(issue.message, issue.field, DraftProblem.Field.NAME),
                modifier = slot,
            ) { form.name = it }
        },
        second = { slot ->
            PublishField(
                label = copy.fieldAuthor,
                value = form.author,
                hint = "",
                enabled = !busy,
                error = errorText(issue.message, issue.field, DraftProblem.Field.AUTHOR),
                modifier = slot,
            ) { form.author = it }
        },
    )
}

/** 第二组：包编号与版本号（改版重发时版本栏会带「上一版 +1」提示）。 */
@Composable
private fun MachineFields(
    copy: MarketPublishCopy,
    form: PublishForm,
    busy: Boolean,
    twoColumns: Boolean,
    issue: FieldIssue,
) {
    val versionHint = form.previousVersion
        ?.let { copy.fill(copy.versionBumpedFormat, it) }
        ?: copy.hintVersion
    FieldPair(
        twoColumns = twoColumns,
        first = { slot ->
            PublishField(
                label = copy.fieldId,
                value = form.id,
                hint = copy.hintId,
                enabled = !busy,
                error = errorText(issue.message, issue.field, DraftProblem.Field.ID),
                modifier = slot,
            ) { form.id = it }
        },
        second = { slot ->
            PublishField(
                label = copy.fieldVersion,
                value = form.version,
                hint = versionHint,
                enabled = !busy,
                keyboard = KeyboardType.Decimal,
                error = errorText(issue.message, issue.field, DraftProblem.Field.VERSION),
                modifier = slot,
            ) { form.version = it }
        },
    )
}

/** 第三组：许可与来源（都可空；来源只收 https://）。 */
@Composable
private fun MetaFields(
    copy: MarketPublishCopy,
    form: PublishForm,
    busy: Boolean,
    twoColumns: Boolean,
    issue: FieldIssue,
) {
    FieldPair(
        twoColumns = twoColumns,
        first = { slot ->
            PublishField(
                label = copy.fieldLicense,
                value = form.license,
                hint = copy.hintLicense,
                enabled = !busy,
                error = errorText(issue.message, issue.field, DraftProblem.Field.LICENSE),
                modifier = slot,
            ) { form.license = it }
        },
        second = { slot ->
            PublishField(
                label = copy.fieldSourceUrl,
                value = form.sourceUrl,
                hint = "",
                enabled = !busy,
                error = errorText(issue.message, issue.field, DraftProblem.Field.SOURCE_URL),
                modifier = slot,
            ) { form.sourceUrl = it }
        },
    )
}

/** 一对字段槽：宽屏并排、窄屏上下；槽位只决定宽度，字段本身仍由 [PublishField] 统一画。 */
@Composable
private fun FieldPair(
    twoColumns: Boolean,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (twoColumns) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { first(Modifier.fillMaxWidth()) }
            Box(Modifier.weight(1f)) { second(Modifier.fillMaxWidth()) }
        }
    } else {
        first(Modifier.fillMaxWidth())
        second(Modifier.fillMaxWidth())
    }
}

/** 两列字段的分界：低于这一档，两列各剩不到 150dp，中文标签已开始折行。 */
private val PUBLISH_TWO_COLUMN_MIN = 500.dp
