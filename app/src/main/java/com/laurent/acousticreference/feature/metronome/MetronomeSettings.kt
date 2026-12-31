package com.laurent.acousticreference.feature.metronome

import kotlin.math.ceil

/**
 * 節拍器設定模型。逐項對照 iOS 母本實現
 * `AcousticReference/Models/MetronomeSettings.swift`（其數值再對照網頁版母本
 * index.html，行號註記指母本）。本檔只含數據與純函數，不含平台依賴。
 *
 * 注意：Gap Click 靜音小節經 Laurent 返修批 2 裁決整項取消——模型欄位
 * 保留供舊存檔／備份解碼相容（與 iOS 現行處理一致），調度與 UI 恆不生效。
 */

/** 節拍器點音色（母本 TIMBRE_OPTIONS）：同名同性格，合成參數在 [ClickSynth]。 */
enum class MetronomeTimbre(val sourceName: String) {
    WOODBLOCK("乐团木鱼"),
    WITTNER("机械钟摆"),
    DIGITAL("DB-90 电子"),
    RIMSHOT("军鼓边击"),
    MARIMBA("温润木琴");

    companion object {
        /** 持久化 rawValue（與 iOS Swift enum rawValue 一致，兩邊存檔互讀）。 */
        fun fromRaw(raw: String?): MetronomeTimbre = when (raw) {
            "wittner" -> WITTNER
            "digital" -> DIGITAL
            "rimshot" -> RIMSHOT
            "marimba" -> MARIMBA
            else -> WOODBLOCK
        }
    }

    val rawValue: String get() = name.lowercase()
}

/** 節拍器預置（母本 metro preset：整組節拍器狀態的命名快照）。 */
data class MetronomePreset(
    val id: String,
    val name: String,
    val bpm: Int,
    val beats: Int,
    val noteUnit: Int,
    val subdivision: Int,
    val timbre: MetronomeTimbre,
    val builtin: Boolean,
) {
    companion object {
        /** 母本 BUILTIN_METRO_PRESETS，逐值照抄。 */
        val builtins: List<MetronomePreset> = listOf(
            MetronomePreset("bi_60_4_4", "基础长音 60", 60, 4, 4, 1, MetronomeTimbre.WOODBLOCK, true),
            MetronomePreset("bi_76_4_4", "室内乐行板 76", 76, 4, 4, 1, MetronomeTimbre.WITTNER, true),
            MetronomePreset("bi_96_3_4", "圆舞曲 96", 96, 3, 4, 1, MetronomeTimbre.WOODBLOCK, true),
            MetronomePreset("bi_120_2_4", "进行曲 120", 120, 2, 4, 2, MetronomeTimbre.RIMSHOT, true),
            MetronomePreset("bi_88_6_8", "复拍律动 88", 88, 6, 8, 1, MetronomeTimbre.MARIMBA, true),
        )
    }
}

/** 漸速快捷方案（母本 RAMP_QUICK_SCHEMES）。 */
data class RampQuickScheme(
    val id: String,
    val label: String,
    /** 目標 = 目前 BPM + delta；off／custom 為 null。 */
    val delta: Int?,
    val bars: Int,
    val step: Int,
) {
    companion object {
        val all: List<RampQuickScheme> = listOf(
            RampQuickScheme("off", "关闭（常规恒速）", null, 0, 0),
            RampQuickScheme("warm_up", "阶梯热身：每4小节 +2 (→ +20)", 20, 4, 2),
            RampQuickScheme("steady_up", "稳步提速：每4小节 +4 (→ +32)", 32, 4, 4),
            RampQuickScheme("sprint_up", "密集冲刺：每2小节 +5 (→ +40)", 40, 2, 5),
            RampQuickScheme("calm_down", "慢练巩固：每4小节 -2 (→ -16)", -16, 4, 2),
            RampQuickScheme("custom", "自订渐速参数…", null, 0, 0),
        )
    }
}

/** 漸速運行狀態（母本 metroRamp）。 */
data class RampState(
    val active: Boolean = false,
    val from: Int = 0,
    val to: Int = 0,
    val step: Int = 1,
    val barsPerStep: Int = 1,
    val barsDone: Int = 0,
) {
    /** 母本 setRampUI 的進度：已完成小節 / 總小節（START 鈕填充比）。 */
    val progress: Double
        get() {
            if (!active) return 0.0
            val totalSteps = maxOf(1, ceil(kotlin.math.abs(to - from).toDouble() / maxOf(1, step)).toInt())
            val totalBars = maxOf(1, totalSteps * barsPerStep)
            return minOf(1.0, barsDone.toDouble() / totalBars)
        }
}

/**
 * 節拍器設定快照。預設值 = 母本 state 初始值：bpm 120、4/4、細分 1、
 * 音色 woodblock、重音 [3,1,2,1]。countIn 在母本是僅執行期開關
 * （預設關、不落盤），持久化層須比照排除。
 */
