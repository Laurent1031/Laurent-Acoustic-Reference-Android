package com.laurent.acousticreference.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laurent.acousticreference.data.AppLanguage
import com.laurent.acousticreference.data.AppState
import com.laurent.acousticreference.data.AppTheme
import com.laurent.acousticreference.data.BackupImporter
import com.laurent.acousticreference.data.DampingProfile
import com.laurent.acousticreference.data.DroneTimbre
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.data.NoiseGateProfile
import com.laurent.acousticreference.data.PitchMode
import com.laurent.acousticreference.data.Temperament
import com.laurent.acousticreference.data.TunerDisplayMode
import com.laurent.acousticreference.data.TunerSettings
import com.laurent.acousticreference.feature.tuner.PitchMath
import com.laurent.acousticreference.service.OverlayTunerService
import com.laurent.acousticreference.ui.components.GlassStrength
import com.laurent.acousticreference.ui.components.LocalGlassStrength
import com.laurent.acousticreference.ui.components.glassFeedback
import com.laurent.acousticreference.ui.layout.AppWindowLayout
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * 設定頁（Material 3 原生組件；規格書 §3.1 對照：設定列表＝ListItem＋Switch、
 * 分段＝Segmented Button、彈出＝ModalBottomSheet、確認＝AlertDialog）。
 *
 * 內容逐項對照 iOS 設定兩面（PreferencesView「校音与节拍偏好」＋
 * SystemSettingsView「系统设置」），不增不減；iOS 已取消的同屏／排練鎖／
 * Gap Click 不出現（Gap Click 僅數據層解碼相容）。
 * 安卓合併為單頁即時生效（見 SettingsViewModel 註解）。
 * 顯示模式［指針｜頻閃］在 iOS 位於調音頁，任務書明列入設定頁，故在此設行；
 * 其標籤借用字典既有鍵「调音」（字典無「顯示模式」獨立鍵，i18n 紀律不自創新串）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
    windowLayout: AppWindowLayout = AppWindowLayout.Compact,
    gridState: LazyGridState = rememberLazyGridState(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val instruments by viewModel.instruments.collectAsStateWithLifecycle()
    val pendingPlan by viewModel.pendingImportPlan.collectAsStateWithLifecycle()
    val importError by viewModel.importError.collectAsStateWithLifecycle()
    val hasPreImport by viewModel.hasPreImportSnapshot.collectAsStateWithLifecycle()
    val bgImageError by viewModel.backgroundImageError.collectAsStateWithLifecycle()
    val exportError by viewModel.exportError.collectAsStateWithLifecycle()

    // 語言真源在 AppState；UI 層單向同步進 L10n 服務（與 iOS ContentView onChange 同構）。
    LaunchedEffect(state.language) { L10n.updateLanguage(state.language) }
    // 讀一次語言狀態，令切換時整頁重組（L10n.t 本身不訂閱快照狀態）。
    @Suppress("UNUSED_VARIABLE") val langTick = L10n.language

    var openSheet by remember { mutableStateOf<SheetKind?>(null) }
    // 「設為默認」按鈕回饋：按下即顯示已設文案，2 秒後自動收起
    // （摘要行本身亦即時更新為新默認值）。
    var metronomeDefaultSaved by remember { mutableStateOf(false) }
    LaunchedEffect(metronomeDefaultSaved) {
        if (metronomeDefaultSaved) {
            delay(2000)
            metronomeDefaultSaved = false
        }
    }
    var showResetDialog by remember { mutableStateOf(false) }
    var showColorDialog by rememberSaveable { mutableStateOf(false) }

    val pickBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { viewModel.onBackupFilePicked(it) } }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let { viewModel.onExportTargetPicked(it) } }
    val pickImageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { viewModel.onBackgroundImagePicked(it) } }

    // MARK: B 線最小接線（2026-12-11）：懸浮窗調音開關＋通知授權。
    // 流程：開開關 → 麥克風權限（microphone 前台服務前提）→
    // 懸浮窗授權（Settings.canDrawOverlays／跳系統授權頁）→ 啟動
    // OverlayTunerService；任一步被拒即中止並回落開關。授權狀態
    // 於回前台時重查（系統設定改授權後即時反映）。
    val context = LocalContext.current
    val overlayRunning by OverlayTunerService.isRunning.collectAsStateWithLifecycle()
    var micGranted by remember { mutableStateOf(OverlayTunerService.hasMicPermission(context)) }
    var overlayGranted by remember {
        mutableStateOf(OverlayTunerService.canDrawOverlays(context))
    }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var pendingOverlayStart by remember { mutableStateOf(false) }
    var micRequested by remember { mutableStateOf(false) }
    var overlayRequested by remember { mutableStateOf(false) }

    fun refreshPermissionStates() {
        micGranted = OverlayTunerService.hasMicPermission(context)
        overlayGranted = OverlayTunerService.canDrawOverlays(context)
        notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        micGranted = granted
        if (!granted) pendingOverlayStart = false
    }
    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        overlayGranted = OverlayTunerService.canDrawOverlays(context)
        if (!overlayGranted) pendingOverlayStart = false
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationsGranted = granted }

    val activity = context as? ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshPermissionStates()
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(pendingOverlayStart, micGranted, overlayGranted) {
        if (!pendingOverlayStart) return@LaunchedEffect
        when {
            !micGranted -> if (!micRequested) {
                micRequested = true
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            !overlayGranted -> if (!overlayRequested) {
                overlayRequested = true
                overlayPermissionLauncher.launch(
                    OverlayTunerService.overlayPermissionIntent(context),
                )
            }
            else -> {
                pendingOverlayStart = false
                OverlayTunerService.start(context)
            }
        }
    }

    // 大屏適配：擴展寬（≥840dp）雙列網格；其餘單列且限寬置中
    // （折疊展開中屏不橫貫全屏）。同一內容 lambda，列數參數化。
    val gridColumns = if (windowLayout.useExpandedColumns) 2 else 1
    val opacity = remember(state.glassOpacity) { mutableIntStateOf(AppState.clampGlass(state.glassOpacity)) }
    SettingsGrid(modifier, gridColumns, gridState, opacity) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            SectionTitle(L10n.t("校音与节拍偏好"))
        }

        // MARK: 組一：樂器／音高顯示／A4
        item {
            SettingsCard {
                PickerRow(
                    title = L10n.t("默认启动主乐器"),
                    sub = L10n.t("启动时自动载入的首选乐器"),
                    valueLabel = instruments.firstOrNull { it.id == state.primaryInstrumentId }
                        ?.displayName ?: state.primaryInstrumentId,
                    onClick = { openSheet = SheetKind.PRIMARY_INSTRUMENT },
                )
                SegmentedRow(
                    title = L10n.t("默认音高显示制式"),
                    sub = L10n.t("大字读数优先展示记谱音或实音"),
                    options = listOf(
                        PitchMode.WRITTEN to L10n.t("记谱音"),
                        PitchMode.CONCERT to L10n.t("实音"),
                    ),
                    selected = state.pitchMode,
                    onSelect = { viewModel.setPitchMode(it) },
                )
                A4StepperRow(
                    a4 = state.tunerSettings.a4,
                    onStep = { viewModel.stepA4(it) },
                    onCyclePreset = { viewModel.cycleA4Preset() },
                )
            }
        }

        // MARK: 組二：阻尼／容差／抗噪／自動麥克風
        item {
            SettingsCard {
                SegmentedRow(
                    title = L10n.t("指针阻尼与响应速度"),
                    sub = L10n.t("独奏抓音头选灵敏，长音稳定训练选平稳"),
                    options = listOf(
                        DampingProfile.FAST to L10n.t("灵敏 Fast"),
                        DampingProfile.BALANCED to L10n.t("标准 Balanced"),
                        DampingProfile.SMOOTH to L10n.t("平稳 Smooth"),
                    ),
                    selected = state.tunerSettings.damping,
                    onSelect = { viewModel.setDamping(it) },
                )
                SegmentedRow(
                    title = L10n.t("准音判定容差范围"),
                    sub = L10n.t("决定指针与沉浸式全屏变绿的判定松紧"),
                    options = toleranceOptions(state.tunerSettings.toleranceCents),
                    selected = state.tunerSettings.toleranceCents,
                    onSelect = { viewModel.setTolerance(it) },
                )
                SegmentedRow(
                    title = L10n.t("环境抗噪阈值 (Noise Gate)"),
                    sub = L10n.t("合奏排练时调高可过滤身旁乐手串音"),
                    options = listOf(
                        NoiseGateProfile.LOW to L10n.t("安静琴房"),
                        NoiseGateProfile.MID to L10n.t("常规排练"),
                        NoiseGateProfile.HIGH to L10n.t("合奏抗串音"),
                    ),
                    selected = state.tunerSettings.noiseGate,
                    onSelect = { viewModel.setNoiseGate(it) },
                )
                SegmentedRow(
                    title = L10n.t("自动开启麦克风"),
                    sub = L10n.t("在调音页点按任意处或切换到调音时自动开启"),
                    options = listOf(
                        true to L10n.t("自动开启"),
                        false to L10n.t("仅手动开启"),
                    ),
                    selected = state.autoMicOnEnter,
                    onSelect = { viewModel.setAutoMic(it) },
                )
            }
        }

        // MARK: 組三：律制
        item {
            SettingsCard {
                SegmentedRow(
                    title = L10n.t("律制 · Temperament"),
                    sub = L10n.t("纯律以主音为基准修正各音级音分，适合弦乐四重奏与合唱"),
                    options = listOf(
                        Temperament.EQUAL to L10n.t("平均律"),
                        Temperament.JUST to L10n.t("纯律"),
                    ),
                    selected = state.tunerSettings.temperament,
                    onSelect = { viewModel.setTemperament(it) },
                )
                if (state.tunerSettings.temperament == Temperament.JUST) {
                    PickerRow(
                        title = L10n.t("纯律主音"),
                        sub = null,
                        valueLabel = NOTE_NAMES_PC[((state.tunerSettings.justTonicPc % 12) + 12) % 12],
                        onClick = { openSheet = SheetKind.JUST_TONIC },
                    )
                }
            }
        }

        // MARK: 顯示模式［指針｜頻閃］（Laurent 定版：指針在左、預設指針）
        item {
            SettingsCard {
                SegmentedRow(
                    title = L10n.t("调音"),
                    sub = null,
                    options = listOf(
                        TunerDisplayMode.NEEDLE to L10n.t("指针"),
                        TunerDisplayMode.STROBE to L10n.t("频闪"),
                    ),
                    selected = state.tunerDisplayMode,
                    onSelect = { viewModel.setDisplayMode(it) },
                )
            }
        }

        // MARK: Drone（任務書明列入設定頁；iOS 在調音頁，值與預設一致）
        item {
            SettingsCard {
                PickerRow(
                    title = L10n.t("基准音音色"),
                    sub = null,
                    valueLabel = L10n.t(state.droneTimbre.sourceName),
                    onClick = { openSheet = SheetKind.DRONE_TIMBRE },
                )
                SwitchRow(
                    title = L10n.t("音高跟随"),
                    sub = null,
                    checked = state.droneFollow,
                    onCheckedChange = { viewModel.setDroneFollow(it) },
                )
            }
        }

        // MARK: 組四：節拍器預設參數
        item {
            SettingsCard {
                LabelRow(
                    title = L10n.t("将当前节拍器参数设为默认"),
                    sub = viewModel.metronomeDefaultSummary(),
                )
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(onClick = {
                        viewModel.saveCurrentMetronomeAsDefault()
                        metronomeDefaultSaved = true
                    }) {
                        Text(L10n.t("设为默认"))
                    }
                    if (metronomeDefaultSaved) {
                        Text(
                            text = L10n.t("已将当前节拍器参数设为默认"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            SectionTitle(L10n.t("系统设置"))
        }

        // MARK: 語言
        item {
            SettingsCard {
                PickerRow(
                    title = L10n.t("界面语言 · Language"),
                    sub = L10n.t("选择界面显示语言，切换立即生效"),
                    valueLabel = state.language.displayName,
                    onClick = { openSheet = SheetKind.LANGUAGE },
                )
            }
        }

        // MARK: 外觀／玻璃／自訂背景
        item {
            SettingsCard {
                LabelRow(
                    title = L10n.t("外观与背景模式"),
                    sub = L10n.t("界面色彩、文字对比度与玻璃通透度随背景自动适配"),
                )
                ThemeOptions(state.themePreference, viewModel::setTheme)
                if (state.themePreference == AppTheme.CUSTOM) {
                    BackgroundControls(
                        state = state,
                        onPickColor = { showColorDialog = true },
                        onPickImage = { pickImageLauncher.launch(arrayOf("image/*")) },
                        onClear = { viewModel.clearCustomBackground() },
                    )
                } else if (state.themePreference != AppTheme.PIT && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SwitchRow(
                        title = L10n.t("动态取色 · Material You"),
                        sub = L10n.t("跟随壁纸生成界面色彩；关闭后使用品牌蓝。准音等判读信号色不受影响"),
                        checked = state.dynamicColorEnabled,
                        onCheckedChange = { viewModel.setDynamicColor(it) },
                    )
                }
                GlassOpacityRow(opacity, viewModel::setGlassOpacity)
            }
        }

        // 應用圖標卡已移除：manifest 無 activity-alias、切換器恆為
        // UnavailableAppIconSwitcher（setIcon 恆 false），留卡即死按鈕；
        // alias 落地後再恢復此卡。

        // MARK: 反饋
        item {
            SettingsCard {
                SwitchRow(
                    title = L10n.t("震动反馈 · Haptics"),
                    sub = L10n.t("节拍器逐拍震动（强拍更明显）、音准达标轻震确认、按键轻触反馈"),
                    checked = state.tunerSettings.hapticsOn,
                    onCheckedChange = { viewModel.setHaptics(it) },
                )
                SwitchRow(
                    title = L10n.t("音效反馈 · Sounds"),
                    sub = L10n.t("操作成功与选取确认的轻提示音（不影响节拍器和基准音）"),
                    checked = state.tunerSettings.soundsOn,
                    onCheckedChange = { viewModel.setSounds(it) },
                )
                SwitchRow(
                    title = L10n.t("调音触感 · Tuning Haptics"),
                    sub = L10n.t("调音时随音分接近渐强提示，进入容差与锁定时确认震动"),
                    checked = state.tunerSettings.tuningHapticsOn,
                    onCheckedChange = { viewModel.setTuningHaptics(it) },
                )
            }
        }

        // MARK: 藍牙延遲補償
        item {
            SettingsCard {
                LabelRow(
                    title = L10n.t("蓝牙延迟补偿"),
                    sub = L10n.t("用蓝牙耳机时把节拍画面延后，与声音对齐"),
                )
                BluetoothCompRow(
                    valueMs = state.metronomeSettings.bluetoothCompMs,
                    onCommit = { viewModel.setBluetoothCompMs(it) },
                )
            }
        }

        // MARK: 屏幕常亮（資訊列：母本無開關、原生自動行為；iOS 同為資訊列）
        item {
            SettingsCard {
                LabelRow(
                    title = L10n.t("屏幕常亮"),
                    sub = L10n.t("应用在前台时保持屏幕常亮，无需手动设置"),
                )
            }
        }

        // MARK: B 線最小接線（2026-12-11）：懸浮窗調音＋通知授權
        // （安卓獨有；iOS 無對照。文案源串未入 i18n 字典前經
        // L10n.t 回源串，待 i18n 線收錄。）
        item {
            SettingsCard {
                SwitchRow(
                    title = L10n.t("悬浮窗调音"),
                    sub = when {
                        overlayRunning -> L10n.t("运行中 · 在其他应用上方显示音高与音分，可拖动")
                        !overlayGranted -> L10n.t("开启时将引导授予「显示在其他应用上方」权限")
                        else -> L10n.t("在其他应用上方显示音高与音分，可拖动")
                    },
                    checked = overlayRunning || pendingOverlayStart,
                    onCheckedChange = { wantOn ->
                        if (wantOn) {
                            micRequested = false
                            overlayRequested = false
                            refreshPermissionStates()
                            pendingOverlayStart = true
                        } else {
                            pendingOverlayStart = false
                            OverlayTunerService.stop(context)
                        }
                    },
                )
                LabelRow(
                    title = L10n.t("播放通知"),
                    sub = if (notificationsGranted) {
                        L10n.t("节拍器与 Drone 背景播放时显示控制通知")
                    } else {
                        L10n.t("未授权时背景播放通知仅出现在系统前台服务入口")
                    },
                )
                if (!notificationsGranted) {
                    Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationPermissionLauncher.launch(
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    )
                                }
                            },
                        ) {
                            Text(L10n.t("允许通知"))
                        }
                    }
                }
            }
        }

        // MARK: 數據備份
        item {
            SettingsCard {
                LabelRow(
                    title = L10n.t("数据备份 · Backup"),
                    sub = L10n.t("导出自订乐器、收藏与全部设置，换机或清数据后可导入恢复"),
                )
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { pickBackupLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(L10n.t("选择备份文件")) }
                    OutlinedButton(
                        onClick = { exportLauncher.launch("laurent-acoustic-reference-backup.json") },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(L10n.t("导出备份")) }
                    if (hasPreImport) {
                        OutlinedButton(
                            onClick = { viewModel.restorePreImportSnapshot() },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(L10n.t("还原导入前状态")) }
                    }
                    Text(
                        text = L10n.t("备份包含全部设置（含调音触觉）；系统权限不随备份迁移"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // MARK: 恢復初始設置
        item {
            SettingsCard {
                LabelRow(
                    title = L10n.t("恢复初始设置"),
                    sub = L10n.t("将全部设置、收藏、自订乐器与预设恢复为出厂状态，无法撤销"),
                )
                Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Button(
                        onClick = { showResetDialog = true },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text(L10n.t("恢复初始设置")) }
                }
            }
        }
    }

    // MARK: 選擇器彈出層（ModalBottomSheet，規格書 §3.1）
    when (openSheet) {
        SheetKind.PRIMARY_INSTRUMENT -> {
            PickerSheet(
                title = L10n.t("默认启动主乐器"),
                onDismiss = { openSheet = null },
            ) {
                items(instruments, key = { it.id }) { inst ->
                    ListItem(
                        headlineContent = { Text(inst.displayName) },
                        supportingContent = { Text(inst.categoryLabel) },
                        trailingContent = {
                            if (inst.id == state.primaryInstrumentId) Text("✓")
                        },
                        modifier = Modifier.clickable {
                            viewModel.setPrimaryInstrument(inst.id)
                            openSheet = null
                        },
                    )
                }
            }
        }
        SheetKind.LANGUAGE -> {
            PickerSheet(
                title = L10n.t("界面语言 · Language"),
                onDismiss = { openSheet = null },
            ) {
                items(AppLanguage.entries, key = { it.wire }) { lang ->
                    ListItem(
                        headlineContent = { Text(lang.displayName) },
                        trailingContent = {
                            if (lang == state.language) Text("✓")
                        },
                        modifier = Modifier.clickable {
                            viewModel.setLanguage(lang)
                            openSheet = null
                        },
                    )
                }
            }
        }
        SheetKind.DRONE_TIMBRE -> {
            PickerSheet(
                title = L10n.t("基准音音色"),
                onDismiss = { openSheet = null },
            ) {
                items(DroneTimbre.entries, key = { it.wire }) { timbre ->
                    ListItem(
                        headlineContent = { Text(L10n.t(timbre.sourceName)) },
                        trailingContent = {
                            if (timbre == state.droneTimbre) Text("✓")
                        },
                        modifier = Modifier.clickable {
                            viewModel.setDroneTimbre(timbre)
                            openSheet = null
                        },
                    )
                }
            }
        }
        SheetKind.JUST_TONIC -> {
            PickerSheet(
                title = L10n.t("纯律主音"),
                onDismiss = { openSheet = null },
            ) {
                items(NOTE_NAMES_PC.indices.toList(), key = { it }) { pc ->
                    ListItem(
                        headlineContent = { Text(NOTE_NAMES_PC[pc]) },
                        trailingContent = {
                            if (pc == state.tunerSettings.justTonicPc) Text("✓")
                        },
                        modifier = Modifier.clickable {
                            viewModel.setJustTonicPc(pc)
                            openSheet = null
                        },
                    )
                }
            }
        }
        null -> Unit
    }

    // MARK: 對話框
    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text(L10n.t("恢复初始设置")) },
            text = { Text(L10n.t("将全部设置、收藏、自订乐器与预设恢复为出厂状态，无法撤销")) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.resetToFactoryDefaults()
                    showResetDialog = false
                }) { Text(L10n.t("确认恢复")) }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text(L10n.t("取消"))
                }
            },
        )
    }

    if (showColorDialog) {
        BackgroundColorDialog(
            initial = state.bgColor,
            onDismiss = { showColorDialog = false },
            onPick = { hex ->
                viewModel.setCustomBackgroundColor(hex)
                showColorDialog = false
            },
        )
    }

    pendingPlan?.let { plan ->
        ImportConfirmDialog(
            plan = plan,
            onConfirm = { viewModel.confirmImport() },
            onDismiss = { viewModel.dismissImport() },
        )
    }

    if (importError != null) {
        AlertDialog(
            onDismissRequest = { viewModel.clearImportError() },
            title = { Text(L10n.t("选择备份文件")) },
            text = { Text(L10n.t("备份文件无法识别，请确认选择的是网页版导出的备份")) },
            confirmButton = {
                TextButton(onClick = { viewModel.clearImportError() }) {
                    Text(L10n.t("关闭"))
                }
            },
        )
    }

    if (exportError) {
        AlertDialog(
            onDismissRequest = { viewModel.clearExportError() },
            text = { Text(L10n.t("备份导出失败，请重新选择保存位置")) },
            confirmButton = {
                TextButton(onClick = { viewModel.clearExportError() }) {
                    Text(L10n.t("关闭"))
                }
            },
        )
    }

    if (bgImageError) {
        AlertDialog(
            onDismissRequest = { viewModel.clearBackgroundImageError() },
            text = { Text(L10n.t("图片读取失败，请重新选择")) },
            confirmButton = {
                TextButton(onClick = { viewModel.clearBackgroundImageError() }) {
                    Text(L10n.t("关闭"))
                }
            },
        )
    }
}

