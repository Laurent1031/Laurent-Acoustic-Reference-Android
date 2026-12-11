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
        val seenIds = HashSet<String>()
        for (i in 0 until instrumentsJson.length()) {
            val obj = instrumentsJson.optJSONObject(i) ?: continue
            val inst = parseInstrument(obj) ?: continue
            // id 重複保留首筆（與收藏／選中解析的 firstOrNull 口徑一致）。
            if (!seenIds.add(inst.id)) continue
            instruments.add(inst)
        }
        if (instruments.isEmpty()) return null

        val categories = ArrayList<InstrumentCategoryEntry>()
        val categoriesJson = root.optJSONArray("categories")
        if (categoriesJson != null) {
            for (i in 0 until categoriesJson.length()) {
                val obj = categoriesJson.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                if (InstrumentCategory.entries.none { it.rawValue == id }) continue
                val name = obj.optString("name")
                if (name.isBlank()) continue
                if (categories.any { it.category.rawValue == id }) continue
                categories.add(
                    InstrumentCategoryEntry(
                        InstrumentCategory.fromRaw(id),
                        name,
                    )
                )
            }
        }

        val guzheng = root.optJSONObject("guzheng")
        // 古箏表驗證：調號只收單字母音名、半音偏移須為有限整數且在
        // 一個八度內、定弦表只收非空音名字串；壞項丟棄不整表失敗。
        val keyOrder = guzheng?.optJSONArray("keyOrder")?.toStringList()
            ?.filter { it.length == 1 && it[0] in 'A'..'G' }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?: listOf("D", "G", "C", "F", "A")
        val keySemitones = LinkedHashMap<String, Int>()
        val semitonesJson = guzheng?.optJSONObject("keySemitones")
        if (semitonesJson != null) {
            val keys = semitonesJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key.length != 1 || key[0] !in 'A'..'G') continue
                val value = semitonesJson.opt(key) as? Number ?: continue
                val semis = value.toDouble()
                if (!semis.isFinite() || semis % 1.0 != 0.0) continue
                if (semis < -12 || semis > 12) continue
                keySemitones[key] = semis.toInt()
            }
        }
        val tunings = LinkedHashMap<String, List<String>>()
        val tuningsJson = guzheng?.optJSONObject("tunings")
        if (tuningsJson != null) {
            val keys = tuningsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key.length != 1 || key[0] !in 'A'..'G') continue
                val notes = tuningsJson.optJSONArray(key)?.toStringList()
                    ?.filter { it.isNotBlank() }
                    ?: continue
                if (notes.isEmpty()) continue
                tunings[key] = notes
            }
        }
        return CatalogData(instruments, categories, keyOrder, keySemitones, tunings)
    }

    /**
     * 單筆樂器解析＋語義驗證（2026-12-11 補強；此前只擋空 id，
     * 壞音域／未知類別／空名會直進目錄與檢測音域）。任一項不合
     * 整筆丟棄（呼叫端逐筆容錯）：
     * - id／name 非空白；category 須為已知 rawValue（不再靜默回落
     *   CUSTOM 把內建樂器塞進自訂頁）；
     * - transposition 須為整數且在 ±24 半音內（目錄實值 −21…+12）；
     * - min/maxFrequency 須為有限正數、max > min，且在可聞／檢測
     *   合理域內（10…20000 Hz，目錄實值 27.5…4200）；
     * - refTargets 只收 note／label 皆非空的筆；stringNotes 只收
     *   非空字串；isGuzheng／isCustom 型別不符退 false。
     * 自訂樂器經 AppGraph 橋樑亦走本函數，同一驗證口徑。
     */
    internal fun parseInstrument(obj: JSONObject): Instrument? {
        val id = obj.optString("id").trim()
        if (id.isEmpty()) return null
        val name = obj.optString("name").trim()
        if (name.isEmpty()) return null
        val categoryRaw = obj.optString("category")
        val category = InstrumentCategory.entries
            .firstOrNull { it.rawValue == categoryRaw } ?: return null
        val transNumber = obj.opt("transposition") as? Number ?: return null
        val transDouble = transNumber.toDouble()
        if (!transDouble.isFinite() || transDouble % 1.0 != 0.0) return null
        if (transDouble < -24 || transDouble > 24) return null
        val minF = (obj.opt("minFrequency") as? Number)?.toDouble() ?: return null
        val maxF = (obj.opt("maxFrequency") as? Number)?.toDouble() ?: return null
        if (!minF.isFinite() || !maxF.isFinite()) return null
        if (minF < 10.0 || maxF > 20000.0 || maxF <= minF) return null
        val refTargets = obj.optJSONArray("refTargets")?.let { array ->
            val list = ArrayList<InstrumentRefTarget>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val note = item.optString("note").trim()
                val label = item.optString("label").trim()
                if (note.isEmpty() || label.isEmpty()) continue
                list.add(InstrumentRefTarget(note = note, label = label))
            }
            list.ifEmpty { null }
        }
        return Instrument(
            id = id,
            category = category,
            categoryLabel = obj.optString("categoryLabel"),
            name = name,
            englishName = obj.optString("englishName"),
            keyName = obj.optString("keyName"),
            transposition = transDouble.toInt(),
            minFrequency = minF,
            maxFrequency = maxF,
            refTargets = refTargets,
            stringNotes = obj.optJSONArray("stringNotes")?.toStringList()
                ?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() },
            isGuzheng = obj.opt("isGuzheng") as? Boolean ?: false,
            isCustom = obj.opt("isCustom") as? Boolean ?: false,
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
        // 非有限音域以 0 落盤（org.json put(Double) 遇 NaN 拋錯），
        // 回讀時 parseInstrument 驗證會丟棄該筆。
        obj.put("minFrequency", if (inst.minFrequency.isFinite()) inst.minFrequency else 0.0)
        obj.put("maxFrequency", if (inst.maxFrequency.isFinite()) inst.maxFrequency else 0.0)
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
