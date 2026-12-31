package com.laurent.acousticreference.feature.metronome

import com.laurent.acousticreference.ui.components.LocalGlassStrength
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.ui.layout.AppWindowLayout
import com.laurent.acousticreference.ui.layout.HeightTier
import com.laurent.acousticreference.ui.layout.heightTierOf
import com.laurent.acousticreference.ui.theme.LocalTunerPalette
import com.laurent.acousticreference.ui.components.glassFeedback
import com.laurent.acousticreference.ui.components.motionEnabled
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import kotlin.math.abs

/**
 * 節拍器頁（規格書 §3／§8 階段 3）：版面對照 iOS 定版——提示列、
 * 預備拍/TAP 列、節拍圓點列、大錶盤（BPM）＋豎直推子、
 * 步進鈕、速度預置橫滑列、bento 選項格、START 大鈕。
 *
 * 版面鐵律（§3.3）：整頁固定一屏、不捲動；各列定高，舞台列以
 * 權重吸收剩餘高度；短屏（<660dp）走緊湊級。例外（2026-12-19
 * 分屏短窗批）：內容高低於捲動門檻（見下）時整頁可捲動兜底——
 * 固定列總高約 487dp（重音分組列出現時約 543dp），分屏內容高
 * 320–500dp 下舞台權重歸零、START 被擠出畫面底，捲動是唯一
 * 不遮擋不重疊的解；門檻以上維持一屏鐵律不變。組件全 Material 3
 * 原生（Switch／FilterChip／Button／ModalBottomSheet），不仿 iOS 形。
 *
 * 動畫量經 [MetronomeViewModel.displayTick] 以 withFrameNanos 驅動；
 * 刻度弧和推子共用 dial、拍點和光圈共用 pulseRender（渲染隔離，
 * 對照 iOS 返修批 3/7 的拆分）。
 */