private enum class SheetKind { PRIMARY_INSTRUMENT, LANGUAGE, DRONE_TIMBRE, JUST_TONIC }

/** 純律主音音名：共用 PitchMath 唯一音名表（合併批後不再自持副本）。 */
private val NOTE_NAMES_PC: List<String> get() = PitchMath.noteNames

/** 容差選項（比照 iOS 審計修復）：固定三檔之外，現值若為匯入帶入的任意值（如 2.5），動態插入一檔令選中態如實對應生效值。 */
private fun toleranceOptions(current: Double): List<Pair<Double, String>> {
    val fixed = listOf(
        1.5 to L10n.t("严苛 ±1.5¢"),
        3.0 to L10n.t("乐团 ±3.0¢"),
        4.0 to L10n.t("宽容 ±4.0¢"),
    )
    if (fixed.any { it.first == current }) return fixed
    val dynamic = current to "±${trimNumber(current)}¢"
    return (fixed + dynamic).sortedBy { it.first }
}

private fun trimNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString()
    else value.toString()

// MARK: - 行組件（Material 3 原生：ListItem 家族）

@Composable
private fun SettingsGrid(
    modifier: Modifier,
    columns: Int,
    gridState: LazyGridState,
    opacity: MutableIntState,
    content: LazyGridScope.() -> Unit,
) {
    // Preview only in this grid during a drag. The repository receives one write on release.
    CompositionLocalProvider(LocalGlassStrength provides GlassStrength(opacity.intValue)) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                modifier = Modifier.widthIn(max = if (columns == 2) 1280.dp else 760.dp).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 14.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = LocalGlassStrength.current.tintAlpha),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) { content() }
    }
}


