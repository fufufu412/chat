plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.chat"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.chatapp"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
        viewBinding = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/9/module-info.class",
            )
        }
    }
}

dependencies {
    // Kotlin Standard Library
    implementation(kotlin("stdlib"))

    // Annotations module (for @Tool, @ToolMethod, @ToolParam)
    implementation(project(":annotations"))
    implementation(libs.play.services.location)
    implementation(libs.androidx.compose.remote.creation.core)
    ksp(project(":ksp-processor"))

    // Android Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation("androidx.asynclayoutinflater:asynclayoutinflater:1.0.0")

    // Lifecycle
    implementation(libs.bundles.lifecycle)

    implementation("androidx.activity:activity-ktx:1.8.2")

    // Activity Compose
    implementation(libs.androidx.activity.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.compose)
    debugImplementation(libs.bundles.compose.debug)

    // Navigation
    implementation(libs.androidx.navigation.compose)

    implementation("com.google.android.gms:play-services-location:21.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3")

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Room
    implementation(libs.bundles.room)
    ksp(libs.room.compiler)

    // Ktor
    implementation(libs.bundles.ktor)

    // Kotlinx Serialization
    implementation(libs.kotlinx.serialization.json)

    // Coroutines
    implementation(libs.bundles.coroutines)

    // Coil
    implementation(libs.coil.compose)

    // Glide (for GIF support from assets)
    implementation(libs.glide)
    implementation(libs.photoview)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // iFly (removed - using Doubao instead)
    // implementation(files("libs/SparkChain.aar"))

    // OkHttp for WebSocket
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)

    // Java-WebSocket for realtime voice
    implementation(libs.java.websocket)

    // MQTT (Eclipse Paho — for EMQX 连接、订阅/发布)
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")

    // SSH (sshj + bcprov — for Termux SSH backend; bcprov 1.78+ supports X25519)
    implementation(libs.sshj) {
        // 排除 sshj 自带的旧版 bcprov,用下面的新版
        exclude(group = "org.bouncycastle", module = "bcprov-jdk18on")
    }
    implementation(libs.bcprov)

    // Markwon (Markdown + LaTeX/tables rendering for chat bubbles)
    implementation(libs.bundles.markwon)

    // Retrofit for V2 Memory API
    implementation(libs.retrofit)

    implementation("com.squareup.retrofit2:converter-gson:${libs.versions.retrofit.get()}")

    // Security
    implementation(libs.androidx.security.crypto)

    // SwipeRefreshLayout
    implementation(libs.androidx.swiperefreshlayout)

    // WebView(WebViewAssetLoader 把 assets/file_preview/ 映射到 https://appassets.androidplatform.net/assets/)
    implementation(libs.androidx.webkit)

    // Transition (AutoTransition, TransitionManager)
    implementation(libs.androidx.transition)

    // Gson
    implementation(libs.gson)
    // 无需外部模板引擎依赖

    // Jsoup for HTML parsing and rewriting (MCP Apps)
    implementation("org.jsoup:jsoup:1.17.2")

    // Sherpa-onnx for wake word detection
    implementation(files("libs/sherpa-onnx-1.12.18.aar"))

    // 高德地图 SDK (本地aar包，包含地图显示、搜索、定位)
    implementation(files("libs/Lite3dMap_1.2.0_AMapSearch_9.7.4_AMapLocation_11.1.200_20260424.aar"))

    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)

    // Shizuku (Shell 命令执行)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // 文件解析
    // 注意：pdfbox-android 自带 Bouncy Castle 1.72（jdk15to18），与 minio 引入的 1.78（jdk18on）
    // 存在类冲突（如 org.bouncycastle.asn1.ASN1Integer）。这里排除旧版 BC，
    // 统一使用 minio 传递的 BC 1.78。Bouncy Castle API 跨版本兼容，不影响 pdfbox-android 内部使用。
    implementation(libs.pdfbox.android) {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
    }
    implementation(libs.android.pdf.viewer)
    implementation(libs.android.doc.viewer)
    implementation(libs.poi.ooxml)
    implementation(libs.poi.scratchpad)
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // MinIO 对象存储
    implementation(libs.minio)

    // StAX API
    implementation("javax.xml.stream:stax-api:1.0-2")
    // StAX 实现（Woodstox）
    implementation("org.codehaus.woodstox:woodstox-core-asl:4.4.1")

    // YAML 解析 (kotlinx.serialization 的 YAML 前端)
    implementation(libs.kaml)

    // Testing
    testImplementation(libs.junit)
    testImplementation("io.mockk:mockk:1.13.8")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    // JVM 单元测试需要 org.json(Android 平台内置,JVM 走显式依赖)
    testImplementation("org.json:json:20231013")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
}