@Composable
fun MetronomeScreen(
    viewModel: MetronomeViewModel,
    modifier: Modifier = Modifier,
    windowLayout: AppWindowLayout = AppWindowLayout.Compact,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showEditor by remember { mutableStateOf(false) }
    var openPanel by remember { mutableStateOf<MetroPanel?>(null) }
    var showSavePreset by remember { mutableStateOf(false) }
    var showDeletePreset by remember { mutableStateOf(false) }
    var showCustomRamp by remember { mutableStateOf(false) }
    var showGrouping by remember { mutableStateOf(false) }

    // Wake on a beat or a new fader target. On return, finish any interrupted animation.
    LaunchedEffect(viewModel) {
        while (true) {
            while (viewModel.isMotionActive) {
                withFrameNanos { viewModel.displayTick(it / 1_000_000_000.0) }
            }
            viewModel.awaitMotion()
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize().imePadding()) {
        val availHeightDp = maxHeight.value
        val tier = heightTierOf(availHeightDp)
        val compact = (tier == HeightTier.Short || tier == HeightTier.Compact) &&
            !windowLayout.isLargeScreen
        val contentWidth = maxWidth - 32.dp
        // 單欄連續縮放（H＝內容可用高）：列距／圓點列高／START 高／
        // bento 列距隨 H 線性增減並鉗制，取代舊 compact 二級跳變
        // （舊版 H 跨 660dp 時圓點列 58→74、列距 5→9，舞台反縮
        // 約 40dp）。大屏雙欄不走此路徑、維持原定值（見下呼叫處）。
        val rowSpacingDp = (4f + (availHeightDp - 480f) / 45f).coerceIn(4f, 9f)
        val dotsHeightDp = (48f + (availHeightDp - 480f) * 0.09f).coerceIn(48f, 74f)
        val startHeightDp = (48f + (availHeightDp - 480f) * 0.02f).coerceIn(48f, 56f)
        val bentoGapDp = (6f + (availHeightDp - 480f) * 0.01f).coerceIn(6f, 8f)
        // 捲動門檻：固定列（縮放後）＋可用舞台（≥~100dp 錶盤）所需
        // 高度；重音分組列多佔約 56dp，門檻同步上移 80dp。門檻不隨
        // 編輯器開關變（避免開編輯器時版面模式跳變）。
        val scrollable = availHeightDp < 696f || showEditor || state.settings.groupingAvailable ||
            androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.05f
        val scrollStageHeightDp = (availHeightDp * 0.36f).coerceIn(150f, 190f)
        // 無條件 remember（勿放進 Modifier.then 的 if 分支：@Composable
        // 呼叫位置＋slot 隨 scrollable 切換 churn，CI #17 嫌疑項上提）。
        val scrollState = rememberScrollState()
        if (windowLayout.useDualPane || windowLayout.isTabletop) {
            // 大屏雙欄（折疊展開／平板）：左舞台（提示／預備拍／圓點／
            // 錶盤推子）、右控制（步進／編輯／預置／bento／START）；
            // 桌面姿態同雙欄（節拍器控制列不需上下分區，雙欄即可達）。
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp)
                    .padding(top = 12.dp, bottom = 16.dp)
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (event.key) {
                            Key.DirectionUp -> { viewModel.stepBpm(1); true }
                            Key.DirectionDown -> { viewModel.stepBpm(-1); true }
                            Key.PageUp -> { viewModel.stepBpm(10); true }
                            Key.PageDown -> { viewModel.stepBpm(-10); true }
                            else -> false
                        }
                    },
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1.15f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    HintRow(viewModel, state, compact = false)
                    ControlRow(viewModel, state, compact = false)
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        BeatDotsRow(
                            viewModel, state,
                            contentWidthDp = maxWidth.value,
                            rowHeightDp = 74f,
                            cellHeightDp = 46f,
                        )
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        StageRow(viewModel, compact = false, onTapNumber = { showEditor = true })
                    }
                }
                if (windowLayout.verticalHingeWidthDp > 0f) {
                    Spacer(Modifier.width(windowLayout.verticalHingeWidthDp.dp))
                }
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    SteppersRow(viewModel)
                    if (showEditor) {
                        BpmEditorRow(viewModel, onClose = { showEditor = false })
                    }
                    TempoPresetRow(viewModel, state)
                    BentoGrid(
                        state = state,
                        compact = false,
                        gapDp = 8f,
                        onPanel = { openPanel = it },
                        onGrouping = { showGrouping = true },
                        onResetAccents = { viewModel.resetAccents() },
                    )
                    }
                    StartButton(viewModel, state, heightDp = 52f)
                }
            }
        } else Column(Modifier.fillMaxSize()) {
            Column(
            modifier = Modifier
                .weight(1f).fillMaxWidth()
                .then(
                    if (scrollable) Modifier.verticalScroll(scrollState)
                    else Modifier
                )
                .padding(horizontal = 16.dp)
                .padding(top = 2.dp, bottom = 8.dp)
                // 外接鍵盤（§2 #24 弱化項，基本支援）：↑↓ ±1、PgUp/PgDn ±10。
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (event.key) {
                        Key.DirectionUp -> { viewModel.stepBpm(1); true }
                        Key.DirectionDown -> { viewModel.stepBpm(-1); true }
                        Key.PageUp -> { viewModel.stepBpm(10); true }
                        Key.PageDown -> { viewModel.stepBpm(-10); true }
                        else -> false
                    }
                },
            verticalArrangement = Arrangement.spacedBy(rowSpacingDp.dp),
        ) {
            HintRow(viewModel, state, compact)
            ControlRow(viewModel, state, compact)
            if (compact && showEditor) {
                BpmEditorRow(viewModel, onClose = { showEditor = false })
            }
            if (!(compact && showEditor)) {
                BeatDotsRow(
                    viewModel, state,
                    contentWidthDp = contentWidth.value,
                    rowHeightDp = dotsHeightDp,
                    cellHeightDp = dotsHeightDp - 17f,
                )
            }
            // 舞台：常規權重吸收剩餘高；捲動模式主軸無限高、weight
            // 不可用，改定高（錶盤在 StageRow 內依舞台高縮放）。
            Box(
                modifier = if (scrollable) {
                    Modifier.fillMaxWidth().height(scrollStageHeightDp.dp)
                } else {
                    Modifier.weight(1f).fillMaxWidth()
                }
            ) {
                StageRow(viewModel, compact, onTapNumber = { showEditor = true })
            }
            SteppersRow(viewModel)
            if (showEditor && !compact) {
                BpmEditorRow(viewModel, onClose = { showEditor = false })
            }
            if (!(compact && showEditor)) {
                TempoPresetRow(viewModel, state)
            }
            BentoGrid(
                state = state,
                compact = compact,
                gapDp = bentoGapDp,
                onPanel = { openPanel = it },
                onGrouping = { showGrouping = true },
                onResetAccents = { viewModel.resetAccents() },
            )
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                StartButton(viewModel, state, heightDp = startHeightDp)
            }
        }

        // Toast（純顯示，不攔截點按）。
        state.toast?.let { toast ->
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 74.dp),
            ) {
                Text(
                    L10n.t(toast),
                    fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }

    openPanel?.let { panel ->
        MetronomePanelSheet(
            panel = panel,
            viewModel = viewModel,
            state = state,
            onDismiss = { openPanel = null },
            onSavePreset = { showSavePreset = true },
            onDeletePreset = { showDeletePreset = true },
            onCustomRamp = { showCustomRamp = true },
        )
    }
    if (showSavePreset) {
        SavePresetDialog(
            viewModel = viewModel,
            onDismiss = { showSavePreset = false },
        )
    }
    if (showDeletePreset) {
        DeletePresetDialog(
            viewModel = viewModel,
            onDismiss = { showDeletePreset = false },
        )
    }
    if (showCustomRamp) {
        CustomRampSheet(viewModel = viewModel, onDismiss = { showCustomRamp = false })
    }
    if (showGrouping) {
        GroupingSheet(viewModel = viewModel, onDismiss = { showGrouping = false })
    }
}