@Composable
private fun LabelRow(title: String, sub: String?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    sub: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    // 單一語義節點（此前整列 clickable＋Switch 自帶節點＝雙節點，
    // 輔助技術讀到兩個開關、點按可能雙重觸發）：整列 toggleable
    // 承載 Role.Switch，Switch 本體 onCheckedChange=null 只作視覺。
    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) },
        supportingContent = sub?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickerRow(
    title: String,
    sub: String?,
    valueLabel: String,
    onClick: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(end = 10.dp))
            Text(valueLabel, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ThemeOptions(selected: AppTheme, onSelect: (AppTheme) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val columns = if (LocalDensity.current.fontScale >= 1.4f) 2 else 3
        AppTheme.entries.chunked(columns).forEach { themes ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                themes.forEach { theme ->
                    val active = theme == selected
                    Box(
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                            .clip(shape)
                            .background(if (active) scheme.primary else scheme.onSurface.copy(alpha = 0.07f))
                            .glassFeedback(shape)
                            .selectable(active, role = Role.RadioButton, onClick = { onSelect(theme) })
                            .padding(6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(L10n.t(theme.displaySourceKey), style = MaterialTheme.typography.labelLarge,
                            color = if (active) scheme.onPrimary else scheme.onSurface,
                            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> SegmentedRow(
    title: String,
    sub: String?,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    LabelRow(title, sub)
    val scheme = MaterialTheme.colorScheme
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val detailStyle = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val labels = options.map { (value, label) ->
        when (value) {
            is DampingProfile -> label.replaceFirst(" ", "\n")
            is Double -> label.replaceFirst(" ±", "\n±")
            else -> label
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        // Measure the translated labels at the user's actual font scale, including imported tolerances.
        val cellWidth = (constraints.maxWidth - with(LocalDensity.current) { 8.dp.roundToPx() }) / options.size
        val stacked = labels.any { label ->
            label.lines().mapIndexed { index, part ->
                measurer.measure(part, if (index == 0) labelStyle else detailStyle).size.width
            }.max() + with(LocalDensity.current) { 10.dp.roundToPx() } > cellWidth
        }
        val track = Modifier.fillMaxWidth().selectableGroup()
            .background(scheme.onSurface.copy(alpha = 0.075f), RoundedCornerShape(18.dp))
            .padding(4.dp)
        @Composable
        fun option(index: Int, modifier: Modifier) {
            val value = options[index].first
            val active = value == selected
            val shape = RoundedCornerShape(14.dp)
            val textColor = if (active) scheme.onPrimary else scheme.onSurface
            Box(
                modifier.heightIn(min = 48.dp).clip(shape)
                    .background(if (active) scheme.primary else Color.Transparent)
                    .glassFeedback(shape)
                    .selectable(active, role = Role.RadioButton, onClick = { onSelect(value) })
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                val label = labels[index]
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label.substringBefore('\n'), style = labelStyle, color = textColor,
                        textAlign = TextAlign.Center)
                    if ('\n' in label) {
                        Text(label.substringAfter('\n'), style = detailStyle,
                            color = textColor, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        if (stacked) {
            Column(track) { options.indices.forEach { option(it, Modifier.fillMaxWidth()) } }
        } else {
            Row(track.height(IntrinsicSize.Min)) {
                options.indices.forEach { option(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun A4StepperRow(
    a4: Double,
    onStep: (Double) -> Unit,
    onCyclePreset: () -> Unit,
) {
    LabelRow(L10n.t("默认 A4"), L10n.t("与调音页的 A4 步进器同步"))
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.065f), RoundedCornerShape(20.dp))
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        @Composable
        fun step(symbol: String, delta: Double, enabled: Boolean) {
            FilledTonalButton(
                onClick = { onStep(delta) }, enabled = enabled, shape = shape,
                modifier = Modifier.size(50.dp).glassFeedback(shape)
                    .semantics { contentDescription = "A4 $symbol 0.5 Hz" },
                contentPadding = PaddingValues(0.dp),
            ) { Text(symbol, fontSize = 22.sp, lineHeight = 24.sp) }
        }
        step("−", -0.5, a4 > TunerSettings.A4_MIN)
        TextButton(onClick = onCyclePreset, modifier = Modifier.weight(1f).heightIn(min = 50.dp),
            contentPadding = PaddingValues(0.dp)) {
            Text(String.format(java.util.Locale.US, "%.1f Hz", a4),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center)
        }
        step("+", 0.5, a4 < TunerSettings.A4_MAX)
    }
}

@Composable
private fun GlassOpacityRow(draft: MutableIntState, onCommit: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        val title = L10n.t("玻璃不透明度")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text("${draft.intValue}%", style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
        Slider(
            value = draft.intValue.toFloat(),
            onValueChange = { draft.intValue = it.roundToInt() },
            onValueChangeFinished = { onCommit(draft.intValue) },
            valueRange = AppState.GLASS_MIN.toFloat()..AppState.GLASS_MAX.toFloat(),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(L10n.t("透明"), style = MaterialTheme.typography.bodySmall)
            Text(L10n.t("不透明"), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** 藍牙補償：0–300 ms、步進 10（比照 iOS 滑桿草稿＋放手提交）。 */
@Composable
private fun BluetoothCompRow(valueMs: Int, onCommit: (Int) -> Unit) {
    var draft by remember(valueMs) { mutableFloatStateOf(valueMs.coerceIn(0, 300).toFloat()) }
    LaunchedEffect(valueMs) { draft = valueMs.coerceIn(0, 300).toFloat() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Slider(
            value = draft,
            onValueChange = { draft = (it / 10).toInt() * 10f },
            onValueChangeFinished = { onCommit(draft.toInt()) },
            valueRange = 0f..300f,
            steps = 29,
            modifier = Modifier.weight(1f),
        )
        Text(text = "${draft.toInt()} ms")
    }
}

/** 自訂背景控制（僅 theme=CUSTOM 時顯示，比照 iOS 顯隱條件）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundControls(
    state: AppState,
    onPickColor: () -> Unit,
    onPickImage: () -> Unit,
    onClear: () -> Unit,
) {
    val status = when (state.bgKind) {
        "color" -> L10n.t("当前色彩背景") + " " + state.bgColor
        "image" -> L10n.t("自定义背景已保存")
        else -> L10n.t("尚未设置自定义背景")
    }
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.bgKind == "color") AppState.parseHexColor(state.bgColor)?.let { ColorSample(it) }
                Text(status, style = MaterialTheme.typography.bodyMedium)
            }
            if (state.bgKind.isNotEmpty()) {
                TextButton(onClick = onClear) { Text(L10n.t("清除背景")) }
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onPickColor, modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(8.dp)) { Text(L10n.t("自选色彩"), textAlign = TextAlign.Center) }
            OutlinedButton(onClick = onPickImage, modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(8.dp)) { Text(L10n.t("选择图片"), textAlign = TextAlign.Center) }
        }
    }
}

private val backgroundColors = listOf(
    "#0A84FF", "#5E5CE6", "#BF5AF2", "#FF375F", "#FF9F0A", "#FFD60A",
    "#30D158", "#64D2FF", "#1C1C1E", "#2C2C2E", "#48484A", "#F2F2F7",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundColorDialog(initial: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var input by rememberSaveable(initial) {
        mutableStateOf(AppState.normalizedColor(initial) ?: backgroundColors.first())
    }
    val rgb = AppState.parseHexColor(input)
    val normalized = AppState.normalizedColor(input)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L10n.t("自选色彩")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.trim() },
                    singleLine = true,
                    label = { Text("#RRGGBB") },
                    isError = normalized == null,
                    trailingIcon = {
                        if (rgb != null) ColorSample(rgb)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    maxItemsInEachRow = 4,
                ) {
                    backgroundColors.forEach { hex ->
                        val selected = normalized == hex
                        Box(
                            Modifier.size(48.dp).clip(CircleShape)
                                .semantics { contentDescription = hex }
                                .selectable(selected, role = Role.RadioButton, onClick = { input = hex }),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) Box(Modifier.size(44.dp).border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape))
                            ColorSample(checkNotNull(AppState.parseHexColor(hex)))
                        }
                    }
                }
                listOf("R", "G", "B").forEachIndexed { index, channel ->
                    val shift = 16 - index * 8
                    val value = ((rgb ?: 0) shr shift) and 255
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(channel, style = MaterialTheme.typography.labelLarge)
                        Slider(
                            value = value.toFloat(),
                            valueRange = 0f..255f,
                            enabled = rgb != null,
                            onValueChange = { next ->
                                val bits = (rgb ?: 0) and (255 shl shift).inv()
                                input = "#%06X".format(java.util.Locale.US, bits or (next.roundToInt() shl shift))
                            },
                            modifier = Modifier.weight(1f).semantics { contentDescription = channel },
                        )
                        Text(if (rgb == null) "–" else value.toString(),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.widthIn(min = 32.dp), textAlign = TextAlign.End)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = normalized != null, onClick = { normalized?.let(onPick) }) {
                Text(L10n.t("保存"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L10n.t("取消")) } },
    )
}

@Composable
private fun ColorSample(rgb: Int) {
    Box(Modifier.size(34.dp).background(Color(0xFF000000.toInt() or rgb), CircleShape)
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f), CircleShape))
}

/** 選擇器底部彈出層（ModalBottomSheet＋LazyColumn）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerSheet(
    title: String,
    onDismiss: () -> Unit,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 24.dp),
            content = content,
        )
    }
}

/** 匯入確認對話框（對照 iOS BackupImportView：將匯入的內容／摘要／注意事項）。 */
@Composable
private fun ImportConfirmDialog(
    plan: BackupImporter.ImportPlan,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L10n.t("导入备份")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L10n.t("将汇入的内容"), style = MaterialTheme.typography.titleSmall)
                plan.summaryLines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (plan.warnings.isNotEmpty()) {
                    Text(L10n.t("注意事项"), style = MaterialTheme.typography.titleSmall)
                    plan.warnings.forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (plan.unmappedKeys.isNotEmpty()) {
                    Text(
                        L10n.t("未随备份汇入") + "：" + plan.unmappedKeys.joinToString("、"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(L10n.t("确认导入")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("取消")) }
        },
    )
}
