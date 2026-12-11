package com.laurent.acousticreference.data

import com.laurent.acousticreference.feature.instruments.InstrumentCatalog
import com.laurent.acousticreference.feature.instruments.Instrument as CatalogInstrument

/**
 * 內建目錄適配器：把 feature/instruments 的 InstrumentCatalog（assets/instruments.json，
 * 與 iOS Resources 同一抽取源）接上數據層的 InstrumentProvider 接口。
 *
 * 存在理由：目錄資產與數據層是兩套字段一一對應的 Instrument 模型（分類
 * 枚舉同名同序、欄位同名同型），本適配器做唯一一次轉換，Repository 與
 * 設定頁只認數據層模型。降級旗標直通目錄（載入失敗時收藏健全化自動跳過）。
 *
 * 欄位名定案（整合批 2026-12-10 逐字核對 iOS AppStore.swift CodingKeys
 * 與 StateJson.kt）：state-v1 落盤形狀兩邊皆為長欄位名（category／
 * englishName／transposition／minFrequency…）；短名（cat／en／trans／
 * minF…）只存在於備份信封（BackupImporter 讀、BackupExporter 寫），
 * 不得混為一談——本適配器不做任何改名，只做模型轉換。
 *
 * 組裝點：Application 啟動先 InstrumentCatalog.load(context)，再以本適配器
 * 建 SettingsRepository（見組裝根 AppGraph）。整合批起 InstrumentsStore
 * 的狀態真源已收斂至 SettingsRepository（見 AppGraph 的橋接註解）。
 */
object CatalogInstrumentProvider : InstrumentProvider {

    override fun builtin(id: String): Instrument? =
        InstrumentCatalog.builtin(id)?.toDataInstrument()

    override fun builtins(): List<Instrument> =
        InstrumentCatalog.builtins.map { it.toDataInstrument() }

    override fun builtinIds(): Set<String> =
        InstrumentCatalog.builtins.mapTo(HashSet()) { it.id }

    override val isDegraded: Boolean get() = InstrumentCatalog.isDegraded
}

/** 目錄模型 → 數據層模型（字段一一對應；分類以 wire 值對齊，未知值回落 CUSTOM）。 */
fun CatalogInstrument.toDataInstrument(): Instrument = Instrument(
    id = id,
    category = InstrumentCategory.fromWire(category.rawValue) ?: InstrumentCategory.CUSTOM,
    categoryLabel = categoryLabel,
    name = name,
    englishName = englishName,
    keyName = keyName,
    transposition = transposition,
    minFrequency = minFrequency,
    maxFrequency = maxFrequency,
    refTargets = refTargets?.map { InstrumentRefTarget(it.note, it.label) },
    stringNotes = stringNotes,
    isGuzheng = isGuzheng,
    isCustom = isCustom,
)
