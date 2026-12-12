package com.laurent.acousticreference.feature.tuner

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laurent.acousticreference.ui.components.GlassBackdropHost
import com.laurent.acousticreference.ui.components.GlassStrength
import com.laurent.acousticreference.ui.components.LaurentGlassSurface
import com.laurent.acousticreference.ui.components.PitchTraceView
import com.laurent.acousticreference.ui.components.TunerGauge
import com.laurent.acousticreference.ui.components.TunerStrobe
import com.laurent.acousticreference.ui.components.defaultGlassTier
import com.laurent.acousticreference.ui.layout.AppWindowLayout
import com.laurent.acousticreference.ui.theme.LocalTunerPalette
import com.laurent.acousticreference.ui.theme.TunerBackground
import com.laurent.acousticreference.ui.theme.TunerPalette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 調音主頁（階段 2 範圍）：品牌行＋主顯示（錶盤／頻閃）＋音名行
 * ＋狀態提示槽＋數據卡（四格讀數＋音高軌跡）＋麥克風鈕。
 * 樂器行／收藏列／目標列／Drone 膠囊屬階段 4／5 的列，不在本
 * 頁本階段範圍（版面預算註記見產出說明）。
 *
 * 版面（§3.3 鐵律）：小屏單欄直向堆疊；提示槽與徽章恆高、狀態
 * 切換不重排；主顯示高度由「可用高 − 固定列」的分級預算給
 * （對照 iOS 返修批 7：compact 分級收縮、主顯示取餘量、下限
 * 48dp 保證不溢出）；品牌不被壓蓋（品牌行恆在最上、恆高）。
 *
 * 大屏（2026-12-11 折疊屏／大屏批）：[windowLayout].isLargeScreen
 * （最小邊 ≥600dp）走雙欄——左主顯示＋音名、右數據卡＋麥克風鈕，
 * 垂直鉸鏈以等寬間隔避開折痕；桌面姿態（tabletop）上下分區。
 * 現有寬高比切換保留為小屏路徑。
 *
 * 橫屏鐵律（規格 §1）：小屏橫向即沉浸全屏佈局（唯一合法橫屏態）；
 * 大屏橫向是雙欄標準佈局（平板／折疊展開的正常姿態），不進沉浸。
 * 標準頁的豎屏鎖定在 Activity 層落（小屏鎖豎屏、大屏放行）。
 *
 * 重組收斂（性能批）：本頁不再在頂層收集整份 TunerUiState——
 * 分析幀 ≈94 Hz 更新 frame/traceSamples，此前整頁（含品牌行、
 * 分段、數據卡文字層）逐幀重組。現各區以 [rememberSlice] 只訂閱
 * 自己消費的欄位切片（map＋distinctUntilChanged＋lifecycle-aware
 * 收集），幀更新只重組主顯示與軌跡，離散讀數只在值變時重組。
 */
@Composable
fun TunerScreen(
    viewModel: TunerViewModel,
    modifier: Modifier = Modifier,
    windowLayout: AppWindowLayout = AppWindowLayout.Compact,
    /** 麥克風鈕點擊（殼層注入權限流程）；null 時直接切換開／停。 */
    onMicToggle: (() -> Unit)? = null,
) {
    val palette = LocalTunerPalette.current
    val glassTier = remember { defaultGlassTier() }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight
        val availHeight = maxHeight // capture: inner BoxScope lambda cannot see BoxWithConstraintsScope (CI run #4)
        if (landscape && !windowLayout.isLargeScreen) {
            ImmersiveTunerLayout(viewModel = viewModel, palette = palette)
        } else {
            GlassBackdropHost(
                tier = glassTier,
                modifier = Modifier.fillMaxSize(),
                background = { TunerBackground(Modifier.fillMaxSize()) {} },
            ) {
                when {
                    windowLayout.isTabletop -> TabletopTunerLayout(
                        viewModel = viewModel,
                        palette = palette,
                        availHeightDp = availHeight.value,
                        onMicToggle = onMicToggle,
                    )
                    windowLayout.useDualPane -> DualPaneTunerLayout(
                        viewModel = viewModel,
                        palette = palette,
                        availHeightDp = availHeight.value,
                        hingeWidthDp = windowLayout.verticalHingeWidthDp,
                        onMicToggle = onMicToggle,
                    )
                    else -> PortraitTunerLayout(
                        viewModel = viewModel,
                        palette = palette,
                        compact = availHeight < 660.dp,
                        availHeightDp = availHeight.value,
                        onMicToggle = onMicToggle,
                    )
                }
            }
        }
    }
}