/** 選單種類（拍號／細分／音色／預設／漸速）。 */
enum class MetroPanel { SIGNATURE, SUBDIVISION, TIMBRE, PRESET, RAMP }

// MARK: - 提示列

@Composable
private fun HintRow(viewModel: MetronomeViewModel, state: MetronomeUiState, compact: Boolean) {
    val palette = LocalTunerPalette.current
    val isCountIn = state.displayIsCountIn && state.isPlaying
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .clickable { viewModel.hintTapped() }
            .semantics { contentDescription = L10n.t("节拍提示") },
    ) {
        Text(
            text = viewModel.hintText(),
            fontSize = 13.sp, fontWeight = FontWeight.Medium,
            color = if (isCountIn) palette.warn
                else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

// MARK: - 預備拍／TAP 列

@Composable
private fun ControlRow(viewModel: MetronomeViewModel, state: MetronomeUiState, compact: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = LocalGlassStrength.current.tintAlpha),
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.height(48.dp).glassFeedback(CircleShape)
                .toggleable(state.settings.countIn, role = Role.Switch) { viewModel.toggleCountIn() },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 12.dp),
            ) {
                Text(L10n.t("预备拍"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = state.settings.countIn,
                    onCheckedChange = null,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = LocalGlassStrength.current.tintAlpha),
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .height(48.dp)
                .glassFeedback(CircleShape)
                .clickable { viewModel.tapTempo(System.nanoTime() / 1_000_000.0) },
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 14.dp)) {
                Text(L10n.t("TAP 测速"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

// MARK: - 節拍圓點列（母本 renderBeatDots + strikePulse；iOS 批定版：拍柱改圓點）

@Composable
private fun BeatDotsRow(
    viewModel: MetronomeViewModel,
    state: MetronomeUiState,
    contentWidthDp: Float,
    rowHeightDp: Float,
    cellHeightDp: Float,
) {
    val count = maxOf(1, state.settings.beatsPerBar)
    val slot = contentWidthDp / count
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(rowHeightDp.dp),
    ) {
        for (pillar in 0 until count) {
            val lvl = state.settings.beatAccents.getOrElse(pillar) { 1 }
            BeatDotCell(
                viewModel = viewModel,
                pillar = pillar,
                lvl = lvl,
                isCurrent = state.currentPillar == pillar,
                slotDp = slot,
                cellHeightDp = cellHeightDp,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun BeatDotCell(
    viewModel: MetronomeViewModel,
    pillar: Int,
    lvl: Int,
    isCurrent: Boolean,
    slotDp: Float,
    cellHeightDp: Float,
    modifier: Modifier = Modifier,
) {
    val pulse by viewModel.pulseRender.collectAsStateWithLifecycle()
    // 功能色走語義色票，不借道 Material You 動態取色（狀態色被壁紙染色會破壞判讀）。
    val palette = LocalTunerPalette.current
    val accent = palette.accent
    val base = when (lvl) { 3 -> 44f; 2 -> 40f; 1 -> 35f; else -> 31f }
    // 直徑同時受圓點格高鉗制：短窗格高縮至 ~34dp 時圓點跟著縮，
    // 不溢出格外壓到等級標籤（舊版直徑下限 24、上限 44 與格高無關）。
    val diameter = minOf(base, maxOf(24f, slotDp - 10f), cellHeightDp)
    val p = if (isCurrent) pulse.value else 0.0
    val sb = if (!motionEnabled()) 0.0 else when (lvl) { 3 -> 0.14; 2 -> 0.10; else -> 0.07 }
    val glowColor = if (isCurrent && pulse.isCountIn) {
        palette.warn
    } else {
        accent
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clickable { viewModel.cycleAccent(pillar) }
            .semantics {
                contentDescription =
                    "${L10n.t("第 %d 拍", pillar + 1)} · " +
                        L10n.t(MetronomeSettings.levelLabels[lvl.coerceIn(0, 3)])
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.height(cellHeightDp.dp),
        ) {
            // 光暈：accent 色徑向漸層至全透明、隨脈衝放大（母本 ::before）。
            // 不用定尺寸 68dp：外層 Box 定高 40/46dp 會把 Canvas 高度鉗到
            // Box 高、光暈上下被裁；改 fillMaxSize 以 minDimension 繪製，
            // 半徑正規化使峰值恰為 r（原 0.85→1.15 倍率除以 1.15），
            // 不破壞整頁定高版面（Box 改 68dp 會令圓點列超高、擠壓舞台）。
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension / 2
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glowColor.copy(alpha = (0.32 * p).toFloat()),
                            Color.Transparent,
                        ),
                        center = center, radius = r,
                    ),
                    radius = r * (0.85f + (p * 0.3).toFloat()) / 1.15f,
                )
            }
            // 本體（依等級樣式）。脈衝放大走 graphicsLayer：版面尺寸恆
            // diameter，不被外層定高 Box 鉗制（diameter×scale 曾超高被裁，
            // 且子件定尺寸時本體其實未真正放大）。
            val scale = 1f + (sb * p).toFloat()
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(diameter.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    },
            ) {
                when (lvl) {
                    3 -> Box(
                        modifier = Modifier
                            .size(diameter.dp)
                            .clip(CircleShape)
                            .background(accent),
                    )
                    2 -> Box(
                        modifier = Modifier
                            .size(diameter.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.18f))
                            .border(1.5.dp, accent, CircleShape),
                    )
                    1 -> Box(
                        modifier = Modifier
                            .size(diameter.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                    else -> Canvas(modifier = Modifier.size(diameter.dp)) {
                        drawCircle(
                            color = Color(0xFF80808C).copy(alpha = 0.5f),
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                                    floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
                            ),
                        )
                    }
                }
                // 亮起漸層覆蓋（隨脈衝）。
                if (lvl > 0 && p > 0) {
                    Box(
                        modifier = Modifier
                            .size(diameter.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        accent.copy(alpha = p.toFloat()),
                                        accent.copy(alpha = (p * 0.55).toFloat()),
                                    )
                                )
                            ),
                    )
                }
                Text(
                    "${pillar + 1}",
                    fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    color = if (lvl == 3) { if (palette.isDark) Color.Black else Color.White }
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            L10n.t(MetronomeSettings.levelLabels[lvl.coerceIn(0, 3)]),
            fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// MARK: - 中央舞台：錶盤＋推子

@Composable
private fun StageRow(
    viewModel: MetronomeViewModel,
    compact: Boolean,
    onTapNumber: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val dialCap = when {
            maxWidth >= 480.dp && maxHeight >= 320.dp -> 320.dp
            maxHeight >= 320.dp -> 248.dp
            else -> 208.dp
        }
        // 上限同時受可用高約束、不設下限硬撐：舞台被壓扁時錶盤跟著
        // 縮小（72dp 下限曾在矮舞台溢出遮擋相鄰列）。
        val dialSize = minOf(dialCap, maxHeight, (maxWidth.value * 0.56f).dp)
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            BpmDialView(viewModel, dialSize, onTapNumber)
            Spacer(Modifier.weight(1f))
            // 推子內縮：軌道右緣距螢幕邊 ≥24dp，避開系統邊緣手勢熱區（§2 #11）。
            BpmFaderView(viewModel, railHeight = dialSize, modifier = Modifier.padding(end = 4.dp).width(68.dp))
        }
    }
}

@Composable
private fun BpmDialView(
    viewModel: MetronomeViewModel,
    size: androidx.compose.ui.unit.Dp,
    onTapNumber: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val dial = viewModel.dial.collectAsStateWithLifecycle()
    val pulse = viewModel.pulseRender.collectAsStateWithLifecycle()
    val palette = LocalTunerPalette.current
    val accent = palette.accent
    val motion = motionEnabled()
    val targetRatio = (state.settings.bpm - MetronomeSettings.BPM_MIN).toFloat() /
        (state.settings.bpmMaxNow - MetronomeSettings.BPM_MIN)

    var dragStartBpm by remember { mutableStateOf<Int?>(null) }
    var dragStartY by remember { mutableStateOf(0f) }

    // 單一容器：錶盤本體＋數字區命中層同 Box 疊合（命中層後宣告、
    // 優先命中中心條帶；其餘區域落到錶盤拖動）。
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size).glassFeedback(CircleShape, depress = false)
            .semantics(mergeDescendants = true) {
            onClick(label = "BPM") { onTapNumber(); true }
        },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragStartBpm = viewModel.state.value.settings.bpm
                            dragStartY = offset.y
                            viewModel.beginAdjust(System.nanoTime() / 1_000_000_000.0)
                        },
                        onDragEnd = {
                            dragStartBpm = null
                            viewModel.endAdjust()
                        },
                        onDragCancel = {
                            dragStartBpm = null
                            viewModel.endAdjust()
                        },
                        onDrag = { change, _ ->
                            val start = dragStartBpm ?: return@detectDragGestures
                            val dy = (dragStartY - change.position.y) / density
                            val nowSec = System.nanoTime() / 1_000_000_000.0
                            viewModel.setBpmFromDrag(start + dy * 0.55, nowSec)
                            viewModel.dragTickBpm(viewModel.state.value.settings.bpm, nowSec)
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.size(size).padding(6.dp)) {
                val radius = this.size.minDimension / 2f
                if (radius <= 0f) return@Canvas
                val ratio = if (motion) dial.value.faderRatio.toFloat() else targetRatio
                val beat = pulse.value
                val glow = if (motion && beat.level > 0) beat.value.toFloat() else 0f
                val light = if (beat.isCountIn) palette.warn else accent
                drawCircle(Brush.radialGradient(listOf(
                    accent.copy(alpha = 0.018f), accent.copy(alpha = 0.082f)),
                    center, radius), radius)
                if (glow > 0.001f) {
                    drawCircle(light.copy(alpha = glow * if (beat.level == 3) 0.32f else 0.19f),
                        radius - minOf(radius, 3.dp.toPx()), style = Stroke((3f + 5f * glow).dp.toPx()))
                }
                drawCircle(accent.copy(alpha = 0.18f), radius, style = Stroke(width = 3.dp.toPx()))
                for (i in 0 until 60) {
                    val a = Math.PI * i / 30.0
                    val dir = Offset(kotlin.math.sin(a).toFloat(), -kotlin.math.cos(a).toFloat())
                    val major = i % 5 == 0
                    drawLine(accent.copy(alpha = if (major) 0.74f else 0.34f),
                        center + dir * (radius - 6.dp.toPx()),
                        center + dir * (radius - (if (major) 15.dp else 10.dp).toPx()),
                        strokeWidth = (if (major) 1.5.dp else 0.8.dp).toPx())
                }
                drawArc(
                    color = accent,
                    startAngle = -90f, sweepAngle = 360f * ratio.coerceIn(0.001f, 1f),
                    useCenter = false,
                    style = Stroke(width = 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
                val angle = Math.PI * 2 * ratio
                val tip = center + Offset(kotlin.math.sin(angle).toFloat(),
                    -kotlin.math.cos(angle).toFloat()) * radius
                drawCircle(accent, 4.8.dp.toPx(), tip)
                drawCircle(if (palette.isPit) Color.Black else palette.glassTint, 2.dp.toPx(), tip)
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 18.dp),
            ) {
                val numberSize = minOf(56f, maxOf(28f, size.value * 0.31f))
                // The rim and fader interpolate. Keep a single unambiguous value during rapid repeats.
                Text(
                    state.settings.bpm.toString(), fontSize = numberSize.sp, lineHeight = numberSize.sp,
                    style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold, color = palette.textPrimary,
                    maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
                )
                Text(
                    "BPM", fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, softWrap = false,
                )
                Text(
                    MetronomeSettings.tempoTerm(state.settings.bpm),
                    fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp, color = accent,
                    maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
                )
            }
        }
        // 數字區手勢（點按開編輯器／橫 scrub／豎拖）：僅覆蓋中心
        // 52dp 高條帶，避免擋住整盤拖動。
        NumberDragLayer(viewModel, onTapNumber, Modifier.fillMaxWidth().height(52.dp))
    }
}

