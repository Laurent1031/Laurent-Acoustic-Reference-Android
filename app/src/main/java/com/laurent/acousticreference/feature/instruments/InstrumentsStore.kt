package com.laurent.acousticreference.feature.instruments

import com.laurent.acousticreference.feature.tuner.PitchMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** 樂器相關持久狀態（對照 iOS AppStore 中樂器庫相關欄位）。 */
data class InstrumentsState(
    val favoriteIds: List<String> = DEFAULT_FAVORITES,
    val customInstruments: List<Instrument> = emptyList(),
    val selectedInstrumentId: String = "alto_sax",
    val primaryInstrumentId: String = "alto_sax",
    /** 古箏目前調號（母本 state.guzhengKey，預設 "D"；僅執行期＋快照，不入主存檔比照 iOS）。 */
    val guzhengKey: String = "D",
    val guzhengFavMigrationDone: Boolean = false,
) {
    companion object {
        /** 母本出廠收藏（古箏不在內——2026-12-10 定版：默認收藏已拿掉古箏）。 */
        val DEFAULT_FAVORITES: List<String> = listOf("alto_sax", "piano", "violin")
    }
}

/**
 * 樂器庫狀態真源（對照 iOS AppStore 的樂器庫部分）：收藏、自訂樂器、
 * 選中／主樂器、古箏調號與古箏收藏遷移。
 *
 * 持久化以注入回調 [persist] 落盤（JSON 串，形狀見 [serialize]）；
 * 實際儲存介質（DataStore／檔案）由階段 4 數據層接上，本類不依賴
 * 介質。載入須在 [InstrumentCatalog.load] 之後以存檔 JSON 呼叫
 * [restore]，內含 iOS init 的健全化與遷移邏輯（逐項對照）。
 *
 * 選樂器的副作用（清音高鎖定／軌跡等）屬調音 VM：外部觀察
 * [state] 的 selectedInstrumentId 變化自行處理，本類只管狀態。
 */
