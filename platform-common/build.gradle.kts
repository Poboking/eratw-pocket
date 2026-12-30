// platform-common —— `:platform` 按方案 A 拆分的**通用半区**（CONTRACT-PLATFORM-SPLIT-A §0）。
//
// 48 件与 Android 无关的平台能力实现（音频焦点/音源解析、图像取图与缓存、输入与宏、存档导入导出、
// 资源包解包、设置/配置、更新清单解析、VM 提示），纯 kotlin.jvm：Android 壳、桌面壳、将来的 iOS 壳
// 共用同一份。判据（本模块不许出现的）：android.* import、AGP 插件、对 `:platform-android` 的依赖。
//
// 包名沿用 `com.eratw.port.platform.*`（路线 A：保包名平移），`:app` / `:render-canvas` / `:tools:*`
// 的 import 零变动 —— 模块边界只换归属，不换语义。
// 依赖方向单向：:platform-common -> :core-vm / :core-async / :render；不反向、不依赖 :mod-runtime。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    // 17 走 catalog 的 versions.jvmTarget（全仓 JVM 面同源）。
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

dependencies {
    // 手势/宏控制器直接复用 render/input 的预填-提交模型（纯 JVM）。
    implementation("com.kotera.port:render")
    // 平台侧实现 core 的音频/图像/存档/更新接口；方向单向，core-vm 不认识本模块。
    implementation("com.kotera.port:core-vm")
    // ASYNC-C2：平台侧实现 core-async 资源四端口（AssetSource/Decoder/Staging/MountPort）。
    implementation("com.kotera.port:core-async")
    // 素材包解包：官方 BGM 资源包以 .7z（LZMA2 solid）分发，JDK 的 ZipFile 读不了；
    // commons-compress 是纯 JVM 实现，xz 供 LZMA2 解码，两者都不碰 Android API。
    implementation(libs.commons.compress)
    implementation(libs.xz)

    // 纯 JVM 单测（M5-A：手势/宏控制器不碰 Android API）
    testImplementation(libs.junit4)
    // Decoder 端口是 suspend fun，单测用 runBlocking 驱动；仅测试源集，不进 main 运行时。
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.3")
}