@Composable
private fun NumberDragLayer(
    viewModel: MetronomeViewModel,
    onTapNumber: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var startBpm by remember { mutableStateOf<Int?>(null) }
    var startX by remember { mutableStateOf(0f) }
    var startY by remember { mutableStateOf(0f) }
    var mode by remember { mutableStateOf(0) } // 0 未定 1 scrub 2 dial
    Box(
        modifier = modifier
            // detectDragGestures 在 touch slop 前抬手不回調，點按編輯須另掛 tap 偵測。
            .pointerInput(Unit) { detectTapGestures(onTap = { onTapNumber() }) }
            .pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { offset ->
                    startBpm = viewModel.state.value.settings.bpm
                    startX = offset.x
                    startY = offset.y
                    mode = 0
                    viewModel.beginAdjust(System.nanoTime() / 1_000_000_000.0)
                },
                onDragEnd = {
                    startBpm = null
                    mode = 0
                    viewModel.endAdjust()
                },
                onDragCancel = {
                    startBpm = null
                    mode = 0
                    viewModel.endAdjust()
                },
                onDrag = { change, _ ->
                    val start = startBpm ?: return@detectDragGestures
                    val dx = (change.position.x - startX) / density
                    val dy = (change.position.y - startY) / density
                    if (mode == 0 && maxOf(abs(dx), abs(dy)) > 9f) {
                        mode = if (abs(dx) > abs(dy)) 1 else 2
                    }
                    val nowSec = System.nanoTime() / 1_000_000_000.0
                    when (mode) {
                        1 -> viewModel.setBpmFromDrag(start + dx * 0.25, nowSec)
                        2 -> viewModel.setBpmFromDrag(start + (-dy) * 0.55, nowSec)
                    }
                    if (mode != 0) {
                        viewModel.dragTickBpm(viewModel.state.value.settings.bpm, nowSec)
                    }
                },
            )
        },
    )
}

