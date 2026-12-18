package com.laurent.acousticreference.audio

import com.laurent.acousticreference.data.DroneBodyEQ
import com.laurent.acousticreference.data.DronePlaybackState
import com.laurent.acousticreference.data.DronePlayer
import com.laurent.acousticreference.data.DroneSynthSpec
import com.laurent.acousticreference.data.DroneTimbre
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * DronePlayer 適配實作（整合批 2026-12-10 落地）：經
 * SharedAudioEngine 的推送佇列輸出（音頻層定的過渡通道），
 * 參數一律取 [DroneTimbre.spec]，不得改值。
 *
 * 【合成圖完整度】渲染為真雙聲道獨立合成，逐項對照 iOS
 * DroneEngine 的 DroneRenderCore 渲染鏈：
 * - 諧波加法合成（spec.harmonics × normalizationScale ×
 *   targetAmplitude）、中心聲顫音（vibratoRate／vibratoDepth）；
 * - body EQ（spec.bodyEQ，單段 peaking／lowShelf 的 RBJ biquad，
 *   係數公式逐式照 iOS BiquadCoefficients，含 lowShelf 的
 *   alpha = sin(w)/(2·0.7071) 近似）只作用於中心聲（合唱混合前）；
 * - 合唱聲像結構（聲場補完批 2026-12-10 補齊）：主聲 ×0.70710678
 *   等量入 L/R；合唱雙聲各自全波形 ×chorusGain——L 聲失諧
 *   −chorusDetuneCents、等功率 pan −0.55，R 聲失諧
 *   ＋chorusDetuneCents、pan ＋0.55（panGains 同 iOS：
 *   angle = (pan＋1)π/4，L = cos、R = sin）；
 * - 低通（截止 min(8000, f × lowpassRatio)、Q = lowpassQ）作用
 *   於混合後，L/R 每聲道各一顆（同係數、獨立狀態，iOS
 *   lpStateL/R 同構）；
 * - 濾波器組以當時頻率組裝（iOS 快照語義），setFrequency
 *   只改頻不重建（iOS retarget 同旨）；換音色在渲染線程內
 *   先淡出 0.14 s 再換參數（iOS setTimbre 同式），且只換
 *   係數、保留 biquad 狀態（iOS 換快照保留狀態同旨）；
 * - 頻率／增益指數趨近平滑（平滑收尾批 2026-12-10 補齊）：
 *   逐樣本一階趨近，alpha = 1 − exp(−1/(sr·τ))（iOS render
 *   原式）；τ：頻率 glideTau 0.045、增益 gainTau 常態
 *   0.045／音色淡出 0.03／停止 0.025；增益目標 =
 *   gainTarget × targetAmplitude（iOS 同式，targetAmplitude
 *   摺入增益目標、波形只乘 normalizationScale）；合唱相位
 *   以平滑後的 currentFreq 推進（iOS 同）；
 * - 音叉 tine（僅 hasTine）：tineFreq = min(10000, f × 6.27)，
 *   觸發後 env = 0.08·exp(−15.92·t)、t < 0.5 s，相位以週期計
 *   （iOS 原式），不經振幅／增益直接加到乾聲，等功率 pan 0.15
 *   L/R 分別乘 cos／sin（iOS tinePan 同式）；
 * - Haas room（聲場補完批 2026-12-10 補齊，渲染鏈尾段）：乾聲
 *   （含 tine）入雙延遲線，L 延遲 11 ms／R 延遲 16 ms（容量
 *   sr×0.05＋2，與 iOS configure 同式），讀出經 room 低通
 *   （L 2600／R 2400 Hz、Q 0.7071）×wet 0.14 疊加輸出。
 * 至此 Drone 渲染與 iOS 的已知差異清零（平滑收尾批
 * 2026-12-10）：頻率／增益平滑狀態機與濾波狀態保留兩項
 * 既有差異已消除。餘下僅接口層差異——iOS glideTau 的
 * 0.09 滑奏路徑由 facade 依目標列滑奏手勢寫入快照，
 * Android 的 DronePlayer.setFrequency 無 glide 參數、
 * 無入口可觸發，故 glideTau 恆 0.045（平滑機制本體與
 * iOS 逐式一致）。
 *
 * 前台服務（mediaPlayback）＋MediaSession 鎖屏控制屬階段 6，
 * 不在本批：本實作只在 App 前台生命週期內出聲。
 *
 * 執行緒：接口方法主線程可呼叫；渲染在專屬守護線程。改頻
 * 經 @Volatile 目標值交渲染線程以指數趨近跟隨（相位累加
 * 器連續、不爆音）；改音色經 @Volatile 請求（音色＋代數）
 * 交渲染線程執行淡出→換參數→淡入；停止經旗標交渲染線程
 * 以 τ 0.025 淡出至閾值後收尾（stop() join 等待其完成）。
 * 濾波係數與狀態只在渲染線程存取。
 */
