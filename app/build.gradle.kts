// 正式签名：YINDUO_SIGNING_ENV 指向一个 env 文件（YINDUO_KEYSTORE / YINDUO_STORE_PASSWORD / YINDUO_KEY_ALIAS / YINDUO_KEY_PASSWORD），
// 文件和 keystore 都不入库。没配时 release 用 debug 签名，只能自己装机，发版脚本会拦下。
val signingEnv: Map<String, String> = System.getenv("YINDUO_SIGNING_ENV")
    ?.let { File(it) }?.takeIf { it.isFile }?.readLines()
    ?.mapNotNull { l -> l.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
    ?.toMap() ?: emptyMap()

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 汽水音效内核是可选的：没有这个目录时不编 C 代码，App 里的汽水音效自动关闭
val tunerMk = file("src/main/cpp/Android.mk")
val hasTuner = tunerMk.exists() && file("src/main/cpp/qishuituner").isDirectory

android {
    namespace = "me.rrmm.yinduo"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "me.rrmm.yinduo"
        minSdk = 26
        targetSdk = 35
        // -Pyd.versionCode=N 只给验更新流程用
        versionCode = (findProperty("yd.versionCode") as String?)?.toInt() ?: 2
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }   // 不少电视系统是 32 位
        // 汽水音效内核只编 64 位，32 位设备上音效自动关闭
        if (hasTuner) externalNativeBuild { ndkBuild { arguments += "APP_PLATFORM=android-26"; abiFilters += "arm64-v8a" } }
    }
    if (hasTuner) externalNativeBuild { ndkBuild { path = tunerMk } }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    signingConfigs {
        if (signingEnv["YINDUO_KEYSTORE"] != null) create("release") {
            storeFile = file(signingEnv.getValue("YINDUO_KEYSTORE"))
            storePassword = signingEnv["YINDUO_STORE_PASSWORD"]
            keyAlias = signingEnv["YINDUO_KEY_ALIAS"]
            keyPassword = signingEnv["YINDUO_KEY_PASSWORD"]
        }
    }
    buildTypes {
        // 电视测试包：-PtvProbe 时换独立包名，不覆盖已装的音多，也碰不到它的登录和设置
        debug { if (project.hasProperty("tvProbe")) applicationIdSuffix = ".tvprobe" }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.window:window:1.3.0")   // 折痕位置、半折叠姿态
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