data class MetronomeSettings(
    val bpm: Int = 120,
    val beatsPerBar: Int = 4,
    val beatUnit: Int = 4,
    val dottedBeat: Boolean = false,
    val subdivision: Int = 1,
    val timbre: MetronomeTimbre = MetronomeTimbre.WOODBLOCK,
    val beatAccents: List<Int> = listOf(3, 1, 2, 1),
    /**
     * 藍牙補償（母本 androidBtCompMs）：0–300 ms、步進 10，
     * 只延遲視覺與震動、不延遲音頻。
     */
    val bluetoothCompMs: Int = 0,
    /** 預備拍開關：僅執行期狀態，不落盤。 */
    val countIn: Boolean = false,

    // Gap Click 欄位（已取消功能；僅解碼相容，恆不生效——見檔頭註）。
    val gapEnabled: Boolean = false,
    val gapSoundBars: Int = 4,
    val gapSilentBars: Int = 4,

    /**
     * 不規則拍分組：各拍號選定的重音分組（鍵 = "拍數/單位"，如 "7/8"）。
     * 分組只是 beatAccents 的生成器：套用分組即以 [accentsForGroups]
     * 重寫 beatAccents，其後手動點按拍柱仍可自由改重音。
     */
    val groupingBySignature: Map<String, List<Int>> = emptyMap(),
) {
    // MARK: - BPM 範圍（母本常數；補強段擴展 20–300，全域單一真源）

    /** 母本 isDottedBeat：附點計拍只在八分音符拍號下生效。 */
    val isDottedBeat: Boolean get() = dottedBeat && beatUnit == 8

    /** 母本 bpmMaxNow。 */
    val bpmMaxNow: Int get() = if (isDottedBeat) BPM_MAX_DOTTED else BPM_MAX

    /** 母本 setBpm 的鉗制：鉗 [bpmMin, bpmMaxNow]。 */
    fun clampedBpm(value: Int): Int = minOf(bpmMaxNow, maxOf(BPM_MIN, value))

    /**
     * 母本 effectiveSubsNow：每拍的細分步數。細分 5（附點搖擺）恆為
     * 2 步（2:1）；附點計拍下八分細分變 3 步、十六分變 6 步。
     */
    val effectiveSubs: Int
        get() {
            if (subdivision == 5) return 2
            if (!isDottedBeat) return subdivision
            return when (subdivision) {
                1 -> 1
                2, 3 -> 3
                4 -> 6
                else -> subdivision
            }
        }

    /** 一小節的計拍數（附點計拍時一拍跨三根八分拍柱）。 */
    val beatsInBar: Int get() = if (isDottedBeat) beatsPerBar / 3 else beatsPerBar

    val currentSignatureKey: String get() = signatureKey(beatsPerBar, beatUnit)

    /** 目前拍號是否提供分組（有預置或已存自訂分組）。 */
    val groupingAvailable: Boolean
        get() = groupingPresets(beatsPerBar, beatUnit).isNotEmpty() ||
            groupingBySignature.containsKey(currentSignatureKey)

    companion object {
        const val BPM_MIN = 20
        const val BPM_MAX = 300

        /**
         * 附點上限推導：母本不變量「附點拍 BPM × 1.5 ≈ 320」且
         * 213/208 ≈ 1.024；新上限按同比例放大：round(300 × 213/208) = 307。
         */
        const val BPM_MAX_DOTTED = 307

        val GAP_BARS_RANGE = 1..16

        fun signatureKey(beats: Int, unit: Int): String = "$beats/$unit"

        /**
         * 分組 → 重音型：組首第一組 3、其餘組首 2、組內其餘 1。
         * 可重現母本全部預設：7/8 [2,2,3] → [3,1,2,1,2,1,1]、
         * 9/8 [3,3,3] → [3,1,1,2,1,1,2,1,1]、5/4 [3,2] → [3,1,1,2,1]。
         */
        fun accentsForGroups(groups: List<Int>): List<Int> {
            val result = ArrayList<Int>()
            groups.forEachIndexed { groupIndex, size ->
                for (i in 0 until maxOf(0, size)) {
                    result.add(if (i == 0) (if (groupIndex == 0) 3 else 2) else 1)
                }
            }
            return result
        }

        /**
         * 重音型 → 分組（以等級 ≥2 的位置為組界，首拍恆為組首）；
         * 與 [accentsForGroups] 互為逆操作（顯示用推導）。
         */
        fun groupsFromAccents(accents: List<Int>): List<Int> {
            if (accents.isEmpty()) return emptyList()
            val groups = ArrayList<Int>()
            var current = 0
            accents.forEachIndexed { i, level ->
                if (i > 0 && level >= 2) {
                    groups.add(current)
                    current = 0
                }
                current += 1
            }
            groups.add(current)
            return groups
        }

        /**
         * 有分組選擇的拍號與其預置分組（首項恆為母本預設分組，其推導
         * 重音與 defaultAccents 逐值相等）。其餘拍號不提供分組。
         */
        fun groupingPresets(beats: Int, unit: Int): List<List<Int>> = when {
            beats == 5 && unit == 4 -> listOf(listOf(3, 2), listOf(2, 3))
            // 5/8 不在母本 11 拍號內，此項為備用預置，無現行入口觸達。
            beats == 5 && unit == 8 -> listOf(listOf(2, 3), listOf(3, 2))
            beats == 7 && unit == 8 -> listOf(
                listOf(2, 2, 3), listOf(2, 3, 2), listOf(3, 2, 2))
            beats == 9 && unit == 8 -> listOf(
                listOf(3, 3, 3), listOf(2, 2, 2, 3), listOf(2, 2, 3, 2),
                listOf(2, 3, 2, 2), listOf(3, 2, 2, 2))
            else -> emptyList()
        }

        /** 母本 SIG_OPTIONS：11 種拍號。 */
        val signatures: List<Pair<Int, Int>> = listOf(
            1 to 4, 2 to 4, 3 to 4, 4 to 4, 5 to 4, 6 to 4,
            3 to 8, 6 to 8, 7 to 8, 9 to 8, 12 to 8,
        )

        /** 母本 SUB_OPTIONS：5 種細分（zh-CN 源串，顯示時經 i18n 查字典）。 */
        val subdivisionOptions: List<Pair<Int, String>> = listOf(
            1 to "♩ 四分", 2 to "♫ 八分", 3 to "♪♪♪ 三连",
            4 to "♬ 十六", 5 to "♩. 附点",
        )

        /** 速度預置（母本 tempoPresetRow）：6 個；name 為 zh-CN 源串。 */
        val tempoPresets: List<Pair<Int, String>> = listOf(
            56 to "慢板", 66 to "柔板", 76 to "行板",
            104 to "中板", 120 to "快板", 176 to "急板",
        )

        // Translations are keyed by the full chip including its speed.
        internal fun tempoPresetKey(bpm: Int, name: String) = "$name $bpm"

        /** 推子吸附點（母本：僅拖動路徑、±1.5 BPM 內吸附）。 */
        val faderSnapPoints = listOf(60, 72, 80, 96, 120, 144, 160)

        /** 重音等級標籤（母本 LEVEL_LABELS，zh-CN 源串）。 */
        val levelLabels = listOf("静音", "弱拍", "次强", "强拍")

        /** 母本 defaultAccentsFor：按拍號給出音樂性預設重音。 */
        fun defaultAccents(beats: Int, unit: Int): List<Int> {
            if (unit == 8 && beats % 3 == 0 && beats >= 6) {
                return (0 until beats).map { i -> if (i == 0) 3 else if (i % 3 == 0) 2 else 1 }
            }
            if (beats == 5) return listOf(3, 1, 1, 2, 1)
            if (beats == 7 && unit == 8) return listOf(3, 1, 2, 1, 2, 1, 1)
            if (beats == 4) return listOf(3, 1, 2, 1)
            if (beats == 3) return listOf(3, 1, 1)
            if (beats == 2) return listOf(3, 1)
            return (0 until beats).map { if (it == 0) 3 else 1 }
        }

        /** 母本 getTempoTerm。 */
        fun tempoTerm(bpm: Int): String = when {
            bpm < 40 -> "GRAVE"
            bpm < 60 -> "LARGO"
            bpm < 76 -> "ADAGIO"
            bpm < 100 -> "ANDANTE"
            bpm < 120 -> "MODERATO"
            bpm < 156 -> "ALLEGRO"
            bpm < 176 -> "VIVACE"
            bpm < 200 -> "PRESTO"
            else -> "PRESTISSIMO"
        }

        /**
         * 存檔健全化（對照 iOS 解碼路徑）：逐欄鉗制＋重音長度正規化
         * ＋分組健全化。壞值回落該欄出廠值，不整份丟棄。
         * 持久化層解碼後必須過此函數（countIn 恆 false，不自存檔讀）。
         */
        fun sanitize(raw: MetronomeSettings): MetronomeSettings {
            val beats = raw.beatsPerBar.coerceIn(1, 12)
            val unit = if (raw.beatUnit in listOf(2, 4, 8, 16)) raw.beatUnit else 4
            val bpmCap = if (raw.dottedBeat && unit == 8) BPM_MAX_DOTTED else BPM_MAX
            val accents =
                if (raw.beatAccents.size != beats) defaultAccents(beats, unit)
                else raw.beatAccents.map { it.coerceIn(0, 3) }
            return raw.copy(
                bpm = raw.bpm.coerceIn(BPM_MIN, bpmCap),
                beatsPerBar = beats,
                beatUnit = unit,
                subdivision = raw.subdivision.coerceIn(1, 5),
                beatAccents = accents,
                bluetoothCompMs = raw.bluetoothCompMs.coerceIn(0, 300),
                countIn = raw.countIn, // 執行期欄保留；落盤層不存它。
                gapSoundBars = raw.gapSoundBars.coerceIn(1, 16),
                gapSilentBars = raw.gapSilentBars.coerceIn(1, 16),
                // 分組健全化：每組 1..12、總和不超過 12，防匯入巨值建表 OOM。
                groupingBySignature = raw.groupingBySignature.filterValues {
                    it.isNotEmpty() && it.all { g -> g in 1..12 } && it.sum() <= 12
                },
            )
        }
    }
}