// MARK: - 狀態切片（重組收斂）

private data class DisplaySlice(
    val frame: PitchReading?,
    val displayMode: TunerDisplayMode,
    val micActive: Boolean,
    val isInTune: Boolean,
    val clipWarning: Boolean,
    val ghostCents: Double?,
    val ghostStartTimeSeconds: Double,
)

private data class NoteSlice(
    val noteText: String,
    val octaveText: String,
    val solfegeText: String,
    val isInTune: Boolean,
    val noteLocked: Boolean,
    val hasNote: Boolean,
)

private data class MetricsSlice(
    val writtenText: String,
    val concertText: String,
    val centsText: String,
    val frequencyText: String,
    val noSignal: Boolean,
    val isInTune: Boolean,
)

private data class TraceSlice(
    val samples: List<TraceSample>,
    val frozen: Boolean,
    val micActive: Boolean,
    val badgeText: String,
)

/**
 * 訂閱 TunerUiState 的一個欄位切片：值未變不重組、背景不收集
 * （collectAsStateWithLifecycle）。selector 須為純欄位投影。
 */
@Composable
private fun <T> rememberSlice(
    viewModel: TunerViewModel,
    selector: (TunerUiState) -> T,
): State<T> {
    val flow = remember(viewModel) {
        viewModel.uiState.map(selector).distinctUntilChanged()
    }
    val initial = remember(viewModel) { selector(viewModel.uiState.value) }
    return flow.collectAsStateWithLifecycle(initialValue = initial)
}

// MARK: - 小屏豎屏（既有路徑）

@Composable
private fun PortraitTunerLayout(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    compact: Boolean,
    availHeightDp: Float,
    onMicToggle: (() -> Unit)? = null,
) {
    val performanceMode by rememberSlice(viewModel) { it.performanceMode }
    val rowSpacing = if (compact) 5.dp else 6.dp
    val traceHeight = if (compact) 44.dp else 56.dp
    // 音名尺寸：iOS clamp(36, availH×0.064, 上限 56／compact 40)，演奏態 ×1.12。
    val noteSize = minOf(
        if (compact) 40f else 56f,
        maxOf(36f, availHeightDp * 0.064f),
    ) * if (performanceMode) 1.12f else 1f
    val octaveSize = minOf(26f, maxOf(16f, availHeightDp * 0.028f))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = if (compact) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(rowSpacing),
    ) {
        BrandRow(viewModel = viewModel, palette = palette)

        DisplayArea(
            viewModel = viewModel,
            palette = palette,
            availHeightDp = availHeightDp,
            performanceMode = performanceMode,
        )

        NoteRow(viewModel = viewModel, palette = palette, noteSize = noteSize, octaveSize = octaveSize)

        StatusHint(viewModel = viewModel, palette = palette)

        DataCard(viewModel = viewModel, palette = palette, traceHeight = traceHeight, compact = compact)

        Spacer(Modifier.weight(1f))

        MicButtonRow(viewModel = viewModel, onMicToggle = onMicToggle)
    }
}

// MARK: - 大屏雙欄（折疊展開／平板）