/**
 * 豎直推子（Material 3 Slider 語彙的自訂豎推子，§2 #11）：膠囊軌、
 * 亮填充自底升起（填充比經 dial spring 發布）、上下限籤同軸。
 * 相對拖動＋吸附（±1.5 BPM）＋超界橡皮筋（值鉗制、軌道縮放示意）。
 */
@Composable
private fun BpmFaderView(
    viewModel: MetronomeViewModel,
    railHeight: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val dial by viewModel.dial.collectAsStateWithLifecycle()
    val accent = LocalTunerPalette.current.accent
    val labelH = with(androidx.compose.ui.platform.LocalDensity.current) { 16.sp.toDp() }
    val railH = maxOf(36.dp, railHeight - labelH * 2 - 8.dp)
    val motion = motionEnabled()
    val ratio = if (motion) dial.faderRatio.toFloat() else
        (state.settings.bpm - MetronomeSettings.BPM_MIN).toFloat() /
            (state.settings.bpmMaxNow - MetronomeSettings.BPM_MIN)
    val fillH = maxOf(14.dp, railH * ratio)

    var faderStartBpm by remember { mutableStateOf<Double?>(null) }
    var faderStartY by remember { mutableStateOf(0f) }
    var faderRubber by remember { mutableStateOf(0.0) }
    var faderSnapped by remember { mutableStateOf<Int?>(null) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier,
    ) {
        Text(
            "${state.settings.bpmMaxNow}",
            fontSize = 11.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
            lineHeight = 14.sp, modifier = Modifier.height(labelH).fillMaxWidth(),
        )
        Box(
            modifier = Modifier
                .width(57.dp)
                .height(railH)
                .glassFeedback(CircleShape, depress = false)
                .graphicsLayer {
                    // 超界橡皮筋：軌道沿拖動方向輕微拉伸（母本 sx/sy）。
                    val r = if (motion) (faderRubber / 60.0).coerceIn(0.0, 1.0) else 0.0
                    scaleX = (1.0 + r * 0.07).toFloat()
                    scaleY = (1.0 + r * 0.025).toFloat()
                }
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(50))
                .pointerInput(railH) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            faderStartBpm = viewModel.state.value.settings.bpm.toDouble()
                            faderStartY = offset.y
                            faderSnapped = null
                            viewModel.beginAdjust(System.nanoTime() / 1_000_000_000.0)
                        },
                        onDragEnd = {
                            faderStartBpm = null
                            faderRubber = 0.0
                            viewModel.endAdjust()
                        },
                        onDragCancel = {
                            faderStartBpm = null
                            faderRubber = 0.0
                            viewModel.endAdjust()
                        },
                        onDrag = { change, _ ->
                            val start = faderStartBpm ?: return@detectDragGestures
                            val maxNow = viewModel.state.value.settings.bpmMaxNow.toDouble()
                            val range = maxNow - MetronomeSettings.BPM_MIN
                            var target = start +
                                (faderStartY - change.position.y) / railH.toPx() * range
                            if (target < MetronomeSettings.BPM_MIN) {
                                faderRubber = MetronomeSettings.BPM_MIN - target
                                target = MetronomeSettings.BPM_MIN.toDouble()
                            } else if (target > maxNow) {
                                faderRubber = target - maxNow
                                target = maxNow
                            } else {
                                faderRubber = 0.0
                            }
                            var snappedNow: Int? = null
                            for (point in MetronomeSettings.faderSnapPoints) {
                                if (abs(target - point) <= 1.5) {
                                    target = point.toDouble()
                                    snappedNow = point
                                }
                            }
                            faderSnapped = snappedNow
                            val nowSec = System.nanoTime() / 1_000_000_000.0
                            viewModel.setBpmFromDrag(target, nowSec)
                            viewModel.dragTickBpm(viewModel.state.value.settings.bpm, nowSec)
                        },
                    )
                },
        ) {
            // 亮填充自底升起。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(fillH)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                accent.copy(alpha = 0.90f),
                                accent.copy(alpha = 0.65f),
                            )
                        )
                    ),
            )
            Text(
                "♩",
                fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                color = if (fillH > 34.dp) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp),
            )
        }
        Text(
            "${MetronomeSettings.BPM_MIN}",
            fontSize = 11.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
            lineHeight = 14.sp, modifier = Modifier.height(labelH).fillMaxWidth(),
        )
    }
    @Suppress("UNUSED_EXPRESSION") faderSnapped
}

