package com.laurent.acousticreference.app

import android.app.Application
import android.content.Context
import android.os.Vibrator
import com.laurent.acousticreference.audio.AudioMetronomePlayer
import com.laurent.acousticreference.audio.AudioTuningParams
import com.laurent.acousticreference.audio.EngineDronePlayer
import com.laurent.acousticreference.audio.EnginePitchSource
import com.laurent.acousticreference.audio.SharedAudioEngine
import com.laurent.acousticreference.audio.TunerAudioEngine
import com.laurent.acousticreference.data.AppState
import com.laurent.acousticreference.data.CatalogInstrumentProvider
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.data.SettingsRepository
import com.laurent.acousticreference.data.TunerSettings
import com.laurent.acousticreference.data.toDataInstrument
import com.laurent.acousticreference.feature.instruments.InstrumentCatalog
import com.laurent.acousticreference.feature.instruments.InstrumentLibraryViewModel
import com.laurent.acousticreference.feature.instruments.InstrumentsState
import com.laurent.acousticreference.feature.instruments.InstrumentsStore
import com.laurent.acousticreference.feature.metronome.HapticTier
import com.laurent.acousticreference.feature.metronome.MetronomeViewModel
import com.laurent.acousticreference.feature.metronome.VibratorBeatHaptics
import com.laurent.acousticreference.feature.settings.SettingsViewModel
import com.laurent.acousticreference.feature.tuner.FakePitchSource
import com.laurent.acousticreference.feature.tuner.PitchSource
import com.laurent.acousticreference.feature.tuner.TunerViewModel
import com.laurent.acousticreference.platform.DataStoreCalibrationStore
import com.laurent.acousticreference.platform.DeviceInfo
import com.laurent.acousticreference.platform.DeviceProfileRepository
import com.laurent.acousticreference.platform.ResolvedProfile
import com.laurent.acousticreference.platform.SelfCalibrator
import com.laurent.acousticreference.service.PlaybackForegroundService
import com.laurent.acousticreference.service.ServiceGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * 組裝根（整合批 2026-12-10）：全 App 唯一建構與接線點。
 * MainActivity 只持有本類並把 ViewModel 交給各 Screen。
 *
 * 持久化統一（本批核心裁決）：
 * - **SettingsRepository 是唯一落盤真源**（DataStore state_v1_json）。
 * - InstrumentsStore 保留為 feature 層狀態適配器（其 iOS 對照的
 *   健全化／遷移邏輯不動）：建構時以 Repository 現值經 restore()
 *   種入；其 persist 回調改寫入 Repository（不再有第二份落盤）；
 *   Repository 側的外部變更（備份匯入／恢復出廠／設定頁改主樂器）
 *   經橋樑收集器以 restore() 回種，等值守衛防雙向回環。
 * - MetronomeViewModel 的 persist 雙回調直寫 Repository；外部
 *   變更經 syncSettingsFromStore／syncUserPresetsFromStore 回灌
 *   （VM 既有 API），同樣以等值守衛防回環。
 * - 欄位名：state-v1 兩邊皆長名（已逐字核對 iOS CodingKeys 與
 *   StateJson），無改名遷移；橋接只做 JSON 形狀與模型轉換。
 *
 * 生命週期：進程單例，經 ServiceGraph.getOrCreate 首次建構
 * （2026-12-19 雙實例修復：此前隨 MainActivity 建構、重建即
 * 第二套引擎／節拍器且舊調度不停，背景回前景雙擊聲）。Activity
 * 重建只重新綁定本圖；scope 為進程級，橋樑不隨 Activity 銷毀
 * 而斷。ViewModel 為手動建構（未走 ViewModelProvider），其
 * viewModelScope 隨本圖存活至進程結束；遷移至
 * ViewModelProvider＋Factory 列後續整理項。
 */
