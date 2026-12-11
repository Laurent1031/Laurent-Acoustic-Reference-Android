// 草稿 — 待 Android SDK 環境確認後定稿（本機無 Android SDK，未驗證可編譯）。
// 插件版本為立項佔位值，定稿時統一在 gradle/libs.versions.toml 鎖定。
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