class InstrumentsStore(
    private val persist: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(InstrumentsState())
    val state: StateFlow<InstrumentsState> = _state.asStateFlow()

    /**
     * 原子化更新（2026-12-11）：讀—改—寫—序列化—persist 全程在
     * 同一鎖內串行。此前 transform 讀舊值、persist 在鎖外讀現值，
     * 併發更新（UI 線程操作 vs Repository 橋樑 restore）可令舊
     * 快照後 persist 覆蓋新快照，或 toggle 基於過期收藏清單計算。
     * 等值不 persist（冪等守衛，防橋樑回環空轉）。
     */
    private val lock = Any()

    private fun update(transform: (InstrumentsState) -> InstrumentsState) {
        synchronized(lock) {
            val next = transform(_state.value)
            if (next == _state.value) return
            _state.value = next
            persist(serialize(next))
        }
    }

    // MARK: - 查詢

    /** 母本 allInstruments()：內建（目錄序）＋自訂（新增序）。 */
    val allInstruments: List<Instrument>
        get() = InstrumentCatalog.builtins + _state.value.customInstruments

    fun instrument(id: String): Instrument? =
        _state.value.customInstruments.firstOrNull { it.id == id }
            ?: InstrumentCatalog.builtin(id)

    val selectedInstrument: Instrument
        get() = instrument(_state.value.selectedInstrumentId)
            ?: InstrumentCatalog.builtins[0]

    fun isFavorite(id: String): Boolean = _state.value.favoriteIds.contains(id)

    /** 有效移調：古箏隨目前調號（母本選調即改寫 trans）。 */
    fun effectiveTransposition(inst: Instrument): Int =
        if (inst.isGuzheng) {
            InstrumentCatalog.guzhengKeySemitones[_state.value.guzhengKey]
                ?: inst.transposition
        } else {
            inst.transposition
        }

    /** 選中樂器的有效檢測音域（供音頻層 range）。 */
    val effectiveRange: InstrumentRange
        get() {
            val inst = selectedInstrument
            return InstrumentRange(
                id = inst.id,
                transposition = effectiveTransposition(inst),
                minFrequency = inst.minFrequency,
                maxFrequency = inst.maxFrequency,
            )
        }

    /** 頂行調號標籤：古箏顯示目前調號，其餘 keyName。 */
    fun keyLabel(inst: Instrument): String =
        if (inst.isGuzheng) "1 = ${_state.value.guzhengKey}" else inst.keyName

    // MARK: - 選擇

    fun selectInstrument(id: String) {
        if (instrument(id) == null) return
        update { it.copy(selectedInstrumentId = id) }
    }

    fun setPrimaryInstrument(id: String) {
        if (instrument(id) == null) return
        update { it.copy(primaryInstrumentId = id) }
    }

    fun setGuzhengKey(key: String) {
        if (key !in InstrumentCatalog.guzhengKeySemitones) return
        update { it.copy(guzhengKey = key) }
    }

    // MARK: - 收藏（母本 toggleFavoriteInstrument）

    fun toggleFavorite(id: String): FavoriteToggleOutcome {
        // 結局在 update 的鎖內基於最新收藏清單判定（原子化，見 lock 註）。
        var outcome = FavoriteToggleOutcome.ADDED
        update { s ->
            val favorites = s.favoriteIds
            when {
                favorites.contains(id) && favorites.size <= 1 -> {
                    // 至少保留 1 個（不變量）。
                    outcome = FavoriteToggleOutcome.REJECTED_MINIMUM
                    s
                }
                favorites.contains(id) -> {
                    outcome = FavoriteToggleOutcome.REMOVED
                    s.copy(favoriteIds = favorites - id)
                }
                else -> {
                    outcome = FavoriteToggleOutcome.ADDED
                    s.copy(favoriteIds = favorites + id)
                }
            }
        }
        return outcome
    }

    /** 收藏排序：新序必須是現有收藏的同一集合，否則忽略（母本防手勢狀態漂移）。 */
    fun reorderFavorites(newOrder: List<String>) {
        update { s ->
            val current = s.favoriteIds
            if (newOrder.size != current.size ||
                newOrder.toSet() != current.toSet() ||
                newOrder == current
            ) {
                s
            } else {
                s.copy(favoriteIds = newOrder)
            }
        }
    }

    /**
     * 收藏步進切換（母本 stepFavoriteInstrument）：dir +1 下一個／−1 上一個，
     * 環繞；收藏 <2 不動作；目前樂器不在收藏中時，+1 自第一個起、
     * −1 自最後一個起。
     */
    fun stepFavorite(dir: Int) {
        val favs = _state.value.favoriteIds.filter { instrument(it) != null }
        if (favs.size < 2) return
        val currentIndex = favs.indexOf(_state.value.selectedInstrumentId)
        val base = if (currentIndex >= 0) currentIndex else if (dir > 0) -1 else 0
        val next = ((base + dir) % favs.size + favs.size) % favs.size
        selectInstrument(favs[next])
    }

    // MARK: - 自訂樂器（母本保存／刪除處理）

    /**
     * 新增或更新一筆自訂樂器，回傳保存後的樂器。換算逐項對照母本：
     * en 空 → "Custom"；keyName 空 → `1 = ${NOTE_NAMES[trans 的 pc]}`；
     * 音域走 [InstrumentRange.customRange] 公式；catLabel 恆
     * "CUSTOM · 自訂樂器"；新 id = `custom_${毫秒時間戳}`。
     */
    fun saveCustomInstrument(
        editingId: String?,
        name: String,
        englishName: String,
        keyName: String,
        transposition: Int,
        category: InstrumentCategory,
        lowMidi: Int,
        highMidi: Int,
    ): Instrument {
        val trimmedEn = englishName.trim()
        val trimmedKey = keyName.trim()
        val pc = ((transposition % 12) + 12) % 12
        val range = InstrumentRange.customRange(
            id = editingId ?: "",
            transposition = transposition,
            lowMidi = lowMidi,
            highMidi = highMidi,
        )
        val inst = Instrument(
            id = editingId ?: "custom_${System.currentTimeMillis()}",
            category = category,
            categoryLabel = "CUSTOM · 自訂樂器",
            name = name,
            englishName = trimmedEn.ifEmpty { "Custom" },
            keyName = trimmedKey.ifEmpty { "1 = ${PitchMath.noteNames[pc]}" },
            transposition = transposition,
            minFrequency = range.minFrequency,
            maxFrequency = range.maxFrequency,
            refTargets = null,
            stringNotes = null,
            isGuzheng = false,
            isCustom = true,
        )
        update { s ->
            // 索引在鎖內基於最新清單計算（原子化，見 lock 註）。
            val customs = s.customInstruments
            val idx = if (editingId != null) {
                customs.indexOfFirst { it.id == editingId }
            } else {
                -1
            }
            s.copy(
                customInstruments = if (idx >= 0) {
                    customs.toMutableList().also { list -> list[idx] = inst }
                } else {
                    customs + inst
                }
            )
        }
        return inst
    }

    /**
     * 刪除自訂樂器（母本 deleteCustomInstrument）：連帶移出收藏；
     * 收藏歸零時回填出廠預設（刪除路徑的不變量守衛，對照 iOS 審計修復）；
     * 若為目前選中樂器，選回目錄第一種；主樂器指向它時退回選中樂器。
     */
    fun deleteCustomInstrument(id: String) {
        update { s ->
            // 全部派生值在鎖內基於最新狀態計算（原子化，見 lock 註）。
            var favorites = s.favoriteIds - id
            if (favorites.isEmpty()) {
                favorites = InstrumentsState.DEFAULT_FAVORITES
                    .filter { fid -> fid != id && instrument(fid) != null }
            }
            val selected = if (s.selectedInstrumentId == id) {
                InstrumentCatalog.builtins[0].id
            } else {
                s.selectedInstrumentId
            }
            val primary = if (s.primaryInstrumentId == id) selected else s.primaryInstrumentId
            s.copy(
                customInstruments = s.customInstruments.filterNot { inst -> inst.id == id },
                favoriteIds = favorites,
                selectedInstrumentId = selected,
                primaryInstrumentId = primary,
            )
        }
    }

    // MARK: - 載入（健全化＋遷移，對照 iOS AppStore.init）

    /**
     * 自存檔 JSON 恢復狀態。逐欄容錯：任一欄缺失或型別漂移只退回該欄
     * 預設。健全化（收藏過濾、空收藏回填、選中／主樂器兜底）在目錄
     * 降級時整段跳過（保留存檔原值）；古箏收藏遷移恆執行一次。
     */
    fun restore(json: String?) {
        val restored = decode(json) ?: InstrumentsState()
        var s = restored
        if (!InstrumentCatalog.isDegraded) {
            // 查剛解碼的 s.customInstruments：instrument() 查舊 _state，首次恢復會誤刪自訂收藏。
            val known = { id: String ->
                s.customInstruments.any { it.id == id } || InstrumentCatalog.builtin(id) != null
            }
            var favorites = s.favoriteIds.filter { known(it) }.distinct()
            if (favorites.isEmpty()) {
                favorites = InstrumentsState.DEFAULT_FAVORITES.filter { known(it) }
            }
            val selected = if (known(s.selectedInstrumentId)) {
                s.selectedInstrumentId
            } else {
                InstrumentCatalog.builtins[0].id
            }
            val primary = if (known(s.primaryInstrumentId)) {
                s.primaryInstrumentId
            } else {
                selected
            }
            s = s.copy(
                favoriteIds = favorites,
                selectedInstrumentId = selected,
                primaryInstrumentId = primary,
            )
        }
        // 古箏收藏遷移（母本旗標 laurent_fav_guzheng_removed_v1）：
        // 未遷移過且收藏 >1 且含古箏 → 移除一次；其後手動加回保留。
        if (!s.guzhengFavMigrationDone) {
            // distinct 一併覆蓋目錄降級跳過健全化的路徑；size 判定在去重之後。
            var favorites = s.favoriteIds.distinct()
            if (favorites.size > 1 && favorites.contains("guzheng")) {
                favorites = favorites - "guzheng"
            }
            s = s.copy(favoriteIds = favorites, guzhengFavMigrationDone = true)
        }
        synchronized(lock) {
            _state.value = s
            // 僅在健全化／遷移真的改動狀態時才 persist：此前無條件回寫，
            // 橋樑每次 restore 都觸發一輪落盤（且與 Repository 側回環互餵）。
            // 以 serialize 前後比較判定（restored 為解碼原值、s 為健全化後）。
            val serialized = serialize(s)
            if (serialized != serialize(restored)) persist(serialized)
        }
    }

    /** 恢復出廠預設（樂器庫部分）：遷移旗標直接立起（出廠收藏不含古箏，遷移為空操作）。 */
    fun resetToFactoryDefaults() {
        synchronized(lock) {
            val defaults = InstrumentsState(guzhengFavMigrationDone = true)
            _state.value = defaults
            persist(serialize(defaults))
        }
    }

    // MARK: - 序列化（供數據層落盤／備份互通）

    /**
     * 存檔形狀（本模組自有，階段 4 數據層納入全 App 存檔時欄名對齊
     * iOS AppStateFile：favoriteInstrumentIds／customInstruments／
     * selectedInstrumentId／primaryInstrumentId／guzhengFavMigrationDone）。
     * guzhengKey 在 iOS 不入主存檔（僅小組件快照），此處一併存出供
     * 安卓前台服務／小組件讀取，讀入時缺欄退回 "D"。
     */
    fun serialize(): String = serialize(_state.value)

    private fun serialize(s: InstrumentsState): String {
        val root = JSONObject()
        root.put("favoriteInstrumentIds", JSONArray(s.favoriteIds))
        val customs = JSONArray()
        for (inst in s.customInstruments) {
            customs.put(InstrumentCatalog.instrumentToJson(inst))
        }
        root.put("customInstruments", customs)
        root.put("selectedInstrumentId", s.selectedInstrumentId)
        root.put("primaryInstrumentId", s.primaryInstrumentId)
        root.put("guzhengKey", s.guzhengKey)
        root.put("guzhengFavMigrationDone", s.guzhengFavMigrationDone)
        return root.toString()
    }

    private fun decode(json: String?): InstrumentsState? {
        if (json.isNullOrEmpty()) return null
        return try {
            val root = JSONObject(json)
            val favorites = ArrayList<String>()
            root.optJSONArray("favoriteInstrumentIds")?.let { array ->
                for (i in 0 until array.length()) {
                    val id = array.optString(i)
                    if (id.isNotEmpty()) favorites.add(id)
                }
            }
            val customs = ArrayList<Instrument>()
            val seenCustomIds = HashSet<String>()
            root.optJSONArray("customInstruments")?.let { array ->
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val inst = InstrumentCatalog.parseInstrument(obj) ?: continue
                    if (!seenCustomIds.add(inst.id)) continue
                    customs.add(inst)
                }
            }
            InstrumentsState(
                favoriteIds = if (root.has("favoriteInstrumentIds")) favorites
                    else InstrumentsState.DEFAULT_FAVORITES,
                customInstruments = customs,
                selectedInstrumentId = root.optString(
                    "selectedInstrumentId", "alto_sax").ifEmpty { "alto_sax" },
                primaryInstrumentId = root.optString(
                    "primaryInstrumentId", "alto_sax").ifEmpty { "alto_sax" },
                guzhengKey = root.optString("guzhengKey", "D").ifEmpty { "D" },
                guzhengFavMigrationDone = root.optBoolean("guzhengFavMigrationDone", false),
            )
        } catch (e: Exception) {
            null
        }
    }
}
