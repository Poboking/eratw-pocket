package com.eratw.port.uicontract

/**
 * 一枚宏：[label] 显示在宏条上，[content] 是点下去要预填的文本（原版 F 键宏语义）。
 *
 * 纯值类型、零 UI 框架依赖，故从 `app` 的 `ShellUi.kt` 抽到本模块作为壳层状态契约的第一枚类型；
 * `app` 侧 `ShellState.macros` 与 `MainActivity` 的构造点改为引用本类型，行为逐字不变。
 */
data class ShellMacro(val label: String, val content: String)