@Composable
private fun DualPaneTunerLayout(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    availHeightDp: Float,
    hingeWidthDp: Float,
    onMicToggle: (() -> Unit)? = null,
) {
    val performanceMode by rememberSlice(viewModel) { it.performanceMode }
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .padding(top = 12.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // 左欄：品牌＋主顯示（放大預算）＋音名＋狀態。
        Column(
            modifier = Modifier.weight(1.15f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BrandRow(viewModel = viewModel, palette = palette)
            DisplayArea(
                viewModel = viewModel,
                palette = palette,
                availHeightDp = availHeightDp,
                performanceMode = performanceMode,
                capFractionOverride = 0.58f,
            )
            NoteRow(viewModel = viewModel, palette = palette, noteSize = 64f, octaveSize = 30f)
            StatusHint(viewModel = viewModel, palette = palette)
            Spacer(Modifier.weight(1f))
        }
        // 垂直鉸鏈間隔：內容不壓折痕（無鉸鏈時寬 0）。
        if (hingeWidthDp > 0f) {
            Spacer(Modifier.width(hingeWidthDp.dp))
        }
        // 右欄：數據卡（軌跡加高）＋麥克風鈕，垂直居中偏下。
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.weight(1f))
            DataCard(viewModel = viewModel, palette = palette, traceHeight = 96.dp, compact = false)
            MicButtonRow(viewModel = viewModel, onMicToggle = onMicToggle)
            Spacer(Modifier.weight(1f))
        }
    }
}

// MARK: - 桌面姿態（折疊半開，鉸鏈水平：上半顯示、下半操作）

@Composable
private fun TabletopTunerLayout(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    availHeightDp: Float,
    onMicToggle: (() -> Unit)? = null,
) {
    val performanceMode by rememberSlice(viewModel) { it.performanceMode }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .padding(top = 12.dp, bottom = 16.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BrandRow(viewModel = viewModel, palette = palette)
            DisplayArea(
                viewModel = viewModel,
                palette = palette,
                availHeightDp = availHeightDp / 2f,
                performanceMode = performanceMode,
                capFractionOverride = 0.62f,
            )
            NoteRow(viewModel = viewModel, palette = palette, noteSize = 56f, octaveSize = 26f)
        }
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusHint(viewModel = viewModel, palette = palette)
            DataCard(viewModel = viewModel, palette = palette, traceHeight = 72.dp, compact = false)
            Spacer(Modifier.weight(1f))
            MicButtonRow(viewModel = viewModel, onMicToggle = onMicToggle)
        }
    }
}

// MARK: - 共用區

/** 品牌行：LAURENT 品牌（恆高、不被壓）＋顯示模式分段。 */
@Composable
private fun BrandRow(viewModel: TunerViewModel, palette: TunerPalette) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = "LAURENT",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                ),
                color = palette.textPrimary,
            )
            Text(
                text = "ACOUSTIC REFERENCE",
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp),
                color = palette.textMuted,
            )
        }
        Spacer(Modifier.weight(1f))
        DisplayModeToggle(viewModel = viewModel)
    }
}

/** 麥克風主鈕（觸控目標 ≥48dp）。 */
@Composable
private fun MicButtonRow(
    viewModel: TunerViewModel,
    onMicToggle: (() -> Unit)? = null,
) {
    val micActive by rememberSlice(viewModel) { it.micActive }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        Button(
            onClick = onMicToggle ?: { viewModel.setMicActive(!micActive) },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .widthIn(min = 160.dp),
        ) {
            Text(if (micActive) "停止" else "開始校音")
        }
    }
}

