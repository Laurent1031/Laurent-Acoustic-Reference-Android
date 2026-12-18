package com.laurent.acousticreference.feature.metronome

import kotlinx.coroutines.flow.StateFlow

/**
 * 節拍器播放 facade 的 UI 側接口（對照 iOS `MetronomeEngine` facade）。
 *
 * 實現由音頻層負責（規格書 §4.3）：內部持有 [MetronomeScheduler]、
 * 以 Oboe 輸出流實現 [MetronomeAudioClock]、管理音頻焦點/中斷恢復，
 * 並把 scheduler 的回調轉到主線程發布。ViewModel 只依賴本接口，
 * 不直接碰音頻與調度線程。
 *
 * 對接點清單（音頻層實現時逐項落實）：
 * - start/stop 冪等；start 失敗須寫 [lastError]（可見失敗，不留假播放）。
 * - [isPlaying] 與調度存亡嚴格同步（中斷凍結後的殭屍態須自愈或停機報錯）。
 * - [audition]：未播放時試聽點音（臨時輸出鏈，播完自拆）。
 * - UI 音效（iOS UISoundEngine 的 tick/switch/success/warn/close）由
 *   音頻層在各呼叫點自行對應，本接口不承擔。
 */
interface MetronomePlayer {
    val isPlaying: StateFlow<Boolean>

    /**
     * 音頻焦點暫時丟失（來電／其他 App 搶佔）而暫停中：調度已凍結、
     * 不出聲，焦點恢復自動續播。此時 [isPlaying] 仍為 true（播放
     * 意圖保留），UI 須以本流呈現暫停態，不得假裝在播；永久丟失
     * 則 [isPlaying] 落 false 並寫 [lastError]。
     */
    val isPausedByInterruption: StateFlow<Boolean>
    val diagnostics: StateFlow<MetronomeDiagnostics>
    val lastError: StateFlow<String?>

    var onBeatVisual: ((BeatVisualEvent) -> Unit)?
    var onRampFinished: (() -> Unit)?
    var onRampChanged: ((RampState) -> Unit)?
    var onBpmChanged: ((Int) -> Unit)?

    fun updateSettings(settings: MetronomeSettings)
    fun start()
    fun stop()
    fun startRamp(from: Int, to: Int, step: Int, barsPerStep: Int)
    fun cancelRamp()
    fun rampSnapshot(): RampState
    fun resetBeatIndex()
    fun resetBarCount()
    fun audition(timbre: MetronomeTimbre, level: Int)
    /** 回前台對帳：仍在播但調度已死 → 走恢復路徑（對照 iOS reconcileAfterForeground）。 */
    fun reconcileAfterForeground()
}
