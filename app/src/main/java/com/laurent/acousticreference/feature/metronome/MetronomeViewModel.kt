package com.laurent.acousticreference.feature.metronome

import com.laurent.acousticreference.data.L10n

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow

/** BPM 里程表一柱（母本 .bpm-col 的 pos/vel/targetPos）。 */
private class OdometerColumn {
    var pos: Double = 0.0
    var vel: Double = 0.0
    var targetPos: Double = 0.0
}

/** 一次拍點脈衝（母本 strikePulse 的執行期狀態）。 */
private data class PulseState(
    val startSec: Double = 0.0,
    val durationMs: Double = 0.0,
    val level: Int = 0,
    val isCountIn: Boolean = false,
    val active: Boolean = false,
)

/**
 * 里程表/推子渲染狀態（對照 iOS DialRenderState 的隔離）：以顯示
 * 幀率發布，只有錶盤/推子子組件觀察，頁面本體不被渲染幀牽動。
 */
data class DialRenderState(
    val odoPositions: List<Double> = listOf(0.0, 0.0, 0.0),
    val odoHundredsBlank: Boolean = true,
    val faderRatio: Double = 0.0,
)

/** 脈衝渲染狀態（對照 iOS PulseRenderState 的隔離）：只有節拍圓點觀察。 */
data class PulseRenderState(
    val value: Double = 0.0,
    val level: Int = 0,
    val isCountIn: Boolean = false,
)

/** 節拍器頁低頻 UI 狀態（設定變更/拍位/播放態才更新）。 */
data class MetronomeUiState(
    val settings: MetronomeSettings = MetronomeSettings(),
    val userPresets: List<MetronomePreset> = emptyList(),
    val activePresetId: String? = null,
    val isPlaying: Boolean = false,
    /** 背景膠囊暫停態（母本 metroCapsulePaused）。 */
    val capsulePaused: Boolean = false,
    val rampState: RampState = RampState(),
    val currentPillar: Int? = null,
    val displayBar: Int = 1,
    val displayBeat: Int = 0,
    val displayBeatsInBar: Int = 4,
    val displayIsCountIn: Boolean = false,
    val toast: String? = null,
) {
    val allPresets: List<MetronomePreset> get() = MetronomePreset.builtins + userPresets
    val activePreset: MetronomePreset? get() = allPresets.firstOrNull { it.id == activePresetId }
    val capsuleVisible: Boolean get() = isPlaying || capsulePaused
}

/**
 * 節拍器畫面狀態機：逐項對照 iOS `MetronomeViewModel`（其邏輯再對照
 * 母本 metro 區塊）。調度與聲音在 [MetronomePlayer] 背後；動畫量
 * （脈衝包絡、BPM 里程表 spring、推子填充 spring）由顯示時鐘驅動
 * （畫面層以 withFrameNanos 呼叫 [displayTick]），公式逐項照母本
 * （spring 360/37.95、子步 1/240、脈衝 attack 立方／decay 2.4 次冪）。
 *
 * UI 音效（母本/iOS 的 tick/switch/success/warn/close uiSound）在
 * iOS 版由 ViewModel 各呼叫點觸發；安卓側音效引擎屬音頻層，
 * 接線時按 iOS 呼叫點逐點對應（呼叫點清單見產出說明），本類不承擔。
 */
