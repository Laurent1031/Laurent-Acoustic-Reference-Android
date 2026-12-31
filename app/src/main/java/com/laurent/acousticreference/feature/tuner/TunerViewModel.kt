package com.laurent.acousticreference.feature.tuner

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.round

/** 主顯示模式（對照 iOS TunerDisplayMode；順序定版［指針｜頻閃］、指針為預設）。 */
enum class TunerDisplayMode { Needle, Strobe }

/**
 * 調音頁 UI 狀態（低頻字段＋最新幀快照）。高頻顯示值（針位、
 * 頻閃相位）不經本狀態逐幀轉發——組件各自以顯示時鐘讀錨點
 * 與目標（GaugeView／StrobeView 內部驅動），本狀態只承載：
 * 最新分析幀（組件的目標／錨點來源）、離散讀數（音名／音分
 * 文字／頻率）、軌跡樣本池與頁面級開關。对照 iOS 返修批 4
 * 的渲染隔離：靜態外殼不因分析幀重組。
 */
data class TunerUiState(
    /** 最新分析幀；null = 尚無任何幀。 */
    val frame: PitchReading? = null,
    val micActive: Boolean = false,
    val instrumentName: String = "",
    val displayMode: TunerDisplayMode = TunerDisplayMode.Needle,
    val hasNote: Boolean = false,
    val noteText: String = "--",
    val octaveText: String = "",
    val solfegeText: String = "本调 --",
    val writtenText: String = "--",
    val concertText: String = "--",
    /** 音分顯示文字（格式：正數帶 +、一位小數、" ¢"，iOS centsDisplayText 同）。 */
    val centsText: String = "-- ¢",
    val displayCents: Double = 0.0,
    val frequencyText: String = "—",
    val isInTune: Boolean = false,
    val noteLocked: Boolean = false,
    val clipWarning: Boolean = false,
    /** 定格針（iOS ghost）：失去穩定鎖定後保留最後穩定音分 1.5 s。 */
    val ghostCents: Double? = null,
    val ghostStartTimeSeconds: Double = 0.0,
    /** 軌跡樣本（8 s 窗＋邊距；定格時停止累積）。 */
    val traceSamples: List<TraceSample> = emptyList(),
    val traceFrozen: Boolean = false,
    val stabilityBadgeText: String = "点按定格",
    /** 無訊號自報（iOS 專屬規範 S-1）：開麥 1.5 s 內無有效幀 → true；見過訊號即清、本會話不再觸發。 */
    val noSignal: Boolean = false,
    /** 演奏態（音名放大、主顯示預算放大；隱藏輔助列屬其他階段的列，本階段只落尺寸語義）。 */
    val performanceMode: Boolean = false,
)

/**
 * 調音頁 ViewModel：訂閱 [PitchSource]（階段 2 為假源），組裝
 * [TunerUiState]。A4／律制／主音／容差現由構造參數給（默認
 * 442／等音律／±3.0¢，規格預設值），設定系統（階段 5）落地
 * 後改由設定層注入，簽名不變。
 */
