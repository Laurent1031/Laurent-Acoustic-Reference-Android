package com.laurent.acousticreference.data

import kotlin.math.ceil
import kotlin.math.max

/** 節拍器點音色（母本 TIMBRE_OPTIONS）：sourceName 為 zh-CN 源串，顯示時經 L10n 查字典。 */
enum class MetronomeTimbre(val wire: String, val sourceName: String) {
    WOODBLOCK("woodblock", "乐团木鱼"),
    WITTNER("wittner", "机械钟摆"),
    DIGITAL("digital", "DB-90 电子"),
    RIMSHOT("rimshot", "军鼓边击"),
    MARIMBA("marimba", "温润木琴");

    companion object {
        fun fromWire(value: String?): MetronomeTimbre? =
            entries.firstOrNull { it.wire == value }
    }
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
        val BUILTINS: List<MetronomePreset> = listOf(
            MetronomePreset("bi_60_4_4", "基础长音 60", 60, 4, 4, 1, MetronomeTimbre.WOODBLOCK, true),
            MetronomePreset("bi_76_4_4", "室内乐行板 76", 76, 4, 4, 1, MetronomeTimbre.WITTNER, true),
            MetronomePreset("bi_96_3_4", "圆舞曲 96", 96, 3, 4, 1, MetronomeTimbre.WOODBLOCK, true),
            MetronomePreset("bi_120_2_4", "进行曲 120", 120, 2, 4, 2, MetronomeTimbre.RIMSHOT, true),
            MetronomePreset("bi_88_6_8", "复拍律动 88", 88, 6, 8, 1, MetronomeTimbre.MARIMBA, true),
        )
    }
}

/** 漸速快捷方案（母本 RAMP_QUICK_SCHEMES）。target = 目前 BPM + delta；off／custom 為 null。 */
data class RampQuickScheme(
    val id: String,
    val label: String,
    val delta: Int?,
    val bars: Int,
    val step: Int,
) {
    companion object {
        val ALL: List<RampQuickScheme> = listOf(
            RampQuickScheme("off", "关闭（常规恒速）", null, 0, 0),
            RampQuickScheme("warm_up", "阶梯热身：每4小节 +2 (→ +20)", 20, 4, 2),
            RampQuickScheme("steady_up", "稳步提速：每4小节 +4 (→ +32)", 32, 4, 4),
            RampQuickScheme("sprint_up", "密集冲刺：每2小节 +5 (→ +40)", 40, 2, 5),
            RampQuickScheme("calm_down", "慢练巩固：每4小节 -2 (→ -16)", -16, 4, 2),
            RampQuickScheme("custom", "自订渐速参数…", null, 0, 0),
        )
    }
}

/**
 * 節拍器設定快照（對照 iOS MetronomeSettings）。預設值 = 母本 state 初始值：
 * bpm 120、4/4、細分 1、音色 woodblock、重音 [3,1,2,1]。
 * countIn（預備拍）為僅執行期狀態，不落盤（母本同），故不在本類。
 *
 * gap 三欄：Gap Click 已由 Laurent 裁決取消（iOS 返修批 2），安卓不平移其功能；
 * 欄位僅為解碼相容保留（比照 iOS 現行處理：模型留欄、UI 不出現、引擎不讀），
 * 備份往返不丟欄。
 */
