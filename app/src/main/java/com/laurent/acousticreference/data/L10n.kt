package com.laurent.acousticreference.data

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * 運行期本地化服務（對照 iOS L10n）：1:1 複刻母本的字典模型——
 * 以 zh-CN 源串為鍵查表，未命中回源串本身。
 *
 * 實現：源串 → 資源 id 對照表由 L10nStrings（自動生成）提供；
 * 資源本體在 res/values-<lang>/strings_i18n.xml（預設 = zh-TW，其餘 7 語各一份），
 * 查表經 createConfigurationContext 取得目標語言的 Resources，
 * Android 的資源回退（缺譯回預設 zh-TW）與 iOS 的「字典→supplement→源串」
 * 末端行為等價（生成時已把 supplement 併入同一資源集）。
 *
 * 語言真源在 AppState.language；UI 層觀察到變更後呼叫 [updateLanguage] 同步進本服務
 * （與 iOS ContentView onChange 單向同步同構）。[language] 為 Compose 可觀察狀態，
 * 切換時所有以 [t] 取串的組件自動重組。
 */
object L10n {

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var localizedResources: android.content.res.Resources? = null

    /** 目前語言（Compose 可觀察；僅經 updateLanguage 變更）。 */
    var language: AppLanguage by mutableStateOf(AppLanguage.ZH_TW)
        private set

    /** App 啟動時呼叫一次（Application 或首個 Activity）。 */
    fun init(context: Context) {
        appContext = context.applicationContext
        applyLocale()
    }

    // 不可名為 setLanguage：會與 var language 的 JVM setter 簽名相撞（CI run #8）。
    fun updateLanguage(newLanguage: AppLanguage) {
        if (language == newLanguage && localizedResources != null) return
        language = newLanguage
        applyLocale()
    }

    private fun applyLocale() {
        val base = appContext ?: return
        val config = Configuration(base.resources.configuration)
        config.setLocale(language.resourceLocale())
        localizedResources = base.createConfigurationContext(config).resources
    }

    /** 查表：源串 → 本地化字串；未收錄或資源缺失回源串本身（母本同）。 */
    fun t(source: String): String {
        language // Compose snapshot read：語言切換時取串組件自動重組。
        val resId = L10nStrings.RES_ID[source] ?: return source
        val resources = localizedResources ?: return source
        return try {
            resources.getString(resId)
        } catch (e: Exception) {
            source
        }
    }

    /** 帶格式參數的查表（模板中的 %d／%s 已於生成時自母本 %@／%ld 轉換）。 */
    fun t(source: String, vararg args: Any): String {
        val template = t(source)
        return try {
            String.format(language.toLocale(), template, *args)
        } catch (e: Exception) {
            template
        }
    }

    /** 目前語言的 Locale（供數字／日期格式化）。 */
    fun currentLocale(): Locale = language.toLocale()
}
