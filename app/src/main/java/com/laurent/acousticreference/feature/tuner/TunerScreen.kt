package com.laurent.acousticreference.feature.tuner

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.ExperimentalMaterial3Api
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
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.ui.components.GlassBackdropHost
import com.laurent.acousticreference.ui.components.GlassStrength
import com.laurent.acousticreference.ui.components.LaurentGlassSurface
import com.laurent.acousticreference.ui.components.PitchTraceView
import com.laurent.acousticreference.ui.components.TunerGauge
import com.laurent.acousticreference.ui.components.TunerStrobe
import com.laurent.acousticreference.ui.components.defaultGlassTier
import com.laurent.acousticreference.ui.layout.AppWindowLayout
import com.laurent.acousticreference.ui.layout.HeightTier
import com.laurent.acousticreference.ui.layout.heightTierOf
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
 * 切換不重排；垂直預算以內容可用高分級＋連續縮放、盈餘三段
 * 權重分散、Short 級整頁捲動兜底（2026-12-19 批，參數與根因
 * 見 PortraitTunerLayout 註）；品牌不被壓蓋（品牌行恆在最上、
 * 恆高、窄寬堆疊不省略）。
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
        val availWidth = maxWidth
        if (landscape && !windowLayout.isLargeScreen) {
            ImmersiveTunerLayout(
                viewModel = viewModel,
                palette = palette,
                availWidthDp = availWidth.value,
                availHeightDp = availHeight.value,
            )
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

/**
 * 小屏豎屏垂直預算（2026-12-19 分屏短窗＋下半空白批）：
 * 以內容可用高分級（[heightTierOf]），各區尺寸隨可用高連續
 * 縮放（無級別邊界跳變），盈餘空間以三段權重 spacer 分散到
 * 品牌↔錶盤、錶盤↔音名、數據卡↔麥克風鈕之間。
 *
 * 舊版根因：主顯示高度被寬度自然高（寬×190/320）與 0.34H 上限
 * 雙重鉗制、其餘列全定高，全部盈餘由數據卡下單一
 * Spacer(weight=1) 吸收——內容高 720dp 時盈餘約 150dp、
 * 820dp 時約 240dp，全堆在下半部成空白帶；短窗（分屏內容高
 * 320–400dp）固定列總高約 412–436dp 超出可用高，非捲動
 * Column 直接把麥克風鈕擠出畫面底。
 *
 * 新預算（H＝內容可用高 dp）：
 * - 列距 (4+(H-360)/75) 鉗 4–12；軌跡高 H×0.095 鉗 36–104
 *   （雙欄軌跡 96dp 為先例，Tall 級軌跡長高吸收盈餘）；
 * - 音名 clamp(28, H×0.07, (H×0.08) 鉗 34–64)，演奏態 ×1.12
 *   （Short 級不放大，保一屏優先）；
 * - 主顯示上限比例 (0.18+H×0.00022) 鉗 0.26–0.38（演奏態
 *   +0.10、上限 0.48），仍與寬度自然高取小、下限 48dp；
 * - Short 級（H<480）整頁可捲動兜底：權重 spacer 換定高
 *   小間隔（捲動 Column 主軸無限高、weight 不可用），縮放後
 *   多數短窗已一屏放下，捲動只保證極端短窗（≲430dp）與
 *   窄寬品牌行堆疊時麥克風鈕仍可達、品牌不被壓蓋。
 */
@Composable
private fun PortraitTunerLayout(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    availHeightDp: Float,
    onMicToggle: (() -> Unit)? = null,
) {
    val performanceMode by rememberSlice(viewModel) { it.performanceMode }
    val tier = heightTierOf(availHeightDp)
    val short = tier == HeightTier.Short
    val compact = tier == HeightTier.Short || tier == HeightTier.Compact
    val rowSpacing = (4f + (availHeightDp - 360f) / 75f).coerceIn(4f, 12f).dp
    val traceHeight = (availHeightDp * 0.095f).coerceIn(36f, 104f).dp
    val noteCap = (availHeightDp * 0.08f).coerceIn(34f, 64f)
    val noteSize = minOf(noteCap, maxOf(28f, availHeightDp * 0.07f)) *
        if (performanceMode && !short) 1.12f else 1f
    val octaveSize = minOf(26f, maxOf(14f, availHeightDp * 0.028f))
    val displayCapFraction = (
        (0.18f + availHeightDp * 0.00022f).coerceIn(0.26f, 0.38f) +
            if (performanceMode && !short) 0.10f else 0f
        ).coerceAtMost(0.48f)
    // 無條件 remember（勿放進 Modifier.then 的 if 分支：@Composable
    // 呼叫位置＋slot 隨 short 切換 churn，CI #17 嫌疑項上提）。
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (short) Modifier.verticalScroll(scrollState)
                else Modifier
            )
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = if (compact) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(rowSpacing),
    ) {
        BrandRow(viewModel = viewModel, palette = palette)

        // 盈餘分散 1/3：品牌↔錶盤（短窗定高 2dp，捲動兜底）。
        if (short) Spacer(Modifier.height(2.dp)) else Spacer(Modifier.weight(1.0f))

        DisplayArea(
            viewModel = viewModel,
            palette = palette,
            availHeightDp = availHeightDp,
            performanceMode = performanceMode,
            capFractionOverride = displayCapFraction,
        )

        // 盈餘分散 2/3：錶盤↔音名。
        if (short) Spacer(Modifier.height(2.dp)) else Spacer(Modifier.weight(0.7f))

        NoteRow(viewModel = viewModel, palette = palette, noteSize = noteSize, octaveSize = octaveSize)

        StatusHint(viewModel = viewModel, palette = palette)

        DataCard(viewModel = viewModel, palette = palette, traceHeight = traceHeight, compact = compact)

        // 盈餘分散 3/3：數據卡↔麥克風鈕（權重最大但不再獨吞）。
        if (short) Spacer(Modifier.height(4.dp)) else Spacer(Modifier.weight(1.3f))

        MicButtonRow(
            viewModel = viewModel,
            onMicToggle = onMicToggle,
            minHeight = when (tier) {
                HeightTier.Short, HeightTier.Compact -> 48.dp
                HeightTier.Regular -> 52.dp
                HeightTier.Tall -> 56.dp
            },
        )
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
            // 上半預算：半高扣品牌行（48）＋音名行（~67）＋列距
            // （16）＋餘裕，餘量給主顯示。舊版固定 0.62×半高在
            // 半高 ~288dp（內容高 ~576）時總高超半高約 22dp，
            // 音名行被壓進下半區；比例改由半高推導、上限仍 0.62。
            val halfHeightDp = availHeightDp / 2f
            DisplayArea(
                viewModel = viewModel,
                palette = palette,
                availHeightDp = halfHeightDp,
                performanceMode = performanceMode,
                capFractionOverride = ((halfHeightDp - 148f) / halfHeightDp)
                    .coerceIn(0.30f, 0.62f),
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

/**
 * 品牌行：LAURENT 品牌（恆高、不被壓）＋顯示模式分段。
 * 窄寬（<320dp，自由視窗／窄分屏）改上下堆疊：品牌兩行
 * maxLines=1＋softWrap=false 永不省略或擠壓，分段落到下一行
 * 靠右；常規寬度維持單行左右佈局不變。
 */
@Composable
private fun BrandRow(viewModel: TunerViewModel, palette: TunerPalette) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth < 320.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BrandText(palette = palette)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    DisplayModeToggle(viewModel = viewModel)
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandText(palette = palette)
                Spacer(Modifier.weight(1f))
                DisplayModeToggle(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun BrandText(palette: TunerPalette) {
    Column {
        Text(
            text = "LAURENT",
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
            ),
            color = palette.textPrimary,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = "ACOUSTIC REFERENCE",
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp),
            color = palette.textMuted,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 麥克風主鈕（觸控目標 ≥48dp）。 */
@Composable
private fun MicButtonRow(
    viewModel: TunerViewModel,
    onMicToggle: (() -> Unit)? = null,
    minHeight: androidx.compose.ui.unit.Dp = 48.dp,
) {
    val micActive by rememberSlice(viewModel) { it.micActive }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        Button(
            onClick = onMicToggle ?: { viewModel.setMicActive(!micActive) },
            modifier = Modifier
                .heightIn(min = minHeight)
                .widthIn(min = 160.dp),
        ) {
            Text(if (micActive) L10n.t("停止") else L10n.t("开始校音"))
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
                        text = L10n.t("削波"),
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
@OptIn(ExperimentalMaterial3Api::class)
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
                        text = if (mode == TunerDisplayMode.Needle) L10n.t("指针") else L10n.t("频闪"),
                        fontSize = 12.sp,
                    )
                },
            )
        }
    }
}

