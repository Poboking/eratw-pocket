// eratw-pocket 根工程 —— EraTW 安卓移植版（玩家端壳层）
//
// 引擎不在这里：core-vm / erbcc / render 在子模块 Kotera/，
// 以 composite build 方式接入（克隆时需 `git submodule update --init --recursive`）。
//
// 模块：
//   :render-canvas    Android 自绘 View 绑定（ConsoleScreen 命中/绘制）
//   :platform         平台能力（资源解包 / 存档 / 音频 / 设置 / 字体绑定）
//   :himera-runtime   Himera Mod 运行时（ModStore / 三语文案表 / zip 闸 / 诊断面 + 内置载体注册表；纯 JVM）
//                     （HIMERA-W1，2026-12-07：原 :mod-host 与 :mod-registry 合流为本模块）
//   :app              Compose 壳层 + 装配 + 出包

pluginManagement {
    repositories {
        // AGP 8.8.2 在 Google Maven；阿里云镜像作兜底/加速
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
include(":platform")
// Himera Mod 运行时层：纯 kotlin.jvm，只吃 core-vm（依赖方向单向：platform / app 消费本模块）。
include(":himera-runtime")
include(":app")

// 引擎仓：core-vm / core-async / render / tools:erbcc / sqlite-adapter / himera-* / samples/* 都在这边。
// 以子模块挂在作目录 Kotera/（克隆时需 `git submodule update --init --recursive`）。
// 自动替换 com.eratw.port:* → Kotera 的对应工程。
includeBuild("Kotera") {
    dependencySubstitution {
        substitute(module("com.eratw.port:core-vm")).using(project(":core-vm"))
        substitute(module("com.eratw.port:core-async")).using(project(":core-async"))
        substitute(module("com.eratw.port:render")).using(project(":render"))
        substitute(module("com.eratw.port:erbcc")).using(project(":tools:erbcc"))
        // SQLite 真实驱动适配器与 RT2 Mod SDK 都在引擎仓，纯 JVM。
        substitute(module("com.eratw.port:sqlite-adapter")).using(project(":sqlite-adapter"))
        // Himera-W1 只改工程名不改发布坐标：外部 mod 作者的构建脚本写死
        // com.eratw.port:mod-api，因此该坐标继续指向引擎仓的 :himera-api。
        substitute(module("com.eratw.port:mod-api")).using(project(":himera-api"))
        // 内置载体样例模块（HIMERA-W1 起 samples/* 取代旧 mod-*）：
        // 仅 `-PhimeraSamples=1` 开发档会真的挂上，缺省 release/debug 都不含样例类。
        substitute(module("com.eratw.port:samples-family")).using(project(":samples:family"))
        substitute(module("com.eratw.port:samples-memory")).using(project(":samples:memory"))
        substitute(module("com.eratw.port:samples-livingworld")).using(project(":samples:livingworld"))
    }
}
