/**
 * `:ui-contract` —— 壳层与 UI 之间的契约层（M4 / kmp3-m4 步 1，纯 JVM）。
 *
 * 目标是「文案单源、状态单源、意图单源」。步 1 只搬运**零 UI 框架依赖、零项目模块依赖**
 * 的纯契约类型；依赖方向恒为 `app -> ui-contract`。
 *
 * ## 本波已落地
 * - [ShellMacro]：壳层宏条值类型（原 `app` 的 `ShellUi.kt`）。
 *
 * ## 经侦察确认**暂不能**在步 1 搬入、留在 `app` 的部分（详见交付报告，勿在本模块硬造）
 *
 * - **ShellState / ShellRoute（路由与页面状态）**：`ShellState`（`app/.../ShellUi.kt`）的每个
 *   字段都用 Compose `mutableStateOf` 持有，且引用 `UiPrefs`、`:platform` 的 `ImeOwner`、
 *   `:core-vm` 的 `ConsoleOption` 与 `RailOptionRules.QuickMacro`；搬进零 UI import 模块等于
 *   重写状态机制，违反「纯搬运 + 行为零变化」。`ShellRoute` 在本基线不存在现成类型。
 * - **三语文案表（ZH/EN/JA）**：12 个 `*Copy.kt` / `SettingsStrings.kt` 全部以
 *   `SettingsLanguage` 为 `of(...)` 入参和 `lang` 字段类型；该枚举物理位于 `:mod-runtime`
 *   （`mod-runtime/src/jvmMain/.../SettingsLanguage.kt`，且其 `clampLanguage` 依赖 `:core-vm`）。
 *   本模块被禁止依赖 `:mod-runtime`（唯一允许的项目依赖例外是纯 JVM 的 `:core-platform`，
 *   而它不含语言枚举），`mod-runtime` 目录又在本波禁碰所有权内。故文案表抽取需组长先裁决
 *   依赖方向 / 语言枚举归宿，本波不就地合并、不造平行枚举。
 * - **ScreenModel + Intent**：本基线没有壳层专用的 `ScreenModel` / `Intent` 密封类型；
 *   壳层意图当前是 `EratwShell(...)` 的一组 Compose lambda 参数（`onSubmit` / `onOption` /
 *   `onQuickMacro` 等），签名耦合 `ConsoleOption`（core-vm）、`RailOptionRules.QuickMacro`（app）、
 *   `HybridOverlayState`（app）与 `CanvasConsoleView`（render-canvas），无法在零依赖模块落地。
 *   新建 MVI 抽象并接线 `MainActivity` 属架构改造，超出步 1 纯搬运范围。
 * - **ShellPorts**：壳层所需平台接口（`ImeOwner` / `InputBarState` / `InputHint` /
 *   `SettingsStore` 等）已在 `:platform`（`com.eratw.port.platform.*`）与 `:core-platform` SPI，
 *   方向已是 `app -> platform`，无需再搬；本基线不存在 app 侧待抽的 `ShellPorts` 接口。
 */
package com.eratw.port.uicontract
