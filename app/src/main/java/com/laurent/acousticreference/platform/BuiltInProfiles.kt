package com.laurent.acousticreference.platform

import com.laurent.acousticreference.audio.DspManaged

/**
 * 內置設備檔案（規格書 §6.4 先行四檔＋全局通用檔）。
 *
 * 落值紀律（§6.1）：只填有依據的參數——平台公開事實（Oboe／AAudio
 * 在 Pixel 的 MMAP 支援、One UI／HyperOS 的後台策略存在性）標
 * INHERITED；需要真機量測的（延遲偏移、緩衝實測、DSP 托管結論）
 * 一律留 null／UNKNOWN 並註 TODO，待階段 7 真機矩陣（規格書 §9）
 * 實測後改 MEASURED 落值，不在此臆造數字。
 */
object BuiltInProfiles {

    /** Pixel 檔：參考實現（§6.4）。AAudio／MMAP 標準路徑。 */
    val pixel = DeviceProfile(
        id = "google_pixel",
        matchManufacturers = setOf("Google"),
        audio = AudioProfile(
            // TODO 階段 7 實測：roundTripLatencyOffsetMs（OboeTester 量測後落值）
            // TODO 階段 7 實測：preferredBufferSizeFrames（以實測 burst 為準前留空）
            mmapAvailable = true, // 平台事實：Pixel 系列支援 AAudio MMAP
            dspManaged = DspManaged.DISABLEABLE, // UNPROCESSED 在 Pixel 上游效（平台事實）
        ),
        display = DisplayProfile(renderStrategy = RenderStrategy.FULL_RATE),
        hapticsTier = HapticsTier.T3, // Pixel 馬達支持 primitives＋振幅控制（平台能力事實）
        glassTier = GlassTier.G2,
        keepAliveGuidance = KeepAliveGuidance.NONE,
        source = ProfileSource.INHERITED,
        notes = "參考檔：其餘欄位（延遲／緩衝）待階段 7 實測落值，現以引擎協商為準。",
    )

    /** 三星 One UI 檔：音頻路由與後台休眠名單有 One UI 特性（§6.4）。 */
    val samsung = DeviceProfile(
        id = "samsung_oneui",
        matchManufacturers = setOf("samsung"),
        audio = AudioProfile(
            // TODO 階段 7 實測：延遲偏移、DSP 托管（One UI 音頻路徑須實測，不臆測）
            mmapAvailable = null,
        ),
        keepAliveGuidance = KeepAliveGuidance.BATTERY_WHITELIST,
        source = ProfileSource.INHERITED,
        notes = "後台引導為 One UI 已知策略；音頻欄位待階段 7 實測。",
    )

    /** 小米 HyperOS 檔：後台最嚴、DSP 托管常見（§6.4／§7.3）。 */
    val xiaomi = DeviceProfile(
        id = "xiaomi_hyperos",
        matchManufacturers = setOf("Xiaomi"),
        matchBrands = setOf("Redmi", "POCO"),
        audio = AudioProfile(
            dspManaged = DspManaged.UNKNOWN,
            dspDetectionRequired = true, // 托管常見：首次啟動必跑檢測（§6.3 第 2 步）
            // TODO 階段 7 實測：延遲偏移、回退鏈落值
        ),
        keepAliveGuidance = KeepAliveGuidance.AUTOSTART_AND_BATTERY,
        source = ProfileSource.INHERITED,
        notes = "自啟＋電池白名單雙引導；DSP 結論以本機檢測為準，不預填。",
    )

    /**
     * 低端通用檔（§6.4）：不按廠商匹配，由 [DeviceProfileRepository]
     * 在 isLowRam 時覆蓋套用——降特效不降功能（§8 階段 7 門檻）。
     */
    val lowEndGeneric = DeviceProfile(
        id = "low_end_generic",
        audio = AudioProfile(
            // 弱 SoC 上 AAudio 路徑穩定性未驗證前不強制回退；留引擎默認。
        ),
        display = DisplayProfile(renderStrategy = RenderStrategy.CAPPED_FRAME_RATE),
        hapticsTier = HapticsTier.T1,
        glassTier = GlassTier.G1,
        source = ProfileSource.GENERIC,
        notes = "60 Hz／低 RAM／弱馬達保底：G1 玻璃、T1 觸覺、限幀渲染，功能全保留。",
    )

    /** 全局通用檔：任何未命中機型的起點，之後由自校準補音頻欄位（§6.2）。 */
    val globalGeneric = DeviceProfile(
        id = "global_generic",
        audio = AudioProfile(),
        display = DisplayProfile(),
        hapticsTier = null, // 運行時以 Vibrator 能力查詢落值
        glassTier = null, // 運行時以渲染自檢落值（§6.3 第 3 步）
        source = ProfileSource.GENERIC,
        notes = "未知機型起點：音頻走引擎協商＋自校準，玻璃／觸覺走運行時判定。",
    )

    /** 參與匹配的檔案（低端檔不參與廠商匹配，單獨覆蓋，見 Repository）。 */
    val matchable: List<DeviceProfile> = listOf(pixel, samsung, xiaomi, globalGeneric)
}