/** 唱名籤本地化：VM 產 zh-CN 源串（「本调 --」整串鍵／「本调 」前綴鍵＋唱名）。 */
private fun localizedSolfege(source: String): String =
    if (source == "本调 --") {
        L10n.t(source)
    } else {
        L10n.t("本调 ") + source.removePrefix("本调 ")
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
                    text = localizedSolfege(slice.solfegeText),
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
                    text = L10n.t("未收到讯号 · 检查麦克风"),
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
                    text = L10n.t("轻点开始校音"),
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
            label = L10n.t("记谱"),
            value = slice.writtenText,
            palette = palette,
            modifier = Modifier.weight(1f),
        )
        MetricBox(
            label = L10n.t("实音"),
            value = slice.concertText,
            palette = palette,
            modifier = Modifier.weight(1f),
        )
        MetricBox(
            label = L10n.t("音分"),
            value = slice.centsText,
            palette = palette,
            valueColor = if (slice.isInTune) palette.okText else palette.textPrimary,
            modifier = Modifier.weight(1f),
        )
        MetricBox(
            label = L10n.t("频率"),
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
        badgeText = L10n.t(slice.badgeText),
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
    availWidthDp: Float,
    availHeightDp: Float,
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
            ImmersiveContent(
                viewModel = viewModel,
                palette = immersivePalette,
                availWidthDp = availWidthDp,
                availHeightDp = availHeightDp,
            )
        }
    }
}

