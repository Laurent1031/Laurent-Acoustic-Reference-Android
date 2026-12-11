package com.laurent.acousticreference.feature.instruments

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 內建樂器目錄：自 assets/instruments.json 載入。該檔與 iOS
 * Resources/instruments.json 為同一抽取源（自網頁版母本 INSTRUMENTS
 * 程式化抽取，逐種 trans/minF/maxF 與原文比對零不一致，見 iOS 專案
 * tools/extraction-report.txt）；安卓端逐字複製同一檔，不另行謄抄。
 *
 * 解析用 Android 內建 org.json（零第三方依賴，比照 iOS 零依賴原則）。
 * 載入失敗（資源缺失／解析錯誤／清單為空）時退回僅含預設樂器的最小
 * 目錄並立 [isDegraded] 旗標——收藏健全化據此跳過，避免一次性資源
 * 故障把用戶收藏永久修剪寫回（對照 iOS AppStore 的降級防線）。
 */
object InstrumentCatalog {

    private var loaded: CatalogData? = null
    private var attempted: Boolean = false

    private data class CatalogData(
        val instruments: List<Instrument>,
        val categories: List<InstrumentCategoryEntry>,
        val guzhengKeyOrder: List<String>,
        val guzhengKeySemitones: Map<String, Int>,
        val guzhengTunings: Map<String, List<String>>,
    )

    /** 須在任何讀取前呼叫一次（Application 或樂器庫入口）；重複呼叫無副作用。 */
    @Synchronized
    fun load(context: Context) {
        if (attempted) return
        loaded = try {
            val raw = context.assets.open("instruments.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            parse(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
        // 成功才立旗標：失敗允許下次重試，不永久降級。
        if (loaded != null) attempted = true
    }

    /** 目錄是否處於保險絲降級態（資源載入失敗、僅剩兜底樂器）。 */
    val isDegraded: Boolean get() = loaded == null

    /** 母本 allInstruments() 的內建部分，順序與母本 INSTRUMENTS 一致。 */
    val builtins: List<Instrument> get() = loaded?.instruments ?: listOf(fallbackAltoSax)

    fun builtin(id: String): Instrument? = builtins.firstOrNull { it.id == id }

    /** 樂器庫分頁（五大類，順序與母本分頁一致）；名稱隨 JSON（zh-TW 渲染值）。 */
    val categories: List<InstrumentCategoryEntry>
        get() {
            val entries = loaded?.categories
            if (entries != null && entries.size == InstrumentCategory.entries.size) {
                return entries
            }
            return listOf(
                InstrumentCategoryEntry(InstrumentCategory.WESTERN_WIND, "西洋管樂"),
                InstrumentCategoryEntry(InstrumentCategory.WESTERN_STR, "弦樂鍵盤"),
                InstrumentCategoryEntry(InstrumentCategory.CHINESE, "民族樂團"),
                InstrumentCategoryEntry(InstrumentCategory.BAND, "現代樂隊"),
                InstrumentCategoryEntry(InstrumentCategory.CUSTOM, "自訂"),
            )
        }

    fun categoryName(category: InstrumentCategory): String =
        categories.firstOrNull { it.category == category }?.name ?: ""

    // MARK: - 古箏

    /** 調號選擇順序（母本 guzhengKeySelect）：D、G、C、F、A。 */
    val guzhengKeyOrder: List<String>
        get() = loaded?.guzhengKeyOrder ?: listOf("D", "G", "C", "F", "A")

    /** 母本 GUZHENG_KEY_SEMITONES。 */
    val guzhengKeySemitones: Map<String, Int>
        get() = loaded?.guzhengKeySemitones
            ?: mapOf("C" to 0, "D" to 2, "F" to 5, "G" to 7, "A" to 9)

    /** 母本 GUZHENG_TUNINGS：調號 → 21 弦實音（高→低）。 */
    fun guzhengTuning(key: String): List<String> =
        loaded?.guzhengTunings?.get(key)
            ?: loaded?.guzhengTunings?.get("D")
            ?: emptyList()

    /** 資源缺失時的保險絲預設樂器（母本 INSTRUMENTS[0]，與 iOS 兜底逐值一致）。 */
    val fallbackAltoSax: Instrument = Instrument(
        id = "alto_sax",
        category = InstrumentCategory.WESTERN_WIND,
        categoryLabel = "WOODWIND · 西洋木管",
        name = "中音薩克斯",
        englishName = "Alto Sax",
        keyName = "1 = E♭",
        transposition = -9,
        minFrequency = 130.0,
        maxFrequency = 1200.0,
        refTargets = listOf(
            InstrumentRefTarget("A4", "樂團A4（記F♯5）"),
            InstrumentRefTarget("B♭4", "管樂B♭4（記G5）"),
            InstrumentRefTarget("E♭4", "本調Do（實E♭4）"),
        ),
        stringNotes = null,
        isGuzheng = false,
        isCustom = false,
    )

    // MARK: - 解析

    private fun parse(root: JSONObject): CatalogData? {
        val instrumentsJson = root.optJSONArray("instruments") ?: return null
        val instruments = ArrayList<Instrument>()
        for (i in 0 until instrumentsJson.length()) {
            val obj = instrumentsJson.optJSONObject(i) ?: continue
            instruments.add(parseInstrument(obj) ?: continue)
        }
        if (instruments.isEmpty()) return null

        val categories = ArrayList<InstrumentCategoryEntry>()
        val categoriesJson = root.optJSONArray("categories")
        if (categoriesJson != null) {
            for (i in 0 until categoriesJson.length()) {
                val obj = categoriesJson.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                if (InstrumentCategory.entries.none { it.rawValue == id }) continue
                categories.add(
                    InstrumentCategoryEntry(
                        InstrumentCategory.fromRaw(id),
                        obj.optString("name"),
                    )
                )
            }
        }

        val guzheng = root.optJSONObject("guzheng")
        val keyOrder = guzheng?.optJSONArray("keyOrder")?.toStringList()
            ?: listOf("D", "G", "C", "F", "A")
        val keySemitones = LinkedHashMap<String, Int>()
        val semitonesJson = guzheng?.optJSONObject("keySemitones")
        if (semitonesJson != null) {
            val keys = semitonesJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                keySemitones[key] = semitonesJson.optInt(key)
            }
        }
        val tunings = LinkedHashMap<String, List<String>>()
        val tuningsJson = guzheng?.optJSONObject("tunings")
        if (tuningsJson != null) {
            val keys = tuningsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                tunings[key] = tuningsJson.optJSONArray(key)?.toStringList() ?: emptyList()
            }
        }
        return CatalogData(instruments, categories, keyOrder, keySemitones, tunings)
    }