// MARK: - 步進鈕與編輯器

@Composable
private fun SteppersRow(viewModel: MetronomeViewModel) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        for ((title, delta) in listOf("−5" to -5, "−1" to -1, "+1" to 1, "+5" to 5)) {
            HoldRepeatButton(
                title = title,
                modifier = Modifier.weight(1f),
            ) { viewModel.stepBpm(delta) }
        }
    }
}

/** 長按連調步進鈕：340 ms 後首發、每 62 ms 連發；短按補發一次（HoldRepeater 語義）。 */
@Composable
private fun HoldRepeatButton(
    title: String,
    modifier: Modifier = Modifier,
    action: () -> Unit,
) {
    val scope = rememberCoroutineScope { kotlinx.coroutines.Dispatchers.Main.immediate }
    val repeater = remember { HoldRepeater(scope) }
    val currentAction by rememberUpdatedState(action)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = LocalGlassStrength.current.tintAlpha),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .height(48.dp)
            .glassFeedback(RoundedCornerShape(12.dp))
            .pointerInput(repeater) {
                detectTapGestures(
                    onPress = {
                        repeater.pressBegan { currentAction() }
                        try {
                            if (tryAwaitRelease()) repeater.pressEnded { currentAction() }
                        } finally {
                            repeater.cancel()
                        }
                    },
                )
            }
            .semantics {
                role = Role.Button
                onClick { currentAction(); true }
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun BpmEditorRow(viewModel: MetronomeViewModel, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val startBpm = remember { state.settings.bpm }
    var text by remember { mutableStateOf(startBpm.toString()) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    fun submit() {
        val value = text.toIntOrNull() ?: return
        if (text != startBpm.toString() || viewModel.state.value.settings.bpm == startBpm) {
            viewModel.setBpm(value)
        }
        onClose()
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        androidx.compose.material3.OutlinedTextField(
            value = text,
            onValueChange = { text = it.filter { ch -> ch.isDigit() }.take(3) },
            singleLine = true,
            label = { Text("BPM") },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submit() }),
            modifier = Modifier.weight(1f).focusRequester(focus),
        )
        androidx.compose.material3.TextButton(onClick = onClose) { Text(L10n.t("取消")) }
        androidx.compose.material3.TextButton(enabled = text.toIntOrNull() != null,
            onClick = { submit() }) { Text(L10n.t("确定"), fontWeight = FontWeight.SemiBold) }
    }
}

