import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    ndkVersion = "27.2.12479018"
    namespace = "com.laurent.acousticreference"
    compileSdk = 36 // 2026-12-11：backdrop 1.0.0 + Compose BOM 2025.12.00 要求（CI run #2 修復）；targetSdk 維持 35 不變運行行為

    defaultConfig {
        applicationId = "com.laurent.acousticreference"
        minSdk = 29 // TODO 定稿：AGSL 需 API 33、AAudio MMAP 需 API 31，低版本走降級路徑（見規格書 §5）
        targetSdk = 35 // TODO 定稿
        // versionCode 隨 CI run number 遞增，確保系統認新版可覆蓋安裝；本地/無環境變量時為 1
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1)
        versionName = "1.0.6"

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
                // CI run #6: CXX1212 "minSdkVersion 26 but STL requires >= 27"
                // despite minSdk=29 + c++_static. Oboe official integration
                // requires the shared STL; pin platform explicitly to
                // android-29 so prefab/STL validation sees API 29, not 26.
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DANDROID_PLATFORM=android-29"
                // NDK r27 requires an explicit opt-in for 16 KB Android devices.
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    signingConfigs {
        // 固定自簽（直裝分發用，非 Play 正式簽名）：keystore 以 base64 文本進版控
        // （signing/laurent-debug.p12.b64），建置時解碼到 build 目錄。取捨：任何人
        // 拿到倉庫都能以同一簽名打包——直裝場景可接受，換來每輪 CI 同簽名、
        // 可覆蓋安裝保留數據；若日後上架 Play，須另建正式 keystore 走 secret 注入。
        create("laurentDebug") {
            val b64 = rootProject.file("signing/laurent-debug.p12.b64")
            val decoded = layout.buildDirectory.file("signing/laurent-debug.p12").get().asFile
            if (b64.exists()) {
                decoded.parentFile.mkdirs()
                // CI run #12: `java` in Kotlin DSL resolves to the Java plugin
                // extension accessor, so java.util.Base64 is unresolved; use
                // the imported Base64 class directly.
                decoded.writeBytes(Base64.getMimeDecoder().decode(b64.readText()))
                storeFile = decoded
            }
            storePassword = "laurent-debug"
            keyAlias = "laurent-debug"
            keyPassword = "laurent-debug"
            storeType = "PKCS12"
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("laurentDebug")
        }
        release {
            isMinifyEnabled = false // TODO 定稿：評估 R8 對 JNI 邊界的影響後再開
            signingConfig = signingConfigs.getByName("laurentDebug")
        }
    }
    // App language may differ from the system locale. Keep all dictionaries available offline.
    bundle { language { enableSplit = false } }
    buildFeatures {
        compose = true
        prefab = true // Oboe prefab（規格書 §4.6 定稿選型）
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        // Kotlin 2.4.21：舊 kotlinOptions.jvmTarget = "17" 已為 error（CI run #3），改 compilerOptions DSL
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // TODO 定稿：版本改走 libs.versions.toml 鎖定
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended") // CI run #4: Icons.Filled/Outlined
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    // C 線 2026-12-11 新增：collectAsStateWithLifecycle（lifecycle-aware
    // 收集，背景停收高頻狀態）；版本與 lifecycle-viewmodel-compose 對齊。
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // 整合批（2026-12-10）：多條線以傳遞依賴取得 coroutines（DataStore／
    // Lifecycle 帶入），版本漂移風險高——改為顯式宣告鎖版，與 Kotlin 2.0.21 同期穩定版對齊。
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.window:window:1.3.0") // 折疊屏姿態/尺寸級別
    // 玻璃雙軌（調研定稿 §4.6）：G2 AndroidLiquidGlass（Backdrop，鎖版本＋
    // 自封裝一層，見 ui/components）、G1 Haze 1.6.9（現行穩定線；2.0 為 alpha 不用）。
    // 坐標與版本以 2026-12-10 上網核實為準，首次 CI 建置時以解析結果覆核。
    implementation("io.github.kyant0:backdrop:1.0.0") // 2.0.1 要求 compileSdk 37/AGP 9.1，降至 1.0.0（API 同名：drawBackdrop/layerBackdrop/blur/lens/vibrancy）
    implementation("dev.chrisbanes.haze:haze:1.6.9")
    implementation("dev.chrisbanes.haze:haze-materials:1.6.9")
    // Oboe（Google 官方，Apache-2.0）以 prefab 形式引入；版本鎖 1.11.2
    // （規格書 §4.6：該版起 AudioStreamRoutingCallback 接口有變，升級須按新 headers 重編）
    implementation("com.google.oboe:oboe:1.11.2")
}