class TunerViewModel(
    private val source: PitchSource,
    private val a4: Double = 442.0,
    private val temperament: Temperament = Temperament.Equal,
    private val justTonicPc: Int = 0,
    private val toleranceCents: Double = 3.0,
    val hapticsOn: Boolean = true,
    val tuningHapticsOn: Boolean = true,
) : ViewModel() {

    private val _uiState = MutableStateFlow(TunerUiState())
    val uiState: StateFlow<TunerUiState> = _uiState.asStateFlow()

    internal var instrumentName: String
        get() = _uiState.value.instrumentName
        set(value) { if (value != instrumentName) _uiState.update { it.copy(instrumentName = value) } }

    // AppGraph owns this VM directly, so replacement must end its collector.
    internal fun dispose() {
        setMicActive(false)
        viewModelScope.cancel()
    }

    val tolerance: Double get() = toleranceCents
    val referenceHz: Double get() = a4

    /** 選中樂器移調（記譜 midi = 實音 midi − transposition），AppGraph 推送。 */
    @Volatile var transposition: Int = 0

    private var micStartedAtSeconds: Double? = null
    private var sawSignal: Boolean = false
    private var lastPitchTime = Double.NEGATIVE_INFINITY
    /** 無訊號計時（開麥後 1.6 s 未見訊號自報；不依賴幀到達）。 */
    private var noSignalJob: Job? = null
    private var lastStableCents: Double = 0.0
    private val pitchHold = PitchHold()
    private var wasStable: Boolean = false

    init {
        viewModelScope.launch {
            source.readings.collect { reading -> onReading(reading) }
        }
    }

    fun setMicActive(active: Boolean) {
        if (active && _uiState.value.micActive) return
        pitchHold.reset()
        if (active) {
            micStartedAtSeconds = System.nanoTime() / 1e9
            sawSignal = false
            lastPitchTime = Double.NEGATIVE_INFINITY
            wasStable = false
            source.start()
            if (!source.isRunning) {
                micStartedAtSeconds = null
                _uiState.update { it.copy(micActive = false, noSignal = true) }
                return
            }
            _uiState.update { it.copy(micActive = true, noSignal = false) }
            // 無訊號自報計時：不依賴幀到達（無幀時 onReading 不會跑）。
            noSignalJob?.cancel()
            noSignalJob = viewModelScope.launch {
                delay(1_600)
                if (_uiState.value.micActive && !sawSignal) {
                    _uiState.update {
                        it.copy(noSignal = true, centsText = "-- ¢", frequencyText = "—")
                    }
                }
            }
        } else {
            noSignalJob?.cancel()
            noSignalJob = null
            source.stop()
            micStartedAtSeconds = null
            _uiState.update {
                it.copy(
                    micActive = false,
                    frame = null,
                    hasNote = false,
                    noteText = "--",
                    octaveText = "",
                    solfegeText = "本调 --",
                    writtenText = "--",
                    concertText = "--",
                    centsText = "-- ¢",
                    frequencyText = "—",
                    noteLocked = false,
                    isInTune = false,
                    clipWarning = false,
                    ghostCents = null,
                    traceSamples = emptyList(),
                    traceFrozen = false,
                    stabilityBadgeText = BADGE_TAP_TO_FREEZE,
                    noSignal = false,
                )
            }
        }
    }

    fun setDisplayMode(mode: TunerDisplayMode) {
        _uiState.update { it.copy(displayMode = mode) }
    }

    fun setPerformanceMode(enabled: Boolean) {
        _uiState.update { it.copy(performanceMode = enabled) }
    }

    /** 軌跡點按定格開關（iOS toggleFreeze 同義：定格保留當下軌跡供讀數）。 */
    fun toggleTraceFreeze() {
        _uiState.update {
            // 無有效樣本（空或全為斷段）時不定格，避免定格一片空白。
            if (it.traceSamples.none { sample -> sample.cents != null }) {
                it
            } else {
                val frozen = !it.traceFrozen
                it.copy(
                    traceFrozen = frozen,
                    stabilityBadgeText = if (frozen) "已定格 · 轻点继续" else BADGE_TAP_TO_FREEZE,
                )
            }
        }
    }

    private fun onReading(reading: PitchReading?) {
        val current = _uiState.value
        if (reading == null || !current.micActive) return // 停麥後遲到幀不復活讀數。
        val freq = reading.frequency
        val targetMidi = reading.targetMidi
        val hasSignal = freq != null && freq.isFinite() && freq > 0 && reading.cents.isFinite() &&
            targetMidi != null && reading.strobe.hasSignal

        // 無訊號自報（S-1）：開麥後 1.5 s 內未見任何有效幀。
        if (hasSignal) lastPitchTime = reading.timeSeconds
        // A short dropout should not flash blank digits. Clear stale values when the ghost expires.
        val stale = !hasSignal && reading.timeSeconds - lastPitchTime > 1.5
        var noSignal = current.noSignal
        val startedAt = micStartedAtSeconds
        if (hasSignal) {
            sawSignal = true
            noSignal = false
        } else if (!sawSignal && startedAt != null &&
            reading.timeSeconds - startedAt > 1.5 && current.micActive
        ) {
            noSignal = true
        }

        // 定格針（iOS ghost）：穩定（容差內持續）後失去穩定時，
        // 以最後穩定音分立定格針 1.5 s（淡出由 GaugeView 驅動）。
        var ghostCents = current.ghostCents
        var ghostStart = current.ghostStartTimeSeconds
        val stableNow = hasSignal && reading.isInTune
        val locked = pitchHold.update(if (stableNow) targetMidi else null, reading.timeSeconds)
        if (stableNow) {
            ghostCents = null
            lastStableCents = reading.cents
        } else if (wasStable && !stableNow) {
            ghostCents = lastStableCents
            ghostStart = reading.timeSeconds
        }
        wasStable = stableNow
        if (ghostCents != null && reading.timeSeconds - ghostStart > 1.5) {
            ghostCents = null
        }

        // 軌跡累積：每幀一筆（有音高記音分、無音高記 null 斷段），
        // 窗 8 s＋0.5 s 邊距；定格時不累積。
        var samples = current.traceSamples
        if (!current.traceFrozen && current.micActive) {
            samples = samples + TraceSample(
                timeSeconds = reading.timeSeconds,
                cents = if (hasSignal) reading.cents else null,
            )
            val cutoff = reading.timeSeconds - 8.5
            val firstKept = samples.indexOfFirst { it.timeSeconds >= cutoff }
            if (firstKept > 0) samples = samples.drop(firstKept)
        }

        _uiState.value = current.copy(
            frame = reading,
            hasNote = hasSignal || (current.hasNote && !stale),
            noteText = if (hasSignal) PitchMath.noteNames[mod12(targetMidi)] else if (stale) "—" else current.noteText,
            octaveText = if (hasSignal) PitchMath.octave(targetMidi).toString() else if (stale) "" else current.octaveText,
            solfegeText = if (hasSignal) {
                "本调 " + PitchMath.solfegeNames[mod12(targetMidi - transposition)]
            } else {
                current.solfegeText
            },
            // 記譜／實音：樂器移調屬樂器層（階段 4）；本階段無移調樂器，兩格同值（見產出說明）。
            writtenText = if (hasSignal) PitchMath.noteName(targetMidi - transposition) else if (stale) "—" else current.writtenText,
            concertText = if (hasSignal) PitchMath.noteName(targetMidi) else if (stale) "—" else current.concertText,
            centsText = when {
                hasSignal -> formatCents(reading.cents)
                noSignal || stale -> "— ¢" // 無訊號成立即清舊值；短暫斷訊（未成立）保留舊值。
                else -> current.centsText
            },
            displayCents = if (hasSignal) reading.cents else current.displayCents,
            frequencyText = if (hasSignal) {
                String.format(java.util.Locale.US, "%.1f Hz", freq)
            } else if (noSignal || stale) {
                "—"
            } else {
                current.frequencyText
            },
            isInTune = stableNow,
            noteLocked = locked,
            clipWarning = reading.clipWarning,
            ghostCents = ghostCents,
            ghostStartTimeSeconds = ghostStart,
            traceSamples = samples,
            noSignal = noSignal,
        )
    }

    private fun mod12(midi: Int): Int = ((midi % 12) + 12) % 12

    /** 音分文字：一位小數（四捨六入五成雙與 iOS String(format:) 的銀行家捨入一致性未核，見產出說明）。 */
    private fun formatCents(cents: Double): String {
        val r = round(cents * 10) / 10
        val rounded = if (r == 0.0) 0.0 else r // 避免 -0.0
        val body = String.format(java.util.Locale.US, "%.1f", rounded)
        return (if (rounded > 0) "+$body" else body) + " ¢"
    }

    companion object {
        /** 容差默認（規格 §1：±3.0¢）。 */
        const val DEFAULT_TOLERANCE_CENTS = 3.0
        /** A4 默認（規格 §1：442）。 */
        const val DEFAULT_A4 = 442.0
        /** 軌跡徽章（未定格）。 */
        private const val BADGE_TAP_TO_FREEZE = "点按定格"
    }
}