// MARK: - 速度預置列

@Composable
private fun TempoPresetRow(viewModel: MetronomeViewModel, state: MetronomeUiState) {
    Box(modifier = Modifier.fillMaxWidth()) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(end = 28.dp),
        ) {
            items(MetronomeSettings.tempoPresets) { (bpm, name) ->
                FilterChip(
                    selected = state.settings.bpm == bpm,
                    onClick = { viewModel.setBpm(bpm) },
                    label = {
                        Text(
                            L10n.t(MetronomeSettings.tempoPresetKey(bpm, name)), fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1, softWrap = false,
                        )
                    },
                )
            }
        }
        // 右緣漸隱提示可橫滑（不攔截點按）。
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(28.dp)
                .height(40.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, MaterialTheme.colorScheme.background)
                    )
                ),
        )
    }
}

// MARK: - Bento 選項格

@Composable
private fun BentoGrid(
    state: MetronomeUiState,
    compact: Boolean,
    gapDp: Float,
    onPanel: (MetroPanel) -> Unit,
    onGrouping: () -> Unit,
    onResetAccents: () -> Unit,
) {
    val s = state.settings
    Column(verticalArrangement = Arrangement.spacedBy(gapDp.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(modifier = Modifier.weight(1f)) {
                TileButton(
                    title = L10n.t("拍号"),
                    value = "${s.beatsPerBar}/${s.beatUnit}" + if (s.isDottedBeat) " ♩." else "",
                    compact = compact,
                ) { onPanel(MetroPanel.SIGNATURE) }
                // 不寫死 size：IconButton 預設觸控目標 48dp（此前 32dp 過小）。
                IconButton(
                    onClick = onResetAccents,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .semantics { contentDescription = L10n.t("重置重音") },
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TileButton(
                title = L10n.t("细分"),
                value = MetronomeSettings.subdivisionOptions
                    .firstOrNull { it.first == s.subdivision }?.second
                    ?.let { L10n.t(it) } ?: "",
                compact = compact,
                modifier = Modifier.weight(1f),
            ) { onPanel(MetroPanel.SUBDIVISION) }
            TileButton(
                title = L10n.t("音色"),
                value = L10n.t(s.timbre.sourceName),
                compact = compact,
                modifier = Modifier.weight(1f),
            ) { onPanel(MetroPanel.TIMBRE) }
        }
        if (s.groupingAvailable) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TileButton(
                    title = L10n.t("重音分组"),
                    value = MetronomeSettings.groupsFromAccents(s.beatAccents)
                        .joinToString("+"),
                    compact = compact,
                    modifier = Modifier.weight(1f),
                ) { onGrouping() }
                Spacer(Modifier.weight(2f))
            }
        }
        WideMenuRow(
            title = L10n.t("预设"),
            value = state.activePreset?.let { if (it.builtin) L10n.t(it.name) else it.name } ?: L10n.t("选择"),
            compact = compact,
        ) { onPanel(MetroPanel.PRESET) }
        WideMenuRow(
            title = L10n.t("渐速"),
            value = if (state.rampState.active) {
                "${state.rampState.from} → ${state.rampState.to}"
            } else {
                L10n.t("未启用")
            },
            compact = compact,
        ) { onPanel(MetroPanel.RAMP) }
    }
}

