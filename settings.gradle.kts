// 草稿 — 待 Android SDK 環境確認後定稿（本機無 Android SDK，未驗證可編譯）。
// 版本號為立項佔位值，定稿時以當時穩定版為準。
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "AcousticReference"
include(":app")
