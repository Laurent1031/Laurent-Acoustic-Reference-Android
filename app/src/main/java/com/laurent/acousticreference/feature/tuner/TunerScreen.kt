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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laurent.acousticreference.ui.components.GlassBackdropHost
import com.laurent.acousticreference.ui.components.GlassStrength
import com.laurent.acousticreference.ui.components.LaurentGlassSurface
import com.laurent.acousticreference.ui.components.PitchTraceView
import com.laurent.acousticreference.ui.components.TunerGauge
import com.laurent.acousticreference.ui.components.TunerStrobe
import com.laurent.acousticreference.ui.components.defaultGlassTier
import com.laurent.acousticreference.ui.theme.LocalTunerPalette
import com.laurent.acousticreference.ui.theme.TunerBackground
import com.laurent.acousticreference.ui.theme.TunerPalette

/**
 * 調音主頁（階段 2 範圍）：品牌行＋主顯示（錶盤／頻閃）＋音名行
 * ＋狀態提示槽＋數據卡（四格讀數＋音高軌跡）＋麥克風鈕。
 * 樂器行／收藏列／目標列／Drone 膠囊屬階段 4／5 的列，不在本
 * 頁本階段範圍（版面預算註記見產出說明）。
 *
 * 版面（§3.3 鐵律）：單欄直向堆疊；提示槽與徽章恆高、狀態
 * 切換不重排；主顯示高度由「可用高 − 固定列」的分級預算給
 * （對照 iOS 返修批 7：compact 分級收縮、主顯示取餘量、下限
 * 48dp 保證不溢出）；品牌不被壓蓋（品牌行恆在最上、恆高）。
 *
 * 橫屏鐵律（規格 §1）：橫向即沉浸全屏佈局（唯一合法橫屏態）；
 * 標準頁的豎屏鎖定在 Activity 層落（階段 0／6 的 manifest 與
 * 方向控制，本組件只按方向給佈局，見產出說明）。
 */
@Composable
fun TunerScreen(
    viewModel: TunerViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsState()
    val palette = LocalTunerPalette.current
    val glassTier = remember { defaultGlassTier() }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight
        val availHeight = maxHeight // capture: inner BoxScope lambda cannot see BoxWithConstraintsScope (CI run #4)
        if (landscape) {
            ImmersiveTunerLayout(state = state, viewModel = viewModel, palette = palette)
        } else {
            GlassBackdropHost(
                tier = glassTier,
                modifier = Modifier.fillMaxSize(),
                background = { TunerBackground(Modifier.fillMaxSize()) {} },
            ) {
                PortraitTunerLayout(
                    state = state,
                    viewModel = viewModel,
                    palette = palette,
                    compact = availHeight < 660.dp,
                    availHeightDp = availHeight.value,
                )
            }
        }
    }
}

@Composable
private fun PortraitTunerLayout(
    state: TunerUiState,
    viewModel: TunerViewModel,
    palette: TunerPalette,
    compact: Boolean,
    availHeightDp: Float,
) {
    val rowSpacing = if (compact) 5.dp else 6.dp
    val traceHeight = if (compact) 30.dp else 44.dp
    // 音名尺寸：iOS clamp(36, availH×0.064, 上限 56／compact 40)，演奏態 ×1.12。
    val noteSize = minOf(
        if (compact) 40f else 56f,
        maxOf(36f, availHeightDp * 0.064f),
    ) * if (state.performanceMode) 1.12f else 1f
    val octaveSize = minOf(26f, maxOf(16f, availHeightDp * 0.028f))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = if (compact) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(rowSpacing),
    ) {
        // 品牌行：LAURENT 品牌（恆高、不被壓）＋顯示模式分段。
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
            DisplayModeToggle(state = state, viewModel = viewModel)
        }

        // 主顯示（錶盤／頻閃同高預算）＋削波覆蓋。
        DisplayArea(
            state = state,
            viewModel = viewModel,
            palette = palette,
            availHeightDp = availHeightDp,
        )

        // 音名行。
        NoteRow(state = state, palette = palette, noteSize = noteSize, octaveSize = octaveSize)

        // 狀態提示槽（恆高 18dp，任何狀態不重排；iOS 單槽輪替同義）。
        StatusHint(state = state, palette = palette)

        // 數據卡：四格讀數＋軌跡。
        DataCard(state = state, viewModel = viewModel, palette = palette, traceHeight = traceHeight, compact = compact)

        Spacer(Modifier.weight(1f))

        // 麥克風主鈕（階段 2 以文字鈕承載；圖標系統屬設計地基後續）。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            Button(
                onClick = { viewModel.setMicActive(!state.micActive) },
            ) {
                Text(if (state.micActive) "停止" else "開始校音")
            }
        }
    }
}