    internal fun parseInstrument(obj: JSONObject): Instrument? {
        val id = obj.optString("id")
        if (id.isEmpty()) return null
        val refTargets = obj.optJSONArray("refTargets")?.let { array ->
            val list = ArrayList<InstrumentRefTarget>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                list.add(
                    InstrumentRefTarget(
                        note = item.optString("note"),
                        label = item.optString("label"),
                    )
                )
            }
            list.ifEmpty { null }
        }
        return Instrument(
            id = id,
            category = InstrumentCategory.fromRaw(obj.optString("category")),
            categoryLabel = obj.optString("categoryLabel"),
            name = obj.optString("name"),
            englishName = obj.optString("englishName"),
            keyName = obj.optString("keyName"),
            transposition = obj.optInt("transposition"),
            minFrequency = obj.optDouble("minFrequency", 0.0),
            maxFrequency = obj.optDouble("maxFrequency", 0.0),
            refTargets = refTargets,
            stringNotes = obj.optJSONArray("stringNotes")?.toStringList(),
            isGuzheng = obj.optBoolean("isGuzheng", false),
            isCustom = obj.optBoolean("isCustom", false),
        )
    }

    internal fun instrumentToJson(inst: Instrument): JSONObject {
        val obj = JSONObject()
        obj.put("id", inst.id)
        obj.put("category", inst.category.rawValue)
        obj.put("categoryLabel", inst.categoryLabel)
        obj.put("name", inst.name)
        obj.put("englishName", inst.englishName)
        obj.put("keyName", inst.keyName)
        obj.put("transposition", inst.transposition)
        obj.put("minFrequency", inst.minFrequency)
        obj.put("maxFrequency", inst.maxFrequency)
        inst.refTargets?.let { targets ->
            val array = JSONArray()
            for (target in targets) {
                val item = JSONObject()
                item.put("note", target.note)
                item.put("label", target.label)
                array.put(item)
            }
            obj.put("refTargets", array)
        }
        inst.stringNotes?.let { notes ->
            val array = JSONArray()
            for (note in notes) array.put(note)
            obj.put("stringNotes", array)
        }
        obj.put("isGuzheng", inst.isGuzheng)
        obj.put("isCustom", inst.isCustom)
        return obj
    }

    private fun JSONArray.toStringList(): List<String> {
        val list = ArrayList<String>()
        for (i in 0 until length()) {
            val value = optString(i)
            if (value.isNotEmpty()) list.add(value)
        }
        return list
    }
}
