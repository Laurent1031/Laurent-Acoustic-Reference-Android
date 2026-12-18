package com.laurent.acousticreference.feature.instruments

import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.feature.tuner.PitchMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 自訂樂器移調選項（母本 ciTrans 十個固定選項，zh-CN 源串）。 */
data class TranspositionOption(val value: Int, val label: String) {
    companion object {
        val base: List<TranspositionOption> = listOf(
            TranspositionOption(0, "同度 · 记谱 = 实音（钢琴/长笛）"),
            TranspositionOption(-2, "降B乐器 · 记谱高大二度（单簧管/小号）"),
            TranspositionOption(-3, "A调 · 记谱高小三度（A调单簧管）"),
            TranspositionOption(-7, "F调 · 记谱高纯五度（圆号/英国管）"),
            TranspositionOption(-9, "降E · 记谱高大六度（中音萨克斯）"),
            TranspositionOption(-12, "低八度 · 记谱高八度（低音提琴）"),
            TranspositionOption(-21, "降E低音 · 记谱高十三度（上低音萨克斯）"),
            TranspositionOption(12, "高八度 · 记谱低八度（短笛）"),
            TranspositionOption(2, "D调 · 记谱低大二度"),
            TranspositionOption(5, "F调 · 记谱低纯四度"),
        )
    }
}

/** 自訂樂器表單草稿（對照 iOS CustomInstrumentFormView 的 @State 群）。 */
data class CustomInstrumentFormState(
    val editingId: String? = null,
    val name: String = "",
    val englishName: String = "",
    val keyName: String = "",
    val transposition: Int = -9,
    val category: InstrumentCategory = InstrumentCategory.CUSTOM,
    val lowMidi: Int = 48,
    val highMidi: Int = 84,
    val nameError: Boolean = false,
    val rangeError: Boolean = false,
) {
    /** 現值不在十個固定選項內時補一項（母本動態標籤「移调 %ld（自定义）」）。 */
    val transpositionOptions: List<TranspositionOption>
        get() = if (TranspositionOption.base.any { it.value == transposition }) {
            TranspositionOption.base
        } else {
            TranspositionOption.base +
                TranspositionOption(transposition, L10n.t("移调 %ld（自定义）", transposition))
        }
}

/**
 * 樂器庫頁邏輯（對照 iOS InstrumentLibraryView）：分頁、搜尋、收藏星、
 * 自訂樂器表單。狀態真源在 [InstrumentsStore]；本類只持頁面級狀態
 * （分頁／搜尋詞／表單草稿／toast）。
 */
class InstrumentLibraryViewModel(
    val store: InstrumentsStore,
) {
    private val _tab = MutableStateFlow(initialTab())
    val tab: StateFlow<InstrumentCategory> = _tab.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _form = MutableStateFlow<CustomInstrumentFormState?>(null)
    val form: StateFlow<CustomInstrumentFormState?> = _form.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    /** 開啟時落在目前樂器所在分頁（自訂樂器落自訂頁）。 */
    private fun initialTab(): InstrumentCategory {
        val current = store.selectedInstrument
        return if (current.isCustom) InstrumentCategory.CUSTOM else current.category
    }

    fun setTab(category: InstrumentCategory) {
        _tab.value = category
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    /**
     * 可見清單（母本 visibleInstruments）：搜尋非空 → 全目錄跨分類搜尋
     * （name／englishName／keyName 小寫包含）；否則按分頁過濾，
     * 自訂頁含全部自訂樂器（不論其歸屬分類）。
     */
    fun visibleInstruments(): List<Instrument> {
        val query = _searchQuery.value.trim().lowercase()
        val all = store.allInstruments
        if (query.isNotEmpty()) {
            return all.filter {
                "${it.name} ${it.englishName} ${it.keyName}".lowercase().contains(query)
            }
        }
        val currentTab = _tab.value
        return all.filter {
            it.category == currentTab ||
                (currentTab == InstrumentCategory.CUSTOM && it.isCustom)
        }
    }

    fun selectInstrument(id: String) {
        store.selectInstrument(id)
    }

    fun toggleFavorite(id: String) {
        when (store.toggleFavorite(id)) {
            FavoriteToggleOutcome.REJECTED_MINIMUM ->
                showToast("至少保留一个收藏")
            else -> Unit
        }
    }

    // MARK: - 自訂樂器表單

    /** 開表單：editing 非空為編輯既有自訂樂器（母本 startEditCustomInstrument）。 */
    fun openForm(editing: Instrument?) {
        _form.value = if (editing != null) {
            CustomInstrumentFormState(
                editingId = editing.id,
                name = editing.name,
                englishName = if (editing.englishName == "Custom") "" else editing.englishName,
                keyName = editing.keyName,
                transposition = editing.transposition,
                category = editing.category,
                lowMidi = PitchMath.midiOf(editing.minFrequency, 0.85),
                highMidi = PitchMath.midiOf(editing.maxFrequency, 1.15),
            )
        } else {
            CustomInstrumentFormState()
        }
    }

    fun updateForm(transform: (CustomInstrumentFormState) -> CustomInstrumentFormState) {
        val current = _form.value ?: return
        _form.value = transform(current)
    }

    fun closeForm() {
        _form.value = null
    }

    /**
     * 保存（母本 save()）：名稱去空白後非空、高音 > 低音，否則立錯誤旗標
     * 不保存。成功後選中該樂器並切到自訂頁（母本 onSaved 行為），回傳 true。
     */
    fun saveForm(): Boolean {
        val draft = _form.value ?: return false
        val trimmedName = draft.name.trim()
        if (trimmedName.isEmpty()) {
            _form.value = draft.copy(nameError = true)
            return false
        }
        if (draft.highMidi <= draft.lowMidi) {
            _form.value = draft.copy(rangeError = true)
            return false
        }
        val saved = store.saveCustomInstrument(
            editingId = draft.editingId,
            name = trimmedName,
            englishName = draft.englishName,
            keyName = draft.keyName,
            transposition = draft.transposition,
            category = draft.category,
            lowMidi = draft.lowMidi,
            highMidi = draft.highMidi,
        )
        _form.value = null
        store.selectInstrument(saved.id)
        _tab.value = InstrumentCategory.CUSTOM
        return true
    }

    fun deleteCustom(id: String) {
        store.deleteCustomInstrument(id)
    }

    fun showToast(message: String) {
        _toast.value = message
    }

    fun clearToast() {
        _toast.value = null
    }
}