/** 主顯示區：高度預算對照 iOS（自然高 vs 可用高比例上限取小，下限 48dp）。 */
@Composable
private fun DisplayArea(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    availHeightDp: Float,
    performanceMode: Boolean,
    capFractionOverride: Float? = null,
) {
    val slice by rememberSlice(viewModel) {
        DisplaySlice(
            frame = it.frame,
            displayMode = it.displayMode,
            micActive = it.micActive,
            isInTune = it.isInTune,
            clipWarning = it.clipWarning,
            ghostCents = it.ghostCents,
            ghostStartTimeSeconds = it.ghostStartTimeSeconds,
        )
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val natural = maxWidth.value * (190f / 320f)
        val capFraction = capFractionOverride ?: when {
            performanceMode -> 0.46f
            availHeightDp >= 740f -> 0.34f
            else -> 0.30f
        }
        val displayHeight = minOf(natural, availHeightDp * capFraction).coerceAtLeast(48f).dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(displayHeight),
            contentAlignment = Alignment.Center,
        ) {
            val frame = slice.frame
            when (slice.displayMode) {
                TunerDisplayMode.Needle -> TunerGauge(
                    cents = frame?.cents ?: 0.0,
                    trail1Cents = frame?.trail1Cents ?: 0.0,
                    trail2Cents = frame?.trail2Cents ?: 0.0,
                    ghostCents = slice.ghostCents,
                    ghostStartTimeSeconds = slice.ghostStartTimeSeconds,
                    micActive = slice.micActive,
                    inTune = slice.isInTune,
                    tolerance = viewModel.tolerance,
                    modifier = Modifier.fillMaxHeight(),
                )
                TunerDisplayMode.Strobe -> TunerStrobe(
                    strobe = frame?.strobe ?: StrobeState(),
                    micActive = slice.micActive,
                    inTune = slice.isInTune,
                    modifier = Modifier.fillMaxHeight(),
                )
            }
            // 削波警示覆蓋（瞬時警示、母本同義；唯一允許的顯示區覆蓋）。
            if (slice.clipWarning) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .border(2.dp, palette.clipWarning, RoundedCornerShape(18.dp)),
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .background(palette.clipWarning, RoundedCornerShape(percent = 50))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "削波",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        // Pit 削波籤底色亮，黑字才有對比；其餘主題白字。
                        color = if (palette.isPit) Color.Black else Color.White,
                    )
                }
            }
        }
    }
}

/** 顯示模式分段：Material 3 Segmented Button（規格 §3.1 定版對應物），順序［指針｜頻閃］。 */
@Composable
private fun DisplayModeToggle(viewModel: TunerViewModel) {
    val displayMode by rememberSlice(viewModel) { it.displayMode }
    val modes = TunerDisplayMode.entries
    SingleChoiceSegmentedButtonRow {
        modes.forEachIndexed { index, mode ->
            SegmentedButton(
                selected = displayMode == mode,
                onClick = { viewModel.setDisplayMode(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                icon = {},
                modifier = Modifier.heightIn(min = 48.dp),
                label = {
                    Text(
                        text = if (mode == TunerDisplayMode.Needle) "指針" else "頻閃",
                        fontSize = 12.sp,
                    )
                },
            )
        }
    }
}

/** 音名行：大字音名＋八度（基線對齊）＋唱名籤（玻璃膠囊）。 */
@Composable
private fun NoteRow(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    noteSize: Float,
    octaveSize: Float,
) {
    val slice by rememberSlice(viewModel) {
        NoteSlice(
            noteText = it.noteText,
            octaveText = it.octaveText,
            solfegeText = it.solfegeText,
            isInTune = it.isInTune,
            noteLocked = it.noteLocked,
            hasNote = it.hasNote,
        )
    }
    val noteColor = when {
        slice.isInTune || slice.noteLocked -> palette.okText
        !slice.hasNote -> palette.textMuted
        else -> palette.textPrimary
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = slice.noteText,
                style = TextStyle(
                    fontSize = noteSize.sp,
                    fontWeight = FontWeight.Bold,
                    color = noteColor,
                    shadow = if (slice.isInTune || slice.noteLocked) {
                        Shadow(
                            color = palette.ok.copy(alpha = if (palette.isDark) 0.42f else 0.28f),
                            blurRadius = if (palette.isDark) 11f else 7f,
                        )
                    } else {
                        null
                    },
                ),
            )
            Text(
                text = slice.octaveText,
                style = TextStyle(
                    fontSize = octaveSize.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textSecondary,
                ),
                modifier = Modifier.padding(start = 2.dp, bottom = (noteSize * 0.08f).dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        // 唱名籤：玻璃膠囊＋同色描邊（鎖定時轉 ok 色；iOS 同）。
        val chipColor = if (slice.noteLocked) palette.okText else palette.accent
        Box {
            LaurentGlassSurface(
                shape = RoundedCornerShape(percent = 50),
                strength = GlassStrength.Default,
            ) {
                Text(
                    text = slice.solfegeText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = chipColor,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .border(1.dp, chipColor.copy(alpha = 0.35f), RoundedCornerShape(percent = 50)),
            )
        }
    }
}

/** 狀態提示槽：恆高 18dp；優先級——無訊號自報 ＞ 未運行提示（運行且正常時隱藏內容、保留高度）。 */
@Composable
private fun StatusHint(viewModel: TunerViewModel, palette: TunerPalette) {
    val noSignal by rememberSlice(viewModel) { it.noSignal }
    val micActive by rememberSlice(viewModel) { it.micActive }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            noSignal -> {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(palette.clipWarning, CircleShape),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "未收到訊號 · 檢查麥克風",
                    fontSize = 12.5.sp,
                    color = palette.clipWarning,
                )
            }
            !micActive -> {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(palette.accent, CircleShape),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "輕點開始校音",
                    fontSize = 12.5.sp,
                    color = palette.textSecondary,
                )
            }
            else -> Unit // 運行正常：空槽保高（iOS 以 opacity 0 同義處理）。
        }
    }
}

