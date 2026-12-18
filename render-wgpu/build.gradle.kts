// :render-wgpu —— wgpu 渲染核心的跨端门面（JVM/Android 侧：JNI 出口 + 门面语义）。
//
// 公开仓采用纯 JVM 模块布局（与 Kotera 引擎模块同形态）：commonMain + jvmMain 合并到 src/main。
// 依赖方向：本模块只吃引擎仓的 :render-ir（FrameIR 字节是唯一交接面），不依赖 :render / :render-canvas。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

dependencies {
    api("com.eratw.port:render-ir")
}
