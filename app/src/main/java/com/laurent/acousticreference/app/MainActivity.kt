package com.laurent.acousticreference.app

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.laurent.acousticreference.data.AppMode
import com.laurent.acousticreference.data.AppTheme
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.feature.instruments.InstrumentLibraryScreen
import com.laurent.acousticreference.feature.metronome.MetronomeScreen
import com.laurent.acousticreference.feature.settings.SettingsScreen
import com.laurent.acousticreference.feature.tuner.TunerScreen
import com.laurent.acousticreference.ui.theme.AcousticReferenceTheme
import com.laurent.acousticreference.ui.theme.ThemePreference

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
 *   CUSTOM（自訂背景）暫映射 System——Theme.kt 尚未消費自訂
 *   背景 token，列未決問題。
 * - 導航標籤暫以預設語言 zh-TW 硬編碼；殼層文案入 L10n 字典
 *   待 i18n 線統一處理（各 Screen 內部文案自理）。
 * - 導航圖標為幾何線稿佔位（無 icons 依賴），待設計定稿替換。
 */
class MainActivity : ComponentActivity() {

    private lateinit var graph: AppGraph

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        graph = AppGraph(
            context = applicationContext,
            application = application,
            scope = lifecycleScope,
        )
        val startRoute = intent?.getStringExtra("route")
            ?.takeIf { it in setOf(Routes.TUNER, Routes.METRONOME) } ?: Routes.TUNER
        setContent {
            AcousticShell(graph, startRoute)
        }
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
private fun AcousticShell(graph: AppGraph, startRoute: String = Routes.TUNER) {
    val appState by graph.repository.state.collectAsState()
    val themePreference = when (appState.themePreference) {
        AppTheme.SYSTEM -> ThemePreference.System
        AppTheme.LIGHT -> ThemePreference.Light
        AppTheme.DARK -> ThemePreference.Dark
        AppTheme.PIT -> ThemePreference.Pit
        AppTheme.CUSTOM -> ThemePreference.System // 自訂背景未接 Theme，見類註
    }

    AcousticReferenceTheme(preference = themePreference) {
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route ?: Routes.TUNER

        // 豎屏鎖定策略（殼層定版，見類註）。
        val activity = LocalContext.current as? ComponentActivity
        // appMode 回寫（備份 mode 如實；冷啟動落點仍收斂調音）。
        LaunchedEffect(currentRoute) {
            val mode = if (currentRoute == Routes.METRONOME) AppMode.METRONOME else AppMode.TUNER
            if (graph.repository.state.value.appMode != mode) {
                graph.repository.update { it.copy(appMode = mode) }
            }
        }
        LaunchedEffect(currentRoute) {
            activity?.requestedOrientation = if (currentRoute == Routes.TUNER) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        Scaffold(
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentRoute == Routes.TUNER,
                        onClick = { navController.navigateTopLevel(Routes.TUNER) },
                        icon = { Icon(TunerIcon, contentDescription = null) },
                        label = { Text(L10n.t("调音")) },
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.METRONOME,
                        onClick = { navController.navigateTopLevel(Routes.METRONOME) },
                        icon = { Icon(MetronomeIcon, contentDescription = null) },
                        label = { Text(L10n.t("节拍器")) },
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.INSTRUMENTS,
                        onClick = { navController.navigateTopLevel(Routes.INSTRUMENTS) },
                        icon = { Icon(LibraryIcon, contentDescription = null) },
                        label = { Text("樂器庫") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.SETTINGS,
                        onClick = { navController.navigateTopLevel(Routes.SETTINGS) },
                        icon = { Icon(SettingsIcon, contentDescription = null) },
                        label = { Text(L10n.t("设置")) },
                    )
                }
            },
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = startRoute,
                modifier = Modifier.padding(innerPadding),
            ) {
                composable(Routes.TUNER) { TunerDestination(graph) }
                composable(Routes.METRONOME) {
                    MetronomeScreen(viewModel = graph.metronomeViewModel)
                }
                composable(Routes.INSTRUMENTS) {
                    InstrumentLibraryScreen(viewModel = graph.instrumentLibraryViewModel)
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(viewModel = graph.settingsViewModel)
                }
            }
        }
    }
}

/** 頂層目的地切換：保留各區返回棧與狀態（Material 3 慣例寫法）。 */
private fun androidx.navigation.NavHostController.navigateTopLevel(route: String) {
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
private fun TunerDestination(graph: AppGraph) {
    val appState by graph.repository.state.collectAsState()
    val viewModel = remember(appState.tunerSettings, graph.useFakePitchSource) {
        graph.tunerViewModel()
    }

    // Repository → VM：顯示模式（設定頁變更即時生效）。
    LaunchedEffect(viewModel, appState.tunerDisplayMode) {
        viewModel.setDisplayMode(appState.tunerDisplayMode.toFeatureDisplayMode())
    }
    // VM → Repository：頁內切換落盤（等值守衛在 update 前比較）。
    LaunchedEffect(viewModel) {
        viewModel.uiState.collect { ui ->
            val dataMode = ui.displayMode.toDataDisplayMode()
            if (graph.repository.state.value.tunerDisplayMode != dataMode) {
                graph.repository.update { it.copy(tunerDisplayMode = dataMode) }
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
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (granted && graph.repository.state.value.autoMicOnEnter) {
            viewModel.setMicActive(true)
        }
    }
    // 回前台重查權限（系統設定授權／撤銷後即時反映）。
    val activity = context as? ComponentActivity
    DisposableEffect(activity) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(viewModel, hasMicPermission) {
        if (graph.repository.state.value.autoMicOnEnter) {
            if (hasMicPermission) {
                viewModel.setMicActive(true)
            } else {
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.setMicActive(false) }
    }

    TunerScreen(viewModel = viewModel)
}

// MARK: - 導航圖標（幾何線稿佔位，待設計定稿）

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
            strokeLineWidth = 2f,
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
    lineTo(16.5f, 9.5f)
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

/** 樂器庫：三行清單。 */
private val LibraryIcon: ImageVector = lineIcon("Library") {
    moveTo(5f, 7f)
    lineTo(19f, 7f)
    moveTo(5f, 12f)
    lineTo(19f, 12f)
    moveTo(5f, 17f)
    lineTo(19f, 17f)
}

/** 設定：外圓＋內點。 */
private val SettingsIcon: ImageVector = lineIcon("Settings") {
    moveTo(12f, 5f)
    arcTo(7f, 7f, 0f, false, true, 12f, 19f)
    arcTo(7f, 7f, 0f, false, true, 12f, 5f)
    moveTo(12f, 10.5f)
    arcTo(1.5f, 1.5f, 0f, false, true, 12f, 13.5f)
    arcTo(1.5f, 1.5f, 0f, false, true, 12f, 10.5f)
}