class MetronomeViewModel(
    private val player: MetronomePlayer,
    private val haptics: BeatHaptics,
    persisted: Pair<MetronomeSettings, List<MetronomePreset>>? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(
        MetronomeUiState(
            settings = persisted?.first ?: MetronomeSettings(),
            userPresets = persisted?.second ?: emptyList(),
        )
    )
    val state: StateFlow<MetronomeUiState> = _state.asStateFlow()

    private val _dial = MutableStateFlow(DialRenderState())
    val dial: StateFlow<DialRenderState> = _dial.asStateFlow()

    private val _pulseRender = MutableStateFlow(PulseRenderState())
    val pulseRender: StateFlow<PulseRenderState> = _pulseRender.asStateFlow()

    /** 持久化出口（數據層注入；取代佔位）。 */
    var persistSettings: (MetronomeSettings) -> Unit = {}
    var persistUserPresets: (List<MetronomePreset>) -> Unit = {}

    private val settings: MetronomeSettings get() = _state.value.settings
    private val isPlaying: Boolean get() = _state.value.isPlaying

    // 動畫內部狀態（主線程限定：displayTick 與事件回調皆主線程）。
    private var pulse = PulseState()
    private val odoCols = Array(3) { OdometerColumn() }
    private var odoValue = 120
    private var odoSettled = true
    private var fillDisp: Double = 120.0
    private var fillVel: Double = 0.0
    private var fillSettled = true
    private var lastTickTimeSec: Double = Double.NaN

    /** 轉盤/推子/數字拖動中（里程表與填充直跟、繞過 spring）。 */
    var bpmAdjusting: Boolean = false
        private set

    /** 拖動中的連續 BPM：只餵推子填充；里程表與 settings 只吃取整值。 */
    private var liveAdjustValue: Double? = null

    private var tapTimesMs = mutableListOf<Double>()
    private var persistJob: Job? = null
    private var toastJob: Job? = null
    private var watchdogJob: Job? = null
    private var lastDragAtSec: Double = 0.0

    init {
        val loaded = settings
        player.updateSettings(loaded)
        odoValue = loaded.bpm
        fillDisp = loaded.bpm.toDouble()
        setOdometerImmediate(loaded.bpm)
        publishFill()

        player.onBeatVisual = { event -> handleBeat(event) }
        player.onRampFinished = {
            update { it.copy(rampState = player.rampSnapshot()) }
            haptics.tapNow(20.0)
            showToast("已到达目标速度")
        }
        player.onRampChanged = { ramp -> update { it.copy(rampState = ramp) } }
        player.onBpmChanged = { bpm -> applyRemoteBpm(bpm) }
        viewModelScope.launch {
            player.isPlaying.collect { playing ->
                update { it.copy(isPlaying = playing) }
                if (!playing) {
                    update { it.copy(currentPillar = null) }
                    pulse = pulse.copy(active = false)
                    _pulseRender.value = PulseRenderState()
                }
            }
        }
        viewModelScope.launch {
            player.lastError.collect { error ->
                if (error != null) showToast(error)
            }
        }
    }

    private inline fun update(block: (MetronomeUiState) -> MetronomeUiState) {
        _state.value = block(_state.value)
    }

    /** 設定變更的統一出口：同步引擎＋防抖落盤（對照 iOS settings didSet）。 */
    private fun applySettings(newSettings: MetronomeSettings) {
        if (newSettings == settings) return
        update { it.copy(settings = newSettings) }
        player.updateSettings(newSettings)
        schedulePersist()
    }

    private fun mutateSettings(block: (MetronomeSettings) -> MetronomeSettings) {
        applySettings(block(settings))
    }

    // MARK: - BPM 變更（母本 setBpm）

    /** 用戶路徑：取消漸速、與現行預置比對後清除 activePresetId。 */
    fun setBpm(value: Int) {
        player.cancelRamp()
        update { it.copy(rampState = player.rampSnapshot()) }
        val preset = _state.value.activePreset
        if (preset != null && preset.bpm != settings.clampedBpm(value)) {
            update { it.copy(activePresetId = null) }
        }
        setBpmRaw(value)
    }

    private fun setBpmRaw(value: Int) {
        val clamped = settings.clampedBpm(value)
        val prev = settings.bpm
        if (clamped == prev) return
        mutateSettings { it.copy(bpm = clamped) }
        // 母本：值變且抵達上下限 → haptic(12)。
        if (clamped == MetronomeSettings.BPM_MIN || clamped == settings.bpmMaxNow) {
            haptics.tapNow(12.0)
        }
        syncBpmRender()
    }

    fun stepBpm(delta: Int) = setBpm(settings.bpm + delta)

    /** 漸速引擎步進回報（不取消漸速、不清預置）；回寫經鉗制收斂。 */
    private fun applyRemoteBpm(bpm: Int) {
        if (bpm == settings.bpm) return
        mutateSettings { it.copy(bpm = it.clampedBpm(bpm)) }
        syncBpmRender()
    }

    /** 拖動 BPM 控件時的 detent 輕震：每變 1、節流 45 ms、3 ms。 */
    private var lastDragTickAtSec: Double = 0.0
    private var lastDragTickValue: Int = Int.MIN_VALUE
    fun dragTickBpm(value: Int, nowSec: Double) {
        if (value == lastDragTickValue) return
        lastDragTickValue = value
        if (nowSec - lastDragTickAtSec < 0.045) return
        lastDragTickAtSec = nowSec
        haptics.tapNow(3.0)
    }

    /**
     * 拖動看門狗：手勢被系統取消時收尾不觸發，bpmAdjusting 會永久
     * 停在 true、里程表凍結於小數位置。beginAdjust 起巡檢：
     * adjusting 期間若 0.35 s 無新拖動值，自動 endAdjust 收斂整數。
     */
    fun beginAdjust(nowSec: Double) {
        bpmAdjusting = true
        lastDragAtSec = nowSec
        watchdogJob?.cancel()
        watchdogJob = viewModelScope.launch {
            while (true) {
                delay(350)
                if (!bpmAdjusting) return@launch
                if (uptimeSec() - lastDragAtSec > 0.35) {
                    endAdjust()
                    return@launch
                }
            }
        }
    }

    fun endAdjust() {
        watchdogJob?.cancel()
        watchdogJob = null
        liveAdjustValue = null
        bpmAdjusting = false
        syncBpmRender()
    }

    /**
     * 拖動路徑專用：連續值只餵推子填充；settings/引擎/里程表只在
     * 「取整值跨格」時更新一次（舊版每觸摸事件都 setBpm 是拖動
     * 卡頓主因）。里程表目標恆為整數：數字落位必須精確整數，
     * 滾動只是 spring 過渡。
     */
    fun setBpmFromDrag(continuous: Double, nowSec: Double) {
        lastDragAtSec = nowSec
        liveAdjustValue = continuous
        val target = continuous.roundToIntCompat()
        if (target != settings.bpm) setBpm(target)
        if (bpmAdjusting) syncFillTarget()
    }

    // MARK: - 拍號／細分／音色／重音

    fun setSignature(beats: Int, unit: Int) {
        if (beats == settings.beatsPerBar && unit == settings.beatUnit) return
        mutateSettings { s ->
            // 切拍號重置重音：存有分組記憶時以分組推導取代預設。
            val groups = s.groupingBySignature[MetronomeSettings.signatureKey(beats, unit)]
            val accents = if (groups != null && groups.sum() == beats) {
                MetronomeSettings.accentsForGroups(groups)
            } else {
                MetronomeSettings.defaultAccents(beats, unit)
            }
            s.copy(beatsPerBar = beats, beatUnit = unit, beatAccents = accents)
        }
        if (isPlaying) player.resetBeatIndex()
        update { it.copy(activePresetId = null) }
        publishFill()
        haptics.tapNow(6.0)
    }

    fun setSubdivision(value: Int) {
        if (value == settings.subdivision) return
        mutateSettings { it.copy(subdivision = value) }
        // 播放中改細分同步歸零拍位（防殘留 subIndex 頂替首拍）。
        if (isPlaying) player.resetBeatIndex()
        update { it.copy(activePresetId = null) }
        haptics.tapNow(6.0)
    }

    fun setTimbre(timbre: MetronomeTimbre) {
        if (timbre == settings.timbre) return
        mutateSettings { it.copy(timbre = timbre) }
        update { it.copy(activePresetId = null) }
        haptics.tapNow(6.0)
        // 母本：未播放時試聽新音色（首柱等級，缺省 3）。
        if (!isPlaying) {
            player.audition(timbre, settings.beatAccents.firstOrNull() ?: 3)
        }
    }

    fun setDottedBeat(on: Boolean) {
        if (on == settings.dottedBeat) return
        mutateSettings { it.copy(dottedBeat = on) }
        if (settings.bpm > settings.bpmMaxNow) setBpmRaw(settings.bpm)
        update { it.copy(activePresetId = null) }
        publishFill()
        if (isPlaying) player.resetBeatIndex()
        haptics.tapNow(6.0)
    }

    /** 點按拍柱：等級向下循環 3→2→1→0→3（母本）。 */
    fun cycleAccent(pillar: Int) {
        if (pillar !in settings.beatAccents.indices) return
        mutateSettings { s ->
            val next = s.beatAccents.toMutableList()
            next[pillar] = (next[pillar] + 3) % 4
            s.copy(beatAccents = next)
        }
        haptics.tapNow(10.0)
    }

    fun resetAccents() {
        mutateSettings {
            it.copy(beatAccents = MetronomeSettings.defaultAccents(it.beatsPerBar, it.beatUnit))
        }
        haptics.patternNow(BeatHapticPatterns.resetAccentsPattern)
    }

    fun toggleCountIn() {
        mutateSettings { it.copy(countIn = !it.countIn) }
        haptics.tapNow(8.0)
    }

    // MARK: - 不規則拍分組

    /** 目前拍號的有效分組：已存分組（合計吻合）優先，否則自目前重音型推導。 */
    val currentGrouping: List<Int>
        get() {
            val stored = settings.groupingBySignature[settings.currentSignatureKey]
            if (stored != null && stored.sum() == settings.beatsPerBar) return stored
            return MetronomeSettings.groupsFromAccents(settings.beatAccents)
        }

    /** 目前重音型是否正等於 currentGrouping 的推導。 */
    val accentsMatchGrouping: Boolean
        get() = MetronomeSettings.accentsForGroups(currentGrouping) == settings.beatAccents

    /** 套用分組：存入分組記憶＋以推導重音重寫 beatAccents。合計不符不動作。 */
    fun setGrouping(groups: List<Int>) {
        if (groups.sum() != settings.beatsPerBar || groups.isEmpty() ||
            groups.any { it < 1 }) return
        mutateSettings { s ->
            s.copy(
                groupingBySignature = s.groupingBySignature + (s.currentSignatureKey to groups),
                beatAccents = MetronomeSettings.accentsForGroups(groups),
            )
        }
        if (isPlaying) player.resetBeatIndex()
        update { it.copy(activePresetId = null) }
        haptics.tapNow(6.0)
    }

    /** 清除分組記憶並回母本預設重音。 */
    fun clearGrouping() {
        mutateSettings { s ->
            s.copy(
                groupingBySignature = s.groupingBySignature - s.currentSignatureKey,
                beatAccents = MetronomeSettings.defaultAccents(s.beatsPerBar, s.beatUnit),
            )
        }
        if (isPlaying) player.resetBeatIndex()
        update { it.copy(activePresetId = null) }
        haptics.tapNow(6.0)
    }

    // MARK: - TAP 測速（母本逐項對照）

    /**
     * TAP：保留最近 5 次、窗口 1800 ms；間隔比 >2.5 視為斷裂重置；
     * 加權平均（權重 0.1/0.2/0.3/0.4 取尾段）→ BPM 取整。
     * 既有限制照現行行為不擅改：窗口 1800 ms 使 <33 BPM 無法取樣。
     */
    fun tapTempo(nowMs: Double) {
        haptics.tapNow(10.0)
        tapTimesMs.add(nowMs)
        while (tapTimesMs.size > 5) tapTimesMs.removeAt(0)
        tapTimesMs = tapTimesMs.filter { nowMs - it <= 1800 }.toMutableList()
        if (tapTimesMs.size < 2) return
        val gaps = (1 until tapTimesMs.size).map { tapTimesMs[it] - tapTimesMs[it - 1] }
        if (gaps.size >= 2) {
            val last = gaps[gaps.size - 1]
            val prev = gaps[gaps.size - 2]
            if ((prev > 0 && last / prev > 2.5) || (last > 0 && prev / last > 2.5)) {
                tapTimesMs = mutableListOf(nowMs)
                return
            }
        }
        val allWeights = listOf(0.1, 0.2, 0.3, 0.4)
        val weights = allWeights.takeLast(gaps.size)
        var sum = 0.0
        var weightSum = 0.0
        for (i in gaps.indices) {
            sum += gaps[i] * weights[i]
            weightSum += weights[i]
        }
        if (sum <= 0 || weightSum <= 0) return // 同毫秒連點 gap=0 防 Inf→BPM 跳上限。
        setBpm((60000 / (sum / weightSum)).roundToIntCompat())
    }

    // MARK: - 播放控制（母本 toggleMetronome）

    fun togglePlay() {
        if (isPlaying) stop() else start()
    }

    fun start() {
        update { it.copy(capsulePaused = false) }
        player.start()
        if (player.isPlaying.value) haptics.tapNow(14.0)
    }

    fun stop() {
        player.stop()
        update { it.copy(capsulePaused = false) }
        haptics.tapNow(10.0)
    }

    /** 背景膠囊點按：播放中 → 暫停（膠囊保留）；暫停中 → 自第一拍重啟。 */
    fun capsuleTapped() {
        if (isPlaying) {
            player.stop()
            update { it.copy(capsulePaused = true) }
        } else if (_state.value.capsulePaused) {
            update { it.copy(capsulePaused = false) }
            player.start()
        }
    }

    /** 提示列點按：小節計數歸 1。 */
    fun hintTapped() {
        if (!isPlaying) return
        player.resetBarCount()
        update { it.copy(displayBar = 1) }
        haptics.tapNow(6.0)
    }

    // MARK: - 預置

    /** store → VM 同步：備份匯入直接寫 store 時以此刷新副本（防單向同步覆寫）。 */
    fun syncUserPresetsFromStore(presets: List<MetronomePreset>) {
        if (presets == _state.value.userPresets) return
        update { it.copy(userPresets = presets) }
        val id = _state.value.activePresetId
        if (id != null && _state.value.allPresets.none { p -> p.id == id }) {
            update { it.copy(activePresetId = null) }
        }
    }

    /** store → VM 設定同步（恢復初始設置後回灌）：賦值比照 init 播種。 */
    fun syncSettingsFromStore(newSettings: MetronomeSettings) {
        player.cancelRamp() // 外部重置後漸速不得繼續改 BPM。
        watchdogJob?.cancel()
        watchdogJob = null
        applySettings(newSettings)
        update { it.copy(activePresetId = null, rampState = RampState()) }
        tapTimesMs.clear()
        liveAdjustValue = null
        bpmAdjusting = false
        odoValue = newSettings.bpm
        fillDisp = newSettings.bpm.toDouble()
        setOdometerImmediate(newSettings.bpm)
        publishFill()
    }

    fun applyPreset(preset: MetronomePreset) {
        player.cancelRamp()
        // 拍號先行：BPM 鉗制須按新拍號的 bpmMaxNow 算（附點預置 301–307）。
        mutateSettings { s ->
            val groups = s.groupingBySignature[
                MetronomeSettings.signatureKey(preset.beats, preset.noteUnit)]
            val accents = if (groups != null && groups.sum() == preset.beats) {
                MetronomeSettings.accentsForGroups(groups)
            } else {
                MetronomeSettings.defaultAccents(preset.beats, preset.noteUnit)
            }
            s.copy(
                beatsPerBar = preset.beats, beatUnit = preset.noteUnit,
                subdivision = preset.subdivision, timbre = preset.timbre,
                beatAccents = accents,
            )
        }
        setBpmRaw(preset.bpm)
        if (isPlaying) player.resetBeatIndex()
        update { it.copy(activePresetId = preset.id, rampState = player.rampSnapshot()) }
        haptics.tapNow(8.0)
        showToast("已套用预设")
    }

    /** 保存目前狀態為預置；同名覆蓋。成功回 true。 */
    fun savePreset(nameRaw: String): Boolean {
        val collapsed = nameRaw.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (collapsed.isEmpty()) {
            showToast("请输入预设名称")
            return false
        }
        val current = _state.value.userPresets
        val idx = current.indexOfFirst { it.name == collapsed }
        val updated: List<MetronomePreset>
        val activeId: String
        if (idx >= 0) {
            val old = current[idx]
            updated = current.toMutableList().apply {
                set(idx, old.copy(
                    bpm = settings.bpm, beats = settings.beatsPerBar,
                    noteUnit = settings.beatUnit, subdivision = settings.subdivision,
                    timbre = settings.timbre))
            }
            activeId = old.id
        } else {
            val preset = MetronomePreset(
                id = "mp-${UUID.randomUUID()}",
                name = collapsed, bpm = settings.bpm,
                beats = settings.beatsPerBar, noteUnit = settings.beatUnit,
                subdivision = settings.subdivision, timbre = settings.timbre,
                builtin = false)
            updated = current + preset
            activeId = preset.id
        }
        update { it.copy(userPresets = updated, activePresetId = activeId) }
        persistUserPresets(updated)
        haptics.tapNow(10.0)
        showToast("已保存预设")
        return true
    }

    fun deleteActiveUserPreset() {
        val id = _state.value.activePresetId ?: return
        val current = _state.value.userPresets
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return
        val updated = current.toMutableList().apply { removeAt(idx) }
        update { it.copy(userPresets = updated, activePresetId = null) }
        persistUserPresets(updated)
    }

    // MARK: - 漸速（母本 applyRampQuickScheme/startCustomRamp）

    /** 回傳 true 表示視圖應開啟自訂漸速面板。 */
    fun applyRampQuick(scheme: RampQuickScheme): Boolean {
        haptics.tapNow(12.0)
        when (scheme.id) {
            "off" -> {
                player.cancelRamp()
                update { it.copy(rampState = player.rampSnapshot()) }
                return false
            }
            "custom" -> return true
            else -> {
                val delta = scheme.delta ?: return false
                val from = settings.bpm
                val to = settings.clampedBpm(from + delta)
                if (to == from) {
                    showToast("当前已在极限速度，无法往该方向渐速")
                    return false
                }
                player.startRamp(from = from, to = to, step = scheme.step,
                    barsPerStep = scheme.bars)
                update { it.copy(rampState = player.rampSnapshot()) }
                if (!isPlaying) start()
                return false
            }
        }
    }

    /**
     * 自訂漸速（驗證：from/to ∈ [20, bpmMaxNow]、to≠from、bars 1–32、
     * step 1–20）。成功回 true。
     */
    fun startCustomRamp(from: Int, to: Int, bars: Int, step: Int): Boolean {
        val maxBpm = settings.bpmMaxNow
        val valid = from in MetronomeSettings.BPM_MIN..maxBpm &&
            to in MetronomeSettings.BPM_MIN..maxBpm &&
            to != from && bars in 1..32 && step in 1..20
        if (!valid) {
            showToast("请检查渐速参数")
            return false
        }
        player.startRamp(from = from, to = to, step = step, barsPerStep = bars)
        update { it.copy(rampState = player.rampSnapshot()) }
        if (!isPlaying) start()
        return true
    }

    fun stopRamp() {
        player.cancelRamp()
        update { it.copy(rampState = player.rampSnapshot()) }
    }

    /** 漸速面板勾選態推導（對照 iOS rampSchemeChecked）。 */
    fun rampSchemeChecked(scheme: RampQuickScheme): Boolean {
        val r = _state.value.rampState
        return when (scheme.id) {
            "off" -> !r.active
            "custom" -> r.active && RampQuickScheme.all.none { s ->
                val d = s.delta ?: return@none false
                s.step == r.step && s.bars == r.barsPerStep && (d > 0) == (r.to > r.from)
            }
            else -> {
                val d = scheme.delta ?: return false
                r.active && scheme.step == r.step && scheme.bars == r.barsPerStep &&
                    (d > 0) == (r.to > r.from)
            }
        }
    }

    // MARK: - 提示列（母本 updateMetroHint）

    fun hintText(): String {
        val s = _state.value
        if (s.isPlaying) {
            if (s.displayIsCountIn) {
                return "● " + L10n.t(
                    "预备拍 · 第 %d/%d 拍 (%d BPM)",
                    s.displayBeat + 1, settings.beatsInBar, settings.bpm,
                )
            }
            val suffix = if (settings.isDottedBeat) {
                " (♩. ${settings.bpm} BPM)"
            } else {
                " (${settings.bpm} BPM)"
            }
            return "● " + L10n.t(
                "第 %d 小节 · 第 %d/%d 拍",
                s.displayBar, s.displayBeat + 1, s.displayBeatsInBar,
            ) + suffix
        }
        return L10n.t("点击拍柱切换：强拍 / 次强 / 弱拍 / 静音")
    }

    // MARK: - 拍點事件 → 脈衝（母本 strikePulse）

    private fun handleBeat(event: BeatVisualEvent) {
        // 停止後殘留的視覺事件不得再點亮拍點／脈衝。用 player 的
        // isPlaying（真源）而非 state 副本：state 經 flow 收集非同步
        // 更新，停止瞬間可能仍為 true，守衛會漏放競態中的舊事件。
        if (!player.isPlaying.value) return
        update {
            it.copy(
                currentPillar = event.pillarIndex,
                displayBar = event.barCount,
                displayBeat = event.beatIndex,
                displayBeatsInBar = event.beatsInBar,
                displayIsCountIn = event.isCountIn,
            )
        }
        // 脈衝時長按主拍間隔（附點不放大：附點只改細分數與拍數，
        // 主拍名義間隔恆 60000/BPM）。
        val beatMs = 60000.0 / event.bpm
        pulse = PulseState(
            startSec = uptimeSec(),
            durationMs = minOf(950.0, maxOf(180.0, beatMs * 0.92)),
            level = event.level, isCountIn = event.isCountIn, active = true)
    }

    // MARK: - 顯示時鐘（畫面層以 withFrameNanos 呼叫；nowSec 為單調時鐘秒）

    private val needsMotion: Boolean
        get() = pulse.active || !odoSettled || !fillSettled

    /** 畫面層據此決定是否繼續幀循環（無動態時停驅動，省電）。 */
    val isMotionActive: Boolean get() = needsMotion

    fun displayTick(nowSec: Double) {
        if (lastTickTimeSec.isNaN()) {
            lastTickTimeSec = nowSec
            return
        }
        val dt = minOf(0.05, maxOf(0.001, nowSec - lastTickTimeSec))
        lastTickTimeSec = nowSec

        if (pulse.active) {
            val elapsedMs = (nowSec - pulse.startSec) * 1000
            if (elapsedMs >= pulse.durationMs) {
                pulse = pulse.copy(active = false)
                _pulseRender.value = _pulseRender.value.copy(value = 0.0)
            } else {
                val t = elapsedMs / pulse.durationMs
                // 母本包絡：attack 段三次方入、decay 段 2.4 次冪出。
                val v = if (t < 0.08) {
                    1 - (1 - t / 0.08).pow(3)
                } else {
                    (1 - t).pow(2.4)
                }
                _pulseRender.value = PulseRenderState(
                    value = v, level = pulse.level, isCountIn = pulse.isCountIn)
            }
        }
        if (!odoSettled) stepOdometer(dt)
        if (!fillSettled) stepFill(dt)
    }

    // MARK: - 里程表（母本 renderBpmNumber/stepBpmReels）

    private fun syncBpmRender() {
        syncOdometerTarget()
        syncFillTarget()
    }

    private fun syncOdometerTarget() {
        val v = settings.bpm
        // 里程表恆以整數 BPM 為目標行 spring 滾動（拖動中亦然）：
        // 數字落位必須精確是整數本身，滾動只是中途特效。
        val dir = if (v > odoValue) 1 else if (v < odoValue) -1 else 0
        odoValue = v
        val digits = listOf(v / 100, (v / 10) % 10, v % 10)
        for (c in 0..2) {
            val cur = ((odoCols[c].targetPos % 10) + 10) % 10
            var dd = (digits[c] - cur + 15) % 10 - 5
            if (dd == -5.0 && dir > 0) dd = 5.0
            odoCols[c].targetPos += dd
        }
        odoSettled = false
        publishOdo()
    }

    private fun setOdometerImmediate(v: Int) {
        val digits = listOf(v / 100, (v / 10) % 10, v % 10)
        for (c in 0..2) {
            odoCols[c].pos = digits[c].toDouble()
            odoCols[c].targetPos = digits[c].toDouble()
            odoCols[c].vel = 0.0
        }
        odoValue = v
        odoSettled = true
        publishOdo()
    }

    private fun stepOdometer(dt: Double) {
        var settled = true
        val steps = maxOf(1, ceil(dt / (1.0 / 240.0)).toInt())
        val h = dt / steps
        for (c in 0..2) {
            repeat(steps) {
                val d = odoCols[c].targetPos - odoCols[c].pos
                val acc = d * 360 - odoCols[c].vel * 37.95
                odoCols[c].vel += acc * h
                odoCols[c].pos += odoCols[c].vel * h
            }
            val d = odoCols[c].targetPos - odoCols[c].pos
            if (abs(d) > 0.002 || abs(odoCols[c].vel) > 0.02) settled = false
        }
        if (settled) {
            for (c in 0..2) {
                odoCols[c].pos = odoCols[c].targetPos
                odoCols[c].vel = 0.0
            }
            odoSettled = true
        }
        publishOdo()
    }

    private fun publishOdo() {
        _dial.value = _dial.value.copy(
            odoPositions = odoCols.map { col -> ((col.pos % 10) + 10) % 10 },
            odoHundredsBlank = settings.bpm < 100,
        )
    }

    // MARK: - 推子填充 spring（母本 stepFaderFill，同組參數）

    private fun syncFillTarget() {
        if (bpmAdjusting) {
            fillDisp = liveAdjustValue ?: settings.bpm.toDouble()
            fillVel = 0.0
            fillSettled = true
            publishFill()
        } else {
            fillSettled = false
        }
    }

    private fun stepFill(dt: Double) {
        val target = settings.bpm.toDouble()
        val steps = maxOf(1, ceil(dt / (1.0 / 240.0)).toInt())
        val h = dt / steps
        repeat(steps) {
            val d = target - fillDisp
            val acc = d * 360 - fillVel * 37.95
            fillVel += acc * h
            fillDisp += fillVel * h
        }
        if (abs(target - fillDisp) <= 0.002 && abs(fillVel) <= 0.02) {
            fillDisp = target
            fillVel = 0.0
            fillSettled = true
        }
        publishFill()
    }

    private fun publishFill() {
        val range = (settings.bpmMaxNow - MetronomeSettings.BPM_MIN).toDouble()
        val ratio = ((fillDisp - MetronomeSettings.BPM_MIN) / range).coerceIn(0.0, 1.0)
        _dial.value = _dial.value.copy(faderRatio = ratio)
    }

    // MARK: - 持久化與 toast

    private fun schedulePersist() {
        persistJob?.cancel()
        persistJob = viewModelScope.launch {
            delay(600)
            persistSettings(settings)
        }
    }

    /** 立即落盤（進背景時呼叫）：只提前執行既有 persist，不改資料。 */
    fun flushPersist() {
        if (persistJob == null) return
        persistJob?.cancel()
        persistJob = null
        persistSettings(settings)
    }

    fun showToast(text: String) {
        update { it.copy(toast = text) }
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(2200)
            update { it.copy(toast = null) }
        }
    }

    /**
     * VM 銷毀收尾（2026-12-11 補）：此前無 onCleared，遷移至
     * ViewModelProvider 後銷毀會留下——未落盤的 debounce 設定
     * （600 ms 窗）、仍在跑的調度播放、player 上指向本 VM 的
     * 回調、watchdog/toast job。逐項收尾；viewModelScope 本身
     * 由框架取消，不在此重複。
     * 註：現行 AppGraph 手動建構 VM 不觸發 onCleared，本函數為
     * 正規生命週期路徑的正確收尾，不改變現行行為。
     */
    override fun onCleared() {
        flushPersist()
        watchdogJob?.cancel()
        watchdogJob = null
        toastJob?.cancel()
        toastJob = null
        player.onBeatVisual = null
        player.onRampFinished = null
        player.onRampChanged = null
        player.onBpmChanged = null
        player.cancelRamp()
        player.stop()
        super.onCleared()
    }

    private fun uptimeSec(): Double = System.nanoTime() / 1_000_000_000.0

    private fun Double.roundToIntCompat(): Int =
        kotlin.math.floor(this + 0.5).toInt()
}
