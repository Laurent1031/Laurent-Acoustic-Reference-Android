package com.laurent.acousticreference.feature.tuner

import kotlinx.coroutines.flow.StateFlow

/**
 * 頻閃一幀狀態（對照 iOS `StrobeState`，由分析層以分析幀率
 * ≈94 Hz 產生，UI 只讀錨點、顯示側自行積分，見 StrobeView）。
 *
 * 時間基準：全 App 統一單調時鐘秒（System.nanoTime() / 1e9，
 * 與 Compose withFrameNanos 的 frameTimeNanos 同鐘），不用牆鐘——
 * 牆鐘跳變會令相位外推爆走（iOS 以 systemUptime 同義處理）。
 */
data class StrobeState(
    /** 圖案旋轉相位錨點（弧度，[0, 2π)）：在 [timeSeconds] 時刻的值。 */
    val phase: Double = 0.0,
    /** 圖案角速度（弧度／秒，帶符號）：正＝偏高（順時針），0¢ 時恆 0。 */
    val angularRate: Double = 0.0,
    /** 可信度 0…1：驅動頻閃環不透明度；無訊號時由分析層衰減至 0。 */
    val confidence: Double = 0.0,
    /** 本幀是否有有效音高。 */
    val hasSignal: Boolean = false,
    /** 本幀分析時刻（單調時鐘秒）。 */
    val timeSeconds: Double = 0.0,
)

/**
 * 一幀檢測讀數（對照 iOS `PitchReading` 的顯示相關子集）。
 * 分析層（階段 1 的 C++/Oboe 引擎）以 ≈94 Hz 寫入；顯示層
 * 不直接消費本幀值驅動針位（針位由錶盤組件的顯示時鐘插值，
 * 見 GaugeView），本幀只給目標與離散讀數。
 */
data class PitchReading(
    /** 原始檢測頻率（Hz）；無有效音高時為 null。 */
    val frequency: Double?,
    /** 平滑後音分（相對目標音，[−50, +50]）：針的目标值。 */
    val cents: Double,
    /** 針尾跡兩層跟隨值（iOS PitchSmoother 彈簧輸出，參數同源）。 */
    val trail1Cents: Double,
    val trail2Cents: Double,
    /** 本幀判準目標音（MIDI；計入鎖定目標／自動最近音）；無有效音高時為 null。 */
    val targetMidi: Int?,
    /** 頻閃錨點（與本幀同刻）。 */
    val strobe: StrobeState,
    /** 是否在容差內（準音）。 */
    val isInTune: Boolean,
    /** 輸入削波警示。 */
    val clipWarning: Boolean = false,
    /** 本幀時刻（單調時鐘秒）。 */
    val timeSeconds: Double,
)

/** 音高軌跡樣本（對照 iOS TunerViewModel.traceSamples：(t, cents?)，null = 該刻無有效音高、斷段）。 */
data class TraceSample(
    val timeSeconds: Double,
    val cents: Double?,
)

/**
 * 檢測數據源接口：調音 UI 只依賴本接口，不依賴引擎實現。
 * 階段 2 由 [FakePitchSource] 假數據驅動；階段 1 引擎完成後
 * 以真源替換，UI 與 ViewModel 不改。
 *
 * [readings] 為 null 表示該刻無幀（未啟動／靜音幀由源決定是否
 * 發送；約定：運行中每分析幀必發一幀，無有效音高以
 * frequency = null 的 PitchReading 表達，不以 null 代替）。
 */
interface PitchSource {
    val readings: StateFlow<PitchReading?>
    val isRunning: Boolean
    fun start()
    fun stop()
}
