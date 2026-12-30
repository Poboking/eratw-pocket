// eratw-pocket 根工程 —— EraTW 安卓移植版（玩家端壳层）
//
// 引擎不在这里：core-vm / core-platform / core-async / render / erbcc / sqlite-adapter / mod-api / samples 在子模块 Kotera/，
// 以 composite build 方式接入（克隆时需 `git submodule update --init --recursive`）。
//
// 模块：
//   :platform-common  平台能力通用半区（纯 JVM：资源解包 / 存档 / 音频 / 设置 / 字体绑定 / 输入宏）
//   :platform-android 平台能力 Android 半区（AssetManager / Bitmap / MediaPlayer / bundled SQLite / 触摸按键搬运）
//   :render-canvas    Android 自绘 View 绑定（ConsoleScreen 命中/绘制）
//   :ui-contract      壳层 UI 纯 JVM 契约层
//   :mod-runtime      Mod 框架运行时（ModStore / 三语文案表 / zip 闸 / 诊断面 + 内置载体注册表；纯 JVM）
//   :app              Compose 壳层 + 装配 + 出包

pluginManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        google()
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        google()
        maven("https://maven.aliyun.com/repository/public")
        mavenCentral()
    }
}

rootProject.name = "eratw-pocket"

include(":render-canvas")
include(":platform-common")
include(":platform-android")
include(":ui-contract")
// Mod 运行时层：纯 kotlin.jvm，只吃 core-vm / core-platform（依赖方向单向：platform / app 消费本模块）。
include(":mod-runtime")
include(":app")

// 引擎仓：core-vm / core-platform / core-async / render / render-ir / tools:erbcc / sqlite-adapter / himera-* / samples/* 都在这边。
// 以子模块挂在根目录 Kotera/（克隆时需 `git submodule update --init --recursive`）。
// 自动替换 com.kotera.port:* → Kotera 的对应工程（引擎仓已改用 com.kotera.port 坐标）。
includeBuild("Kotera") {
    dependencySubstitution {
        substitute(module("com.kotera.port:core-vm")).using(project(":core-vm"))
        substitute(module("com.kotera.port:core-platform")).using(project(":core-platform"))
        substitute(module("com.kotera.port:core-async")).using(project(":core-async"))
        substitute(module("com.kotera.port:render")).using(project(":render"))
        substitute(module("com.kotera.port:render-api")).using(project(":render-api"))
        substitute(module("com.kotera.port:render-ir")).using(project(":render-ir"))
        // wgpu 渲染层门面（JVM/JNI 出口）随渲染层归引擎仓，壳层只保留 Android 绑定。
        substitute(module("com.kotera.port:render-wgpu")).using(project(":render-wgpu"))
        substitute(module("com.kotera.port:erbcc")).using(project(":tools:erbcc"))
        // SQLite 真实驱动适配器与 Mod SDK 都在引擎仓，纯 JVM。
        substitute(module("com.kotera.port:sqlite-adapter")).using(project(":sqlite-adapter"))
        // Mod SDK 坐标；保留外部 mod 旧坐标 com.eratw.port:mod-api / mod-testing 的兼容映射。
        substitute(module("com.kotera.port:mod-api")).using(project(":himera-api"))
        substitute(module("com.eratw.port:mod-api")).using(project(":himera-api"))
        substitute(module("com.kotera.port:mod-testing")).using(project(":himera-testing"))
        substitute(module("com.eratw.port:mod-testing")).using(project(":himera-testing"))
        // 内置载体样例模块：
        // 仅 `-PmodSamples=1` 开发档会真的挂上，缺省 release/debug 都不含样例类。
        substitute(module("com.kotera.port:samples-family")).using(project(":samples:family"))
        substitute(module("com.kotera.port:samples-memory")).using(project(":samples:memory"))
        substitute(module("com.kotera.port:samples-livingworld")).using(project(":samples:livingworld"))
        substitute(module("com.kotera.port:samples-template")).using(project(":samples:template"))
    }
}
