plugins {
    alias(libs.plugins.android.library)
    // W3（AGP 9 内置 Kotlin）：移除 org.jetbrains.kotlin.android（AGP 9.0 起内置 Kotlin 默认启用，
    // 显式 apply 与新 DSL 不兼容）；KGP 版本由根 plugins 块声明的 2.4.21 自动对齐。
}

// platform-android —— `:platform` 按方案 A 拆分后的**真 Android 半区**（CONTRACT-PLATFORM-SPLIT-A §0）。
//
// 只收「必须碰 android.* / AndroidX」的 16 件：APK assets 读取（AssetManager）、BitmapFactory 解码、
// MediaPlayer/音频焦点、SQLite bundled 驱动、字形光栅（Paint/Canvas）、Android 触摸/按键搬运。
// 凡不进这一张清单的，一律放 `:platform-common`（纯 JVM，桌面/iOS 壳共用）。
// 依赖方向单向：:platform-android -> :platform-common -> :core-vm；本模块不反向被 platform-common 引用。
android {
    namespace = "com.eratw.port.platform"
    // W3（CONTRACT-KMP-IOS-2 §3.3 K-1）：compileSdk 走 catalog 的 37.1（带 minor），用 AGP 9
    // 展开 DSL；主版本/minor 从 catalog 字符串解析，不散落字面量。
    val compileSdkVersion = libs.versions.compileSdk.get()
    compileSdk {
        version = release(compileSdkVersion.substringBefore('.').toInt()) {
            minorApiLevel = compileSdkVersion.substringAfter('.').toInt()
        }
    }

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    testOptions {
        unitTests {
            // GameImageFiles 的并发单测在纯 JVM 上跑：android.jar 桩默认「调用即抛 Stub!」，
            // 这里改成返回缺省值（Log.i 静默、BitmapFactory.decodeFile 返回 null），
            // 让「索引并发读写」这条数据竞争守卫可不依赖真机验证。
            isReturnDefaultValues = true
        }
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

dependencies {
    // 通用半区用 api 再导出：`:app` 只点名 `:platform-android`，历史上「经 :platform 拿通用件」
    // 的调用点（GameHost / 设置页 / 导入链）继续无感。模块间单向。
    api(project(":platform-common"))
    // M5-A INPUT-BIND：手势/宏控制器的 Android 搬运面复用 render/input 的预填-提交模型。
    implementation("com.kotera.port:render")
    // 平台侧实现 core 的音频/图像/设置接口；core-vm 是纯 JVM 库，不反向依赖本模块，无环。
    implementation("com.kotera.port:core-vm")
    // ASYNC-C2：AndroidAssetSource / AndroidBitmapAssetDecoder 实现 core-async 资源四端口。
    implementation("com.kotera.port:core-async")
    // SQLite 迁移 W1：Android 侧真实 bundled 驱动。低版本 Android 的 system SQLite 不支持
    // ON CONFLICT DO UPDATE 等语料用法，故只认 bundled（SQLite 3.46.0），不做 framework 回退；
    // 连接串/沙箱路径的解析与 core 端口转换在 :sqlite-adapter。
    implementation("com.kotera.port:sqlite-adapter")
    implementation(libs.androidx.sqlite.bundled)
    // 纯 JVM 单测（M5-A：手势/宏控制器不碰 Android API）；Android 单测默认跑 JUnit4
    testImplementation(libs.junit4)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.3")
}