class EngineDronePlayer(
    private val shared: SharedAudioEngine,
) : DronePlayer, AudioInterruptionListener {

    private val _state = MutableStateFlow(DronePlaybackState())
    override val state: StateFlow<DronePlaybackState> = _state.asStateFlow()

    @Volatile
    private var playing: Boolean = false

    /** 焦點中斷暫停：渲染迴圈據此停推送（相位不推進），恢復續播。 */
    @Volatile
    private var pausedByInterruption: Boolean = false

    init {
        shared.addInterruptionListener(this)
    }

    @Volatile
    private var stopRequested: Boolean = false

    @Volatile
    private var currentTimbre: DroneTimbre = DroneTimbre.OBOE

    @Volatile
    private var currentFrequencyHz: Double = 0.0

    /** 音色切換請求（播放中 setTimbre 置位，渲染線程以淡出→換參數→淡入消費）。 */
    @Volatile
    private var pendingTimbre: DroneTimbre? = null

    /** 音色切換請求代數（每次播放中 setTimbre 遞增；渲染線程據此重啟淡出計時，iOS generation 守衛同旨）。 */
    @Volatile
    private var timbreRequestGen: Int = 0

    /** tine 重觸發請求（start 置位，渲染線程消費；換音色的 tine 重觸發在換參數時於渲染線程內直接執行）。 */
    @Volatile
    private var tineTriggerPending: Boolean = false

    private var renderThread: Thread? = null
    private var holdsLease: Boolean = false

    @Synchronized
    override fun start(timbre: DroneTimbre, frequencyHz: Double) {
        if (playing) {
            // 接口契約：已在播放時等價於改音色＋改頻。
            setTimbre(timbre)
            setFrequency(frequencyHz)
            return
        }
        if (!shared.acquire()) {
            _state.value = DronePlaybackState(
                isPlaying = false,
                timbre = timbre,
                frequencyHz = frequencyHz,
                errorMessage = "音頻引擎啟動失敗",
            )
            return
        }
        holdsLease = true
        currentTimbre = timbre
        currentFrequencyHz = frequencyHz
        tineTriggerPending = true
        stopRequested = false
        playing = true
        // 焦點中斷中啟動：入暫停態，渲染迴圈等恢復事件再出聲。
        pausedByInterruption = shared.isPausedByInterruption
        _state.value = DronePlaybackState(
            isPlaying = true,
            isPausedByInterruption = pausedByInterruption,
            timbre = timbre,
            frequencyHz = frequencyHz,
            errorMessage = null,
        )
        renderThread = Thread({ renderLoop() }, "drone-render").apply {
            isDaemon = true
            start()
        }
    }

    override fun setFrequency(frequencyHz: Double) {
        currentFrequencyHz = frequencyHz
        _state.value = _state.value.copy(frequencyHz = frequencyHz)
    }

    override fun setTimbre(timbre: DroneTimbre) {
        currentTimbre = timbre
        // iOS setTimbre：播放中先淡出（gainTau 0.03）、0.14 s
        // 後換快照再淡入——淡出／換參數／淡入全在渲染線程的
        // 狀態機內執行，此處只登記請求（代數遞增：連續切換
        // 以最後一次為準並重啟淡出計時，iOS generation 守衛
        // 同旨）。未播放時只記值，下次 start 以新音色組裝。
        if (playing) {
            pendingTimbre = timbre
            timbreRequestGen++
        }
        _state.value = _state.value.copy(timbre = timbre)
    }

    @Synchronized
    override fun stop() {
        if (!playing) return
        stopRequested = true
        renderThread?.join(500)
        renderThread = null
        playing = false
        pausedByInterruption = false
        if (holdsLease) {
            holdsLease = false
            shared.release()
        }
        _state.value = _state.value.copy(
            isPlaying = false,
            isPausedByInterruption = false,
            errorMessage = null,
        )
    }

    // MARK: - AudioInterruptionListener（主線程，SharedAudioEngine 廣播）

    override fun onInterruptionPaused() {
        if (!playing || pausedByInterruption) return
        pausedByInterruption = true
        _state.value = _state.value.copy(isPausedByInterruption = true)
    }

    override fun onInterruptionResumed() {
        if (!playing || !pausedByInterruption) return
        pausedByInterruption = false
        _state.value = _state.value.copy(isPausedByInterruption = false)
    }

    @Synchronized
    override fun onInterruptionLost() {
        if (!playing) return
        // 永久丟失：停播並如實更新狀態（既有 L10n 鍵），不假裝在播。
        stop()
        _state.value = _state.value.copy(errorMessage = "基准音因中断停止，未自动恢复")
    }

    private fun renderLoop() {
        val sampleRate = shared.engine.diagnostics().sampleRateHz
            .takeIf { it > 0 }?.toDouble() ?: 48000.0
        val blockFrames = 1024
        val buffer = FloatArray(blockFrames * 2)

        var phase = 0.0          // 中心聲基頻相位（弧度）
        var chorusPhaseL = 0.0   // 合唱 L 聲相位：失諧 −cents、pan −0.55（iOS phaseChorusL）
        var chorusPhaseR = 0.0   // 合唱 R 聲相位：失諧 ＋cents、pan ＋0.55（iOS phaseChorusR）
        var vibratoPhase = 0.0

        // 平滑狀態機（iOS DroneRenderCore 同構）：currentFreq
        // 以 glideTau 指數趨近目標頻率（起始值於首個有效目標
        // 到達時 prime 為目標值——iOS prime 起始即目標頻率、
        // 無滑音，同旨）；currentGain 以 gainTau 趨近
        // gainTarget × targetAmplitude（gainTarget 1 = 發聲、
        // 0 = 靜音；gainTau 隨相位切換：常態 0.045、音色
        // 淡出 0.03、停止 0.025，iOS 快照原值）。
        var currentFreq = Double.NaN
        var currentGain = 0.0
        var gainTarget = 1.0
        var gainTau = GAIN_TAU
        var stopFadeActive = false

        // 音色切換狀態機：activeTimbre／activeSpec 為現行渲染
        // 參數（iOS 現行快照）；請求到達先淡出，swapSamplesLeft
        // 歸零置 swapReady、於下一塊開頭換參數（iOS 換快照
        // 於 render buffer 邊界生效，同粒度）。
        var activeTimbre = currentTimbre
        var activeSpec = activeTimbre.spec
        var seenTimbreGen = timbreRequestGen
        var swapSamplesLeft = 0
        var swapReady = false

        // 濾波鏈（只在渲染線程存取）：body（中心聲）＋低通
        // （混合後，L/R 各一顆、同係數、獨立狀態）。係數與
        // 狀態分離（iOS 快照／渲染核心同構）：換參數只換係數
        // （updateCoefficients）、狀態保留。低通初值為 iOS
        // 快照預設（1000 Hz／Q 0.7071），首個有效目標頻率
        // 到達時以當時頻率組裝（applySpecParameters）。
        val bodyFilter = Biquad(bodyCoefficients(activeSpec, sampleRate))
        val lowpassFilterL = Biquad(
            BiquadCoefficients.lowpass(1000.0, 0.7071, sampleRate))
        val lowpassFilterR = Biquad(
            BiquadCoefficients.lowpass(1000.0, 0.7071, sampleRate))
        var filtersPrimed = false
        // tine 頻率屬快照參數（iOS makeSnapshot 以組裝當時
        // 頻率定值，retarget 不更新）：組裝／換音色時以當時
        // 目標頻率定值，改頻不動。
        var tineFreq = 0.0

        // 以 activeSpec＋給定頻率換入濾波係數與 tine 頻率
        // （狀態保留；iOS 換快照同旨）。只在渲染線程呼叫。
        fun applySpecParameters(freqHz: Double) {
            bodyFilter.updateCoefficients(bodyCoefficients(activeSpec, sampleRate))
            val lp = BiquadCoefficients.lowpass(
                activeSpec.lowpassCutoff(freqHz), activeSpec.lowpassQ, sampleRate)
            lowpassFilterL.updateCoefficients(lp)
            lowpassFilterR.updateCoefficients(lp)
            tineFreq = if (activeSpec.hasTine) minOf(10000.0, freqHz * 6.27) else 0.0
        }
        // Haas room 狀態（iOS DroneRenderCore.configure 同位）：
        // room 低通係數只隨採樣率定，整輪渲染期間不變，不隨
        // 濾波器組重建換新（狀態跨音色切換保留，iOS 同）；
        // 延遲線容量 sr×0.05＋2，L/R 共用同一寫入索引（iOS
        // delayIndex 單索引同構）。
        val roomFilterL = Biquad(
            BiquadCoefficients.lowpass(ROOM_LOWPASS_L_HZ, ROOM_Q, sampleRate))
        val roomFilterR = Biquad(
            BiquadCoefficients.lowpass(ROOM_LOWPASS_R_HZ, ROOM_Q, sampleRate))
        val delayCap = (sampleRate * 0.05).toInt() + 2
        val delayLineL = DoubleArray(delayCap)
        val delayLineR = DoubleArray(delayCap)
        var delayIndex = 0
        val delaySamplesL = minOf(delayCap - 1, (ROOM_DELAY_L_SEC * sampleRate).roundToInt())
        val delaySamplesR = minOf(delayCap - 1, (ROOM_DELAY_R_SEC * sampleRate).roundToInt())
        // tine 狀態：相位以週期計（iOS 原式）、tineTime ≥ 0.5 為休止。
        var tinePhase = 0.0
        var tineTime = 1.0

        var wasPausedByInterruption = false
        while (true) {
            if (pausedByInterruption) {
                // 焦點中斷暫停：停推送、相位與濾波狀態凍結，恢復
                // 後增益自 0 以常態 τ 淡入（不爆音、不補播）。
                wasPausedByInterruption = true
                if (stopRequested) break
                sleepQuietly(20)
                continue
            }
            if (wasPausedByInterruption) {
                wasPausedByInterruption = false
                currentGain = 0.0
            }
            val targetFreq = currentFrequencyHz
            if (targetFreq <= 0.0) {
                // 無有效頻率：靜默等待（狀態異常防禦，不出聲不退出）。
                if (stopRequested) break
                sleepQuietly(10)
                continue
            }
            if (!filtersPrimed) {
                // 以首個有效目標頻率組裝濾波係數與 tine 頻率
                // （iOS start 以起始頻率組裝快照同旨）。
                applySpecParameters(targetFreq)
                filtersPrimed = true
            }
            // iOS prime：起始頻率直接定值（無滑音）、增益自 0 淡入。
            if (currentFreq.isNaN()) currentFreq = targetFreq
            if (tineTriggerPending) {
                tineTriggerPending = false
                tinePhase = 0.0
                tineTime = 0.0
            }
            // 停止優先於音色切換（iOS stop 的 generation 守衛
            // 使待換快照作廢，同旨）：增益目標歸零、τ 換停止
            // 值 0.025，並取消待換參數。
            if (stopRequested && !stopFadeActive) {
                stopFadeActive = true
                gainTarget = 0.0
                gainTau = STOP_GAIN_TAU
                swapSamplesLeft = 0
                swapReady = false
            }
            // 音色切換請求：啟動（或重啟）淡出計時；淡出期間
            // 仍以舊 spec 渲染（iOS 同），計時屆滿在樣本迴圈
            // 內置旗標、下一塊開頭換參數。
            val gen = timbreRequestGen
            if (gen != seenTimbreGen) {
                seenTimbreGen = gen
                if (!stopRequested) {
                    gainTarget = 0.0
                    gainTau = TIMBRE_FADE_TAU
                    swapSamplesLeft = (sampleRate * TIMBRE_FADE_SECONDS).roundToInt()
                    swapReady = false
                }
            }
            // 換參數生效點（塊邊界）：係數換新、狀態保留；
            // tine 以新 spec＋當時目標頻率重組並重觸發；淡入
            // 以常態 gainTau 0.045（iOS 新快照原值）。
            if (swapReady) {
                swapReady = false
                if (!stopRequested) {
                    pendingTimbre?.let { activeTimbre = it }
                    activeSpec = activeTimbre.spec
                    applySpecParameters(targetFreq)
                    tinePhase = 0.0
                    tineTime = 0.0
                    gainTarget = 1.0
                    gainTau = GAIN_TAU
                }
            }
            val spec = activeSpec
            val harmonics = spec.harmonics
            // iOS 快照原式：ratioL = 2^(−cents/1200)、ratioR = 2^(＋cents/1200)。
            val chorusRatioL = 2.0.pow(-spec.chorusDetuneCents / 1200.0)
            val chorusRatioR = 2.0.pow(spec.chorusDetuneCents / 1200.0)
            // iOS 出聲判準只看 chorusGain > 0（現行 7 音色中
            // chorusGain > 0 者 detune 恆 ≠ 0，無實質差別）。
            val hasChorus = spec.chorusGain > 0.0
            // 一階指數趨近係數（iOS render 原式，逐塊重算——
            // iOS 逐 render 自快照讀 τ，同粒度）。
            val freqAlpha = 1.0 - exp(-1.0 / (sampleRate * GLIDE_TAU))
            val gainAlpha = 1.0 - exp(-1.0 / (sampleRate * gainTau))
            val gainGoal = gainTarget * spec.targetAmplitude

            var fadedOut = false
            for (i in 0 until blockFrames) {
                // 頻率／增益一階指數趨近平滑（iOS render 原式，
                // 母本 setTargetAtTime 語義）：頻率以 glideTau
                // 趨近目標、增益以 gainTau 趨近目標增益。
                currentFreq += (targetFreq - currentFreq) * freqAlpha
                currentGain += (gainGoal - currentGain) * gainAlpha
                // 音色淡出計時：屆滿只置旗標，換參數於下一塊
                // 開頭生效（iOS 換快照的 buffer 邊界粒度）。
                if (swapSamplesLeft > 0) {
                    swapSamplesLeft--
                    if (swapSamplesLeft == 0) swapReady = true
                }
                // 停止淡出完成：增益殘量低於 iOS 拆引擎時點
                // （stop 後 200 ms、τ 0.025，殘量 ≈ 1.6e-4）
                // 即收尾（本塊餘段不推送，與既有收尾行為同）。
                if (stopFadeActive && currentGain < FADE_DONE_EPSILON) {
                    fadedOut = true
                    break
                }

                // 顫音（僅中心聲）：LFO 相位先行推進（iOS
                // render 原順序），瞬時頻率 = currentFreq ×
                // (1 + depth × sin)；depth = 0 時恆 1（iOS
                // 無條件計算同結果）。
                vibratoPhase += 2 * PI * spec.vibratoRate / sampleRate
                if (vibratoPhase >= 2 * PI) vibratoPhase -= 2 * PI
                val vibrato = 1.0 + spec.vibratoDepth * sin(vibratoPhase)
                phase += 2 * PI * currentFreq * vibrato / sampleRate
                if (phase > 2 * PI * 1024) phase -= 2 * PI * 1024 // 防精度漂移的粗繞回

                // 合唱相位：以平滑後的 currentFreq 推進（不經
                // 顫音，iOS 同）、無條件累積（出聲與否不影響，
                // iOS 同）；粗繞回與中心聲同式。
                chorusPhaseL += 2 * PI * currentFreq * chorusRatioL / sampleRate
                if (chorusPhaseL > 2 * PI * 1024) chorusPhaseL -= 2 * PI * 1024
                chorusPhaseR += 2 * PI * currentFreq * chorusRatioR / sampleRate
                if (chorusPhaseR > 2 * PI * 1024) chorusPhaseR -= 2 * PI * 1024

                var center = 0.0
                for (k in 1 until harmonics.size) {
                    val amp = harmonics[k]
                    if (amp != 0.0) center += amp * sin(phase * k)
                }
                // body EQ：只作用中心聲（iOS 渲染鏈同位）。
                center = bodyFilter.process(center)

                // 主聲 ×0.70710678 等量入 L/R（iOS 原字面值）。
                var inL = center * MAIN_GAIN
                var inR = center * MAIN_GAIN
                if (hasChorus) {
                    // 合唱雙聲：各自全波形 ×chorusGain，等功率
                    // pan ∓0.55 展開（iOS inL/inR 組裝同式）。
                    var chL = 0.0
                    var chR = 0.0
                    for (k in 1 until harmonics.size) {
                        val amp = harmonics[k]
                        if (amp != 0.0) {
                            chL += amp * sin(chorusPhaseL * k)
                            chR += amp * sin(chorusPhaseR * k)
                        }
                    }
                    chL *= spec.chorusGain
                    chR *= spec.chorusGain
                    inL += chL * CHORUS_PAN_L.first + chR * CHORUS_PAN_R.first
                    inR += chL * CHORUS_PAN_L.second + chR * CHORUS_PAN_R.second
                }
                // 低通：作用於混合後，L/R 各一顆（iOS 同構）。
                // 增益：normalizationScale × currentGain（iOS
                // 波形乘 normScale、低通後乘 currentGain；線性
                // 鏈下乘法可交換，結果等價）。
                var dryL = lowpassFilterL.process(inL)
                var dryR = lowpassFilterR.process(inR)
                dryL *= spec.normalizationScale * currentGain
                dryR *= spec.normalizationScale * currentGain

                // 音叉 tine：不經振幅／增益直接加到乾聲（iOS
                // 同位），等功率 pan 0.15 的 L/R 係數分別乘。
                if (tineFreq > 0.0 && tineTime < 0.5) {
                    tinePhase += tineFreq / sampleRate
                    if (tinePhase >= 1.0) tinePhase -= floor(tinePhase)
                    val env = 0.08 * exp(-15.92 * tineTime)
                    val tine = sin(2 * PI * tinePhase) * env
                    dryL += tine * TINE_PAN.first
                    dryR += tine * TINE_PAN.second
                    tineTime += 1.0 / sampleRate
                }

                // Haas room（渲染鏈尾段，iOS 同位同式）：乾聲
                // （含 tine）寫入延遲線 → 延遲讀出 → room 低通
                // → ×wet 0.14 疊加；索引 L/R 共用、幀末遞增。
                delayLineL[delayIndex] = dryL
                delayLineR[delayIndex] = dryR
                val wetL = roomFilterL.process(
                    delayLineL[(delayIndex - delaySamplesL + delayCap) % delayCap]) * ROOM_WET
                val wetR = roomFilterR.process(
                    delayLineR[(delayIndex - delaySamplesR + delayCap) % delayCap]) * ROOM_WET
                delayIndex = (delayIndex + 1) % delayCap

                buffer[i * 2] = (dryL + wetL).toFloat()
                buffer[i * 2 + 1] = (dryR + wetR).toFloat()
            }
            if (fadedOut) break

            val written = shared.engine.pushOutputSamples(buffer, 2)
            if (written < blockFrames) {
                // 佇列滿：短睡後繼續（丟棄本塊餘段；連續音高下相位
                // 累加器照常推進，聽感為極短時移，不爆音）。
                sleepQuietly(5)
            } else {
                sleepQuietly(10)
            }
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}

/**
 * 等功率聲像（iOS DroneRenderCore.panGains 同式）：
 * angle = (pan＋1)π/4，回傳 (L = cos(angle), R = sin(angle))。
 */
private fun equalPowerPan(pan: Double): Pair<Double, Double> {
    val angle = (pan + 1) * PI / 4
    return cos(angle) to sin(angle)
}

/** 主聲入 L/R 的等功率中心係數（iOS 原字面值 0.70710678）。 */
private const val MAIN_GAIN: Double = 0.70710678

/** 合唱 L 聲聲像：pan −0.55 → (L ≈ 0.938191, R ≈ 0.346117)。 */
private val CHORUS_PAN_L: Pair<Double, Double> = equalPowerPan(-0.55)

/** 合唱 R 聲聲像：pan ＋0.55 → (L ≈ 0.346117, R ≈ 0.938191)。 */
private val CHORUS_PAN_R: Pair<Double, Double> = equalPowerPan(0.55)

/** tine 聲像：pan 0.15 → (L ≈ 0.619094, R ≈ 0.785317)。 */
private val TINE_PAN: Pair<Double, Double> = equalPowerPan(0.15)

// 平滑時間常數（iOS DroneRenderCore 快照／facade 寫入原值）。

/**
 * 頻率滑音 τ（iOS glideTau 一般路徑 0.045）。iOS 的 0.09
 * 滑奏路徑由 facade 依目標列滑奏手勢寫入快照；Android
 * DronePlayer.setFrequency 無 glide 參數、無入口可觸發，
 * 故本實作恆 0.045（接口層差異，非平滑機制差異）。
 */
private const val GLIDE_TAU: Double = 0.045

/** 增益 τ：常態淡入（iOS 快照 gainTau 原值 0.045）。 */
private const val GAIN_TAU: Double = 0.045

/** 增益 τ：停止淡出（iOS stop 寫入快照的 0.025）。 */
private const val STOP_GAIN_TAU: Double = 0.025

/** 增益 τ：音色切換淡出（iOS setTimbre 寫入快照的 0.03）。 */
private const val TIMBRE_FADE_TAU: Double = 0.03

/** 音色切換淡出時長（iOS setTimbre 於換快照前等待的 140 ms）。 */
private const val TIMBRE_FADE_SECONDS: Double = 0.14

/**
 * 停止淡出收尾閾值：iOS 於 stop 後 200 ms 拆引擎，τ 0.025
 * 下增益殘量 = targetAmplitude × e^(−0.2/0.025) ≈ 1.6e-4；
 * 本實作增益低於 2e-4 即收尾，時點與殘量同量級。
 */
private const val FADE_DONE_EPSILON: Double = 0.0002

// Haas room 常數（iOS DroneRenderCore／makeSnapshot 原值）。
private const val ROOM_DELAY_L_SEC: Double = 0.011
private const val ROOM_DELAY_R_SEC: Double = 0.016
private const val ROOM_LOWPASS_L_HZ: Double = 2600.0
private const val ROOM_LOWPASS_R_HZ: Double = 2400.0
private const val ROOM_Q: Double = 0.7071
private const val ROOM_WET: Double = 0.14

/** body EQ 係數（spec.bodyEQ 分派；iOS 快照組裝同式）。 */
private fun bodyCoefficients(spec: DroneSynthSpec, sampleRate: Double): BiquadCoefficients =
    when (val eq = spec.bodyEQ) {
        is DroneBodyEQ.Peaking ->
            BiquadCoefficients.peaking(eq.freq, eq.q, eq.gainDB, sampleRate)
        is DroneBodyEQ.LowShelf ->
            BiquadCoefficients.lowShelf(eq.freq, eq.gainDB, sampleRate)
    }

/**
 * RBJ biquad 係數（已以 a0 歸一）：逐式對照 iOS
 * DroneEngine.BiquadCoefficients（含 peaking 以 Q 直接入
 * alpha = sin(w)/(2Q)、lowShelf 以 alpha = sin(w)/(2·0.7071)
 * 的等效近似——兩處均照 iOS 原式，不改教科書形式）。
 */
private class BiquadCoefficients(
    val b0: Double, val b1: Double, val b2: Double,
    val a1: Double, val a2: Double,
) {
    companion object {
        fun lowpass(freq: Double, q: Double, sampleRate: Double): BiquadCoefficients {
            val w = 2 * PI * freq / sampleRate
            val alpha = sin(w) / (2 * q)
            val cosw = cos(w)
            val a0 = 1 + alpha
            return BiquadCoefficients(
                b0 = (1 - cosw) / 2 / a0, b1 = (1 - cosw) / a0, b2 = (1 - cosw) / 2 / a0,
                a1 = -2 * cosw / a0, a2 = (1 - alpha) / a0,
            )
        }

        fun peaking(freq: Double, q: Double, gainDB: Double, sampleRate: Double): BiquadCoefficients {
            val a = 10.0.pow(gainDB / 40)
            val w = 2 * PI * freq / sampleRate
            val alpha = sin(w) / (2 * q)
            val cosw = cos(w)
            val a0 = 1 + alpha / a
            return BiquadCoefficients(
                b0 = (1 + alpha * a) / a0, b1 = -2 * cosw / a0, b2 = (1 - alpha * a) / a0,
                a1 = -2 * cosw / a0, a2 = (1 - alpha / a) / a0,
            )
        }

        fun lowShelf(freq: Double, gainDB: Double, sampleRate: Double): BiquadCoefficients {
            val a = 10.0.pow(gainDB / 40)
            val w = 2 * PI * freq / sampleRate
            val alpha = sin(w) / (2 * 0.7071)
            val cosw = cos(w)
            val sq = 2 * sqrt(a) * alpha
            val a0 = (a + 1) + (a - 1) * cosw + sq
            return BiquadCoefficients(
                b0 = a * ((a + 1) - (a - 1) * cosw + sq) / a0,
                b1 = 2 * a * ((a - 1) - (a + 1) * cosw) / a0,
                b2 = a * ((a + 1) - (a - 1) * cosw - sq) / a0,
                a1 = -2 * ((a - 1) + (a + 1) * cosw) / a0,
                a2 = ((a + 1) + (a - 1) * cosw - sq) / a0,
            )
        }
    }
}

/**
 * biquad（Direct Form I，iOS BiquadState 同式）：係數與狀態
 * 分離——[updateCoefficients] 只換係數、保留 x/y 歷史（iOS
 * 換快照只換係數、渲染核心的 BiquadState 不動，同旨）。
 */
private class Biquad(private var c: BiquadCoefficients) {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    /** 換係數保留狀態（組裝／音色切換時呼叫，只在渲染線程內）。 */
    fun updateCoefficients(newCoefficients: BiquadCoefficients) {
        c = newCoefficients
    }

    fun process(x: Double): Double {
        val y = c.b0 * x + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }
}
