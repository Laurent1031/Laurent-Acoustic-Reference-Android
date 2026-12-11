package com.laurent.acousticreference.platform

import android.content.Context
import android.os.Build
import com.laurent.acousticreference.audio.DspManaged
import com.laurent.acousticreference.audio.InputSourcePref

/** 觸覺等級（規格書 §5.4）：T3 primitives 編排／T2 振幅波形／T1 基礎／T0 無。 */
enum class HapticsTier {
    T0,
    T1,
    T2,
    T3,
}

/** 玻璃等級（規格書 §5.2）：G2 折射／G1 模糊＋光影／G0 半透明 Material。 */
enum class GlassTier {
    G0,
    G1,
    G2,
}

/** 渲染策略（規格書 §6.1）：全速／限幀／相位積分參數覆寫。 */
enum class RenderStrategy {
    FULL_RATE,
    CAPPED_FRAME_RATE,
    PHASE_TUNED,
}

/** 後台保活引導（規格書 §5.5／§6.1）。 */
enum class KeepAliveGuidance {
    NONE,
    BATTERY_WHITELIST,
    AUTOSTART_AND_BATTERY,
}

/** 檔案出處（規格書 §6.1）：實測／繼承／自校準／通用。未實測不臆造。 */
enum class ProfileSource {
    MEASURED,
    INHERITED,
    SELF_CALIBRATED,
    GENERIC,
}

/** 設備檔案的音頻欄位（規格書 §6.1）。null = 未落值，走引擎／系統默認。 */
data class AudioProfile(
    /** 往返延遲校準偏移（毫秒）；節拍調度與 Drone 跟隨的補償基準。 */
    val roundTripLatencyOffsetMs: Double? = null,
    /** 偏好緩衝幀數；null = 引擎按 framesPerBurst×2 調諧。 */
    val preferredBufferSizeFrames: Int? = null,
    /** 音源優先鏈（規格書 §4.3）：未處理 → 語音識別 → 通用。 */
    val inputSourceChain: List<InputSourcePref> = listOf(
        InputSourcePref.UNPROCESSED,
        InputSourcePref.VOICE_RECOGNITION,
        InputSourcePref.GENERIC,
    ),
    /** AGC／降噪托管標誌：可關／不可關／未知。 */
    val dspManaged: DspManaged = DspManaged.UNKNOWN,
    /** 本機型是否必須跑 DSP 托管檢測（如小米：托管常見，規格書 §7.3）。 */
    val dspDetectionRequired: Boolean = false,
    /** MMAP 低延遲路徑可用性；null = 未知，運行時以流協商結果為準。 */
    val mmapAvailable: Boolean? = null,
    /** 是否強制回退 OpenSL ES（AAudio 驅動異常機型，規格書 §4.3）。 */
    val forceOpenslFallback: Boolean = false,
)

/** 設備檔案的顯示欄位（規格書 §6.1）。 */
data class DisplayProfile(
    /** 刷新率上限（Hz）；null = 讀設備實際值。 */
    val refreshRateCapHz: Int? = null,
    val renderStrategy: RenderStrategy = RenderStrategy.FULL_RATE,
)

/**
 * 一份設備檔案（規格書 §6.1 schema 的 Kotlin 形）。
 *
 * 匹配鍵：[matchModels] 非空時須型號精確命中（且廠商鍵任一命中）；
 * 僅廠商／品牌鍵命中為 OEM 通用檔；全空為全局通用檔（見
 * [DeviceProfileRepository] 的套用優先級）。
 * [hapticsTier]／[glassTier] 為 null 表示「由運行時能力查詢／渲染
 * 自檢落值」，檔案不臆測（規格書 §6.1「未實測的機型不臆造參數」）。
 */
data class DeviceProfile(
    val id: String,
    val matchManufacturers: Set<String> = emptySet(),
    val matchBrands: Set<String> = emptySet(),
    val matchModels: Set<String> = emptySet(),
    val audio: AudioProfile = AudioProfile(),
    val display: DisplayProfile = DisplayProfile(),
    val hapticsTier: HapticsTier? = null,
    val glassTier: GlassTier? = null,
    val keepAliveGuidance: KeepAliveGuidance = KeepAliveGuidance.NONE,
    val source: ProfileSource = ProfileSource.GENERIC,
    /** 實測日期（ISO 日期字串）；非實測檔為 null。 */
    val measuredDate: String? = null,
    /** 適用固件版本範圍（自由文本，實測檔用）；未知為 null。 */
    val firmwareRange: String? = null,
    val notes: String = "",
)

/** 運行時設備識別資訊（規格書 §6.1 識別鍵的取值面）。 */
data class DeviceInfo(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val socModel: String,
    val sdkInt: Int,
    val maxRefreshRateHz: Float,
    val isLowRam: Boolean,
) {
    /** 自校準存儲與檔案匹配的日誌鍵。 */
    val deviceKey: String get() = "$manufacturer|$brand|$model"

    companion object {
        /** 以 Build 字段與系統服務探取（不含需權限的資訊）。 */
        fun probe(context: Context): DeviceInfo {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE)
                as android.app.ActivityManager
            // Context.getDisplay() 為 API 30+；minSdk 29 須走舊路徑。
            // DisplayManager 取面板支援模式上限（非目前模式）；非 Activity Context 亦安全。
            val refreshRate = runCatching {
                val dm = context.getSystemService(Context.DISPLAY_SERVICE)
                    as android.hardware.display.DisplayManager
                val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 60.0f
            }.getOrDefault(60.0f)
            return DeviceInfo(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                brand = Build.BRAND.orEmpty(),
                model = Build.MODEL.orEmpty(),
                socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Build.SOC_MODEL.orEmpty()
                } else {
                    Build.HARDWARE.orEmpty()
                },
                sdkInt = Build.VERSION.SDK_INT,
                maxRefreshRateHz = refreshRate,
                isLowRam = activityManager.isLowRamDevice,
            )
        }
    }
}
