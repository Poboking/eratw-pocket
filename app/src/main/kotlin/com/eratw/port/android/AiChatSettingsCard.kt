package com.eratw.port.android

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ui.design.ShellButton
import com.eratw.port.android.ui.design.ShellField
import com.eratw.port.android.ui.design.ShellFilterChip
import com.eratw.port.android.ui.design.ShellShape
import com.eratw.port.android.ui.design.ShellSpace
import com.eratw.port.android.ui.design.ShellType
import com.eratw.port.core.compat.NativePluginDescriptor
import com.eratw.port.core.policy.NativePluginAssembly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AI 对话插件的配置面（**插件专属 UI，不进设置页骨架**）。
 *
 * 由 [PluginConfigPanels] 按清单 id 分派；跨回收的可变状态经 [PluginPanelHost] 从屏级传入
 * （卡滚出视口会被懒加载网格回收，卡内 `remember` 必丢）。
 *
 * 傻瓜化设计（2026-12-02）：玩家只需「选服务商 → 粘贴密钥 → 测试连接」三步。
 * - 服务商用 [ShellFilterChip] 一排列出（[AiChatPresets]），点一下自动填端点与常用模型名；
 * - 端点 / 模型仍可手改（自定义服务商走「自定义」档）；
 * - 「测试连接」在 IO 线程发一条极短请求，成功/失败就地显示，不用进游戏试错；
 * - 每次改动都 [AiChatPrefs.publishToRuntime]，适配器下一拍取到新值 —— **无需重开一局**；
 * - 底部给游戏内操作指引（行动列表里的 AI 对话按钮），否则玩家不知道去哪触发。
 *
 * 字段表来自清单 [NativePluginAssembly.configFieldsOf]，API 21/22 没有安全存储时整段
 * 只显示「需要 Android 6.0+」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiChatSettingsCard(
    plugin: NativePluginDescriptor,
    lang: SettingsLanguage,
    host: PluginPanelHost,
    scope: CoroutineScope,
) {
    val copy = AiChatCopy.of(lang)
    val state = host.state(plugin.id) { AiChatCardState() }
    val context = LocalContext.current
    var endpoint by remember { mutableStateOf(AiChatPrefs.endpoint(context)) }
    var model by remember { mutableStateOf(AiChatPrefs.model(context)) }
    var promptExtra by remember { mutableStateOf(AiChatPrefs.promptExtra(context)) }
    var preset by remember { mutableStateOf(AiChatPresets.match(endpoint)) }

    // 只读探测「已存密钥还能不能解开」：卡每次进入组合探一次（滚回来也会重探）。
    // 读不出来 ≠ 没填过 —— 不提示的话玩家看到空输入框只会以为自己没保存，然后再也连不上。
    // READABLE 则挂上常驻「已存一把密钥」指示：输入面永不回显，空框是稳态，必须显式告诉
    // 玩家「有钥匙在后面」，否则每次回到设置页都重演一遍「我的 key 呢」（2026-12-03 实测反馈）。
    AiChatKeyStateProbe(context, state)

    // 字段表来自清单（不是硬编码三个字段）：清单加字段时这里会自动多一个输入位。
    // 展示序 = 玩家操作流（选服务商 → 端点 → 模型 → 粘密钥），清单声明序只是身份序，
    // 渲染前重排不改语义。当前渲染 when 只支持 endpoint/model/apiKey 三支；清单新增的未认识
    // id 暂不渲染（通用只读/可编辑兜底行待扩展配置域统一组件，见 F-app-09 台账），此处不承诺「不丢」。
    val fields = remember(plugin.id) {
        val presentOrder = listOf("endpoint", "model", "apiKey")
        NativePluginAssembly.configFieldsOf(plugin)
            .sortedBy { field -> presentOrder.indexOf(field.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    // 分区骨架走扩展插件共用资产（EXT-PLUGIN-UI）：所有扩展卡同一套标题/说明排版。
    ExtensionSection(title = copy.configTitle, hint = copy.configIntro)
    if (!AiChatSecrets.supported) {
        Text(text = copy.needsAndroid6, color = UiColors.Warn, style = ShellType.Label)
        return
    }
    AiChatPresetChips(copy = copy, preset = preset) { candidate ->
        preset = candidate
        if (!candidate.custom) {
            // 预设档一键填端点 + 常用模型；自定义档保留玩家已填内容。
            endpoint = candidate.endpoint
            model = candidate.model
            AiChatPrefs.setEndpoint(context, candidate.endpoint)
            AiChatPrefs.setModel(context, candidate.model)
            AiChatPrefs.publishToRuntime(context)
        }
    }
    fields.forEach { field ->
        when (field.id) {
            "endpoint" -> {
                AiChatTextField(copy.fieldLabel(field.id), endpoint) {
                    endpoint = it
                    AiChatPrefs.setEndpoint(context, it)
                    AiChatPrefs.publishToRuntime(context)
                    preset = AiChatPresets.match(it)
                }
                // 自定义档最常见的错是只填 base（漏 /v1/chat/completions）⇒ 服务商回 404，
                // 玩家却以为是密钥问题。把正确形状直接写在输入框下面。
                Text(
                    text = copy.endpointHint,
                    color = UiColors.TextDim,
                    style = ShellType.Caption,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            "model" -> AiChatTextField(copy.fieldLabel(field.id), model) {
                model = it
                AiChatPrefs.setModel(context, it)
                AiChatPrefs.publishToRuntime(context)
            }
            "apiKey" -> AiChatApiKeySection(copy, context, state, scope)
        }
    }
    // 自定义提示词是移植版扩展项（语料契约里没有，不在清单 configFields 里）：
    // 挂在凭据字段之后、「测试连接」之前 —— 属于「想调再调」的可选项。
    AiChatPromptSection(copy, promptExtra) {
        promptExtra = it
        AiChatPrefs.setPromptExtra(context, it)
        // 明文 prefs 读写 + 快照发布，代价与端点/模型逐键回调同量级。
        AiChatPrefs.publishToRuntime(context)
    }
    // 测试连接读的是**输入框里的现值**（草稿密钥当场落盘），不要求玩家先点「保存密钥」：
    // 「填完 → 测试」是玩家的自然顺序，多一步就多一处静默失败（2026-12-03 实测反馈）。
    AiChatTestRow(copy, context, state, scope)
    Spacer(Modifier.height(8.dp))
    Text(text = copy.inGameHint, color = UiColors.TextDim, style = ShellType.Caption)
}

/**
 * 进入组合时探测一次已存密钥的状态（UNREADABLE 挂红字 / READABLE 点亮常驻「已存」指示）。
 * Keystore 解密放在 IO：首次生成密钥在低端机上可达百毫秒级，不该压在主线程。
 * 独立成段只为把 [AiChatSettingsCard] 压回 detekt 的 LongMethod 阈内 —— 探测语义没变。
 */
@Composable
private fun AiChatKeyStateProbe(context: Context, state: AiChatCardState) {
    LaunchedEffect(Unit) {
        val keyState = withContext(Dispatchers.IO) { AiChatSecrets.readState(context) }
        state.keyUnreadable = keyState == AiChatSecrets.KeyState.UNREADABLE
        state.keyStored = keyState == AiChatSecrets.KeyState.READABLE
    }
}

/**
 * 服务商预设一排 chip（自定义永远最后）。
 *
 * 单独抽出来是因为 [AiChatSettingsCard] 已经顶到 detekt 的 LongMethod 阈：预设段有 20 行、
 * 纯粹的「展示 + 回调」，留在大函数里只会挤占真正需要一眼读完的配置面。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiChatPresetChips(
    copy: AiChatCopy,
    preset: AiChatPreset,
    onPick: (AiChatPreset) -> Unit,
) {
    Text(
        text = copy.presetLabel,
        color = UiColors.TextDim,
        style = ShellType.Caption,
        modifier = Modifier.padding(top = 6.dp),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AiChatPresets.ALL.forEach { candidate ->
            ShellFilterChip(
                text = if (candidate.custom) copy.presetCustom else candidate.label,
                selected = preset.id == candidate.id,
                onClick = { onPick(candidate) },
            )
        }
    }
}

/**
 * 「测试连接」按钮 + 结果行。
 *
 * 与旧版的差别（2026-12-03，玩家实测「填好 key 点测试没反应」）：
 * - 用**输入框现值**测：草稿密钥先落盘再测，玩家不必先点「保存密钥」（少一步就少一处静默失败）；
 * - 点击当帧就把按钮切成「正在测试…」，不等协程调度；
 * - 结果**双通道**：卡内留一行可回看 + 弹一条 Toast —— 竖屏 + 输入法展开时，结果行可能正好
 *   落在键盘下面，只靠卡内文案等于「没反应」；
 * - 整次测试有硬上限（[ChatTimeoutProfile.CONNECTION_TEST]），超时也给结果并恢复按钮；
 * - 失败文案由 [AiChatCopy.errorText] 按 core 的错误码翻三语（**不再透出中文异常消息**）。
 */
@Composable
private fun AiChatTestRow(
    copy: AiChatCopy,
    context: Context,
    state: AiChatCardState,
    scope: CoroutineScope,
) {
    val report: (AiChatTestOutcome) -> Unit = { result ->
        state.outcome = result
        // applicationContext：玩家看到结果后立刻退出设置页时，Toast 仍要能正常显示，
        // 不要持 Activity 引用（长 Toast 跨 Activity 销毁是经典的泄漏/异常面）。
        Toast.makeText(context.applicationContext ?: context, result.message, Toast.LENGTH_LONG).show()
    }
    OutlinedButton(
        onClick = {
            // enabled 已经挡住重入；这道闸防的是「上一条协程还没收尾、状态没来得及刷」的窗口。
            if (!state.testing) {
                state.testing = true
                state.outcome = null
                // 点击这一拍把待测草稿抓下来：applyKeyOutcome 的「已保存」凭据判的是它，
                // 不是测试结束时框里的值（测试期间输入框仍可编辑，拿现值会判错对象）。
                val testedDraft = state.keyDraft
                // scope 来自 [SettingsScreen]（不是卡内 rememberCoroutineScope）：本卡滚出视口
                // 会被懒加载网格回收，卡内 scope 会把这个请求一起取消 —— 玩家回来只看到按钮复原。
                scope.launch {
                    val attempt = runCatching { AiChatProbe.run(context, testedDraft, copy) }
                    // 先把按钮放回可点状态：取消（玩家退出设置页）也要复原，否则下次进来
                    // 按钮永远停在「正在测试…」（2026-12-03 复查发现的残留态）。
                    state.testing = false
                    // 协程已被取消：结果与 Toast 都不该再追着人跑。
                    if (!isActive) return@launch
                    attempt.onSuccess { result ->
                        applyKeyOutcome(state, testedDraft, result)
                        report(result.outcome)
                    }.onFailure { error ->
                        // runCatching 会把 CancellationException 一起收进 failure；
                        // 上面已按活性返回，这里只剩真实失败。
                        if (error is CancellationException) return@launch
                        val outcome = AiChatTestOutcome(
                            ok = false,
                            message = copy.testFailedPrefix + copy.errUnknown,
                        )
                        state.outcome = outcome
                        report(outcome)
                    }
                }
            }
        },
        enabled = !state.testing,
        modifier = Modifier.padding(top = 6.dp).heightIn(min = ShellSpace.RowMinHeight),
        shape = ShellShape.Chip,
        colors = ShellButton.outlined(),
        // 禁用时描边跟内容色一起压淡：只压字不压框，玩家会以为还能再点（ShellButton.border 的原意）。
        border = ShellButton.border(enabled = !state.testing),
        contentPadding = ShellButton.CompactPadding,
    ) {
        Text(if (state.testing) copy.testing else copy.testButton, style = ShellType.Label)
    }
    state.outcome?.let {
        Text(
            text = it.message,
            color = if (it.ok) UiColors.Accent else UiColors.Warn,
            style = ShellType.Label,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * 测试结果里的凭据状态回写到输入面（收旧红字 / 标出读不出来 / 挂「已保存」凭据）。
 *
 * 草稿**不清空**（2026-12-03 玩家实测反馈：测试完框空了像 key 被擦了）：测试连接已经把
 * 草稿落盘，框里那串掩码点就是刚存进 Keystore 的那把钥匙；清掉它玩家只会以为密钥丢了，
 * 轻则重敲一遍，重则顺手点「保存密钥」—— 而空草稿在那里的语义是「清除」，等于把真密钥
 * 抹掉。已存密钥依旧不回显：框里是玩家本拍自己输入的内容（密码框掩码显示），不是从
 * 存储读回来的明文。「无论成败」都成立：落盘发生在发请求之前，请求失败不影响密钥已存。
 *
 * @param testedDraft 点击「测试连接」那一拍抓下来的待测草稿（见 [AiChatTestRow]），
 *   不是调用时的框内现值 —— 测试期间输入框仍可编辑。
 */
internal fun applyKeyOutcome(state: AiChatCardState, testedDraft: String, result: AiChatProbe.Result) {
    state.keyWriteFailed = !result.keySaved
    state.keyUnreadable = result.keyUnreadable
    if (result.keySaved && testedDraft.isNotBlank()) {
        // 真密钥此刻已在 Keystore：挂凭据 + 点亮常驻「已存一把密钥」指示。
        state.keyNotice = AiChatKeyNotice.SAVED
        state.keyStored = true
    }
}

/** endpoint / model 的非机密明文输入（字段名由清单 configFields 给出）。 */
@Composable
private fun AiChatTextField(label: String, value: String, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        label = { Text(label, style = ShellType.Caption) },
        textStyle = ShellType.Body,
        colors = ShellField.outlined(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        // 键盘上的「完成」得真的收键盘：不收的话下一屏按钮被输入法压着，
        // 玩家点上去等于点在键盘上（2026-12-03 实测反馈里的典型观感）。
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}

/**
 * 自定义提示词的多行输入段（移植版扩展项，非清单字段）。
 *
 * 非空时适配器把它追加到语料 prompt 末尾（语料里的人设/状态/注意事项一个不动）——
 * 玩家用它补人设细节、改文风、加自己的规则；PC 上同样的效果只能手改 ERB。逐键持久化 +
 * 发布快照，与端点/模型同一套模式：卡滚出视口回收后 `remember` 从 prefs 重读，不丢内容。
 */
@Composable
private fun AiChatPromptSection(copy: AiChatCopy, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        minLines = 3,
        maxLines = 6,
        label = { Text(copy.promptLabel, style = ShellType.Caption) },
        textStyle = ShellType.Body,
        colors = ShellField.outlined(),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    Text(
        text = copy.promptHint,
        color = UiColors.TextDim,
        style = ShellType.Caption,
        modifier = Modifier.padding(top = 2.dp),
    )
}

/**
 * API key 密码输入段：草稿由卡外的 [AiChatCardState] 持有（测试连接要读、滚出视口不能丢），
 * 「保存密钥」成功即清空，输入面永不回显已存密钥 —— 这是本卡刻意保持的铁律。空框因此成为
 * 稳态，所以框空且确有存钥匙时必须给常驻指示（[AiChatCopy.keyStoredHint]），否则玩家每次
 * 回设置页都会把空框误读成「没存过 / 被清了」（2026-12-03 玩家实测反馈的根因之一）；
 * 框里有草稿时玩家自己看得见掩码点，不必重复提示。
 *
 * Keystore 的加解密与写盘全部在 [Dispatchers.IO]：首次生成密钥 / 低端机上的系统调用
 * 都可能到百毫秒级，压在主线程会让输入法掉字（复核时实测 1~5 ms，但首次生成更慢）。
 */
@Composable
private fun AiChatApiKeySection(
    copy: AiChatCopy,
    context: Context,
    state: AiChatCardState,
    scope: CoroutineScope,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = state.keyDraft,
        onValueChange = {
            state.keyDraft = it
            // 玩家一开始改密钥，上一条「已保存 / 已清除」与上次失败红字就都过时了。
            state.keyNotice = null
            state.keyWriteFailed = false
        },
        singleLine = true,
        label = { Text(copy.fieldLabel("apiKey"), style = ShellType.Caption) },
        textStyle = ShellType.Body,
        colors = ShellField.outlined(),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    TextButton(
        onClick = {
            // 保存与清除都走这里：留空（或只有空白）= 清除已存密钥。
            // 必须先 trim：从网页复制的密钥常带尾部空格/换行，原样存下去会让服务商认成无效，
            // 而玩家在密码框里根本看不出差别。纯空格则按「清除」处理，不存一把假密钥。
            val draft = state.keyDraft.trim()
            scope.launch {
                val ok = withContext(Dispatchers.IO) { AiChatSecrets.writeApiKey(context, draft) }
                state.keyWriteFailed = !ok
                if (ok) {
                    // 新密钥已落盘：旧的「读不出来」状态作废（否则成功之后还挂着一条红字）。
                    state.keyUnreadable = false
                    state.keyNotice = if (draft.isEmpty()) AiChatKeyNotice.CLEARED else AiChatKeyNotice.SAVED
                    // 存储指示跟着落盘结果走：存了真钥匙点亮，清除（空草稿）熄灭。
                    state.keyStored = draft.isNotEmpty()
                    state.keyDraft = ""
                    // 密钥落盘后立刻发布到运行期快照：下一次行动就用新密钥（无需重开一局）。
                    // refreshKey = true：这是密钥真的变了的三个入口之一（另外两个是清除与测试落盘）。
                    withContext(Dispatchers.IO) { AiChatPrefs.publishToRuntime(context, refreshKey = true) }
                }
            }
        },
        colors = ShellButton.text(),
        contentPadding = ShellButton.CompactPadding,
    ) {
        Text(copy.saveKey, style = ShellType.Caption)
    }
    if (state.keyStored && state.keyDraft.isBlank()) {
        // 常驻指示：框是空的但确有一把可读密钥。只放「已存」的事实，不回显内容 ——
        // 这是「输入面永不回显」铁律的配套面，没有它空框就是静默失败。
        Text(text = copy.keyStoredHint, color = UiColors.TextDim, style = ShellType.Label)
    }
    if (state.keyUnreadable) {
        // 比「保存失败」更要紧：它解释的是「为什么我明明填过还是连不上」。
        Text(text = copy.keyUnreadable, color = UiColors.Warn, style = ShellType.Label)
    }
    if (state.keyWriteFailed) {
        Text(text = copy.keyWriteFailed, color = UiColors.Warn, style = ShellType.Label)
    }
    state.keyNotice?.let { notice ->
        Text(
            text = if (notice == AiChatKeyNotice.SAVED) copy.keySaved else copy.keyCleared,
            color = UiColors.TextDim,
            style = ShellType.Label,
        )
    }
}