/** 主顯示區：高度預算對照 iOS（自然高 vs 可用高比例上限取小，下限 48dp）。 */
@Composable
private fun DisplayArea(
    state: TunerUiState,
    viewModel: TunerViewModel,
    palette: TunerPalette,
    availHeightDp: Float,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val natural = maxWidth.value * (190f / 320f)
        val capFraction = when {
            state.performanceMode -> 0.46f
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
            val frame = state.frame
            when (state.displayMode) {
                TunerDisplayMode.Needle -> TunerGauge(
                    cents = frame?.cents ?: 0.0,
                    trail1Cents = frame?.trail1Cents ?: 0.0,
                    trail2Cents = frame?.trail2Cents ?: 0.0,
                    ghostCents = state.ghostCents,
                    ghostStartTimeSeconds = state.ghostStartTimeSeconds,
                    micActive = state.micActive,
                    inTune = state.isInTune,
                    tolerance = viewModel.tolerance,
                    modifier = Modifier.fillMaxHeight(),
                )
                TunerDisplayMode.Strobe -> TunerStrobe(
                    strobe = frame?.strobe ?: StrobeState(),
                    micActive = state.micActive,
                    inTune = state.isInTune,
                    modifier = Modifier.fillMaxHeight(),
                )
            }
            // 削波警示覆蓋（瞬時警示、母本同義；唯一允許的顯示區覆蓋）。
            if (state.clipWarning) {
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
                        color = Color.White,
                    )
                }
            }
        }
    }
}

/** 顯示模式分段：Material 3 Segmented Button（規格 §3.1 定版對應物），順序［指針｜頻閃］。 */
@Composable
private fun DisplayModeToggle(state: TunerUiState, viewModel: TunerViewModel) {
    val modes = TunerDisplayMode.entries
    SingleChoiceSegmentedButtonRow {
        modes.forEachIndexed { index, mode ->
            SegmentedButton(
                selected = state.displayMode == mode,
                onClick = { viewModel.setDisplayMode(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                icon = {},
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
    state: TunerUiState,
    palette: TunerPalette,
    noteSize: Float,
    octaveSize: Float,
) {
    val noteColor = when {
        state.isInTune || state.noteLocked -> palette.okText
        !state.hasNote -> palette.textMuted
        else -> palette.textPrimary
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = state.noteText,
                style = TextStyle(
                    fontSize = noteSize.sp,
                    fontWeight = FontWeight.Bold,
                    color = noteColor,
                    shadow = if (state.isInTune || state.noteLocked) {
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
                text = state.octaveText,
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
        val chipColor = if (state.noteLocked) palette.ok else palette.accent
        Box {
            LaurentGlassSurface(
                shape = RoundedCornerShape(percent = 50),
                strength = GlassStrength.Default,
            ) {
                Text(
                    text = state.solfegeText,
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
private fun StatusHint(state: TunerUiState, palette: TunerPalette) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            state.noSignal -> {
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
            !state.micActive -> {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(palette.accent, CircleShape),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "輕點任意處開始校音",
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
    state: TunerUiState,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricBox(
                    label = "記譜",
                    value = state.writtenText,
                    palette = palette,
                    modifier = Modifier.weight(1f),
                )
                MetricBox(
                    label = "實音",
                    value = state.concertText,
                    palette = palette,
                    modifier = Modifier.weight(1f),
                )
                MetricBox(
                    label = "音分",
                    value = state.centsText,
                    palette = palette,
                    valueColor = if (state.isInTune) palette.ok else palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                MetricBox(
                    label = "頻率",
                    value = if (state.noSignal) "—" else state.frequencyText,
                    palette = palette,
                    modifier = Modifier.weight(1f),
                )
            }
            PitchTraceView(
                samples = state.traceSamples,
                tolerance = viewModel.tolerance,
                frozen = state.traceFrozen,
                micActive = state.micActive,
                badgeText = state.stabilityBadgeText,
                onTap = { viewModel.toggleTraceFreeze() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(traceHeight),
            )
        }
    }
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
            )
        }
    }
}

/**
 * 橫屏沉浸全屏（唯一合法橫屏態，規格 §1）：黑底、主顯示放大
 * 居左、音名／音分／頻率居右。不渲染標準頁任何其他列。
 */
@Composable
private fun ImmersiveTunerLayout(
    state: TunerUiState,
    viewModel: TunerViewModel,
    palette: TunerPalette,
) {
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
                val frame = state.frame
                when (state.displayMode) {
                    TunerDisplayMode.Needle -> TunerGauge(
                        cents = frame?.cents ?: 0.0,
                        trail1Cents = frame?.trail1Cents ?: 0.0,
                        trail2Cents = frame?.trail2Cents ?: 0.0,
                        ghostCents = state.ghostCents,
                        ghostStartTimeSeconds = state.ghostStartTimeSeconds,
                        micActive = state.micActive,
                        inTune = state.isInTune,
                        tolerance = viewModel.tolerance,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TunerDisplayMode.Strobe -> TunerStrobe(
                        strobe = frame?.strobe ?: StrobeState(),
                        micActive = state.micActive,
                        inTune = state.isInTune,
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
                        text = state.noteText,
                        fontSize = 64.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.isInTune) palette.okText else palette.needle,
                    )
                    Text(
                        text = state.octaveText,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
                    )
                }
                Text(
                    text = state.centsText,
                    style = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (state.isInTune) palette.ok else palette.textPrimary,
                )
                Text(
                    text = if (state.noSignal) "—" else state.frequencyText,
                    style = TextStyle(
                        fontSize = 16.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = palette.textSecondary,
                )
                DisplayModeToggle(state = state, viewModel = viewModel)
            }
        }
    }
}