/** 數據卡：玻璃面＋四格讀數＋音高軌跡（母本單一 .data-card；iOS 同構）。 */
@Composable
private fun DataCard(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    traceHeight: androidx.compose.ui.unit.Dp,
    compact: Boolean,
) {
    LaurentGlassSurface(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 8.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricsRow(viewModel = viewModel, palette = palette)
            TraceArea(viewModel = viewModel, traceHeight = traceHeight)
        }
    }
}

/** 四格讀數（只訂閱文字切片，軌跡幀不牽動本列重組）。 */
@Composable
private fun MetricsRow(viewModel: TunerViewModel, palette: TunerPalette) {
    val slice by rememberSlice(viewModel) {
        MetricsSlice(
            writtenText = it.writtenText,
            concertText = it.concertText,
            centsText = it.centsText,
            frequencyText = it.frequencyText,
            noSignal = it.noSignal,
            isInTune = it.isInTune,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MetricBox(
            label = "記譜",
            value = slice.writtenText,
            palette = palette,
            modifier = Modifier.weight(1f),
        )
        MetricBox(
            label = "實音",
            value = slice.concertText,
            palette = palette,
            modifier = Modifier.weight(1f),
        )
        MetricBox(
            label = "音分",
            value = slice.centsText,
            palette = palette,
            valueColor = if (slice.isInTune) palette.okText else palette.textPrimary,
            modifier = Modifier.weight(1f),
        )
        MetricBox(
            label = "頻率",
            value = if (slice.noSignal) "—" else slice.frequencyText,
            palette = palette,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 音高軌跡（樣本切片；高度由 traceHeight 直給，不再 heightIn 鉗制）。 */
@Composable
private fun TraceArea(
    viewModel: TunerViewModel,
    traceHeight: androidx.compose.ui.unit.Dp,
) {
    val slice by rememberSlice(viewModel) {
        TraceSlice(
            samples = it.traceSamples,
            frozen = it.traceFrozen,
            micActive = it.micActive,
            badgeText = it.stabilityBadgeText,
        )
    }
    PitchTraceView(
        samples = slice.samples,
        tolerance = viewModel.tolerance,
        frozen = slice.frozen,
        micActive = slice.micActive,
        badgeText = slice.badgeText,
        onTap = { viewModel.toggleTraceFreeze() },
        modifier = Modifier
            .fillMaxWidth()
            .height(traceHeight),
    )
}

/** 數據卡單格（iOS MetricBox 同參數：標籤 10sp semibold muted／值 15sp semibold 等寬數字）。 */
@Composable
private fun MetricBox(
    label: String,
    value: String,
    palette: TunerPalette,
    modifier: Modifier = Modifier,
    valueColor: Color = palette.textPrimary,
) {
    LaurentGlassSurface(
        shape = RoundedCornerShape(12.dp),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textMuted,
                maxLines = 1,
            )
            Text(
                text = value,
                style = TextStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 橫屏沉浸全屏（小屏唯一合法橫屏態，規格 §1）：黑底、主顯示放大
 * 居左、音名／音分／頻率居右。不渲染標準頁任何其他列。
 *
 * 淺色主題修正（2026-12-11）：沉浸恆黑底，此前淺色色票的深字
 * （needle/textPrimary 近黑）落在黑底不可讀。沉浸態強制深色
 * 色票（pit 保持 pit）並以深色 ColorScheme 包裹分段控件——
 * 舞台模式恆暗，與主題偏好解耦。
 */
@Composable
private fun ImmersiveTunerLayout(
    viewModel: TunerViewModel,
    palette: TunerPalette,
) {
    val immersivePalette = if (palette.isDark) palette else TunerPalette.Dark
    CompositionLocalProvider(LocalTunerPalette provides immersivePalette) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = immersivePalette.accent,
                onPrimary = Color.White,
                background = Color.Black,
                onBackground = immersivePalette.textPrimary,
                surface = Color(0xFF1C1C1E),
                onSurface = immersivePalette.textPrimary,
                surfaceVariant = Color(0xFF2C2C2E),
                onSurfaceVariant = immersivePalette.textSecondary,
                outline = immersivePalette.textMuted,
            ),
        ) {
            ImmersiveContent(viewModel = viewModel, palette = immersivePalette)
        }
    }
}

@Composable
private fun ImmersiveContent(
    viewModel: TunerViewModel,
    palette: TunerPalette,
) {
    val slice by rememberSlice(viewModel) {
        DisplaySlice(
            frame = it.frame,
            displayMode = it.displayMode,
            micActive = it.micActive,
            isInTune = it.isInTune,
            clipWarning = it.clipWarning,
            ghostCents = it.ghostCents,
            ghostStartTimeSeconds = it.ghostStartTimeSeconds,
        )
    }
    val note by rememberSlice(viewModel) {
        NoteSlice(
            noteText = it.noteText,
            octaveText = it.octaveText,
            solfegeText = it.solfegeText,
            isInTune = it.isInTune,
            noteLocked = it.noteLocked,
            hasNote = it.hasNote,
        )
    }
    val metrics by rememberSlice(viewModel) {
        MetricsSlice(
            writtenText = it.writtenText,
            concertText = it.concertText,
            centsText = it.centsText,
            frequencyText = it.frequencyText,
            noSignal = it.noSignal,
            isInTune = it.isInTune,
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                val frame = slice.frame
                when (slice.displayMode) {
                    TunerDisplayMode.Needle -> TunerGauge(
                        cents = frame?.cents ?: 0.0,
                        trail1Cents = frame?.trail1Cents ?: 0.0,
                        trail2Cents = frame?.trail2Cents ?: 0.0,
                        ghostCents = slice.ghostCents,
                        ghostStartTimeSeconds = slice.ghostStartTimeSeconds,
                        micActive = slice.micActive,
                        inTune = slice.isInTune,
                        tolerance = viewModel.tolerance,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TunerDisplayMode.Strobe -> TunerStrobe(
                        strobe = frame?.strobe ?: StrobeState(),
                        micActive = slice.micActive,
                        inTune = slice.isInTune,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.width(24.dp))
            Column(
                modifier = Modifier.width(200.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = note.noteText,
                        fontSize = 64.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (note.isInTune) palette.okText else palette.needle,
                    )
                    Text(
                        text = note.octaveText,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
                    )
                }
                Text(
                    text = metrics.centsText,
                    style = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (metrics.isInTune) palette.okText else palette.textPrimary,
                )
                Text(
                    text = if (metrics.noSignal) "—" else metrics.frequencyText,
                    style = TextStyle(
                        fontSize = 16.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = palette.textSecondary,
                )
                DisplayModeToggle(viewModel = viewModel)
            }
        }
    }
}
