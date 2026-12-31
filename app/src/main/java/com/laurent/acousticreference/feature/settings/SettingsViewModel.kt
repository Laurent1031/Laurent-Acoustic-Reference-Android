package com.laurent.acousticreference.feature.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.laurent.acousticreference.data.AppLanguage
import com.laurent.acousticreference.data.AppState
import com.laurent.acousticreference.data.AppTheme
import com.laurent.acousticreference.data.BackupImporter
import com.laurent.acousticreference.data.DampingProfile
import com.laurent.acousticreference.data.DroneTimbre
import com.laurent.acousticreference.data.Instrument
import com.laurent.acousticreference.data.NoiseGateProfile
import com.laurent.acousticreference.data.PitchMode
import com.laurent.acousticreference.data.SettingsRepository
import com.laurent.acousticreference.data.Temperament
import com.laurent.acousticreference.data.TunerDisplayMode
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 設定頁 ViewModel：所有寫入直達 SettingsRepository（唯一真源），本類不持副本。
 * 兩面分工的安卓映射：iOS「校音与节拍偏好」為交易式草稿、「系统设置」為即時生效；
 * 安卓按 Material 慣例合併為單一設定頁、全項即時生效（規格書 §3 安卓原生總則），
 * 淨效果與 iOS 一致（差異僅在偏好頁無「完成／取消」一步，見產出說明）。
 */
