package com.laurent.acousticreference.platform

import com.laurent.acousticreference.audio.AudioTuningParams
import com.laurent.acousticreference.audio.DspManaged

/** 解析後的生效檔案：合併結果＋命中出處（診斷模式呈現用）。 */
data class ResolvedProfile(
    val profile: DeviceProfile,
    /** 命中的內置檔 id（global_generic 表示未精確命中）。 */
    val matchedProfileId: String,
    /** 是否有自校準欄位實際覆寫／補入。 */
    val appliedSelfCalibration: Boolean,
    /** 自校準記錄的時間（epoch ms）；未套用時 null。 */
    val calibratedAtEpochMs: Long?,
)

/**
 * 設備檔案套用邏輯（規格書 §6.2 套用優先級的實作）：
 *
 *   內置機型檔（型號精確命中）＞ 同 OEM 通用檔 ＞ 全局通用檔
 *   ＋ 低端覆蓋（isLowRam 時以低端檔的非空欄位覆蓋顯示／觸覺面）
 *   ＋ 自校準補入（只補內置檔缺失欄位：延遲偏移為 null 才補；
 *     DSP 結論為 UNKNOWN 才補——內置實測檔欄位優先於自校準，
 *     與 §6.2「自校準只補缺失或標為可覆寫的欄位」同義）
 *
 * 檔案隨 App 版本更新（內置檔版本化於 [BuiltInProfiles]），
 * 新機型按同一 schema 增檔，不改本類邏輯。
 */
class DeviceProfileRepository(
    private val store: CalibrationStore,
    private val builtIns: List<DeviceProfile> = BuiltInProfiles.matchable,
    private val lowEndProfile: DeviceProfile = BuiltInProfiles.lowEndGeneric,
    private val globalProfile: DeviceProfile = BuiltInProfiles.globalGeneric,
) {

    suspend fun resolve(info: DeviceInfo): ResolvedProfile {
        var base = matchBuiltIn(info)
        val matchedId = base.id

        if (info.isLowRam) {
            base = overlayLowEnd(base)
        }

        val stored = store.load(info.deviceKey)
        var applied = false
        var calibratedAt: Long? = null
        if (stored != null) {
            var audio = base.audio
            if (audio.roundTripLatencyOffsetMs == null && stored.latencyOffsetMs != null) {
                audio = audio.copy(roundTripLatencyOffsetMs = stored.latencyOffsetMs)
                applied = true
            }
            if (audio.dspManaged == DspManaged.UNKNOWN && stored.dspManaged != null) {
                audio = audio.copy(dspManaged = stored.dspManaged)
                applied = true
            }
            if (applied) {
                base = base.copy(audio = audio)
                calibratedAt = stored.calibratedAtEpochMs
            }
        }

        return ResolvedProfile(
            profile = base,
            matchedProfileId = matchedId,
            appliedSelfCalibration = applied,
            calibratedAtEpochMs = calibratedAt,
        )
    }

    /** 生效檔案 → 引擎下發入參（platform → audio 的唯一映射點）。 */
    fun audioTuningParams(resolved: ResolvedProfile): AudioTuningParams {
        val audio = resolved.profile.audio
        return AudioTuningParams(
            bufferFrames = audio.preferredBufferSizeFrames ?: 0,
            inputSourceStart = audio.inputSourceChain.firstOrNull()
                ?: com.laurent.acousticreference.audio.InputSourcePref.UNPROCESSED,
            forceOpenslFallback = audio.forceOpenslFallback,
        )
    }

    private fun matchBuiltIn(info: DeviceInfo): DeviceProfile {
        // 第一級：型號精確命中（檔須宣告型號且廠商／品牌任一相符）。
        for (profile in builtIns) {
            if (profile.matchModels.isEmpty()) continue
            val modelHit = profile.matchModels.any {
                it.equals(info.model, ignoreCase = true)
            }
            if (modelHit && manufacturerOrBrandMatches(profile, info)) {
                return profile
            }
        }
        // 第二級：同 OEM 通用檔。
        for (profile in builtIns) {
            if (profile.matchModels.isNotEmpty()) continue
            if (profile.id == globalProfile.id) continue
            if (manufacturerOrBrandMatches(profile, info)) return profile
        }
        // 第三級：全局通用檔。
        return globalProfile
    }

    private fun manufacturerOrBrandMatches(profile: DeviceProfile, info: DeviceInfo): Boolean {
        val manufacturerHit = profile.matchManufacturers.any {
            it.equals(info.manufacturer, ignoreCase = true)
        }
        val brandHit = profile.matchBrands.any {
            it.equals(info.brand, ignoreCase = true)
        }
        return manufacturerHit || brandHit
    }

    /** 低端覆蓋：只覆蓋低端檔有落值的面向（顯示策略／觸覺／玻璃）。 */
    private fun overlayLowEnd(base: DeviceProfile): DeviceProfile = base.copy(
        display = base.display.copy(
            renderStrategy = lowEndProfile.display.renderStrategy,
        ),
        hapticsTier = lowEndProfile.hapticsTier ?: base.hapticsTier,
        glassTier = lowEndProfile.glassTier ?: base.glassTier,
    )
}
