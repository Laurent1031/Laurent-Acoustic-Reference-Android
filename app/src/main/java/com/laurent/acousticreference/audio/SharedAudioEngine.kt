package com.laurent.acousticreference.audio

import java.util.concurrent.atomic.AtomicInteger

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
 * 注意：引擎 start 同時開輸入＋輸出雙流（音頻層既定行為，見
 * TunerAudioEngine）；節拍器／Drone 單獨使用時麥克風亦隨之開啟，
 * 「只開輸出流」屬音頻層未決問題（其產出說明 §5.2／§7），不在
 * 整合批處置範圍。
 */
class SharedAudioEngine(val engine: TunerAudioEngine) {

    private val leases = AtomicInteger(0)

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
     */
    fun acquire(params: AudioTuningParams = AudioTuningParams()): Boolean {
        while (true) {
            val current = leases.get()
            if (current > 0) {
                if (leases.compareAndSet(current, current + 1)) return true
            } else {
                if (!leases.compareAndSet(0, 1)) continue
                val effectiveParams = tuningParamsProvider?.invoke() ?: params
                if (engine.start(effectiveParams)) return true
                leases.decrementAndGet()
                return false
            }
        }
    }

    /** 釋放一張租約；歸零時 stop 引擎。超額 release 為 no-op。 */
    fun release() {
        while (true) {
            val current = leases.get()
            if (current <= 0) return
            if (leases.compareAndSet(current, current - 1)) {
                if (current - 1 == 0) engine.stop()
                return
            }
        }
    }
}
