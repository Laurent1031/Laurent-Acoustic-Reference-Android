package com.laurent.acousticreference.data

/** 樂器分類（iOS InstrumentCategory，raw 值同母本 cat）。 */
enum class InstrumentCategory(val wire: String) {
    WESTERN_WIND("western_wind"),
    WESTERN_STR("western_str"),
    CHINESE("chinese"),
    BAND("band"),
    CUSTOM("custom");

    companion object {
        fun fromWire(value: String?): InstrumentCategory? =
            entries.firstOrNull { it.wire == value }
    }
}

/** 樂器快捷目標音（母本 refTargets 的 {label, note}）。 */
data class InstrumentRefTarget(
    val note: String,
    val label: String,
)

/**
 * 一種樂器（母本 INSTRUMENTS 一筆／自訂樂器一筆，同構；對照 iOS Instrument）。
 * 內建目錄由階段 4 自母本程式化抽取（instruments.json 同源），本類只定義形狀。
 * name 為 zh-TW 渲染值（抽取時查母本字典），其餘欄位為母本原值。
 */
data class Instrument(
    val id: String,
    val category: InstrumentCategory,
    /** 母本 catLabel 的 zh-TW 渲染（如 "WOODWIND · 西洋木管"）；自訂樂器恆 "CUSTOM · 自訂樂器"。 */
    val categoryLabel: String,
    /** zh-TW 顯示名。 */
    val name: String,
    val englishName: String,
    val keyName: String,
    /** 母本 trans：記譜音 midi = 實音 midi − transposition。 */
    val transposition: Int,
    val minFrequency: Double,
    val maxFrequency: Double,
    val refTargets: List<InstrumentRefTarget>? = null,
    val stringNotes: List<String>? = null,
    val isGuzheng: Boolean = false,
    val isCustom: Boolean = false,
) {
    /** 母本 instDisplayName／頂行樂器名格式：`${name} · ${en}`。 */
    val displayName: String get() = "$name · $englishName"
}

/**
 * 樂器目錄存取接口（階段 4 樂器庫實現；數據層與設定頁只依賴本接口）。
 * isDegraded = 目錄載入失敗的降級態：此時健全化必須跳過（比照 iOS——
 * 一次性的資源故障不得把收藏修剪後永久寫回）。
 */
interface InstrumentProvider {
    /** 內建＋自訂的解析（自訂優先，與 iOS AppStore.instrument(id:) 同序由 Repository 組合）。 */
    fun builtin(id: String): Instrument?
    fun builtins(): List<Instrument>
    fun builtinIds(): Set<String>
    val isDegraded: Boolean
}

/** 目錄未接線時的保底實現：恆降級態，令健全化跳過、收藏原值保留，不丟數據。 */
object EmptyInstrumentProvider : InstrumentProvider {
    override fun builtin(id: String): Instrument? = null
    override fun builtins(): List<Instrument> = emptyList()
    override fun builtinIds(): Set<String> = emptySet()
    override val isDegraded: Boolean = true
}
