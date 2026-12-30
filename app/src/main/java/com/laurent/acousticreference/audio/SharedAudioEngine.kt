package com.laurent.acousticreference.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * 音頻焦點中斷狀態（全 App 單一真源，UI 橫幅／通知文案讀此流）。
 * - [None]：無中斷；
 * - [PausedTransient]：暫時丟失（來電／其他 App 搶佔／延遲授予
 *   待發）——各播放方已暫停，焦點恢復自動續播；
 * - [LostPermanent]：永久丟失或中斷恢復失敗——各播放方已停播，
 *   本狀態保留作 UI 提示，至使用者關閉橫幅或下一次成功啟動清除。
 */
enum class AudioInterruptionState {
    None,
    PausedTransient,
    LostPermanent,
}

/**
 * 中斷事件監聽（節拍器／Drone／音高源登記）。全部在主線程回調
 * （焦點變化經 AudioSessionManager 的主線程 Handler 派發）。
 */
interface AudioInterruptionListener {
    /** 暫時中斷開始：暫停出聲與排程，保留播放意圖待自動恢復。 */
    fun onInterruptionPaused()

    /** 焦點恢復且引擎已重啟：續播（重新錨定排程，不補播錯過的拍）。 */
    fun onInterruptionResumed()

    /** 永久丟失／恢復失敗：停播並更新自身 UI 狀態，不得假裝在播。 */
    fun onInterruptionLost()
}

/**
 * 共享引擎租約：TunerAudioEngine 全 App 單例（組裝根持有），調音
 * 採集（EnginePitchSource）、節拍器（AudioMetronomePlayer）與
 * Drone（EngineDronePlayer）三方共用同一原生引擎與同一輸出佇列。
 *
 * 租約語義：首個 acquire 真正 start 引擎、最後一個 release 才
 * stop——避免節拍器播放中使用者切去調音（或反之）時，一方的
 * stop 誤殺另一方的音頻。引擎自身的 start/stop 冪等守衛仍在，
 * 本類只負責跨使用方的引用計數。
 *
 * 中斷協調（2026-12-19 焦點中斷修復）：焦點只由引擎內部的
 * AudioSessionManager 持有一份（全 App 單一會話），引擎把焦點
 * 事件轉交本類，本類維護 [interruption] 單一真源並廣播給已登記
 * 的播放方。此前節拍器／Drone 完全不感知中斷：暫時丟失時調度
 * 照跑、點擊排進已停的流，永久丟失後 isPlaying 仍為 true 假
 * 播放，前台服務亦不收。
 *
 * 注意：引擎 start 同時開輸入＋輸出雙流（音頻層既定行為，見
 * TunerAudioEngine）；節拍器／Drone 單獨使用時麥克風亦隨之開啟，
 * 「只開輸出流」屬音頻層未決問題（其產出說明 §5.2／§7），不在
 * 整合批處置範圍。
 */
class SharedAudioEngine(val engine: TunerAudioEngine) {

    private val leases = AtomicInteger(0)

    private val _interruption = MutableStateFlow(AudioInterruptionState.None)
    val interruption: StateFlow<AudioInterruptionState> = _interruption.asStateFlow()

    /** 目前是否處於暫時中斷暫停（播放方啟動時據此入暫停態）。 */
    val isPausedByInterruption: Boolean
        get() = _interruption.value == AudioInterruptionState.PausedTransient

    private val listeners = CopyOnWriteArrayList<AudioInterruptionListener>()

    init {
        engine.onFocusInterruptionBegan = {
            _interruption.value = AudioInterruptionState.PausedTransient
            listeners.forEach { it.onInterruptionPaused() }
        }
        engine.onFocusInterruptionEnded = { resumed ->
            if (resumed) {
                _interruption.value = AudioInterruptionState.None
                listeners.forEach { it.onInterruptionResumed() }
            } else {
                // 引擎恢復失敗已自行 stop 收尾：按永久丟失處置，
                // 各播放方停播報錯，不留假播放。
                _interruption.value = AudioInterruptionState.LostPermanent
                listeners.forEach { it.onInterruptionLost() }
            }
        }
        engine.onFocusPermanentLoss = {
            _interruption.value = AudioInterruptionState.LostPermanent
            listeners.forEach { it.onInterruptionLost() }
        }
    }

    /** 登記中斷監聽（播放方建構時呼叫一次；重複登記同一實例為 no-op）。 */
    fun addInterruptionListener(listener: AudioInterruptionListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeInterruptionListener(listener: AudioInterruptionListener) {
        listeners.remove(listener)
    }

    /** 使用者關閉永久丟失橫幅（僅清提示，不改任何播放狀態）。 */
    fun dismissInterruptionNotice() {
        if (_interruption.value == AudioInterruptionState.LostPermanent) {
            _interruption.value = AudioInterruptionState.None
        }
    }

    /**
     * 引擎啟動參數供應（組裝根注入）：首租約 start 時呼叫，取
     * DeviceProfile 解析結果映射的 AudioTuningParams；未注入或
     * 檔案未解析完成時以默認參數啟動（引擎側調諧兜底）。
     */
    @Volatile
    var tuningParamsProvider: (() -> AudioTuningParams)? = null

    /** 目前是否至少一方持有租約（引擎應為運行中）。 */
    val isLeased: Boolean get() = leases.get() > 0

    /**
     * 取得租約。首個租約觸發引擎 start（[params] 僅首租約生效）；
     * start 失敗回 false 且不計租約。
     *
     * 自癒：租約數 >0 但引擎已停（永久丟失／錯誤收尾後仍有使用
     * 方未釋放租約，如調音頁 micActive 未及清）時，先重啟引擎
     * 再計租約——否則新播放方拿到「有租約」卻面對死引擎，假
     * 播放。中斷暫停中（PausedByInterruption）不重啟，租約照計，
     * 播放方入暫停態待焦點恢復。
     */
    fun acquire(params: AudioTuningParams = AudioTuningParams()): Boolean {
        while (true) {
            val current = leases.get()
            if (current > 0) {
                val engineState = engine.state.value
                if (engineState is EngineState.Stopped || engineState is EngineState.Error) {
                    if (!startEngine(params)) return false
                }
                if (leases.compareAndSet(current, current + 1)) return true
            } else {
                if (!leases.compareAndSet(0, 1)) continue
                if (startEngine(params)) return true
                leases.decrementAndGet()
                return false
            }
        }
    }

    private fun startEngine(params: AudioTuningParams): Boolean {
        val effectiveParams = tuningParamsProvider?.invoke() ?: params
        if (!engine.start(effectiveParams)) return false
        // 成功啟動即清除上一輪永久丟失提示（橫幅不殘留）。
        if (_interruption.value == AudioInterruptionState.LostPermanent) {
            _interruption.value = AudioInterruptionState.None
        }
        return true
    }

    /** 釋放一張租約；歸零時 stop 引擎。超額 release 為 no-op。 */
    fun release() {
        while (true) {
            val current = leases.get()
            if (current <= 0) return
            if (leases.compareAndSet(current, current - 1)) {
                if (current - 1 == 0) {
                    engine.stop()
                    // 暫停態下全員退出：焦點已由引擎放棄，不會再有
                    // 恢復事件，暫停提示一併清。LostPermanent 保留
                    // 作 UI 提示（播放方停播釋放租約正是其觸發路徑，
                    // 在此清掉橫幅永遠不出現），待使用者關閉或下次
                    // 成功啟動清除。
                    if (_interruption.value == AudioInterruptionState.PausedTransient) {
                        _interruption.value = AudioInterruptionState.None
                    }
                }
                return
            }
        }
    }
}
