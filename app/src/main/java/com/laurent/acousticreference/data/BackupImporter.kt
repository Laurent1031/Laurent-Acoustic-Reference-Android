package com.laurent.acousticreference.data

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * 網頁版備份匯入器（對照 iOS BackupImporter，規格書 §2 #16）。
 * 備份信封：`{ app: "LAURENT-Acoustic-Reference", v: 1, profile, settings }`
 * ——profile 為母本 localStorage `laurent_profile_v7` 的形狀、settings 為
 * `laurent_settings_v6` 的形狀。安卓經 SAF OpenDocument 選檔讀入（設定頁負責），
 * 本類只做純解析：先組裝 ImportPlan（零副作用），用戶確認後才由
 * SettingsRepository.applyImport 套用。
 *
 * 紀律（與 iOS 同）：
 * 1. 先做信封級驗證（app 字串須符、profile／settings 至少一段為物件）。
 * 2. 段級整段替換、欄位級容錯：枚舉值無法識別只跳該欄並記警告，不整份失敗；
 *    數值一律鉗制（a4 [430,450]、容差 [0.5,10]、玻璃 [8,96] 等，口徑與 StateJson 一致）。
 * 3. 警告與摘要以 zh-CN 源串組裝（顯示端經 L10n 查表本地化；含插值者在組裝期
 *    以 format 鍵本地化），與 iOS 返修批 7・A5 的裁決一致。
 */
object BackupImporter {

    const val EXPECTED_APP_TAG = "LAURENT-Acoustic-Reference"

    enum class ImportError { NOT_JSON, WRONG_APP, EMPTY_ENVELOPE }

    class ImportException(val error: ImportError) : Exception(error.name)