@Composable
private fun TileButton(
    title: String,
    value: String,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = LocalGlassStrength.current.tintAlpha),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .heightIn(min = 48.dp)
            .glassFeedback(RoundedCornerShape(16.dp))
            .clickable { onClick() },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = if (compact) 6.dp else 8.dp),
        ) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun WideMenuRow(
    title: String,
    value: String,
    compact: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = LocalGlassStrength.current.tintAlpha),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .glassFeedback(RoundedCornerShape(14.dp))
            .clickable { onClick() },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp),
        ) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(start = 12.dp),
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// MARK: - START 主鈕（漸速進度填充）

@Composable
private fun StartButton(viewModel: MetronomeViewModel, state: MetronomeUiState, heightDp: Float) {
    // container 保持 colorScheme.primary、字色以 onPrimary 配對
    // （palette.accent 深色值配白字對比僅約 3.65，不足）。
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    Button(
        onClick = { viewModel.togglePlay() },
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = accent),
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .glassFeedback(RoundedCornerShape(16.dp)),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (state.isPlaying && state.rampState.active) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(state.rampState.progress.toFloat())
                        .background(onAccent.copy(alpha = 0.12f)),
                )
            }
            Row(Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.isPlaying) {
                    Box(Modifier.size(13.dp).background(onAccent, RoundedCornerShape(3.dp)))
                } else {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(22.dp), tint = onAccent)
                }
                Text(
                    if (state.isPlaying) L10n.t("停止节拍器") else L10n.t("启动节拍器"),
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = onAccent,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
    }
}