class AppGraph(
    context: Context,
    application: Application,
    private val scope: CoroutineScope,
    /** 預覽／測試開關：true 時調音頁以 FakePitchSource 驅動（不開麥、不碰引擎）。 */
    val useFakePitchSource: Boolean = false,
) {
    private val appContext: Context = context.applicationContext

    // MARK: - 設備檔案（platform 層組裝：探取 → 解析 → 供引擎參數與震動檔位）

    private val calibrationStore = DataStoreCalibrationStore(appContext)

    val profileRepository = DeviceProfileRepository(calibrationStore)

    /**
     * 自校準（2026-12-11 接線，此前 SelfCalibrator 從未實例化）：
     * 引擎運行中才有延遲／DSP 數據，故不在啟動時空跑——由殼層在
     * 調音開麥後呼叫 [maybeRunSelfCalibration] 觸發（見該函數）。
     * 渲染自檢（RenderSelfCheck）未注入，玻璃欄位維持檔案值。
     */
    lateinit var selfCalibrator: SelfCalibrator
        private set

    @Volatile
    private var selfCalibrationDone = false

    @Volatile
    private var selfCalibrationInFlight = false

    @Volatile
    var resolvedProfile: ResolvedProfile? = null
        private set

    // MARK: - 唯一落盤真源與共享引擎

    val repository: SettingsRepository

    val sharedEngine: SharedAudioEngine

    // MARK: - 樂器庫（Repository 真源 + Store 適配器）

    val instrumentsStore: InstrumentsStore

    val instrumentLibraryViewModel: InstrumentLibraryViewModel

    // MARK: - 節拍器

    val metronomePlayer: AudioMetronomePlayer

    val metronomeViewModel: MetronomeViewModel

    // MARK: - Drone（接口已接線；UI 消費端隨調音頁 Drone 控件補入後啟用）

    val dronePlayer: EngineDronePlayer

    // MARK: - 設定

    val settingsViewModel: SettingsViewModel

    // MARK: - 調音（VM 隨設定鍵重建，見 tunerViewModel()）

    private var currentTunerViewModel: TunerViewModel? = null
    private var currentTunerSource: PitchSource? = null
    private var currentTunerKey: TunerKey? = null

    private data class TunerKey(
        val settings: TunerSettings,
        val useFakeSource: Boolean,
    )

    init {
        // 目錄先行：Repository 的健全化與 Store 的 restore 都依賴它。
        InstrumentCatalog.load(appContext)

        repository = SettingsRepository(appContext, CatalogInstrumentProvider)
        // 冷啟動種入節拍器默認（本圖為進程單例，init 即冷啟動一次；
        // Activity 重建不重種）：有 metronomeDefault 即以其覆蓋目前
        // 參數，令播放器／VM 建構與橋樑同步口徑一致（只種 VM 會被
        // Repository→VM 橋樑以 metronomeSettings 回灌覆蓋）。藍牙補償
        // 為環境校準值、設定頁獨立調整，保留現行值不被快照回退。
        repository.state.value.metronomeDefault?.let { default ->
            val current = repository.state.value.metronomeSettings
            val seeded = default.copy(bluetoothCompMs = current.bluetoothCompMs)
            if (seeded != current) {
                repository.update { it.copy(metronomeSettings = seeded) }
            }
        }
        // i18n 接線：初始化本地化服務並與 Repository 語言單向同步。
        L10n.init(appContext)
        L10n.updateLanguage(repository.state.value.language)
        scope.launch {
            repository.state
                .map { it.language }
                .distinctUntilChanged()
                .collect { L10n.updateLanguage(it) }
        }

        sharedEngine = SharedAudioEngine(TunerAudioEngine(appContext))
        selfCalibrator = SelfCalibrator(sharedEngine.engine, calibrationStore)
        sharedEngine.tuningParamsProvider = {
            resolvedProfile?.let { profileRepository.audioTuningParams(it) }
                ?: AudioTuningParams()
        }

        // 樂器庫：persist 回調寫入 Repository；建構後以 Repository 現值種入。
        instrumentsStore = InstrumentsStore(persist = { json -> writeStoreJsonToRepository(json) })
        instrumentsStore.restore(seedJson(repository.state.value))
        instrumentLibraryViewModel = InstrumentLibraryViewModel(instrumentsStore)

        // 節拍器：震動檔位隨設備檔案解析結果（未解析／檔位缺失時 T2 中檔兜底）。
        val vibrator = appContext.getSystemService(Vibrator::class.java)
        val haptics = VibratorBeatHaptics(vibrator) {
            val tierName = resolvedProfile?.profile?.hapticsTier?.name
            tierName?.let { runCatching { HapticTier.valueOf(it) }.getOrNull() }
                ?: HapticTier.T2
        }
        // 震動總開關接線：初值同步寫入（防首拍競態），其後收集
        // tunerSettings.hapticsOn 變化寫入同一 haptics 實例（播放器
        // 與 VM 共用此實例，enabled 為 @Volatile，調度線程即時可見）。
        haptics.enabled = repository.state.value.tunerSettings.hapticsOn
        scope.launch {
            repository.state
                .map { it.tunerSettings.hapticsOn }
                .distinctUntilChanged()
                .collect { haptics.enabled = it }
        }
        val initialState = repository.state.value
        metronomePlayer = AudioMetronomePlayer(
            shared = sharedEngine,
            haptics = haptics,
            initialSettings = initialState.metronomeSettings.toFeatureSettings(),
        )
        metronomeViewModel = MetronomeViewModel(
            player = metronomePlayer,
            haptics = haptics,
            persisted = initialState.metronomeSettings.toFeatureSettings() to
                initialState.metronomeUserPresets.map { it.toFeaturePreset() },
        )
        metronomeViewModel.persistSettings = { featureSettings ->
            val dataSettings = featureSettings.toDataSettings()
            if (repository.state.value.metronomeSettings != dataSettings) {
                repository.update { it.copy(metronomeSettings = dataSettings) }
            }
        }
        metronomeViewModel.persistUserPresets = { featurePresets ->
            val dataPresets = featurePresets.map { it.toDataPreset() }
            if (repository.state.value.metronomeUserPresets != dataPresets) {
                repository.update { it.copy(metronomeUserPresets = dataPresets) }
            }
        }

        dronePlayer = EngineDronePlayer(sharedEngine)

        settingsViewModel = SettingsViewModel(application, repository)

        startBridges()
        resolveDeviceProfile()

        // B 線最小接線（2026-12-11）：登記本圖供懸浮窗／前台播放
        // 兩 Service 共用同一引擎與播放器（見 service/ServiceGraph）；
        // 並啟動播放→前台服務橋樑（節拍器／Drone 任一播放中即拉起
        // mediaPlayback 前台服務＋通知控制，皆停即收）。
        // 2026-12-19：建構入口收斂為 ServiceGraph.getOrCreate
        // 進程單例，登記只認首圖、不再被 Activity 重建覆蓋。
        ServiceGraph.register(this)
        startPlaybackForegroundBridge()
    }

    // MARK: - B 線：播放→前台服務橋樑（2026-12-11 最小接線）

    /** 橋樑快照：只含影響通知文案／存亡的欄位，distinct 後才動作。 */
    private data class PlaybackSnapshot(
        val metronomePlaying: Boolean,
        val metronomePausedByInterruption: Boolean,
        val bpm: Int,
        val dronePlaying: Boolean,
        val dronePausedByInterruption: Boolean,
        val droneTimbreWire: String,
    )

    private fun startPlaybackForegroundBridge() {
        scope.launch {
            combine(
                metronomePlayer.isPlaying,
                metronomePlayer.isPausedByInterruption,
                dronePlayer.state,
                metronomeViewModel.state,
            ) { metronomePlaying, metronomePaused, drone, metronomeUi ->
                PlaybackSnapshot(
                    metronomePlaying = metronomePlaying,
                    metronomePausedByInterruption = metronomePaused,
                    bpm = metronomeUi.settings.bpm,
                    dronePlaying = drone.isPlaying,
                    dronePausedByInterruption = drone.isPausedByInterruption,
                    droneTimbreWire = drone.timbre.wire,
                )
            }.distinctUntilChanged().collect { snapshot ->
                // Drone 頻率不入快照：音高跟隨逐幀改頻不刷新通知
                // （文案頻率為拉起／組合變更當刻值），防通知洪水。
                if (snapshot.metronomePlaying || snapshot.dronePlaying) {
                    PlaybackForegroundService.start(appContext)
                } else {
                    PlaybackForegroundService.stop(appContext)
                }
            }
        }
    }

    // MARK: - 調音 ViewModel（設定鍵變了才重建；舊源先停）

    /**
     * 取得與目前 Repository 調音設定匹配的 TunerViewModel。
     * a4／容差／阻尼／律制／主音任一變更 → 舊 source 先 stop
     * （釋放引擎租約、停其收集），再以新參數建源與 VM。
     * 顯示模式不入鍵：由殼層以 setDisplayMode 直接推送。
     */
    @Synchronized
    fun tunerViewModel(): TunerViewModel {
        val state = repository.state.value
        val key = TunerKey(state.tunerSettings, useFakePitchSource)
        val existing = currentTunerViewModel
        if (existing != null && currentTunerKey == key) return existing

        currentTunerViewModel?.dispose()
        (currentTunerSource as? EnginePitchSource)?.dispose()
        val s = state.tunerSettings
        val featureTemperament = s.temperament.toFeatureTemperament()
        val source: PitchSource = if (useFakePitchSource) {
            FakePitchSource(scope, s.a4, s.toleranceCents)
        } else {
            EnginePitchSource(
                shared = sharedEngine,
                scope = scope,
                a4 = s.a4,
                damping = s.damping,
                temperament = featureTemperament,
                justTonicPc = s.justTonicPc,
                toleranceCents = s.toleranceCents,
            )
        }
        val viewModel = TunerViewModel(
            source = source,
            a4 = s.a4,
            temperament = featureTemperament,
            justTonicPc = s.justTonicPc,
            toleranceCents = s.toleranceCents,
            hapticsOn = s.hapticsOn,
            tuningHapticsOn = s.tuningHapticsOn,
        )
        viewModel.transposition = instrumentsStore.effectiveRange.transposition
        viewModel.instrumentName = instrumentsStore.selectedInstrument.name
        viewModel.setDisplayMode(state.tunerDisplayMode.toFeatureDisplayMode())
        currentTunerSource = source
        currentTunerViewModel = viewModel
        currentTunerKey = key
        return viewModel
    }

    // MARK: - 橋樑（雙向同步，等值守衛防回環）

    private fun startBridges() {
        // Repository → Store：外部變更（匯入／出廠重置／設定頁）回種。
        scope.launch {
            repository.state.collect { state ->
                if (storeSliceOf(state) != instrumentsStore.state.value) {
                    instrumentsStore.restore(seedJson(state))
                }
            }
        }
        // Repository → 節拍器 VM：外部變更回灌（VM 自身 persist 寫入
        // 的等值變更被守衛跳過）。
        scope.launch {
            repository.state.collect { state ->
                val featureSettings = state.metronomeSettings.toFeatureSettings()
                // countIn 為執行期欄（轉換恆 false）：守衛忽略它，防 VM 自身 persist 回灌重置。
                val vmSettings = metronomeViewModel.state.value.settings
                if (featureSettings.copy(countIn = vmSettings.countIn) != vmSettings) {
                    metronomeViewModel.syncSettingsFromStore(featureSettings)
                }
                val featurePresets = state.metronomeUserPresets.map { it.toFeaturePreset() }
                if (featurePresets != metronomeViewModel.state.value.userPresets) {
                    metronomeViewModel.syncUserPresetsFromStore(featurePresets)
                }
            }
        }
        // 選中樂器 → 引擎檢測音域（樂器音域與噪聲門／A4 隨設定同批生效）。
        scope.launch {
            instrumentsStore.state.collect { applyInstrumentRange() }
        }
        scope.launch {
            repository.state.collect { applyInstrumentRange() }
        }
    }

    private fun applyInstrumentRange() {
        val range = instrumentsStore.effectiveRange
        val tunerSettings = repository.state.value.tunerSettings
        currentTunerViewModel?.transposition = range.transposition
        currentTunerViewModel?.instrumentName = instrumentsStore.selectedInstrument.name
        sharedEngine.engine.setInstrumentRange(
            instrumentMinFrequencyHz = range.minFrequency,
            instrumentMaxFrequencyHz = range.maxFrequency,
            rmsGate = tunerSettings.noiseGate.rmsThreshold,
            referenceA4 = tunerSettings.a4,
        )
    }

    private fun resolveDeviceProfile() {
        scope.launch {
            val info = DeviceInfo.probe(appContext)
            resolvedProfile = profileRepository.resolve(info)
        }
    }

    /**
     * 自校準觸發點（殼層在調音開麥後呼叫）：本 process 只成功跑
     * 一次；已有 30 天內校準記錄則跳過。延遲 1.5 s 等引擎運行
     * 穩定（時間戳估算需運行中採樣）；引擎未運行／無可落值時
     * 不標記完成，下次開麥再試。落值後重解析設備檔案令其生效。
     */
    fun maybeRunSelfCalibration() {
        if (selfCalibrationDone || selfCalibrationInFlight) return
        if (!::selfCalibrator.isInitialized) return
        selfCalibrationInFlight = true
        scope.launch {
            try {
                delay(1500)
                val info = DeviceInfo.probe(appContext)
                val stored = calibrationStore.load(info.deviceKey)
                val freshMs = 30L * 24 * 60 * 60 * 1000
                if (stored != null &&
                    System.currentTimeMillis() - stored.calibratedAtEpochMs < freshMs
                ) {
                    selfCalibrationDone = true
                    return@launch
                }
                val outcome = selfCalibrator.run(info)
                if (outcome.savedToStore) {
                    selfCalibrationDone = true
                    resolvedProfile = profileRepository.resolve(info)
                }
            } catch (e: Exception) {
                // 自校準失敗不影響調音本體；下次開麥重試。
            } finally {
                selfCalibrationInFlight = false
            }
        }
    }

    // MARK: - 樂器庫橋接（JSON 形狀 = InstrumentsStore.serialize 形狀）

    /** Repository 現值 → Store 的 restore 種子（長欄位名，與 store serialize 同形）。 */
    private fun seedJson(state: AppState): String {
        val root = JSONObject()
        root.put("favoriteInstrumentIds", JSONArray(state.favoriteInstrumentIds))
        val customs = JSONArray()
        for (instrument in state.customInstruments) {
            customs.put(InstrumentCatalog.instrumentToJson(instrument.toFeatureInstrument()))
        }
        root.put("customInstruments", customs)
        root.put("selectedInstrumentId", state.selectedInstrumentId)
        root.put("primaryInstrumentId", state.primaryInstrumentId)
        root.put("guzhengKey", repository.guzhengKey)
        root.put("guzhengFavMigrationDone", state.guzhengFavMigrationDone)
        return root.toString()
    }

    /** Repository 現值映射成的 Store 狀態（橋樑等值比較用）。 */
    private fun storeSliceOf(state: AppState): InstrumentsState = InstrumentsState(
        favoriteIds = state.favoriteInstrumentIds,
        customInstruments = state.customInstruments.map { it.toFeatureInstrument() },
        selectedInstrumentId = state.selectedInstrumentId,
        primaryInstrumentId = state.primaryInstrumentId,
        guzhengKey = repository.guzhengKey,
        guzhengFavMigrationDone = state.guzhengFavMigrationDone,
    )

    /** Store persist 回調：解析其 serialize JSON 寫回 Repository（等值跳過）。 */
    private fun writeStoreJsonToRepository(json: String) {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            return
        }
        val favorites = ArrayList<String>()
        root.optJSONArray("favoriteInstrumentIds")?.let { array ->
            for (i in 0 until array.length()) {
                val id = array.optString(i)
                if (id.isNotEmpty()) favorites.add(id)
            }
        }
        val customs = ArrayList<com.laurent.acousticreference.data.Instrument>()
        root.optJSONArray("customInstruments")?.let { array ->
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                InstrumentCatalog.parseInstrument(obj)?.let { customs.add(it.toDataInstrument()) }
            }
        }
        val selected = root.optString("selectedInstrumentId", "")
        val primary = root.optString("primaryInstrumentId", "")
        val migrationDone = root.optBoolean("guzhengFavMigrationDone", false)
        val guzhengKey = root.optString("guzhengKey", "")

        val current = repository.state.value
        val changed = current.favoriteInstrumentIds != favorites ||
            current.customInstruments != customs ||
            (selected.isNotEmpty() && current.selectedInstrumentId != selected) ||
            (primary.isNotEmpty() && current.primaryInstrumentId != primary) ||
            current.guzhengFavMigrationDone != migrationDone
        if (changed) {
            repository.update {
                it.copy(
                    favoriteInstrumentIds = favorites,
                    customInstruments = customs,
                    selectedInstrumentId = if (selected.isNotEmpty()) selected
                        else it.selectedInstrumentId,
                    primaryInstrumentId = if (primary.isNotEmpty()) primary
                        else it.primaryInstrumentId,
                    guzhengFavMigrationDone = migrationDone,
                )
            }
        }
        if (guzhengKey.isNotEmpty() && repository.guzhengKey != guzhengKey) {
            repository.guzhengKey = guzhengKey
        }
    }
}