class SettingsViewModel(
    application: Application,
    val repository: SettingsRepository,
    var appIconSwitcher: AppIconSwitcher = UnavailableAppIconSwitcher,
) : AndroidViewModel(application) {

    val state: StateFlow<AppState> = repository.state

    /** 樂器清單（內建＋自訂）隨 state 變化重算，供主樂器選擇器。 */
    val instruments: StateFlow<List<Instrument>> = repository.state
        .distinctUntilChangedBy { it.customInstruments }
        .map { repository.allInstruments() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, repository.allInstruments())

    // MARK: 調音偏好

    fun setPrimaryInstrument(id: String) = repository.setPrimaryInstrument(id)

    fun setPitchMode(mode: PitchMode) =
        repository.update { it.copy(pitchMode = mode) }

    fun stepA4(delta: Double) = repository.update { s ->
        s.copy(tunerSettings = s.tunerSettings.copy(a4 = s.tunerSettings.steppedA4(delta)))
    }

    /** A4 讀數點擊循環預設（母本）：440 → 442 → 443 → 440… */
    fun cycleA4Preset() = repository.update { s ->
        val presets = com.laurent.acousticreference.data.TunerSettings.A4_PRESETS
        val next = presets.firstOrNull { it > s.tunerSettings.a4 } ?: presets[0]
        s.copy(tunerSettings = s.tunerSettings.copy(a4 = next))
    }

    fun setDamping(profile: DampingProfile) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(damping = profile))
    }

    fun setTolerance(cents: Double) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(
            toleranceCents = com.laurent.acousticreference.data.TunerSettings.clampTolerance(cents)))
    }

    fun setNoiseGate(profile: NoiseGateProfile) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(noiseGate = profile))
    }

    fun setAutoMic(on: Boolean) = repository.update { it.copy(autoMicOnEnter = on) }

    fun setTemperament(temperament: Temperament) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(temperament = temperament))
    }

    fun setJustTonicPc(pc: Int) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(
            justTonicPc = com.laurent.acousticreference.data.TunerSettings.normalizePc(pc)))
    }

    fun setDisplayMode(mode: TunerDisplayMode) =
        repository.update { it.copy(tunerDisplayMode = mode) }

    /** 「將目前節拍器參數設為默認」：來源為 store 現行 metronomeSettings（安卓單一真源；iOS 為 VM 現值快照，語義等價）。 */
    fun saveCurrentMetronomeAsDefault() =
        repository.setMetronomeDefault(repository.state.value.metronomeSettings)

    fun metronomeDefaultSummary(): String =
        repository.metronomeDefaultSummary(repository.state.value.metronomeDefault)

    // MARK: Drone

    fun setDroneTimbre(timbre: DroneTimbre) =
        repository.update { it.copy(droneTimbre = timbre) }

    fun setDroneFollow(follow: Boolean) =
        repository.update { it.copy(droneFollow = follow) }

    // MARK: 系統設定

    fun setLanguage(language: AppLanguage) =
        repository.update { it.copy(language = language) }

    private var imageLoad: kotlinx.coroutines.Job? = null

    fun setTheme(theme: AppTheme) {
        if (theme != AppTheme.CUSTOM) imageLoad?.cancel()
        repository.update { it.copy(themePreference = theme) }
    }

    /** Material You 動態取色開關（預設開；關回品牌藍，判讀信號色恆不參與）。 */
    fun setDynamicColor(enabled: Boolean) =
        repository.update { it.copy(dynamicColorEnabled = enabled) }

    fun setGlassOpacity(value: Int) =
        repository.update { it.copy(glassOpacity = AppState.clampGlass(value)) }

    fun setCustomBackgroundColor(hex: String) {
        imageLoad?.cancel()
        repository.setCustomBackgroundColor(hex)
    }

    fun clearCustomBackground() {
        imageLoad?.cancel()
        repository.clearCustomBackground()
    }

    /** 選圖（SAF）結果處理：解碼→長邊 ≤1600 縮放→JPEG 編碼→存圖（比照 iOS 選圖流程的體積控制）。 */
    fun onBackgroundImagePicked(uri: Uri) {
        imageLoad?.cancel()
        imageLoad = viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) { loadScaledJpeg(uri) } ?: run {
                _backgroundImageError.value = true
                return@launch
            }
            repository.setCustomBackgroundImage(bytes)
        }
    }

    private fun loadScaledJpeg(uri: Uri): ByteArray? = try {
        val context = getApplication<Application>()
        // 先讀邊界算採樣率，避免大圖全尺寸解碼 OOM。
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val bitmap = input.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val maxSide = maxOf(bitmap.width, bitmap.height)
        val scaled = if (maxSide > 1600) {
            val ratio = 1600f / maxSide
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        val ok = scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        if (ok) out.toByteArray() else null
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    private val _backgroundImageError = MutableStateFlow(false)
    val backgroundImageError: StateFlow<Boolean> = _backgroundImageError.asStateFlow()
    fun clearBackgroundImageError() { _backgroundImageError.value = false }

    // MARK: 圖標

    private val _currentIcon = MutableStateFlow(appIconSwitcher.currentIcon())
    val currentIcon: StateFlow<AppIconOption> = _currentIcon.asStateFlow()

    private val _iconSwitchError = MutableStateFlow(false)
    val iconSwitchError: StateFlow<Boolean> = _iconSwitchError.asStateFlow()

    fun setAppIcon(option: AppIconOption) {
        if (appIconSwitcher.setIcon(option)) {
            _currentIcon.value = option
            _iconSwitchError.value = false
        } else {
            _iconSwitchError.value = true
        }
    }

    fun clearIconSwitchError() { _iconSwitchError.value = false }

    // MARK: 回饋／藍牙

    fun setHaptics(on: Boolean) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(hapticsOn = on))
    }

    fun setSounds(on: Boolean) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(soundsOn = on))
    }

    fun setTuningHaptics(on: Boolean) = repository.update {
        it.copy(tunerSettings = it.tunerSettings.copy(tuningHapticsOn = on))
    }

    fun setBluetoothCompMs(ms: Int) = repository.update {
        it.copy(metronomeSettings = it.metronomeSettings.copy(
            bluetoothCompMs = ms.coerceIn(0, 300)))
    }

    // MARK: 備份匯入／導出

    private val _pendingImportPlan = MutableStateFlow<BackupImporter.ImportPlan?>(null)
    val pendingImportPlan: StateFlow<BackupImporter.ImportPlan?> = _pendingImportPlan.asStateFlow()

    private val _importError = MutableStateFlow<BackupImporter.ImportError?>(null)
    val importError: StateFlow<BackupImporter.ImportError?> = _importError.asStateFlow()

    private val _hasPreImportSnapshot = MutableStateFlow(repository.hasPreImportSnapshot)
    val hasPreImportSnapshot: StateFlow<Boolean> = _hasPreImportSnapshot.asStateFlow()

    /** SAF 選檔結果：讀檔→組裝計劃（零副作用）→掛起待用戶確認。 */
    fun onBackupFilePicked(uri: Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    // 限讀 40MB：背景圖 ≤12MB，profile／settings 兩段各寫
                    // 一份 base64 data URL（各約 16MB）合計約 32MB＋其餘
                    // 欄位，24MB 上限會誤殺合法備份；超限視為壞檔防 OOM。
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                        val buf = ByteArray(40 * 1024 * 1024 + 1)
                        var total = 0
                        while (true) {
                            val n = input.read(buf, total, buf.size - total)
                            if (n < 0) break
                            total += n
                            if (total > 40 * 1024 * 1024) return@use null
                        }
                        String(buf, 0, total, Charsets.UTF_8)
                    }
                } catch (e: Exception) {
                    null
                }
            }
            if (text == null) {
                _importError.value = BackupImporter.ImportError.NOT_JSON
                return@launch
            }
            try {
                _pendingImportPlan.value = withContext(Dispatchers.IO) {
                    BackupImporter.makePlan(text, repository.instrumentsCatalogIds())
                }
                _importError.value = null
            } catch (e: BackupImporter.ImportException) {
                _importError.value = e.error
            } catch (e: Exception) {
                _importError.value = BackupImporter.ImportError.NOT_JSON
            }
        }
    }

    fun confirmImport() {
        val plan = _pendingImportPlan.value ?: return
        imageLoad?.cancel()
        repository.applyImport(plan)
        _pendingImportPlan.value = null
        _hasPreImportSnapshot.value = repository.hasPreImportSnapshot
    }

    fun dismissImport() { _pendingImportPlan.value = null }

    fun clearImportError() { _importError.value = null }

    /** SAF CreateDocument 結果：把備份 JSON 寫入用戶選定位置。 */
    private val _exportError = MutableStateFlow(false)
    val exportError: StateFlow<Boolean> = _exportError.asStateFlow()
    fun clearExportError() { _exportError.value = false }

    fun onExportTargetPicked(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stream = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                if (stream == null) {
                    _exportError.value = true
                    return@launch
                }
                stream.bufferedWriter().use { it.write(repository.buildBackupJson()) }
                _exportError.value = false
            } catch (e: Exception) {
                _exportError.value = true
            }
        }
    }

    fun restorePreImportSnapshot() {
        imageLoad?.cancel()
        if (repository.restorePreImportSnapshot()) {
            _hasPreImportSnapshot.value = repository.hasPreImportSnapshot
        }
    }

    // MARK: 重置

    /** 恢復初始設置。節拍器運行時設定由節拍器側觀察 state 變化自行同步（先停播），不在本類職責。 */
    fun resetToFactoryDefaults() {
        imageLoad?.cancel()
        repository.resetToFactoryDefaults()
        _currentIcon.value = appIconSwitcher.currentIcon()
        _hasPreImportSnapshot.value = repository.hasPreImportSnapshot
    }
}
