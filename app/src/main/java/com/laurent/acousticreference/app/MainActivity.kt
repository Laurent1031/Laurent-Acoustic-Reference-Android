package com.laurent.acousticreference.app

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import com.laurent.acousticreference.ui.components.motionEnabled
import android.Manifest
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.laurent.acousticreference.audio.AudioInterruptionState
import com.laurent.acousticreference.data.AppMode
import com.laurent.acousticreference.data.AppTheme
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.feature.instruments.InstrumentLibraryScreen
import com.laurent.acousticreference.feature.metronome.MetronomeScreen
import com.laurent.acousticreference.feature.settings.SettingsScreen
import com.laurent.acousticreference.feature.tuner.TunerScreen
import com.laurent.acousticreference.platform.entry.RouteEntry
import com.laurent.acousticreference.service.ServiceGraph
import com.laurent.acousticreference.data.AppState
import com.laurent.acousticreference.ui.components.GlassStrength
import com.laurent.acousticreference.ui.components.LocalGlassStrength
import com.laurent.acousticreference.ui.layout.AppWindowLayout
import com.laurent.acousticreference.ui.layout.rememberAppWindowLayout
import com.laurent.acousticreference.ui.theme.AcousticReferenceTheme
import com.laurent.acousticreference.ui.theme.CustomBackground
import com.laurent.acousticreference.ui.theme.ThemePreference
import com.laurent.acousticreference.ui.theme.TunerBackground

/**
 * App 殼（整合批 2026-12-10）：單 Activity + Navigation Compose。
 *
 * 殼層定版事項：
 * - 頂層四區（調音／節拍器／樂器庫／設定）以 Material 3
 *   NavigationBar 切換（規格書 §3.1 原生慣例）；冷啟動落點恆
 *   調音（AppState.appMode 註解的既定語義）。
 * - **豎屏鎖定策略（規格書 §1）**：manifest 不寫死方向，運行時
 *   按目的地切換 requestedOrientation——節拍器／樂器庫／設定
 *   三個標準頁鎖豎屏；調音頁放行傳感器方向，因 TunerScreen 以
 *   寬高比切換佈局，轉橫即進沉浸全屏、轉直回標準佈局。全 App
 *   橫屏唯一合法態仍是調音沉浸全屏，標準頁絕不橫屏渲染。
 * - 麥克風權限在殼層取得（規格書 §2 #20：引擎層不處理權限）：
 *   進調音頁且 autoMicOnEnter 開 → 已授權即自動開麥、未授權
 *   即發起請求；被拒不自動重彈（落調音頁未運行提示態），離開
 *   調音頁停麥。
 * - 主題：Repository 的 themePreference 映射至 ThemePreference；
 *   CUSTOM（自訂背景）2026-12-11 接通（色／圖＋亮度判讀）；
 *   動態取色預設開、設定可關（判讀信號色恆不參與）。
 * - 大屏（2026-12-11 折疊屏批）：最小邊 ≥600dp 改 NavigationRail
 *   ＋四區雙欄／擴展佈局、標準頁放行橫屏；小屏維持底欄＋豎屏
 *   鎖＋調音橫屏沉浸（寬高比路徑保留）。
 * - 導航標籤暫以預設語言 zh-TW 硬編碼；殼層文案入 L10n 字典
 *   待 i18n 線統一處理（各 Screen 內部文案自理）。
 * - 導航圖標為幾何線稿佔位（無 icons 依賴），待設計定稿替換。
 */
class MainActivity : ComponentActivity() {

    private lateinit var graph: AppGraph

