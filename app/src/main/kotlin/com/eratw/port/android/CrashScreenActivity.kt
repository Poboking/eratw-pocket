package com.eratw.port.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.design.ShellType
import java.io.File

/**
 * 崩溃屏（C6）：玩家当场读得到「出了什么事」，而不是对着桌面反复点图标。
 *
 * ## 为什么必须是独立进程（manifest 的 `android:process=":crash"`）
 *
 * 崩溃线程可能就是 UI 线程：那一刻原进程的 Choreographer 已经不会再喂下一帧，任何在
 * `MainActivity` 窗口上画的尝试都可能只画到一半就被系统回收。独立进程不共享那条死线程的
 * 消息循环，于是「当场」两个字才成立。代价是：**不许碰 `MainActivity` 的任何状态**——
 * 本类只吃 intent 里的五个标量（见 [EXTRA_EXCEPTION_TYPE] 一族），界面上的一切都用
 * 平台控件现搭（`ScrollView` + `TextView` + 两颗 `Button`），不引 Compose 树。
 *
 * ## 为什么这一屏自己取语言
 *
 * 崩溃处理器跑在崩溃线程上（可能是 UI 线程），在那里读首选项就是一次 UI 线程磁盘读——
 * 那不在取证豁免窗口里。本进程（`:crash`）不装 StrictMode（[EratwApplication] 对
 * `:crash` 进程早退），所以在自己的 `onCreate` 里读一次是安全的。
 *
 * ## 一切失败都静默降级
 *
 * 取语言失败退中文，摘要解析失败退标题，连视图都搭不起来就摆一个最朴素的 `TextView`。
 * 这一屏的职责是「别让玩家什么都看不到」，它自己再抛一次就是拿「想显示错误」换「更快的死」。
 *
 * ## 第三方归属面（CONTRACT-THIRDPARTY-FAULT §4.3）
 *
 * intent 另带四枚 extra（[ThirdPartyFaultAttribution.EXTRA_HAS_ATTRIBUTION] 一族）。
 * 只有「归因坐实 + 可卸载包 ID 非空」时才变脸：正文前补一行归属说明、主按钮换成
 * 「卸载导致崩溃的内容并重新启动」并执行真卸载（逐包 [ModManageUninstall.uninstall]；
 * 内置载体只写 `.off` 停用标记，复用 [ModEnablement]，不改 mod-runtime 的语义）。
 * `EXTRA_GAME_ROOT` 空串时**不猜路径**：整段处置退回「重新启动」原行为并记一条告警。
 * 无归属 / extra 缺失 / 解析失败 ⇒ 界面（含按钮数、文案、顺序）逐字不变。
 *
 * 主题刻意用平台自己的 `Theme.Material.NoActionBar`（manifest 里点名），不依赖本应用的
 * 主题资源：这套界面存在的场景就是「进程刚刚出过事」，少解析一层应用资源就少一个失败点。
 */
class CrashScreenActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val copy = runCatching { CrashScreenCopy.of(UiPrefs.settingsLanguage(this)) }
            .getOrDefault(CrashScreenCopy.ZH)
        val summary = runCatching { summaryOf(intent) }.getOrNull()
        val attribution = runCatching { thirdPartyAttributionOf(intent) }.getOrNull()
        val baseBody = runCatching {
            summary?.let { CrashSummaryText.screenText(copy, it) } ?: copy.title
        }.getOrDefault(copy.title)
        // 无归属时 baseBody 原样上屏（逐字不变）；有归属才在正文前补一行归属说明。
        val body = attribution?.let { info ->
            copy.fill(copy.thirdPartyRelatedFormat, info.packageIds.joinToString(copy.thirdPartyPackageSeparator)) +
                "\n\n" + baseBody
        } ?: baseBody
        val content = runCatching { buildContent(copy, body, attribution) }.getOrElse { fallbackView(body, copy) }
        runCatching { setContentView(content) }
    }

    /** 界面：可滚正文 + 「重新启动」（有归属时换成卸载并重启）/「关闭」两颗按钮。 */
    private fun buildContent(copy: CrashScreenCopy, body: String, attribution: CrashThirdPartyAttribution?): View {
        val scroll = buildScrollableBody(copy, body)
        val restart = Button(this).apply {
            text = attribution?.let {
                // 有可卸载包才说「卸载」；只命中内置载体时只能说「停用」（它们随包提供，删不掉）。
                if (it.packageIds.isEmpty()) {
                    copy.thirdPartyDisableRestartButton
                } else {
                    copy.thirdPartyUninstallRestartButton
                }
            } ?: copy.restartButton
            isAllCaps = false
            setOnClickListener {
                if (attribution != null) {
                    uninstallAttributedPackagesAndRelaunch(attribution)
                } else {
                    relaunchGame()
                }
            }
        }
        val close = Button(this).apply {
            text = copy.closeButton
            isAllCaps = false
            setOnClickListener { finishQuietly() }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(restart, weighted())
            addView(close, weighted())
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(EratwInk.consoleBgArgb())
            addView(
                scroll,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply { weight = 1f },
            )
            addView(
                buttons,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    /** 可滚正文：正文 + 版本号脚注（无交互面；归属与否共用同一套，保证无归属时逐字不变）。 */
    private fun buildScrollableBody(copy: CrashScreenCopy, body: String): ScrollView {
        val message = TextView(this).apply {
            setTextColor(EratwInk.textArgb())
            textSize = ShellType.Body.fontSize.value
            setPadding(
                dip(BODY_HORIZONTAL_PADDING_DIP),
                dip(BODY_TOP_PADDING_DIP),
                dip(BODY_HORIZONTAL_PADDING_DIP),
                dip(MESSAGE_BOTTOM_PADDING_DIP),
            )
            // 允许长按复制：玩家发反馈时不必依赖截图（口径同崩壳失败最后一屏）。
            setTextIsSelectable(true)
            text = body
        }
        val versionLine = TextView(this).apply {
            setTextColor(EratwInk.textMutedArgb())
            textSize = ShellType.Label.fontSize.value
            setPadding(
                dip(BODY_HORIZONTAL_PADDING_DIP),
                0,
                dip(BODY_HORIZONTAL_PADDING_DIP),
                dip(FOOTER_BOTTOM_PADDING_DIP),
            )
            setTextIsSelectable(true)
            text = copy.versionLine(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        }
        return ScrollView(this).apply {
            val bodyStack = LinearLayout(this@CrashScreenActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(message)
                addView(versionLine)
            }
            addView(bodyStack)
        }
    }

    /** 连控件都搭不起来时的最后一屏：一行可选文字，至少还能截图（版本号也带上）。 */
    private fun fallbackView(body: String, copy: CrashScreenCopy): TextView = TextView(this).apply {
        setTextColor(EratwInk.textArgb())
        setBackgroundColor(EratwInk.consoleBgArgb())
        textSize = ShellType.Body.fontSize.value
        setPadding(dip(28), dip(48), dip(28), dip(24))
        setTextIsSelectable(true)
        text = runCatching {
            "$body\n\n${copy.versionLine(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)}"
        }.getOrDefault(body)
    }

    /**
     * 「重新启动」：直接起主进程的 [MainActivity]。
     *
     * 崩溃屏是前台窗口，所以这一发不受「后台启动 Activity」限制；`CLEAR_TASK` 把死进程留下
     * 的旧任务清掉。起不来（ROM 拦了）就留在这一屏，玩家还能点「关闭」，不会静默什么都不做。
     */
    private fun relaunchGame() {
        val started = runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                ),
            )
        }.onFailure { Log.w(LOG_TAG, "崩溃屏重启游戏失败（留在本屏等玩家关闭）", it) }.isSuccess
        if (started) finishQuietly()
    }

    /** 「关闭」：结束这一屏。不额外杀进程 —— `:crash` 进程里没有别的组件，系统自会回收。 */
    private fun finishQuietly() {
        runCatching { finishAndRemoveTask() }
            .onFailure { runCatching { finish() } }
    }

    /**
     * 第三方归属坐实的主按钮：逐包真卸载 + 内置载体写停用标记，**全部结束后才重启**。
     *
     * - `gameRoot` 空串时不猜路径：整段退回「重新启动」原行为并记一条告警；
     * - 任一包卸载失败仍继续重启（残留下次启动由孤儿 GC 兜底），不弹二次失败屏；
     * - 整段包在 `runCatching` 内：这一屏自己再抛一次就是拿「想卸载」换「更快的死」。
     */
    private fun uninstallAttributedPackagesAndRelaunch(attribution: CrashThirdPartyAttribution) {
        runCatching {
            if (attribution.gameRoot.isBlank()) {
                Log.w(LOG_TAG, "第三方归属缺游戏根：不猜路径，退回「重新启动」原行为")
                return
            }
            // rt2Dir 口径与装配收集面同源（ModEnablement.rt2Dir = `mods/rt2/`）。
            val rt2Dir = ModEnablement.rt2Dir(File(attribution.gameRoot))
            attribution.packageIds.forEach { id ->
                val done = runCatching { ModManageUninstall.uninstall(rt2Dir, id) }
                    .onFailure { Log.w(LOG_TAG, "卸载抛出（残留交下次启动孤儿 GC 兜底）pkg=$id", it) }
                    .getOrDefault(false)
                if (!done) Log.w(LOG_TAG, "卸载未完成（残留交下次启动孤儿 GC 兜底）pkg=$id")
            }
            attribution.quarantinedIds.forEach { id ->
                val marked = runCatching { ModEnablement.setEnabled(rt2Dir, id, false) }
                    .onFailure { Log.w(LOG_TAG, "停用标记写入抛出 pkg=$id", it) }
                    .getOrDefault(false)
                if (!marked) Log.w(LOG_TAG, "停用标记未写成 pkg=$id")
            }
        }.onFailure { Log.w(LOG_TAG, "第三方内容处置未完成（退回「重新启动」原行为）", it) }
        relaunchGame()
    }

    /**
     * intent 里的第三方四枚 extra → 归属读数；无 flag 或两类包 ID 全空返回 null，
     * 界面走「逐字不变」的那条原路。只有内置载体（不可卸载）也算归属 —— 那时按钮只说停用。
     */
    private fun thirdPartyAttributionOf(intent: Intent?): CrashThirdPartyAttribution? =
        intent?.takeIf { it.getBooleanExtra(ThirdPartyFaultAttribution.EXTRA_HAS_ATTRIBUTION, false) }
            ?.let { received ->
                val packageIds = received.extraPackageIds(ThirdPartyFaultAttribution.EXTRA_PACKAGE_IDS)
                val quarantinedIds =
                    received.extraPackageIds(ThirdPartyFaultAttribution.EXTRA_QUARANTINED_IDS)
                if (packageIds.isEmpty() && quarantinedIds.isEmpty()) {
                    null
                } else {
                    CrashThirdPartyAttribution(
                        packageIds,
                        quarantinedIds,
                        received.getStringExtra(ThirdPartyFaultAttribution.EXTRA_GAME_ROOT).orEmpty(),
                    )
                }
            }

    /** 读一枚包 ID 清单 extra：按分隔符切、去空白；缺失或全空 = 空清单。 */
    private fun Intent.extraPackageIds(name: String): List<String> =
        getStringExtra(name)?.split(PACKAGE_LIST_SEPARATOR)?.filter { it.isNotBlank() }.orEmpty()

    /** intent 里的五个标量 → 摘要；异常类型缺失（不可能是我们发的）返回 null。 */
    private fun summaryOf(intent: Intent?): CrashSummary? {
        val type = intent?.getStringExtra(EXTRA_EXCEPTION_TYPE)?.takeIf { it.isNotBlank() } ?: return null
        return CrashSummary(
            exceptionType = type,
            atMillis = intent.getLongExtra(EXTRA_AT_MILLIS, 0L),
            threadName = intent.getStringExtra(EXTRA_THREAD_NAME).orEmpty(),
            censusLine = intent.getStringExtra(EXTRA_CENSUS_LINE)?.takeIf { it.isNotBlank() },
            reportName = intent.getStringExtra(EXTRA_REPORT_NAME)?.takeIf { it.isNotBlank() },
        )
    }

    private fun weighted(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply { weight = 1f }

    private fun dip(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        /** logcat tag（与 [MainActivity.TAG] 分开：两个进程的日志要能分得清）。 */
        internal const val LOG_TAG: String = "EratwCrashScreen"

        // 崩溃摘要的五个标量。键名带包前缀，避免与别的启动方撞车。
        internal const val EXTRA_EXCEPTION_TYPE: String = "com.eratw.port.android.crash.exception_type"
        internal const val EXTRA_AT_MILLIS: String = "com.eratw.port.android.crash.at_millis"
        internal const val EXTRA_THREAD_NAME: String = "com.eratw.port.android.crash.thread_name"
        internal const val EXTRA_CENSUS_LINE: String = "com.eratw.port.android.crash.census_line"
        internal const val EXTRA_REPORT_NAME: String = "com.eratw.port.android.crash.report_name"

        // 第三方包 ID 并列串的分隔符（生产端 CrashForensics 用 "\u001f" join，同一字符拆开）。
        private const val PACKAGE_LIST_SEPARATOR: String = "\u001f"

        // 版本号小字（玩家截图反馈要自带版本信息）：弱一档字色 + 注脚字号，
        // 不抢正文；正文底 padding 相应收窄给小字让位。
        private const val MESSAGE_BOTTOM_PADDING_DIP: Int = 8

        // 可滚正文的留白（dp）：正文四周与版本脚注底距。与 4.x 期定稿的崩溃屏版式一致。
        private const val BODY_HORIZONTAL_PADDING_DIP: Int = 28
        private const val BODY_TOP_PADDING_DIP: Int = 48
        private const val FOOTER_BOTTOM_PADDING_DIP: Int = 24
    }
}

/**
 * 崩溃屏的第三方归属读数（intent 四枚 extra 的解析面；null = 无归属，界面逐字不变）。
 *
 * @property packageIds 可真卸载的包 ID（生产端已去重排序）；非空才进归属面
 * @property quarantinedIds 内置载体（只写 `.off` 停用标记，不真删）
 * @property gameRoot 游戏根绝对路径；空串 = 处置退回「重新启动」原行为（不猜路径）
 */
internal data class CrashThirdPartyAttribution(
    val packageIds: List<String>,
    val quarantinedIds: List<String>,
    val gameRoot: String,
)
