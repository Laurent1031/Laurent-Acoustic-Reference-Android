package com.laurent.acousticreference.data

import android.content.Context
import android.graphics.BitmapFactory
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "acoustic_reference",
    // 檔案層損壞（截斷／位元翻轉）時以空 Preferences 取代而非每讀必拋
    // CorruptionException：loadInitial 退預設、後續寫入可正常落盤自癒。
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 單一持久化數據層（對照 iOS AppStore）：設定、收藏、自訂樂器、Drone 偏好、
 * 節拍器設定與自訂預置、App 模式，統一由此管理與落盤。
 *
 * 存儲形狀：整份 AppState 以 StateJson 編為單一 JSON 字串存入 DataStore
 * Preferences（key = state_v1_json）——原子整體寫入、與 iOS state-v1.json
 * 欄位同構、遷移集中一處。自訂背景圖走獨立文件（filesDir/acoustic_reference/
 * custom-bg.bin），不內嵌 JSON（理由見 AppState 註解 3）。
 *
 * 寫入紀律：變更即存；冪等守衛（內容未變不重寫）；寫入失敗不標記已寫，
 * 下次變更自動重試（比照 iOS 返修批 7・C8）。所有狀態變更經 [update]
 * 在鎖內串行化，StateFlow 為唯一真源；引擎側不直接持有本類，
 * 由 UI 層單向同步（與 iOS 的 ContentView onChange 同構）。
 *
 * 落盤協程（2026-12-11 修「退出丟寫」）：寫入不掛 Activity 的
 * lifecycleScope（退出／重建即取消、在途寫入遺失），改由
 * Application 級（process 級）scope 上的**單一寫入協程**串行
 * 消費兩條 conflated 通道（狀態快照／背景圖，最新值勝出、舊快照
 * 自動被覆蓋不排隊）。單一消費者保證寫入順序與 update 順序一致，
 * 不再需要序號守衛。process 被系統直接殺死時最後一筆仍可能遺失
 * （平台固有限制），但正常退出／切背景／Activity 重建不丟。
 */
