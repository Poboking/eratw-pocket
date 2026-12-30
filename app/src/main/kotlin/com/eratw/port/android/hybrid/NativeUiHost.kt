package com.eratw.port.android.hybrid

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eratw.port.android.NativeUiCopy
import com.eratw.port.android.UiPrefs
import com.kotera.port.core.host.NativeUiRequest
import com.kotera.port.core.host.NativeUiResult

/**
 * 一块原生屏的「按钮语义」。
 *
 * 只描述「点确认/取消分别回投什么」，玩家可见的字**不在这里**（归 [NativeUiCopy]，
 * 按设置语言单路取一次）；真正的绘制在 [NativeUiHost] 的通用骨架里，新屏只需在
 * [NativeUiScreens] 登记一个 spec，不必再写一份 Compose。
 */
class NativeUiScreenSpec(
    val screenId: String,
    /** 点确认：返回回投给 VM 的结果。 */
    val confirm: (NativeUiRequest) -> NativeUiResult,
    /** 点取消：返回回投给 VM 的结果（缺省 FAILED，不写出参）。 */
    val cancel: (NativeUiRequest) -> NativeUiResult = { NativeUiResult(NativeUiResult.FAILED) },
)

/**
 * C 档内置原生屏注册表。
 *
 * 只放**引擎/移植自用**的屏（调试回显之类），不承接语料或 mod 的自定义表单 —— 那属于
 * 声明式节点面。未知屏一律不画节点并在调用点回 FAILED（见 [NativeUiHost]）。
 */
object NativeUiScreens {
    /**
     * 回显屏：确认回 OK + intArg，取消回 FAILED。
     *
     * 语义对齐 CALLSHARP 的原生方法出参口径（accepted 才写出参），因此确认是唯一会把
     * intArg 原样带回去的分支。
     */
    val ECHO: NativeUiScreenSpec = NativeUiScreenSpec(
        screenId = "ECHO",
        confirm = { request -> NativeUiResult(NativeUiResult.OK, request.intArg) },
    )

    private val all: List<NativeUiScreenSpec> = listOf(ECHO)

    /** 按 screenId 取屏（大小写不敏感）；未登记返回 null。 */
    fun resolve(screenId: String): NativeUiScreenSpec? =
        all.firstOrNull { it.screenId.equals(screenId, ignoreCase = true) }
}

/**
 * C 档宿主 UI 覆盖层：把 [NativeUiGate] 的在途请求画成一块模态卡片。
 *
 * 四条硬约束：
 * 1. 渲染闸 = [enabled] && pending != null；关态或空请求一律不画（也绝不残留半张卡）。
 * 2. 未知屏不画节点，只在首次见到时回投 FAILED，把 VM 从等待里放出来。
 * 3. 所有回投都走 [NativeUiGate.complete]（幂等），不在 UI 里自己判断超时。
 * 4. 玩家可见的字全部来自 [NativeUiCopy]，本文件不许出现内联文案（AGENTS 文案表约定 §6）。
 */
@Composable
fun NativeUiHost(gate: NativeUiGate, enabled: Boolean, modifier: Modifier = Modifier) {
    LaunchedEffect(gate, enabled) { gate.setEnabled(enabled) }
    DisposableEffect(gate) {
        onDispose { gate.setEnabled(false) }
    }
    val context = LocalContext.current
    val copy = remember(context) { NativeUiCopy.of(UiPrefs.settingsLanguage(context)) }
    val pending by gate.pending.collectAsState()
    val request = pending
    if (!enabled || request == null) return
    val spec = NativeUiScreens.resolve(request.screenId)
    if (spec == null) {
        LaunchedEffect(gate, request.screenId) { gate.complete(NativeUiResult(NativeUiResult.FAILED)) }
        return
    }
    Box(
        modifier = modifier.fillMaxSize().background(SCRIM),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.widthIn(max = 420.dp).padding(24.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = copy.nativeUiTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = describe(request),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = { gate.complete(spec.cancel(request)) }) {
                        Text(copy.nativeUiCancel)
                    }
                    TextButton(onClick = { gate.complete(spec.confirm(request)) }) {
                        Text(copy.nativeUiConfirm)
                    }
                }
            }
        }
    }
}

private const val SCRIM_ARGB = 0x99000000
private val SCRIM = Color(SCRIM_ARGB)

/** 诊断面读数（screenId / 实参）：调试用，不进玩家文案表。 */
private fun describe(request: NativeUiRequest): String {
    val builder = StringBuilder()
    builder.append("screen = ").append(request.screenId)
    builder.append("\nintArg = ").append(request.intArg)
    if (request.strArg.isNotEmpty()) builder.append("\nstrArg = ").append(request.strArg)
    builder.append("\npkg = ").append(request.packageId.ifEmpty { "ere" })
    return builder.toString()
}