@Composable
private fun ImmersiveContent(
    viewModel: TunerViewModel,
    palette: TunerPalette,
    availWidthDp: Float,
    availHeightDp: Float,
) {
    // 短高橫屏（分屏橫放內容高可低至 ~200dp）：右欄讀數隨可用
    // 高／寬連續縮放。舊版定值（音名 64sp＋列距 8＋padding 24）
    // 右欄總高約 244dp，內容高 <244dp 時上下溢出遮擋。
    val noteSize = minOf(availHeightDp * 0.23f, availWidthDp * 0.16f)
        .coerceIn(32f, 64f)
    val centsSize = (noteSize * 0.34f).coerceIn(14f, 22f)
    val freqSize = (noteSize * 0.25f).coerceIn(12f, 16f)
    val edgePadding = (availHeightDp * 0.07f).coerceIn(10f, 24f).dp
    val columnSpacing = if (availHeightDp < 300f) 5.dp else 8.dp
    val readoutWidth = (availWidthDp * 0.36f).coerceIn(150f, 200f).dp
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
                .padding(edgePadding),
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
            Spacer(Modifier.width(edgePadding))
            Column(
                modifier = Modifier.width(readoutWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(columnSpacing),
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = note.noteText,
                        fontSize = noteSize.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (note.isInTune) palette.okText else palette.needle,
                    )
                    Text(
                        text = note.octaveText,
                        fontSize = (noteSize * 0.44f).sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(start = 2.dp, bottom = (noteSize * 0.09f).dp),
                    )
                }
                Text(
                    text = metrics.centsText,
                    style = TextStyle(
                        fontSize = centsSize.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (metrics.isInTune) palette.okText else palette.textPrimary,
                )
                Text(
                    text = if (metrics.noSignal) "—" else metrics.frequencyText,
                    style = TextStyle(
                        fontSize = freqSize.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = palette.textSecondary,
                )
                DisplayModeToggle(viewModel = viewModel)
            }
        }
    }
}