class SettingsRepository(
    context: Context,
    private val instruments: InstrumentProvider = EmptyInstrumentProvider,
) {
    private val appContext: Context = context.applicationContext
    private val dataStore: DataStore<Preferences> = appContext.appDataStore

    private val filesDir: File = File(appContext.filesDir, "acoustic_reference").apply { mkdirs() }
    private val customBgFile = File(filesDir, "custom-bg.bin")
    private val preImportFile = File(filesDir, "state-pre-import.json")
    private val preImportBgFile = File(filesDir, "state-pre-import-bg.bin")
    private val corruptBackupDir = filesDir

    // 單一寫入協程的兩條 conflated 通道（見類註）：trySend 恆成功，
    // 未消費的舊快照被新快照覆蓋，消費者永遠只寫最新值。
    private val stateWrites = Channel<AppState>(Channel.CONFLATED)
    private val bgWrites = Channel<BgWrite>(Channel.CONFLATED)

    private class BgWrite(val data: ByteArray?)

    /** 僅寫入協程讀寫（init 賦初值故 @Volatile）。 */
    @Volatile
    private var lastPersistedJson: String? = null

    /** 冷啟動時磁碟上的 state JSON 原值（無存檔／讀取失敗為 null），init 用作落盤守衛初值。 */
    private var diskJsonAtLoad: String? = null

    /** 僅寫入協程讀寫。 */
    private var lastBgDataWritten: ByteArray? = null

    /**
     * 自訂背景圖現值（分檔內容的記憶體鏡像，CUSTOM 主題 UI 消費）。
     * 變更即發布（不等落盤完成），落盤由寫入協程隨後跟上。
     */
    private val _customBgImage = MutableStateFlow<ByteArray?>(null)
    val customBackgroundImageBytes: StateFlow<ByteArray?> = _customBgImage.asStateFlow()

    private val _state: MutableStateFlow<AppState>
    val state: StateFlow<AppState> get() = _state.asStateFlow()

    /** 選樂器脈衝：每次 selectInstrument +1（含同名重選）；調音側訂閱執行副作用。不落盤。 */
    private val _selectionPulse = MutableStateFlow(0)
    val selectionPulse: StateFlow<Int> get() = _selectionPulse.asStateFlow()

    // 僅執行期狀態（母本 state 層，不落盤）：
    /** 古箏調號（母本 state.guzhengKey，預設 "D"，重開即回 D）。 */
    @Volatile
    var guzhengKey: String = "D"

    /** 演奏態附加模式（純顯示層執行期開關，不落盤）。 */
    @Volatile
    var performanceMode: Boolean = false

    init {
        val loaded = loadInitial()
        _state = MutableStateFlow(loaded)
        // 落盤守衛初值記磁碟原值（或 null），不記遷移後編碼：此前記
        // encode(loaded) 令 writeState 的冪等守衛把健全化／遷移／落點
        // 收斂的結果視為「已落盤」，無後續變更時永遠不回存、每啟動重跑。
        lastPersistedJson = diskJsonAtLoad
        // 背景圖已寫值追蹤：分檔存在即其現值（首輪不重寫）。
        lastBgDataWritten = if (customBgFile.exists()) readBgBytes() else null
        _customBgImage.value = lastBgDataWritten
        startWriter()
        // 有存檔且載入結果與磁碟原值不同（遷移／健全化／損壞退預設）即
        // 回存一次；全新安裝（原值 null）不主動建檔，首變更時才落盤。
        val diskJson = diskJsonAtLoad
        if (diskJson != null) {
            val encoded = try { StateJson.encode(loaded) } catch (e: Exception) { null }
            if (encoded != null && encoded != diskJson) persist(loaded)
        }
    }

    /** 單一寫入協程：Application 級 scope（companion），不隨 Activity 退出取消。 */
    private fun startWriter() {
        appScope.launch {
            while (true) {
                select {
                    stateWrites.onReceive { snapshot -> writeState(snapshot) }
                    bgWrites.onReceive { write -> writeBackgroundImage(write.data) }
                }
            }
        }
    }

    // MARK: - 載入與遷移

    /**
     * 冷啟動載入：DataStore 首讀（IO 線程同步等待，保證首幀即真值、不出佔位跳動）→
     * 解碼（損壞走備份＋預設）→ 健全化與一次性遷移 → 落點收斂 TUNER → 回存。
     */
    private fun loadInitial(): AppState {
        val json = try {
            runBlocking(Dispatchers.IO) {
                dataStore.data.first()[KEY_STATE_JSON]
            }
        } catch (e: Exception) {
            null // DataStore 損壞不崩啟動，退預設（損壞證據由 decode 路徑備份）。
        }
        diskJsonAtLoad = json
        var snapshot = if (json != null) {
            StateJson.decode(json) ?: run {
                backupCorrupt(json)
                AppState()
            }
        } else {
            AppState()
        }
        snapshot = applyLoadMigrations(snapshot)
        // 冷啟動首頁恆為調音器（Laurent 定版，iOS 返修批 15 同式）：
        // 覆蓋模式記憶在啟動落點上的效果；會話內切換不受影響。
        // 主樂器冷啟動載入：selected 收斂為 primary（「啟動時自動
        // 載入的首選樂器」）；primary 不可解析（目錄降級）時保留
        // 原 selected，不把未知 id 種進選中態。
        val primaryKnown = snapshot.customInstruments.any {
            it.id == snapshot.primaryInstrumentId
        } || instruments.builtin(snapshot.primaryInstrumentId) != null
        snapshot = snapshot.copy(
            appMode = AppMode.TUNER,
            selectedInstrumentId = if (primaryKnown) {
                snapshot.primaryInstrumentId
            } else {
                snapshot.selectedInstrumentId
            },
        )
        return snapshot
    }

    /** 檔案存在但整體解碼失敗：原檔改名備份保留證據（iOS 返修批 7・C1），不靜默歸零。 */
    private fun backupCorrupt(json: String) {
        try {
            val backup = File(corruptBackupDir, "state-corrupt-${System.currentTimeMillis() / 1000}.json")
            backup.writeText(json)
        } catch (e: Exception) {
            // 備份失敗不阻塞啟動；預設值路徑照常。
        }
    }

    /**
     * 載入期健全化＋一次性遷移（比照 iOS AppStore.applySnapshot）：
     * - 自訂樂器語義健全化（id 空／音域反轉丟棄、id 去重保留首筆）；
     * - 收藏／選中健全化（目錄降級時跳過，保留原值防資源故障永久修剪）；
     * - 古箏收藏遷移、顯示模式改指針遷移、自動麥克風改開啟遷移（各只翻轉一次）。
     */
    private fun applyLoadMigrations(snapshot: AppState): AppState {
        var s = snapshot.copy(
            customInstruments = sanitizedCustomInstruments(snapshot.customInstruments)
        )
        if (!instruments.isDegraded) {
            // 查快照自身的自訂清單：init 期 _state 尚未賦值，經 instrument() 讀它會崩。
            val known = { id: String ->
                s.customInstruments.any { it.id == id } || instruments.builtin(id) != null
            }
            var favorites = s.favoriteInstrumentIds.filter { known(it) }.distinct()
            if (favorites.isEmpty()) {
                favorites = listOf("alto_sax", "piano", "violin").filter { known(it) }
            }
            val selected = if (known(s.selectedInstrumentId)) {
                s.selectedInstrumentId
            } else {
                instruments.builtins().firstOrNull()?.id ?: s.selectedInstrumentId
            }
            val primary = if (known(s.primaryInstrumentId)) {
                s.primaryInstrumentId
            } else {
                selected
            }
            s = s.copy(
                favoriteInstrumentIds = favorites,
                selectedInstrumentId = selected,
                primaryInstrumentId = primary,
            )
        }
        if (!s.guzhengFavMigrationDone) {
            // distinct 一併覆蓋目錄降級跳過健全化的路徑（去重不修剪未知 id，
            // 不違「保留原值防資源故障永久修剪」）；size 判定須在去重之後。
            var favs = s.favoriteInstrumentIds.distinct()
            if (favs.size > 1 && favs.contains("guzheng")) {
                favs = favs.filter { it != "guzheng" }
            }
            s = s.copy(favoriteInstrumentIds = favs, guzhengFavMigrationDone = true)
        }
        if (!s.displayModeV9Migrated) {
            s = s.copy(tunerDisplayMode = TunerDisplayMode.NEEDLE, displayModeV9Migrated = true)
        }
        if (!s.autoMicDefaultV15Migrated) {
            s = s.copy(autoMicOnEnter = true, autoMicDefaultV15Migrated = true)
        }
        return s
    }

    /** 自訂樂器語義健全化（iOS 返修批 7・C13）：id 去重保留首筆（與解析序一致）。 */
    private fun sanitizedCustomInstruments(list: List<Instrument>): List<Instrument> {
        val seen = HashSet<String>()
        return list.filter { inst ->
            inst.id.isNotEmpty() && inst.minFrequency.isFinite() &&
                inst.maxFrequency.isFinite() && inst.minFrequency > 0 &&
                inst.maxFrequency > inst.minFrequency &&
                seen.add(inst.id)
        }
    }

    // MARK: - 變更與落盤

    /** 唯一變更入口：鎖內計算新值、發布、異步落盤。transform 必須為純函數。 */
    fun update(transform: (AppState) -> AppState) {
        val newState: AppState
        synchronized(this) {
            newState = transform(_state.value)
            if (newState == _state.value) return
            _state.value = newState
        }
        persist(newState)
    }

    /** 入隊最新快照（conflated：舊快照未寫即被覆蓋，單一消費者串行落盤）。 */
    private fun persist(snapshot: AppState) {
        stateWrites.trySend(snapshot)
    }

    /** 寫入協程內執行：編碼＋DataStore 原子寫；失敗不標記，下次變更重試。 */
    private suspend fun writeState(snapshot: AppState) {
        val json = try {
            StateJson.encode(snapshot)
        } catch (e: Exception) {
            return
        }
        if (json == lastPersistedJson) return
        try {
            dataStore.edit { it[KEY_STATE_JSON] = json }
            lastPersistedJson = json
        } catch (e: Exception) {
            // 寫入失敗保留 lastPersistedJson 舊值，下次變更自動重試同一內容。
        }
    }

    /**
     * 背景圖變更入口：先發布記憶體鏡像（UI 立即生效），再入隊落盤。
     * 僅在圖本身變更時寫／刪分檔；成功才標記（失敗下次變更時重試）。
     */
    private fun persistBackgroundImage(data: ByteArray?) {
        _customBgImage.value = data
        bgWrites.trySend(BgWrite(data))
    }

    /** 寫入協程內執行：tmp＋rename 原子換檔。 */
    private fun writeBackgroundImage(data: ByteArray?) {
        val current = lastBgDataWritten
        val unchanged = (data == null && current == null) ||
            (data != null && current != null && data.contentEquals(current))
        if (unchanged) return
        try {
            if (data != null) {
                val tmp = File(filesDir, "custom-bg.bin.tmp")
                tmp.writeBytes(data)
                if (tmp.renameTo(customBgFile)) {
                    lastBgDataWritten = data
                } else {
                    tmp.delete()
                }
            } else {
                customBgFile.delete()
                if (!customBgFile.exists()) lastBgDataWritten = null
            }
        } catch (e: Exception) {
            // 保留未標記，下次再試。
        }
    }

    fun readBgBytes(): ByteArray? =
        try { if (customBgFile.exists()) customBgFile.readBytes() else null }
        catch (e: Exception) { null }

    // MARK: - 目錄解析

    /** 母本 allInstruments()：內建（目錄序）＋自訂（新增序）。 */
    fun allInstruments(): List<Instrument> = instruments.builtins() + _state.value.customInstruments

    fun instrument(id: String): Instrument? =
        _state.value.customInstruments.firstOrNull { it.id == id } ?: instruments.builtin(id)

    /** 內建目錄 id 集（備份匯入的收藏／主樂器解析口徑，見 BackupImporter）。 */
    fun instrumentsCatalogIds(): Set<String> = instruments.builtinIds()

    val selectedInstrument: Instrument?
        get() = instrument(_state.value.selectedInstrumentId)

    fun isFavorite(id: String): Boolean = _state.value.favoriteInstrumentIds.contains(id)

    // MARK: - 業務入口（比照 iOS AppStore）

    /** 選樂器入口（母本 selectInstrument）：設定選中 id 並發脈衝（含同名重選）。 */
    fun selectInstrument(id: String) {
        update { it.copy(selectedInstrumentId = id) }
        _selectionPulse.update { it + 1 }
    }

    /** 設定預設啟動主樂器：寫入 primary、即選中該樂器、未收藏則插入收藏首位。 */
    fun setPrimaryInstrument(id: String) {
        update { s ->
            val favs = if (s.favoriteInstrumentIds.contains(id)) {
                s.favoriteInstrumentIds
            } else {
                listOf(id) + s.favoriteInstrumentIds
            }
            s.copy(primaryInstrumentId = id, selectedInstrumentId = id, favoriteInstrumentIds = favs)
        }
        _selectionPulse.value += 1
    }

    /** 收藏切換（母本 toggleFavoriteInstrument）：至少保留 1 個，被拒回 REJECTED_MINIMUM。 */
    fun toggleFavorite(id: String): FavoriteToggleOutcome {
        val current = _state.value.favoriteInstrumentIds
        return when {
            current.contains(id) -> {
                if (current.size <= 1) {
                    FavoriteToggleOutcome.REJECTED_MINIMUM
                } else {
                    update { it.copy(favoriteInstrumentIds = current.filter { f -> f != id }) }
                    FavoriteToggleOutcome.REMOVED
                }
            }
            else -> {
                update { it.copy(favoriteInstrumentIds = current + id) }
                FavoriteToggleOutcome.ADDED
            }
        }
    }

    /** 將目前節拍器參數設為預設（母本 btnSaveCurrentMetroAsDefault）。 */
    fun setMetronomeDefault(settings: MetronomeSettings) {
        update { it.copy(metronomeDefault = settings) }
    }

    /** 偏好摘要（母本 profMetroSummaryText）：「默认：」前綴＋BPM・拍號・音色本地化名。 */
    fun metronomeDefaultSummary(settings: MetronomeSettings?): String {
        val s = settings ?: MetronomeSettings()
        return L10n.t("默认：") + "${s.bpm} BPM · ${s.beatsPerBar}/${s.beatUnit} · " +
            L10n.t(s.timbre.sourceName)
    }

    // MARK: - 自訂背景（母本 themeMode=custom；僅 CUSTOM 主題下生效）

    /** 目前背景圖（image 態）：記憶體鏡像；無圖回 null。UI 訂閱走 [customBackgroundImageBytes]。 */
    val customBackgroundImage: ByteArray?
        get() = if (_state.value.bgKind == "image") _customBgImage.value else null

    /** 背景是否為淺色（相對亮度 > 0.18 → 淺色底深字）；無背景可判時回深色側（保守）。 */
    val customBackgroundIsLight: Boolean
        get() = when (_state.value.bgKind) {
            "color" -> {
                val hex = AppState.parseHexColor(_state.value.bgColor) ?: return false
                AppState.hexLuminance(hex) > 0.18
            }
            "image" -> {
                val bytes = _customBgImage.value ?: return false
                cachedImageLuminance(bytes)?.let { it > 0.18 } ?: false
            }
            else -> false
        }

    // 亮度快取：同一 ByteArray 實例只解碼一次（UI 重組頻繁讀取此值）。
    @Volatile
    private var luminanceCacheFor: ByteArray? = null

    @Volatile
    private var luminanceCacheValue: Double? = null

    private fun cachedImageLuminance(bytes: ByteArray): Double? {
        if (luminanceCacheFor === bytes) return luminanceCacheValue
        val value = imageLuminance(bytes)
        luminanceCacheFor = bytes
        luminanceCacheValue = value
        return value
    }

    /**
     * 圖片平均亮度：先讀 bounds、inSampleSize 採樣解碼（長邊 ≤256）
     * 再縮繪至 16×16，逐像素線性化後平均再加權（與 iOS imageLuminance
     * 同式）。此前全尺寸解碼：背景圖雖經選圖流程縮至長邊 ≤1600，
     * 分檔被換成大圖（還原／匯入路徑）時全尺寸 Bitmap 可直接 OOM；
     * 採樣後記憶體與原圖尺寸脫鉤，OOM 仍兜底回 null（呼叫端退深色側）。
     */
    private fun imageLuminance(bytes: ByteArray): Double? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > 256) {
            sampleSize *= 2
        }
        val bmp = try {
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize },
            )
        } catch (e: OutOfMemoryError) {
            null
        } ?: return null
        try {
            val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, 16, 16, true)
            try {
                var rSum = 0.0
                var gSum = 0.0
                var bSum = 0.0
                for (y in 0 until 16) {
                    for (x in 0 until 16) {
                        val px = scaled.getPixel(x, y)
                        rSum += linearize(android.graphics.Color.red(px) / 255.0)
                        gSum += linearize(android.graphics.Color.green(px) / 255.0)
                        bSum += linearize(android.graphics.Color.blue(px) / 255.0)
                    }
                }
                val n = 16.0 * 16.0
                return 0.2126 * rSum / n + 0.7152 * gSum / n + 0.0722 * bSum / n
            } finally {
                if (scaled !== bmp) scaled.recycle()
            }
        } catch (e: OutOfMemoryError) {
            return null
        } finally {
            bmp.recycle()
        }
    }

    private fun linearize(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)

    /** 設定純色背景並切到自訂模式（母本在 custom 模式內操作背景；入口自動切換）。 */
    fun setCustomBackgroundColor(hex: String) {
        val color = AppState.normalizedColor(hex) ?: return
        update { it.copy(bgColor = color, bgKind = "color", themePreference = AppTheme.CUSTOM) }
    }

    /** 設定圖片背景並切到自訂模式（data 須已由選圖流程縮放編碼，長邊 ≤1600、JPEG）。 */
    fun setCustomBackgroundImage(data: ByteArray) {
        update { it.copy(bgKind = "image", themePreference = AppTheme.CUSTOM) }
        persistBackgroundImage(data)
    }

    /** 只存圖不切主題（選圖讀取在途時用戶已切離自訂外觀的競態收尾，比照 iOS）。 */
    fun storeCustomBackgroundImageData(data: ByteArray) {
        update { it.copy(bgKind = "image") }
        persistBackgroundImage(data)
    }

    fun clearCustomBackground() {
        update { it.copy(bgKind = "", bgColor = "") }
        persistBackgroundImage(null)
    }

    // MARK: - 匯入前快照（專屬規範 S-4：恆留 1 份、覆寫舊份）

    val hasPreImportSnapshot: Boolean get() = preImportFile.exists()

    /**
     * 把現行 state 編碼一份為匯入前存底（背景圖分檔一併存底／無圖清舊存底）。
     * 內容恆取記憶體現值 _state 編碼，不取 lastPersistedJson：後者是寫入
     * 協程的已落盤追蹤，最新變更尚在佇列時會存到底舊一版，還原即丟變更。
     */
    fun savePreImportSnapshot() {
        try {
            preImportFile.writeText(StateJson.encode(_state.value))
            preImportBgFile.delete()
            // 用記憶體鏡像而非分檔：背景圖寫入可能尚在寫入協程佇列中。
            _customBgImage.value?.let { preImportBgFile.writeBytes(it) }
        } catch (e: Exception) {
            // 存底失敗不阻塞匯入確認流程；還原入口以 hasPreImportSnapshot 為顯示門。
        }
    }

    /** 還原匯入前狀態：存底 JSON＋背景圖分檔 → 全量套用 → 落盤。損壞／缺失回 false、零副作用。 */
    fun restorePreImportSnapshot(): Boolean {
        val text = try { preImportFile.readText() } catch (e: Exception) { return false }
        val snapshot = StateJson.decode(text) ?: return false
        // 背景圖經寫入協程復位（與其他寫入串行，不與在途寫競態）：
        // 無存底圖時移除現行圖；記憶體鏡像即時發布。
        val restoredBg = try {
            if (preImportBgFile.exists()) preImportBgFile.readBytes() else null
        } catch (e: Exception) {
            return false
        }
        synchronized(this) { _state.value = snapshot }
        persist(snapshot)
        persistBackgroundImage(restoredBg)
        return true
    }

    // MARK: - 匯入套用（用戶確認後才執行；段級整段替換、未映射段保留）

    /**
     * 套用匯入計劃（比照 iOS AppStore.applyImport）：套用前先存匯入前快照；
     * 自訂樂器先行（收藏／主樂器解析依賴它）；段未出現的欄位保留現行值。
     * 語言變更後的 L10n 同步由 UI 層觀察 state.language 處理（本類不持有 L10n）。
     */
    fun applyImport(plan: BackupImporter.ImportPlan) {
        savePreImportSnapshot()
        val planBg = plan.customBgImageData
        update { s ->
            var next = s
            // 調音偏好欄位級合成（跨段覆寫 plan 有值的欄）：
            var tuner = s.tunerSettings
            plan.a4?.let { tuner = tuner.copy(a4 = it) }
            plan.damping?.let { tuner = tuner.copy(damping = it) }
            plan.toleranceCents?.let { tuner = tuner.copy(toleranceCents = it) }
            plan.noiseGate?.let { tuner = tuner.copy(noiseGate = it) }
            plan.temperament?.let { tuner = tuner.copy(temperament = it) }
            plan.justTonicPc?.let { tuner = tuner.copy(justTonicPc = it) }
            plan.hapticsOn?.let { tuner = tuner.copy(hapticsOn = it) }
            plan.soundsOn?.let { tuner = tuner.copy(soundsOn = it) }
            // tuningHapticsOn 走原生擴展鍵遷移；舊備份缺鍵保留現行值。
            plan.tuningHapticsOn?.let { tuner = tuner.copy(tuningHapticsOn = it) }
            next = next.copy(tunerSettings = tuner)

            if (plan.hasProfile) {
                plan.customInstruments?.let { next = next.copy(customInstruments = it) }
                plan.favoriteInstrumentIds?.let { next = next.copy(favoriteInstrumentIds = it) }
                plan.pitchMode?.let { next = next.copy(pitchMode = it) }
                plan.droneTimbre?.let { next = next.copy(droneTimbre = it) }
                plan.droneFollow?.let { next = next.copy(droneFollow = it) }
                plan.autoMicOnEnter?.let { next = next.copy(autoMicOnEnter = it) }
                plan.metronomeUserPresets?.let { next = next.copy(metronomeUserPresets = it) }
                // 預設態：原生擴展明示（含 null＝未設默認）整份覆寫；
                // 舊備份僅在母本 default* 推導出值時覆寫。
                if (plan.metronomeDefaultSet) {
                    next = next.copy(metronomeDefault = plan.metronomeDefault)
                } else {
                    plan.metronomeDefault?.let { next = next.copy(metronomeDefault = it) }
                }
                // 目前節拍器整組（原生擴展）；舊備份缺鍵保留現行值。
                plan.metronomeSettings?.let { next = next.copy(metronomeSettings = it) }
            }
            if (plan.hasSettings) {
                plan.language?.let { next = next.copy(language = it) }
                plan.appMode?.let { next = next.copy(appMode = it) }
                plan.themePreference?.let { next = next.copy(themePreference = it) }
                plan.tunerDisplayMode?.let { next = next.copy(tunerDisplayMode = it) }
                plan.dynamicColorEnabled?.let { next = next.copy(dynamicColorEnabled = it) }
                plan.glassOpacity?.let { next = next.copy(glassOpacity = it) }
            }
            // 背景三欄（profile／settings 共用映射，plan 欄位不分段）：
            plan.bgKind?.let { next = next.copy(bgKind = it) }
            plan.bgColorHex?.let { next = next.copy(bgColor = it) }
            next
        }
        // 主樂器／選中樂器：
        // - 備份帶收藏清單時收藏已整段精確替換，主／選中直接寫入，
        //   不走 setPrimaryInstrument 的「插入收藏首位」（那會污染備份
        //   收藏的內容與順序，primary 本可不在收藏內）；選中缺鍵時
        //   沿舊語義收斂為 primary。
        // - 備份無收藏清單時沿舊路徑 setPrimaryInstrument 維持不變量，
        //   再以原生擴展 selectedInstId（若有）覆蓋選中態。
        if (plan.favoriteInstrumentIds != null) {
            val primary = plan.primaryInstrumentId
            val selected = plan.selectedInstrumentId ?: primary
            if (primary != null || selected != null) {
                update { s ->
                    var next = s
                    primary?.let { next = next.copy(primaryInstrumentId = it) }
                    selected?.let { next = next.copy(selectedInstrumentId = it) }
                    next
                }
                _selectionPulse.update { it + 1 }
            }
        } else {
            plan.primaryInstrumentId?.let { setPrimaryInstrument(it) }
            plan.selectedInstrumentId?.let { selectInstrument(it) }
        }
        // 整段替換自訂樂器後重驗選中／主樂器指向（懸空即時收斂，比照 iOS）：
        val after = _state.value
        if (instrument(after.selectedInstrumentId) == null) {
            instruments.builtins().firstOrNull()?.id?.let { selectInstrument(it) }
        }
        if (instrument(_state.value.primaryInstrumentId) == null) {
            update { it.copy(primaryInstrumentId = it.selectedInstrumentId) }
        }
        // 背景圖分檔：plan 有圖才換；備份明示背景非 image 時清舊圖檔
        // （防殘留日後復活）；bgKind=image 但無圖資料（導出省略）時
        // 不動現行圖（省略的備份不得清掉現行背景）。
        if (planBg != null) {
            persistBackgroundImage(planBg)
        } else if (plan.clearCustomBgImage) {
            persistBackgroundImage(null)
        }
    }

    // MARK: - 恢復初始設置（比照 iOS resetToFactoryDefaults）

    /**
     * 全部落盤狀態回到出廠預設，與全新安裝首啟一致（兩遷移旗標直接立起，
     * 語義見 iOS 註解）。執行期狀態（古箏調號、演奏態）一併回預設；
     * 匯入前快照同步銷毀（留著等於留一條隱形還原路，與「恢復初始」語義不符）。
     * 節拍器運行時設定不在本類真源內，由呼叫端另行同步。
     */
    fun resetToFactoryDefaults() {
        val defaults = AppState(
            guzhengFavMigrationDone = true,
            displayModeV9Migrated = true,
            autoMicDefaultV15Migrated = true,
        )
        synchronized(this) { _state.value = defaults }
        persist(defaults)
        persistBackgroundImage(null)
        guzhengKey = "D"
        performanceMode = false
        try {
            preImportFile.delete()
            preImportBgFile.delete()
        } catch (e: Exception) {
            // 銷毀失敗不阻塞重置本體。
        }
        _selectionPulse.value += 1
    }

    // MARK: - 備份導出（供設定頁 SAF CreateDocument 寫出）

    /** 組裝網頁版兼容備份 JSON（信封格式見 BackupExporter）。 */
    fun buildBackupJson(): String =
        BackupExporter.buildJson(_state.value, _customBgImage.value)

    companion object {
        private val KEY_STATE_JSON = stringPreferencesKey("state_v1_json")

        /**
         * Application 級（process 級）寫入 scope：不綁任何 Activity
         * 生命週期，退出／重建不取消在途落盤（見類註「退出丟寫」）。
         */
        private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