data class MetronomeSettings(
    val bpm: Int = 120,
    val beatsPerBar: Int = 4,
    val beatUnit: Int = 4,
    val dottedBeat: Boolean = false,
    val subdivision: Int = 1,
    val timbre: MetronomeTimbre = MetronomeTimbre.WOODBLOCK,
    val beatAccents: List<Int> = listOf(3, 1, 2, 1),
    /** 藍牙補償（母本 androidBtCompMs）：0–300 ms、步進 10，只延遲視覺與震動、不延遲音頻。 */
    val bluetoothCompMs: Int = 0,
    // Gap Click 解碼相容欄（功能已取消，勿在 UI／引擎使用）：
    val gapEnabled: Boolean = false,
    val gapSoundBars: Int = 4,
    val gapSilentBars: Int = 4,
    /** 不規則拍分組：鍵 = "拍數/單位"；未選定的拍號恆用 defaultAccents。 */
    val groupingBySignature: Map<String, List<Int>> = emptyMap(),
) {
    /** 母本 isDottedBeat：附點計拍只在八分音符拍號下生效。 */
    val isDottedBeat: Boolean get() = dottedBeat && beatUnit == 8

    /** 母本 bpmMaxNow。 */
    val bpmMaxNow: Int get() = if (isDottedBeat) BPM_MAX_DOTTED else BPM_MAX

    /** 母本 setBpm 鉗制：鉗 [BPM_MIN, bpmMaxNow]（呼叫端先 round）。 */
    fun clampedBpm(value: Int): Int = value.coerceIn(BPM_MIN, bpmMaxNow)

    /** 母本 effectiveSubsNow：每拍的細分步數。細分 5（附點搖擺）恆 2 步；附點計拍下八分變 3 步、十六分變 6 步。 */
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

        /** 附點上限：母本不變量按同比例放大 round(300 × 213/208) = 307。 */
        const val BPM_MAX_DOTTED = 307
        val GAP_BARS_RANGE = 1..16
        val VALID_BEAT_UNITS = listOf(2, 4, 8, 16)

        fun signatureKey(beats: Int, unit: Int): String = "$beats/$unit"

        /** 分組 → 重音型：組首第一組 3、其餘組首 2、組內其餘 1。 */
        fun accents(forGroups: List<Int>): List<Int> {
            val result = mutableListOf<Int>()
            for ((groupIndex, size) in forGroups.withIndex()) {
                for (i in 0 until max(0, size)) {
                    result.add(if (i == 0) (if (groupIndex == 0) 3 else 2) else 1)
                }
            }
            return result
        }

        /** 重音型 → 分組（以等級 ≥2 的位置為組界，首拍恆為組首）；與 accents(forGroups) 互為逆操作。 */
        fun groups(fromAccents: List<Int>): List<Int> {
            if (fromAccents.isEmpty()) return emptyList()
            val groups = mutableListOf<Int>()
            var current = 0
            for ((i, level) in fromAccents.withIndex()) {
                if (i > 0 && level >= 2) {
                    groups.add(current)
                    current = 0
                }
                current += 1
            }
            groups.add(current)
            return groups
        }

        /** 有分組選擇的拍號與其預置分組（首項恆為母本預設分組）。 */
        fun groupingPresets(beats: Int, unit: Int): List<List<Int>> = when {
            beats == 5 && unit == 4 -> listOf(listOf(3, 2), listOf(2, 3))
            beats == 5 && unit == 8 -> listOf(listOf(2, 3), listOf(3, 2))
            beats == 7 && unit == 8 -> listOf(listOf(2, 2, 3), listOf(2, 3, 2), listOf(3, 2, 2))
            beats == 9 && unit == 8 -> listOf(
                listOf(3, 3, 3), listOf(2, 2, 2, 3), listOf(2, 2, 3, 2),
                listOf(2, 3, 2, 2), listOf(3, 2, 2, 2))
            else -> emptyList()
        }

        /** 母本 SIG_OPTIONS：11 種拍號。 */
        val SIGNATURES: List<Pair<Int, Int>> = listOf(
            1 to 4, 2 to 4, 3 to 4, 4 to 4, 5 to 4, 6 to 4,
            3 to 8, 6 to 8, 7 to 8, 9 to 8, 12 to 8,
        )

        /** 母本 SUB_OPTIONS：5 種細分（zh-CN 源串；顯示時經 L10n 查字典）。 */
        val SUBDIVISION_OPTIONS: List<Pair<Int, String>> = listOf(
            1 to "♩ 四分", 2 to "♫ 八分", 3 to "♪♪♪ 三连", 4 to "♬ 十六", 5 to "♩. 附点",
        )

        /** 速度預置（母本 tempoPresetRow）：name 為 zh-CN 源串，字典鍵為「名＋空格＋BPM」複合串。 */
        val TEMPO_PRESETS: List<Pair<Int, String>> = listOf(
            56 to "慢板", 66 to "柔板", 76 to "行板",
            104 to "中板", 120 to "快板", 176 to "急板",
        )

        /** 推子吸附點（母本，僅拖動路徑、±1.5 BPM 內吸附）。 */
        val FADER_SNAP_POINTS = listOf(60, 72, 80, 96, 120, 144, 160)

        /** 重音等級標籤（母本 LEVEL_LABELS，zh-CN 源串）。 */
        val LEVEL_LABELS = listOf("静音", "弱拍", "次强", "强拍")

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

        /** 解碼／匯入端的重音正規化：長度不符重建預設重音；長度符者等級鉗 [0, 3]。 */
        fun normalizedAccents(accents: List<Int>, beats: Int, unit: Int): List<Int> =
            if (accents.size != beats) defaultAccents(beats, unit)
            else accents.map { it.coerceIn(0, 3) }

        /** 分組健全化：空組或含 <1 的組長整筆丟棄。 */
        fun sanitizedGrouping(raw: Map<String, List<Int>>): Map<String, List<Int>> =
            raw.filterValues { it.isNotEmpty() && it.all { g -> g >= 1 } }
    }
}

/** 漸速運行狀態（母本 metroRamp，僅執行期、不落盤；置此供節拍器階段共用）。 */
data class RampState(
    val active: Boolean = false,
    val from: Int = 0,
    val to: Int = 0,
    val step: Int = 1,
    val barsPerStep: Int = 1,
    val barsDone: Int = 0,
) {
    /** 母本 setRampUI 的進度：已完成小節 / 總小節。 */
    val progress: Double
        get() {
            if (!active) return 0.0
            val totalSteps = max(1, ceil(kotlin.math.abs(to - from).toDouble() / max(1, step)).toInt())
            val totalBars = max(1, totalSteps * barsPerStep)
            return minOf(1.0, barsDone.toDouble() / totalBars)
        }
}