    // A 線：已開啟時外部入口（磁貼／小部件／Shortcuts）經 singleTop
    // onNewIntent 送達的待切路由；殼層消費後清回 null。
    private val pendingRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 練習工具：前景運行保持螢幕常亮（設定頁資訊列同義宣稱）。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        // 進程單例圖（2026-12-19 雙實例修復）：Activity 重建只
        // 重新綁定同一 AppGraph／播放引擎，不新建第二套節拍器。
        graph = ServiceGraph.getOrCreate(
            context = applicationContext,
            application = application,
        )
        val startRoute = RouteEntry.routeFrom(intent) ?: Routes.TUNER
        setContent {
            AcousticShell(
                activity = this@MainActivity,
                graph = graph,
                startRoute = startRoute,
                pendingRoute = pendingRoute.value,
                onPendingRouteConsumed = { pendingRoute.value = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        RouteEntry.routeFrom(intent)?.let { pendingRoute.value = it }
    }

    override fun onResume() {
        super.onResume()
        // 前台對帳：節拍器調度殭屍自愈＋引擎殭屍重啟（各實現自理）。
        if (::graph.isInitialized) {
            graph.metronomePlayer.reconcileAfterForeground()
            graph.sharedEngine.engine.reconcileAfterForeground()
        }
    }
}

private object Routes {
    const val TUNER = "tuner"
    const val METRONOME = "metronome"
    const val INSTRUMENTS = "instruments"
    const val SETTINGS = "settings"
}

@Composable
private fun AcousticShell(
    activity: ComponentActivity,
    graph: AppGraph,
    startRoute: String = Routes.TUNER,
    pendingRoute: String? = null,
    onPendingRouteConsumed: () -> Unit = {},
) {
    val appState by graph.repository.state.collectAsStateWithLifecycle()
    val themePreference = when (appState.themePreference) {
        AppTheme.SYSTEM -> ThemePreference.System
        AppTheme.LIGHT -> ThemePreference.Light
        AppTheme.DARK -> ThemePreference.Dark
        AppTheme.PIT -> ThemePreference.Pit
        AppTheme.CUSTOM -> ThemePreference.Custom
    }
    // CUSTOM 背景入參：色票／圖片＋亮度判定（圖片位元組訂閱鏡像流）。
    val bgImageBytes by graph.repository.customBackgroundImageBytes
        .collectAsStateWithLifecycle()
    val customBackground = remember(
        appState.themePreference, appState.bgKind, appState.bgColor, bgImageBytes,
    ) {
        if (appState.themePreference != AppTheme.CUSTOM) {
            null
        } else {
            CustomBackground(
                color = if (appState.bgKind == "color") {
                    AppState.parseHexColor(appState.bgColor)?.let { hex ->
                        Color(
                            red = ((hex shr 16) and 0xFF) / 255f,
                            green = ((hex shr 8) and 0xFF) / 255f,
                            blue = (hex and 0xFF) / 255f,
                        )
                    }
                } else {
                    null
                },
                imageBytes = if (appState.bgKind == "image") bgImageBytes else null,
                isLight = graph.repository.customBackgroundIsLight,
            )
        }
    }
    val windowLayout = rememberAppWindowLayout()

    AcousticReferenceTheme(
        preference = themePreference,
        dynamicColor = appState.dynamicColorEnabled,
        customBackground = customBackground,
    ) {
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route ?: Routes.TUNER

        // appMode 回寫（備份 mode 如實；冷啟動落點仍收斂調音）。
        // A 線：同語義同步外部入口目前模式（磁貼 active／小部件高亮）。
        LaunchedEffect(currentRoute) {
            val mode = if (currentRoute == Routes.METRONOME) AppMode.METRONOME else AppMode.TUNER
            if (graph.repository.state.value.appMode != mode) {
                graph.repository.update { it.copy(appMode = mode) }
            }
            RouteEntry.recordLastRoute(activity, mode.wire)
        }
        // A 線：外部入口直達（已開啟時 onNewIntent 送達）。
        LaunchedEffect(pendingRoute) {
            val target = pendingRoute ?: return@LaunchedEffect
            if (target != currentRoute) {
                navController.navigateTopLevel(target)
            }
            onPendingRouteConsumed()
        }
        // 方向策略：小屏標準頁鎖豎屏、調音放行（沉浸橫屏）；
        // 大屏（折疊展開／平板）全區放行，雙欄佈局承接橫屏。
        LaunchedEffect(currentRoute, windowLayout.isLargeScreen) {
            activity.requestedOrientation = when {
                windowLayout.isLargeScreen ->
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                currentRoute == Routes.TUNER ->
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR
                else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        // 背景層（主題漸層／CUSTOM 色圖）鋪滿全殼，四區共用；
        // Scaffold 透明，導航欄保留 Material 表面色。
        val motion = motionEnabled()
        val navItems = listOf(
            Triple(Routes.TUNER, TunerIcon, L10n.t("调音")),
            Triple(Routes.METRONOME, MetronomeIcon, L10n.t("节拍器")),
            Triple(Routes.INSTRUMENTS, LibraryIcon, L10n.t("乐器库")),
            Triple(Routes.SETTINGS, SettingsIcon, L10n.t("设置")),
        )
        // 玻璃不透明度接線：state.glassOpacity 經 LocalGlassStrength
        // 供 LaurentGlassSurface 缺省強度（顯式傳 strength 處不受影響）。
        CompositionLocalProvider(
            LocalGlassStrength provides GlassStrength(
                AppState.clampGlass(appState.glassOpacity),
            ),
        ) {
        TunerBackground(modifier = Modifier.fillMaxSize()) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (windowLayout.isLargeScreen) {
                    // 大屏：NavigationRail（M3 大屏慣例），底欄讓位雙欄。
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        navItems.forEach { (route, icon, label) ->
                            NavigationRailItem(
                                selected = currentRoute == route,
                                onClick = { navController.navigateTopLevel(route) },
                                icon = { Icon(icon, contentDescription = null) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                Scaffold(
                    modifier = Modifier.weight(1f),
                    containerColor = Color.Transparent,
                    bottomBar = {
                        if (!windowLayout.isLargeScreen) {
                            NavigationBar {
                                navItems.forEach { (route, icon, label) ->
                                    NavigationBarItem(
                                        selected = currentRoute == route,
                                        onClick = { navController.navigateTopLevel(route) },
                                        icon = { Icon(icon, contentDescription = null) },
                                        label = { Text(label) },
                                    )
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    Column(modifier = Modifier.padding(innerPadding)) {
                        // 音頻焦點中斷橫幅（全區共用，調音／節拍器／
                        // Drone 任一受影響都在殼層呈現，不假裝在播）。
                        InterruptionBanner(graph)
                        NavHost(
                            navController = navController,
                            startDestination = startRoute,
                            enterTransition = {
                                if (!motion) EnterTransition.None else {
                                    val from = navItems.indexOfFirst { it.first == initialState.destination.route }
                                    val to = navItems.indexOfFirst { it.first == targetState.destination.route }
                                    fadeIn(tween(185)) + slideInHorizontally(tween(190)) {
                                        to.compareTo(from) * (it / 32)
                                    }
                                }
                            },
                            exitTransition = { if (motion) fadeOut(tween(105)) else ExitTransition.None },
                            modifier = Modifier.weight(1f),
                        ) {
                        composable(Routes.TUNER) {
                            TunerDestination(graph, windowLayout)
                        }
                        composable(Routes.METRONOME) {
                            MetronomeScreen(
                                viewModel = graph.metronomeViewModel,
                                windowLayout = windowLayout,
                            )
                        }
                        composable(Routes.INSTRUMENTS) {
                            InstrumentLibraryScreen(
                                viewModel = graph.instrumentLibraryViewModel,
                                windowLayout = windowLayout,
                                onSelected = { navController.navigateTopLevel(Routes.TUNER) },
                            )
                        }
                        composable(Routes.SETTINGS) {
                            SettingsScreen(
                                viewModel = graph.settingsViewModel,
                                windowLayout = windowLayout,
                            )
                        }
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * 音頻焦點中斷橫幅（Material 3，殼層全區共用）：
 * - 暫時丟失：常駐橫幅說明已暫停、恢復後自動繼續（不帶關閉鈕，
 *   焦點恢復即自行消失）；
 * - 永久丟失：橫幅說明播放已停止，帶關閉鈕（或下一次成功啟動
 *   自動清除，見 SharedAudioEngine）。
 * 文案走 L10n 源串鍵（繁／簡／英已補，其餘語言回退繁體）。
 */
@Composable
private fun InterruptionBanner(graph: AppGraph) {
    val interruption by graph.sharedEngine.interruption.collectAsStateWithLifecycle()
    if (interruption == AudioInterruptionState.None) return
    val paused = interruption == AudioInterruptionState.PausedTransient
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (paused) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        contentColor = if (paused) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onErrorContainer
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(
                text = L10n.t(
                    if (paused) {
                        "音频被其他应用占用，已暂停，恢复后将自动继续"
                    } else {
                        "音频焦点已丢失，播放已停止"
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (!paused) {
                TextButton(onClick = { graph.sharedEngine.dismissInterruptionNotice() }) {
                    Text(L10n.t("关闭"))
                }
            }
        }
    }
}

/** 頂層目的地切換：保留各區返回棧與狀態（Material 3 慣例寫法）。 */
private fun androidx.navigation.NavHostController.navigateTopLevel(route: String) {
    if (currentDestination?.route == route) return
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * 調音目的地：VM 隨調音設定鍵重建（AppGraph 內管理）；顯示模式
 * 雙向同步（設定頁改 → 推送 VM；頁內切換 → 回寫 Repository 落
 * 「模式記憶」）；麥克風權限與自動開麥（見 MainActivity 類註）。
 */
@Composable
private fun TunerDestination(
    graph: AppGraph,
    windowLayout: AppWindowLayout = AppWindowLayout.Compact,
) {
    val appState by graph.repository.state.collectAsStateWithLifecycle()
    val viewModel = remember(appState.tunerSettings, graph.useFakePitchSource) {
        graph.tunerViewModel()
    }

    // Repository → VM：顯示模式（設定頁變更即時生效）。
    LaunchedEffect(viewModel, appState.tunerDisplayMode) {
        viewModel.setDisplayMode(appState.tunerDisplayMode.toFeatureDisplayMode())
    }
    // VM → Repository：頁內切換落盤（等值守衛在 update 前比較）。
    // lifecycle-aware：僅 STARTED 時收集（背景不空轉高頻 uiState）。
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.uiState.collect { ui ->
                val dataMode = ui.displayMode.toDataDisplayMode()
                if (graph.repository.state.value.tunerDisplayMode != dataMode) {
                    graph.repository.update { it.copy(tunerDisplayMode = dataMode) }
                }
            }
        }
    }

    // 麥克風：權限＋自動開麥；離開目的地停麥。
    val context = LocalContext.current
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    // 手動點麥克風鈕觸發的待開麥：授權後即開（不依賴 autoMicOnEnter）。
    var pendingStart by remember { mutableStateOf(false) }
    // 自動開麥的權限請求只發一次，避免回前台撤銷權限後又彈請求。
    var autoPermissionRequested by rememberSaveable { mutableStateOf(false) }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        permissionDenied = !granted
        val shouldStart = pendingStart || graph.repository.state.value.autoMicOnEnter
        pendingStart = false
        if (granted && shouldStart && !viewModel.uiState.value.micActive) {
            viewModel.setMicActive(true)
            graph.maybeRunSelfCalibration()
        }
    }
    // 回前台重查權限（系統設定授權／撤銷後即時反映）。
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                // 回前台發現權限已撤銷且正在收音：停麥回無讀數態。
                if (hasMicPermission) permissionDenied = false
                if (!hasMicPermission && viewModel.uiState.value.micActive) {
                    viewModel.setMicActive(false)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(viewModel, hasMicPermission) {
        if (graph.repository.state.value.autoMicOnEnter) {
            if (hasMicPermission) {
                if (!viewModel.uiState.value.micActive) {
                    viewModel.setMicActive(true)
                    // 自校準觸發點：引擎運行中才有數據（AppGraph 內部
                    // 延遲＋去重＋30 天新鮮度判定）。
                    graph.maybeRunSelfCalibration()
                }
            } else if (!autoPermissionRequested) {
                autoPermissionRequested = true
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.setMicActive(false) }
    }
    // 音頻焦點永久丟失：引擎已停、音高源已自停，同步清 micActive，
    // 調音頁不假裝收音（暫時中斷不關麥，恢復自動續收，殼層橫幅
    // 呈現暫停態）。
    val interruption by graph.sharedEngine.interruption.collectAsStateWithLifecycle()
    LaunchedEffect(interruption, viewModel) {
        if (interruption == AudioInterruptionState.LostPermanent &&
            viewModel.uiState.value.micActive
        ) {
            viewModel.setMicActive(false)
        }
    }

    val engineState by graph.sharedEngine.engine.state.collectAsStateWithLifecycle()
    LaunchedEffect(engineState, viewModel) {
        if (engineState is com.laurent.acousticreference.audio.EngineState.Error &&
            graph.sharedEngine.engine.state.value == engineState && viewModel.uiState.value.micActive
        ) {
            viewModel.setMicActive(false)
            android.widget.Toast.makeText(context, L10n.t("未收到讯号 · 检查麦克风"),
                android.widget.Toast.LENGTH_LONG).show()
        }
    }
    if (permissionDenied && !hasMicPermission) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { permissionDenied = false },
            text = { Text(L10n.t("麦克风权限被拒绝，请到系统设置开启")) },
            confirmButton = {
                TextButton(onClick = {
                    permissionDenied = false
                    val settings = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + context.packageName))
                    try {
                        context.startActivity(settings)
                    } catch (_: android.content.ActivityNotFoundException) {
                        context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
                    }
                }) { Text(L10n.t("前往设置")) }
            },
            dismissButton = {
                TextButton(onClick = { permissionDenied = false }) { Text(L10n.t("取消")) }
            },
        )
    }
    TunerScreen(
        viewModel = viewModel,
        windowLayout = windowLayout,
        onMicToggle = {
            when {
                viewModel.uiState.value.micActive -> viewModel.setMicActive(false)
                hasMicPermission -> {
                    viewModel.setMicActive(true)
                    graph.maybeRunSelfCalibration()
                }
                else -> {
                    pendingStart = true
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
    )
}

// MARK: - 導航圖標

private fun lineIcon(name: String, builder: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round,
            strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
            pathBuilder = builder,
        )
    }.build()

/** 錶盤：半圓弧＋指針。 */
private val TunerIcon: ImageVector = lineIcon("Tuner") {
    moveTo(4f, 17f)
    arcTo(8f, 8f, 0f, false, true, 20f, 17f)
    moveTo(12f, 17f)
    lineTo(16.5f, 10.5f)
    moveTo(12f, 5f)
    lineTo(12f, 6.5f)
    moveTo(4f, 8f)
    lineTo(5f, 9f)
}

/** 節拍器：梯形機身＋擺桿。 */
private val MetronomeIcon: ImageVector = lineIcon("Metronome") {
    moveTo(9f, 3f)
    lineTo(15f, 3f)
    lineTo(19f, 21f)
    lineTo(5f, 21f)
    close()
    moveTo(12f, 19f)
    lineTo(16f, 7f)
}

private val LibraryIcon = Icons.Outlined.LibraryMusic
private val SettingsIcon = Icons.Outlined.Settings
