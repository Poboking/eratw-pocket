plugins {
    alias(libs.plugins.android.library)
    // W3（AGP 9 内置 Kotlin）：移除 org.jetbrains.kotlin.android（AGP 9.0 起内置 Kotlin 默认启用，
    // 显式 apply 与新 DSL 不兼容）；KGP 版本由根 plugins 块声明的 2.4.21 自动对齐。
}

// M4-SKEL：Android 绑定层。只做「DisplayList 的 DrawCmd → Canvas」这一段，
// 不持有语义（行号、滚动、命中全在 :render）。:render 是纯 JVM 模块，依赖方向仍是单向。
android {
    namespace = "com.eratw.port.render.canvas"
    // W3（CONTRACT-KMP-IOS-2 §3.3 K-1）：compileSdk 由字面 35 改为沿 catalog 的 37.1（带 minor），
    // 用 AGP 9 展开 DSL，不散落字面量。
    val compileSdkVersion = libs.versions.compileSdk.get()
    compileSdk {
        version = release(compileSdkVersion.substringBefore('.').toInt()) {
            minorApiLevel = compileSdkVersion.substringAfter('.').toInt()
        }
    }

    defaultConfig {
        // 低版本兼容的承重点：minSdk 24（Android 7.0）由 app 的 core library desugaring 兜住
        // core-vm 用到的 java.nio.file / java.time（见 :app 的 desugar_jdk_libs_nio）。
        minSdk = libs.versions.minSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jvmTarget.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jvmTarget.get())
    }

    buildFeatures {
        buildConfig = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(libs.versions.jvmTarget.get()))
    }
}

// 字体随包：把 :render 的成品与度量表拷进本模块 assets，避免 1.1 MB 二进制在仓内出现第二份。
// W3（AGP 9）：legacy `android.sourceSets...assets.srcDir(Provider<Directory>)` 被禁
// （android.sourceset.disallowProvider 默认 true，报错原文："You cannot add Provider instances
// to the Android SourceSet API"），迁移到 Variant Sources API。本模块 syncRenderFonts 是 Sync，
// Gradle 9.6 的 AbstractCopyTask/Sync 仅暴露 File destinationDir、无 DirectoryProperty 输出
// （javap 实证），无法走 addGeneratedSourceDirectory 的 wiredWith；故用 addStaticSourceDirectory
// 注册生成目录的绝对路径（AGP 9.5.3 SourceDirectories 接口实有方法），任务先后顺序仍由下面
// preBuild.dependsOn(syncRenderFonts) 显式保证（等价旧写法的 preBuild 钩子，不依赖 AGP 自动接线）。
val renderFontAssets = layout.buildDirectory.dir("generated/renderFontAssets")
val syncRenderFonts = tasks.register<Sync>("syncRenderFonts") {
    from(rootProject.layout.projectDirectory.dir("Kotera/render/src/main/resources/fonts"))
    into(renderFontAssets.map { it.dir("fonts") })
}
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addStaticSourceDirectory(renderFontAssets.get().asFile.absolutePath)
    }
}
tasks.named("preBuild").configure { dependsOn(syncRenderFonts) }

dependencies {
    // 对外暴露 ConsoleScreen / DisplayList 类型，app 不必再单独依赖 :render
    api("com.kotera.port:render")
    // `:render` 对 `:core-vm` 是 implementation，但它的**公共 API** 里出现了 core 类型
    // （`GraphicsLayer.cbgLayers: List<CbgLayerSnapshot>`、`ScreenScene.cbgLayers` —— CBG 图层的
    // 契约 DTO 就是 core 那一份，render 不复制字段以免两处漂移）。所以本模块绘制 CBG 图层时
    // 必须能解析该类型 ⇒ 直接依赖 :core-vm（方向仍是单向 canvas → render/core，无反向依赖）。
    // 2026-11-06 实测：缺这一行 `:render-canvas:compileDebugKotlin` 报
    // `Cannot access class 'com.eratw.port.core.host.CbgLayerSnapshot'`。
    implementation("com.kotera.port:core-vm")
    // WGPU-S1：帧出口 `FrameIrBridge`（纯 JVM，只吃 DrawCmd + GlyphEntry）。方向仍单向 canvas → render-ir，
    // render-ir 不认识 Android/Surface；视图只装一次 sink，不攒线程、不算图集。
    implementation("com.kotera.port:render-ir")
    // W6-mappingcolor：取色几何单元（MappingColorGeometry / MappingColorScan）是纯 JVM 的，
    // 同坐标对拍用例走 JUnit5（口径与 :render 的测试面一致，不需要 Robolectric/真机）。
    // W3 补：本模块已不 apply KGP（AGP 9 内置 Kotlin），`kotlin("test")` 的框架变体选择不再生效，
    // 显式取 JUnit5 绑定（否则 `kotlin.test.Test` 解析不到，compileDebugUnitTestKotlin 直接 UNRESOLVED_IMPORT）。
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5:${libs.versions.kotlin.get()}")
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

