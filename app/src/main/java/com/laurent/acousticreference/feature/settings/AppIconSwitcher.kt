package com.laurent.acousticreference.feature.settings

/**
 * App 圖標選項（對照 iOS 設定頁三項：跟隨系統／深色／淺色）。
 * iOS 以 alternate icon 實現；安卓按規格書 §2 #29 以 activity-alias 實現（降級項），
 * 屬平台層（階段 6）接線點：設定頁只依賴本接口，不感知實現。
 */
enum class AppIconOption(val displaySourceKey: String) {
    FOLLOW_SYSTEM("跟随系统"),
    DARK("深色"),
    LIGHT("浅色"),
}

/** 圖標切換接口（平台層實現：activity-alias 啟停＋Themed Icon）。 */
interface AppIconSwitcher {
    fun currentIcon(): AppIconOption

    /** 切換圖標；成功回 true，失敗回 false（設定頁顯示「圖標切換失敗，請重試」）。 */
    fun setIcon(option: AppIconOption): Boolean
}

/** 平台層未接線時的保底實現：恆跟隨系統、切換回失敗（設定頁據此顯示失敗提示，不靜默假裝成功）。 */
object UnavailableAppIconSwitcher : AppIconSwitcher {
    override fun currentIcon(): AppIconOption = AppIconOption.FOLLOW_SYSTEM
    override fun setIcon(option: AppIconOption): Boolean = false
}
