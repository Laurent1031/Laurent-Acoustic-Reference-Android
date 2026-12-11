// 2026-12-11 CI run #2 修復：backdrop 2.0.1 要求 compileSdk 37 + AGP 9.1.0
//（Compose 1.12.0 傳遞依賴），與本專案 AGP 8.x 線不相容。改走已驗證組合：
// AGP 8.13.2 + Kotlin 2.4.21 + Compose BOM 2025.12.00 + backdrop 1.0.0 +
// compileSdk 36（見 app/build.gradle.kts）。Gradle 需 8.13（workflow 已同步）。
plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
