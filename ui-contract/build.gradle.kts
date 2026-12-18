// :ui-contract —— 壳层与 UI 之间的纯 JVM 契约层（零 UI 框架 import、零项目模块依赖）。
// 公开仓采用纯 JVM 模块布局：源集在 src/main。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}
