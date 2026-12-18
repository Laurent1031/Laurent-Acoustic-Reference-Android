package com.laurent.acousticreference.data

import kotlinx.coroutines.flow.StateFlow

/** Drone 播放狀態（音頻層回報，UI 只讀）。 */
data class DronePlaybackState(
    val isPlaying: Boolean = false,
    /**
     * 音頻焦點暫時丟失而暫停中：不出聲、焦點恢復自動續播。
     * 此時 [isPlaying] 仍為 true（播放意圖保留），UI／通知須以
     * 本欄呈現暫停態；永久丟失則 isPlaying 落 false 並寫
     * [errorMessage]。
     */
    val isPausedByInterruption: Boolean = false,
    val timbre: DroneTimbre = DroneTimbre.OBOE,
    /** 目前輸出頻率（Hz）；音高跟隨開啟時由調音側逐幀更新。 */
    val frequencyHz: Double = 0.0,
    /** 引擎啟動失敗訊息（源串，顯示端經 L10n 處理）；null = 無錯誤。比照 iOS「不靜默失敗」。 */
    val errorMessage: String? = null,
)

/**
 * Drone 播放接口——數據層／設定層與音頻層之間的唯一契約。
 *
 * 實現方：音頻層（階段 1，Oboe 輸出流），按 [DroneTimbre.spec] 搭建合成圖
 * （諧波波表＋低通＋共鳴 EQ＋合唱聲＋顫音，參數不得改值），並承載：
 * - 背景播放：實現方須以前台服務（mediaPlayback 類型）＋MediaSession 鎖屏控制承載（規格書 §2 #5/#25）；
 * - 音高跟隨（droneFollow）：跟隨的目標頻率由調音側經 [setFrequency] 逐幀餵入，
 *   實現方只負責平滑改頻，不得自行讀檢測結果（與 iOS 單向同步同構）；
 * - 純律校正：餵入的頻率已由調音側按律制校正完畢，實現方不感知律制。
 *
 * 偏好真源在 AppState（droneTimbre／droneFollow），本接口不落盤、不持有偏好。
 * 執行緒：所有方法可在主線程呼叫；實現方自行切換至音頻線程，不得阻塞呼叫端。
 */
interface DronePlayer {
    val state: StateFlow<DronePlaybackState>

    /** 開始播放（已在播放時等價於改音色＋改頻）。頻率由呼叫端按 A4／律制／移調算好。 */
    fun start(timbre: DroneTimbre, frequencyHz: Double)

    /** 播放中改頻（音高跟隨與 A4／主音變更共用此入口）。 */
    fun setFrequency(frequencyHz: Double)

    /** 播放中改音色（按新 spec 重建合成圖，頻率不變）。 */
    fun setTimbre(timbre: DroneTimbre)

    /** 停止播放並釋放輸出流（背景服務由實現方一併收尾）。 */
    fun stop()
}