    /** 匯入計劃：欄位為 null = 備份未提供該欄，套用時保留現行值。 */
    data class ImportPlan(
        val hasProfile: Boolean = false,
        val hasSettings: Boolean = false,
        // profile 段：
        val primaryInstrumentId: String? = null,
        val favoriteInstrumentIds: List<String>? = null,
        val customInstruments: List<Instrument>? = null,
        val a4: Double? = null,
        val pitchMode: PitchMode? = null,
        val damping: DampingProfile? = null,
        val toleranceCents: Double? = null,
        val noiseGate: NoiseGateProfile? = null,
        val droneTimbre: DroneTimbre? = null,
        val droneFollow: Boolean? = null,
        val temperament: Temperament? = null,
        val justTonicPc: Int? = null,
        val autoMicOnEnter: Boolean? = null,
        val metronomeDefault: MetronomeSettings? = null,
        val metronomeUserPresets: List<MetronomePreset>? = null,
        // settings 段：
        val language: AppLanguage? = null,
        val appMode: AppMode? = null,
        val hapticsOn: Boolean? = null,
        val soundsOn: Boolean? = null,
        val themePreference: AppTheme? = null,
        val glassOpacity: Int? = null,
        // 背景（兩段共用映射）：
        val bgKind: String? = null,
        val bgColorHex: String? = null,
        val customBgImageData: ByteArray? = null,
        // 審計面：
        val unmappedKeys: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
        val summaryLines: List<String> = emptyList(),
    ) {
        // data class 含 ByteArray 欄位：equals/hashCode 以引用比較該欄，可接受（計劃為一次性物件）。
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImportPlan) return false
            return hasProfile == other.hasProfile && hasSettings == other.hasSettings &&
                primaryInstrumentId == other.primaryInstrumentId &&
                favoriteInstrumentIds == other.favoriteInstrumentIds &&
                customInstruments == other.customInstruments && a4 == other.a4 &&
                pitchMode == other.pitchMode && damping == other.damping &&
                toleranceCents == other.toleranceCents && noiseGate == other.noiseGate &&
                droneTimbre == other.droneTimbre && droneFollow == other.droneFollow &&
                temperament == other.temperament && justTonicPc == other.justTonicPc &&
                autoMicOnEnter == other.autoMicOnEnter &&
                metronomeDefault == other.metronomeDefault &&
                metronomeUserPresets == other.metronomeUserPresets &&
                language == other.language && appMode == other.appMode &&
                hapticsOn == other.hapticsOn && soundsOn == other.soundsOn &&
                themePreference == other.themePreference && glassOpacity == other.glassOpacity &&
                bgKind == other.bgKind && bgColorHex == other.bgColorHex &&
                ((customBgImageData == null && other.customBgImageData == null) ||
                    (customBgImageData != null && other.customBgImageData != null &&
                        customBgImageData.contentEquals(other.customBgImageData))) &&
                unmappedKeys == other.unmappedKeys && warnings == other.warnings &&
                summaryLines == other.summaryLines
        }

        override fun hashCode(): Int {
            var result = hasProfile.hashCode()
            result = 31 * result + hasSettings.hashCode()
            result = 31 * result + (primaryInstrumentId?.hashCode() ?: 0)
            result = 31 * result + (customBgImageData?.contentHashCode() ?: 0)
            result = 31 * result + summaryLines.hashCode()
            return result
        }
    }

    /** 可變組裝器（內部用）。 */
    private class PlanBuilder {
        var hasProfile = false
        var hasSettings = false
        var primaryInstrumentId: String? = null
        var favoriteInstrumentIds: List<String>? = null
        var customInstruments: List<Instrument>? = null
        var a4: Double? = null
        var pitchMode: PitchMode? = null
        var damping: DampingProfile? = null
        var toleranceCents: Double? = null
        var noiseGate: NoiseGateProfile? = null
        var droneTimbre: DroneTimbre? = null
        var droneFollow: Boolean? = null
        var temperament: Temperament? = null
        var justTonicPc: Int? = null
        var autoMicOnEnter: Boolean? = null
        var metronomeDefault: MetronomeSettings? = null
        var metronomeUserPresets: List<MetronomePreset>? = null
        var language: AppLanguage? = null
        var appMode: AppMode? = null
        var hapticsOn: Boolean? = null
        var soundsOn: Boolean? = null
        var themePreference: AppTheme? = null
        var glassOpacity: Int? = null
        var bgKind: String? = null
        var bgColorHex: String? = null
        var customBgImageData: ByteArray? = null
        val warnings = mutableListOf<String>()

        fun build(unmappedKeys: List<String>): ImportPlan {
            val plan = ImportPlan(
                hasProfile = hasProfile, hasSettings = hasSettings,
                primaryInstrumentId = primaryInstrumentId,
                favoriteInstrumentIds = favoriteInstrumentIds,
                customInstruments = customInstruments, a4 = a4, pitchMode = pitchMode,
                damping = damping, toleranceCents = toleranceCents, noiseGate = noiseGate,
                droneTimbre = droneTimbre, droneFollow = droneFollow,
                temperament = temperament, justTonicPc = justTonicPc,
                autoMicOnEnter = autoMicOnEnter, metronomeDefault = metronomeDefault,
                metronomeUserPresets = metronomeUserPresets, language = language,
                appMode = appMode, hapticsOn = hapticsOn, soundsOn = soundsOn,
                themePreference = themePreference, glassOpacity = glassOpacity,
                bgKind = bgKind, bgColorHex = bgColorHex,
                customBgImageData = customBgImageData,
                unmappedKeys = unmappedKeys, warnings = warnings.toList(),
                summaryLines = emptyList(),
            )
            return plan.copy(summaryLines = buildSummary(plan))
        }
    }

    /**
     * 組裝匯入計劃。[builtinCatalogIds] 為內建目錄 id 集（收藏／主樂器解析口徑，
     * 與 iOS 同：以內建目錄為準）。解析失敗拋 [ImportException]。
     */
    fun makePlan(jsonText: String, builtinCatalogIds: Set<String>): ImportPlan {
        val envelope = try { JSONObject(jsonText) } catch (e: Exception) {
            throw ImportException(ImportError.NOT_JSON)
        }
        if (envelope.optStringOrNull("app") != EXPECTED_APP_TAG) {
            throw ImportException(ImportError.WRONG_APP)
        }
        val profile = envelope.optJSONObject("profile")
        val settings = envelope.optJSONObject("settings")
        if (profile == null && settings == null) {
            throw ImportException(ImportError.EMPTY_ENVELOPE)
        }
        val b = PlanBuilder()
        b.hasProfile = profile != null
        b.hasSettings = settings != null

        if (envelope.optBooleanOrNull("bgOmitted") == true) {
            b.warnings.add("备份未包含背景图（母本导出时已省略）")
        }

        // 自訂樂器先行（收藏／主樂器解析依賴它，與 iOS makePlan 同序）。
        var importedCustoms: List<Instrument> = emptyList()
        // 型別非陣列時不賦值：保留現行自訂樂器，不因型別漂移整段清空。
        profile?.optJSONArray("customInstruments")?.let { raw ->
            importedCustoms = mapCustomInstruments(raw, b)
            b.customInstruments = importedCustoms
        }
        // 收藏／主樂器解析含匯入的自訂樂器，不只內建目錄。
        val resolvableIds = builtinCatalogIds + importedCustoms.map { it.id }
        if (profile != null) mapProfile(profile, resolvableIds, b)
        if (settings != null) mapSettings(settings, b)

        val unmapped = sortedSetOf<String>()
        if (profile != null) {
            val keys = profile.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k !in KNOWN_PROFILE_KEYS) unmapped.add(k)
            }
        }
        if (settings != null) {
            val keys = settings.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k !in KNOWN_SETTINGS_KEYS) unmapped.add(k)
            }
        }
        return b.build(unmapped.toList())
    }

    private val KNOWN_PROFILE_KEYS = setOf(
        "defaultA4", "pitchMode", "damping", "tolerance",
        "noiseGate", "droneTimbre", "droneFollow", "temperament",
        "justTonicPc", "autoMicOnEnter",
        "favoriteInstIds", "primaryInstId", "customInstruments",
        "metroPresets",
        "defaultBpm", "defaultBeats", "defaultNoteUnit",
        "dottedBeat", "defaultTimbre",
        "defaultSubdivision", "defaultBeatAccents",
        "defaultBluetoothCompMs", "defaultGapEnabled",
        "defaultGapSoundBars", "defaultGapSilentBars",
        "defaultGrouping",
        "bgKind", "bgColor", "customBgDataUrl",
    )

    private val KNOWN_SETTINGS_KEYS = setOf(
        "lang", "mode", "hapticsOn", "soundsOn", "themeMode",
        "glassAlpha", "bgKind", "bgColor", "customBgDataUrl",
    )

    // MARK: profile 段

    private fun mapProfile(profile: JSONObject, catalogIds: Set<String>, b: PlanBuilder) {
        profile.optDoubleOrNull("defaultA4")?.let { b.a4 = TunerSettings.clampA4(it) }
        profile.optStringOrNull("pitchMode")?.let { s ->
            b.pitchMode = PitchMode.fromWire(s)
            if (b.pitchMode == null) b.warnings.add("pitchMode 值无法识别，已跳过")
        }
        profile.optStringOrNull("damping")?.let { s ->
            b.damping = DampingProfile.fromWire(s)
            if (b.damping == null) b.warnings.add("damping 值无法识别，已跳过")
        }
        profile.optDoubleOrNull("tolerance")?.let {
            b.toleranceCents = TunerSettings.clampTolerance(it)
        }
        profile.optStringOrNull("noiseGate")?.let { s ->
            b.noiseGate = NoiseGateProfile.fromWire(s)
            if (b.noiseGate == null) b.warnings.add("noiseGate 值无法识别，已跳过")
        }
        profile.optStringOrNull("droneTimbre")?.let { s ->
            b.droneTimbre = DroneTimbre.fromWire(s)
            if (b.droneTimbre == null) b.warnings.add("droneTimbre 值无法识别，已跳过")
        }
        profile.optBooleanOrNull("droneFollow")?.let { b.droneFollow = it }
        profile.optStringOrNull("temperament")?.let { s ->
            b.temperament = Temperament.fromWire(s)
            if (b.temperament == null) b.warnings.add("temperament 值无法识别，已跳过")
        }
        profile.optIntOrNull("justTonicPc")?.let {
            b.justTonicPc = TunerSettings.normalizePc(it)
        }
        profile.optBooleanOrNull("autoMicOnEnter")?.let { b.autoMicOnEnter = it }

        mapBackground(profile, b)

        // 收藏：只留目錄可解析的 id、去重保序；全滅時退回預設三件（與載入健全化同口徑）。
        profile.optJSONArray("favoriteInstIds")?.let { rawFavs ->
            val seen = HashSet<String>()
            val favs = mutableListOf<String>()
            for (i in 0 until rawFavs.length()) {
                val id = rawFavs.opt(i) as? String ?: continue
                if (catalogIds.contains(id) && seen.add(id)) favs.add(id)
            }
            if (favs.isEmpty()) {
                b.favoriteInstrumentIds =
                    listOf("alto_sax", "piano", "violin").filter { catalogIds.contains(it) }
                b.warnings.add("备份收藏无法解析，已退回预设收藏")
            } else {
                b.favoriteInstrumentIds = favs
            }
        }

        // 主樂器：可解析才映射（套用時同時設為選中樂器——母本匯入後重載即以 primary 為目前樂器）。
        profile.optStringOrNull("primaryInstId")?.let { s ->
            if (catalogIds.contains(s)) {
                b.primaryInstrumentId = s
            } else {
                b.warnings.add("primaryInstId 指向不存在的乐器，已跳过")
            }
        }

        mapMetronomeDefault(profile, b)
        mapUserPresets(profile, b)
    }

    /** 節拍器預設參數：母本五欄任一出現即組成整份快照；原生擴展七鍵一併讀回（往返不丟欄）。 */
    private fun mapMetronomeDefault(profile: JSONObject, b: PlanBuilder) {
        val metroKeys = listOf(
            "defaultBpm", "defaultBeats", "defaultNoteUnit", "dottedBeat", "defaultTimbre",
            "defaultSubdivision", "defaultBeatAccents", "defaultBluetoothCompMs",
            "defaultGapEnabled", "defaultGapSoundBars", "defaultGapSilentBars", "defaultGrouping",
        )
        if (metroKeys.none { profile.has(it) && !profile.isNull(it) }) return
        val beats = (profile.optIntOrNull("defaultBeats") ?: 4).coerceIn(1, 12)
        val rawUnit = profile.optIntOrNull("defaultNoteUnit") ?: 4
        val unit = if (rawUnit in MetronomeSettings.VALID_BEAT_UNITS) rawUnit else 4
        val dotted = profile.optBooleanOrNull("dottedBeat") ?: false
        val timbre = MetronomeTimbre.fromWire(profile.optStringOrNull("defaultTimbre"))
            ?: MetronomeTimbre.WOODBLOCK
        var metro = MetronomeSettings(
            beatsPerBar = beats, beatUnit = unit, dottedBeat = dotted, timbre = timbre,
        )
        profile.optIntOrNull("defaultBpm")?.let { metro = metro.copy(bpm = metro.clampedBpm(it)) }
        profile.optIntOrNull("defaultSubdivision")?.let {
            metro = metro.copy(subdivision = it.coerceIn(1, 5))
        }
        profile.optIntOrNull("defaultBluetoothCompMs")?.let {
            metro = metro.copy(bluetoothCompMs = it.coerceIn(0, 300))
        }
        profile.optBooleanOrNull("defaultGapEnabled")?.let { metro = metro.copy(gapEnabled = it) }
        profile.optIntOrNull("defaultGapSoundBars")?.let {
            metro = metro.copy(gapSoundBars = it.coerceIn(1, 16))
        }
        profile.optIntOrNull("defaultGapSilentBars")?.let {
            metro = metro.copy(gapSilentBars = it.coerceIn(1, 16))
        }
        profile.optJSONObject("defaultGrouping")?.let { rawGrouping ->
            val grouping = mutableMapOf<String, List<Int>>()
            val keys = rawGrouping.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = rawGrouping.optJSONArray(k) ?: continue
                val groups = (0 until arr.length()).mapNotNull { i -> (arr.opt(i) as? Number)?.toInt() }
                if (groups.size == arr.length() && groups.isNotEmpty() && groups.all { it >= 1 }) {
                    grouping[k] = groups
                }
            }
            metro = metro.copy(groupingBySignature = grouping)
        }
        // 重音：備份有自訂重音且長度合拍數才直用，否則以拍號預設生成（舊備份路徑）。
        val rawAccents = profile.optJSONArray("defaultBeatAccents")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> (arr.opt(i) as? Number)?.toInt() }
                .takeIf { it.size == arr.length() }
        }
        metro = if (rawAccents != null && rawAccents.size == metro.beatsPerBar) {
            metro.copy(beatAccents = rawAccents.map { it.coerceIn(0, 3) })
        } else {
            metro.copy(beatAccents = MetronomeSettings.defaultAccents(metro.beatsPerBar, metro.beatUnit))
        }
        b.metronomeDefault = metro
    }

    /** 用戶節拍器預置（母本 metroPresets 的形狀）：逐筆容錯、id 去重。 */
    private fun mapUserPresets(profile: JSONObject, b: PlanBuilder) {
        val rawPresets = profile.optJSONArray("metroPresets") ?: return
        val presets = mutableListOf<MetronomePreset>()
        val seen = HashSet<String>()
        for (i in 0 until rawPresets.length()) {
            val dict = rawPresets.optJSONObject(i) ?: continue
            val id = dict.optStringOrNull("id")?.takeIf { it.isNotEmpty() } ?: continue
            val name = dict.optStringOrNull("name")?.takeIf { it.isNotEmpty() } ?: continue
            if (!seen.add(id)) continue
            val unit = dict.optIntOrNull("noteUnit") ?: 4
            presets.add(
                MetronomePreset(
                    id = id, name = name,
                    bpm = (dict.optIntOrNull("bpm") ?: 120).coerceIn(20, 300),
                    beats = (dict.optIntOrNull("beats") ?: 4).coerceIn(1, 12),
                    noteUnit = if (unit in MetronomeSettings.VALID_BEAT_UNITS) unit else 4,
                    subdivision = (dict.optIntOrNull("subdivision") ?: 1).coerceIn(1, 5),
                    timbre = MetronomeTimbre.fromWire(dict.optStringOrNull("timbre"))
                        ?: MetronomeTimbre.WOODBLOCK,
                    builtin = false,
                )
            )
        }
        b.metronomeUserPresets = presets
    }

    /**
     * 母本自訂樂器形狀：{id, cat, catLabel, name, en, keyName, trans, minF, maxF}
     * ——音域以頻率存，原生 Instrument 同樣以頻率存，直搬零換算。
     * 壞筆（缺 id／name、maxF ≤ minF）整筆跳過並記數。
     */
    private fun mapCustomInstruments(raw: JSONArray?, b: PlanBuilder): List<Instrument> {
        if (raw == null) return emptyList()
        val result = mutableListOf<Instrument>()
        val seen = HashSet<String>()
        var skipped = 0
        for (i in 0 until raw.length()) {
            val dict = raw.optJSONObject(i)
            val id = dict?.optStringOrNull("id")?.takeIf { it.isNotEmpty() }
            val name = dict?.optStringOrNull("name")?.takeIf { it.isNotEmpty() }
            val minF = dict?.optDoubleOrNull("minF")
            val maxF = dict?.optDoubleOrNull("maxF")
            if (dict == null || id == null || name == null || minF == null || maxF == null ||
                !minF.isFinite() || !maxF.isFinite() ||
                maxOf(20.0, minF) >= minOf(20000.0, maxF) || !seen.add(id)
            ) {
                skipped += 1
                continue
            }
            val trans = (dict.optIntOrNull("trans") ?: 0).coerceIn(-24, 24)
            val pc = TunerSettings.normalizePc(trans)
            result.add(
                Instrument(
                    id = id,
                    category = InstrumentCategory.fromWire(dict.optStringOrNull("cat"))
                        ?: InstrumentCategory.CUSTOM,
                    categoryLabel = dict.optStringOrNull("catLabel") ?: "CUSTOM · 自訂樂器",
                    name = name,
                    englishName = dict.optStringOrNull("en")?.takeIf { it.isNotEmpty() } ?: "Custom",
                    keyName = dict.optStringOrNull("keyName")
                        ?: "1 = ${NOTE_NAMES[pc]}",
                    transposition = trans,
                    minFrequency = maxOf(20.0, minF),
                    maxFrequency = minOf(20000.0, maxF),
                    refTargets = null, stringNotes = null,
                    isGuzheng = false, isCustom = true,
                )
            )
        }
        if (skipped > 0) {
            b.warnings.add(L10n.t("自订乐器有 %ld 笔格式不完整，已跳过", skipped))
        }
        return result
    }

    /** 音名表（母本 PitchMath.noteNames 的 pc 名；僅供匯入缺 keyName 時組裝）。 */
    private val NOTE_NAMES = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

    // MARK: settings 段

    private fun mapSettings(settings: JSONObject, b: PlanBuilder) {
        settings.optStringOrNull("lang")?.let { s ->
            b.language = AppLanguage.fromWire(s)
            if (b.language == null) b.warnings.add("lang 值无法识别，已跳过")
        }
        settings.optStringOrNull("mode")?.let { s ->
            // 同屏（dual）原生已取消：源頭收斂為 tuner 並於摘要警告（比照 iOS 專屬規範 S-4）。
            if (s == "dual") {
                b.appMode = AppMode.TUNER
                b.warnings.add("网页版同屏模式在原生版已取消，已切换为调音模式")
            } else {
                b.appMode = AppMode.fromWire(s)
                if (b.appMode == null) b.warnings.add("mode 值无法识别，已跳过")
            }
        }
        settings.optBooleanOrNull("hapticsOn")?.let { b.hapticsOn = it }
        settings.optBooleanOrNull("soundsOn")?.let { b.soundsOn = it }
        settings.optStringOrNull("themeMode")?.let { s ->
            when (s) {
                "system" -> b.themePreference = AppTheme.SYSTEM
                "light" -> b.themePreference = AppTheme.LIGHT
                "dark" -> b.themePreference = AppTheme.DARK
                "custom" -> b.themePreference = AppTheme.CUSTOM
                else -> b.warnings.add("themeMode 值无法识别，已跳过")
            }
        }
        settings.optIntOrNull("glassAlpha")?.let {
            b.glassOpacity = AppState.clampGlass(it)
        }
        mapBackground(settings, b)
    }

    // MARK: 背景（兩段共用）

    /**
     * bgKind 只收 ""／"color"／"image"；bgColor 須可解析為 #RRGGBB；
     * customBgDataUrl 為 data URL，解 base64（上限 12 MB，超出跳過並記警告）。
     */
    private fun mapBackground(dict: JSONObject, b: PlanBuilder) {
        dict.optStringOrNull("bgKind")?.let { s ->
            if (s in listOf("", "color", "image")) {
                b.bgKind = s
            } else {
                b.warnings.add("bgKind 值无法识别，已跳过")
            }
        }
        dict.optStringOrNull("bgColor")?.let { s ->
            if (s.isNotEmpty()) {
                if (AppState.parseHexColor(s) != null) {
                    b.bgColorHex = s
                } else {
                    b.warnings.add("bgColor 值无法识别，已跳过")
                }
            }
        }
        dict.optStringOrNull("customBgDataUrl")?.let { s ->
            if (s.isNotEmpty()) {
                val data = decodeDataURL(s)
                when {
                    data == null -> b.warnings.add("customBgDataUrl 无法解析，已跳过")
                    data.size <= 12 * 1024 * 1024 -> b.customBgImageData = data
                    else -> b.warnings.add("背景图过大（>12 MB），已跳过")
                }
            }
        }
    }

    /** data URL（data:<mime>;base64,<payload>）→ ByteArray。 */
    private fun decodeDataURL(string: String): ByteArray? {
        if (!string.startsWith("data:")) return null
        val comma = string.indexOf(',')
        if (comma < 0) return null
        val header = string.substring(0, comma)
        if (!header.contains(";base64")) return null
        // 解碼前以長度估算大小，超 12MB 直接跳過防 OOM。
        if ((string.length - comma - 1) * 3L / 4 > 12L * 1024 * 1024) return null
        return try {
            Base64.decode(string.substring(comma + 1), Base64.DEFAULT)
        } catch (e: Exception) {
            null
        }
    }

    // MARK: 摘要

    /** 摘要行（組裝期本地化，比照 iOS buildSummary）。 */
    private fun buildSummary(plan: ImportPlan): List<String> {
        val lines = mutableListOf<String>()
        if (plan.hasProfile) {
            val parts = mutableListOf<String>()
            plan.favoriteInstrumentIds?.let {
                parts.add(L10n.t("收藏 %ld 件", it.size))
            }
            plan.customInstruments?.let {
                parts.add(L10n.t("自订乐器 %ld 件", it.size))
            }
            plan.metronomeUserPresets?.let {
                parts.add(L10n.t("节拍器预置 %ld 组", it.size))
            }
            if (plan.metronomeDefault != null) parts.add(L10n.t("节拍器预设参数"))
            parts.add(L10n.t("调音偏好"))
            lines.add(L10n.t("个人资料段：") + parts.joinToString(L10n.t("、")))
        }
        if (plan.hasSettings) {
            lines.add(L10n.t("系统设定段：语言／外观／玻璃／回馈开关"))
        }
        return lines
    }
}
