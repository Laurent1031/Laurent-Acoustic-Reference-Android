package com.laurent.acousticreference.platform

import com.laurent.acousticreference.audio.DspManaged
import com.laurent.acousticreference.audio.TunerAudioEngine

/** 渲染自檢結果（規格書 §6.3 第 3 步）。 */
data class RenderCalibration(
    val glassTier: GlassTier,
    val renderStrategy: RenderStrategy,
)

/**
 * 渲染自檢的執行接口：短時渲染壓力測試屬渲染層（階段 2），
 * 本框架只定接口與結果落檔方式，實作由渲染線程模塊提供後注入。
 */
interface RenderSelfCheck {
    suspend fun run(): RenderCalibration
}

/** 一次自校準的結局（診斷模式呈現：哪些欄位落值、哪些保持通用）。 */
data class CalibrationOutcome(
    /** 延遲估算（毫秒）；不可得時 null（欄位保持通用檔值，診斷標「未校準」）。 */
    val latencyOffsetMs: Double?,
    val dspManaged: DspManaged,
    val renderCalibration: RenderCalibration?,
    val savedToStore: Boolean,
    val notes: String,
)

/**
 * 自校準流程（規格書 §6.3）：未知機型／首次啟動／音頻路徑變化時跑。
 *
 * 1. 延遲實測：採「輸入輸出時間戳差估算法」（§6.3 允許的兩法之一）——
 *    讀引擎運行中的時間戳差估算值作為本機延遲欄位。回環脈衝法需要
 *    揚聲器→麥克風聲學路徑成立（耳機場景不成立），列為真機階段的
 *    增強項，不在此臆測實作（見產出說明未決問題）。
 * 2. DSP 托管檢測：走原生探針（Oboe 引擎 runDspProbe），證據不足
 *    回 UNKNOWN 並保持通用檔值。
 * 3. 渲染自檢：經 [RenderSelfCheck] 注入（可為 null——未注入時跳過，
 *    玻璃／渲染欄位維持檔案值）。
 *
 * 全程應在首次進調音頁前完成、不阻塞啟動落點（§6.3 末段）：呼叫方
 * 在背景協程執行本流程，結果經 [DeviceProfileRepository] 在下一次
 * resolve 時生效；本次結果同時回存 [CalibrationStore]。
 */
class SelfCalibrator(
    private val engine: TunerAudioEngine,
    private val store: CalibrationStore,
    private val renderSelfCheck: RenderSelfCheck? = null,
) {

    suspend fun run(info: DeviceInfo): CalibrationOutcome {
        val notes = StringBuilder()

        // 1. 延遲：引擎須運行中才有時間戳估算。
        val diagnostics = engine.diagnostics()
        val latency = diagnostics.estimatedInputLatencyMs
            .takeIf { diagnostics.running && it >= 0.0 }
        if (latency == null) {
            notes.append("延遲未落值（引擎未運行或時間戳不可得），保持通用檔並標未校準。")
        }

        // 2. DSP 托管檢測（原生探針，阻塞式，已在引擎層切背景線程）。
        val dsp = if (diagnostics.running) {
            engine.runDspProbe()
        } else {
            notes.append("DSP 檢測跳過（引擎未運行）。")
            DspManaged.UNKNOWN
        }

        // 3. 渲染自檢（注入才跑）。
        val render = renderSelfCheck?.run()

        val hasValues = latency != null || dsp != DspManaged.UNKNOWN
        if (hasValues) {
            store.save(
                StoredCalibration(
                    deviceKey = info.deviceKey,
                    latencyOffsetMs = latency,
                    dspManaged = dsp.takeIf { it != DspManaged.UNKNOWN },
                    calibratedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        }

        return CalibrationOutcome(
            latencyOffsetMs = latency,
            dspManaged = dsp,
            renderCalibration = render,
            savedToStore = hasValues,
            notes = notes.toString(),
        )
    }
}
