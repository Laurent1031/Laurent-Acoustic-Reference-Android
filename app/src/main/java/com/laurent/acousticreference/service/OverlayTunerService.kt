package com.laurent.acousticreference.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.laurent.acousticreference.app.MainActivity
import com.laurent.acousticreference.app.toFeatureTemperament
import com.laurent.acousticreference.audio.AudioInterruptionState
import com.laurent.acousticreference.audio.EnginePitchSource
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.data.TunerSettings
import com.laurent.acousticreference.feature.tuner.FakePitchSource
import com.laurent.acousticreference.feature.tuner.PitchReading
import com.laurent.acousticreference.feature.tuner.PitchSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * B 線（2026-12-11）：懸浮窗調音（安卓獨有項）。
 *
 * 實現選型（任務書二選一）：**原生 View**，不用 ComposeView。
 * 理由：懸浮窗宿主是 Service，無 Activity 的 LifecycleOwner／
 * SavedStateRegistryOwner／ViewModelStoreOwner，ComposeView 需
 * 自建三者並手動驅動生命週期事件，複雜度與洩漏風險都高；
 * 懸浮窗內容僅音名／音分／頻率三讀數＋音分條＋關閉鈕，原生
 * View 足夠且拖動以 WindowManager.LayoutParams 直改最直接。
 * 視覺走深色半透明圓角卡（與調音頁深色玻璃同調的簡化版，
 * 不引玻璃管線進懸浮窗）。
 *
 * 權限與規範：
 * - SYSTEM_ALERT_WINDOW 已在 manifest 宣告；運行時以
 *   [Settings.canDrawOverlays] 檢查、[overlayPermissionIntent]
 *   跳系統授權頁（流程在設定頁 B 線卡片，本服務啟動時再驗
 *   一次，防授權被撤後殘留啟動）。
 * - 前台服務類型 microphone（manifest foregroundServiceType=
 *   "microphone"，權限 FOREGROUND_SERVICE_MICROPHONE 已宣告）：
 *   Android 14+ 要求啟動時 RECORD_AUDIO 已授權，否則
 *   startForeground 拋 SecurityException——設定頁流程先要麥克
 *   風權限再開懸浮窗；本服務仍捕捉該例外並自停（不留假運行）。
 *   FOREGROUND_SERVICE_TYPE_MICROPHONE 常量 API 30 起，API 29
 *   走兩參數 startForeground（該版無 microphone 類型概念）。
 * - 啟動時機：設定頁前台操作觸發，合 Android 12+ 前台服務
 *   後台啟動限制與 Android 14 麥克風 while-in-use 限制。
 *
 * 引擎共用（不重複開麥）：
 * - 音高源為 EnginePitchSource，建在 ServiceGraph.graph 的
 *   sharedEngine 之上，走既有租約制：與主調音頁同開時共用
 *   同一引擎同一麥克風流，任一方 stop 只釋放自己的租約。
 * - 參數（A4／阻尼／律制／主音／容差）取 Repository 現行
 *   TunerSettings，與調音頁同源；設定變更時經 distinct 收集
 *   重建音高源即時跟隨（定版參數本身不動，只讀現值）。
 * - useFakePitchSource 預覽模式下改用 FakePitchSource，不開麥。
 *
 * 交互：整卡拖動（觸摸位移直改 LayoutParams 並 updateViewLayout，
 * 鉗制於螢幕內）；右上 ✕ 關閉；通知亦有關閉動作。START_NOT_STICKY。
 */
class OverlayTunerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var noteView: TextView? = null
    private var centsView: TextView? = null
    private var frequencyView: TextView? = null
    private var centsBar: CentsBarView? = null

    private var pitchSource: PitchSource? = null
    private var readingsJob: Job? = null
    private var settingsJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 先履行 startForegroundService 時限義務，再處理動作。
        ServiceNotifications.ensureChannels(this)
        try {
            startForegroundWithType()
        } catch (e: SecurityException) {
            // Android 14+：RECORD_AUDIO 未授權時 microphone 類型
            // 前台服務被拒——自停並如實反映未運行。
            _isRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_CLOSE) {
            shutdown()
            return START_NOT_STICKY
        }

        val graph = ServiceGraph.graph
        if (graph == null || !canDrawOverlays(this)) {
            shutdown()
            return START_NOT_STICKY
        }

        if (rootView == null) {
            if (!attachWindow()) {
                shutdown()
                return START_NOT_STICKY
            }
            startPitchPipeline()
        }
        _isRunning.value = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        teardownWindowAndSource()
        scope.cancel()
        _isRunning.value = false
        super.onDestroy()
    }

    // MARK: - 前台服務與通知

    private fun startForegroundWithType() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                ServiceNotifications.ID_OVERLAY,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(ServiceNotifications.ID_OVERLAY, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val closeIntent = PendingIntent.getService(
            this,
            REQUEST_CLOSE,
            Intent(this, OverlayTunerService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, ServiceNotifications.CHANNEL_OVERLAY)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(L10n.t("悬浮窗调音"))
            .setContentText(L10n.t("正在其他应用上方显示音高"))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                L10n.t("关闭"),
                closeIntent,
            )
            .build()
    }

    // MARK: - 懸浮窗本體（原生 View）

    private fun attachWindow(): Boolean {
        val manager = getSystemService(WindowManager::class.java) ?: return false
        windowManager = manager

        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(225, 18, 20, 26))
                setStroke(dp(1), Color.argb(90, 255, 255, 255))
            }
        }

        // 頂行：標題＋關閉鈕。
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = L10n.t("悬浮窗调音")
            setTextColor(Color.argb(190, 255, 255, 255))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            // 觸控目標最小 48dp（原 padding 後僅約 26dp 高）。
            minWidth = dp(48)
            minHeight = dp(48)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(2), dp(2))
            contentDescription = L10n.t("关闭")
            setOnClickListener { shutdown() }
        }
        header.addView(title)
        header.addView(close)
        root.addView(header)

        noteView = TextView(this).apply {
            text = "—"
            setTextColor(Color.WHITE)
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(noteView)

        centsView = TextView(this).apply {
            text = "—"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(centsView)

        centsBar = CentsBarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(168), dp(22)).apply {
                topMargin = dp(4)
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        root.addView(centsBar)

        frequencyView = TextView(this).apply {
            text = ""
            setTextColor(Color.argb(170, 255, 255, 255))
            textSize = 12f
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(frequencyView)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(96)
        }
        layoutParams = params
        installDrag(root, params)

        return try {
            manager.addView(root, params)
            rootView = root
            true
        } catch (e: Exception) {
            // 授權競態撤銷等：BadTokenException／SecurityException。
            rootView = null
            false
        }
    }

    /**
     * 螢幕旋轉／尺寸變更後把窗口重鉗制回螢幕內（原位置在新尺寸下
     * 可能整卡落在畫面外）。post 到下一幀，待新尺寸量測完成再算。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = rootView ?: return
        val params = layoutParams ?: return
        view.post {
            clampToScreen(view, params)
            runCatching { windowManager?.updateViewLayout(view, params) }
        }
    }

    /** 把窗口位置鉗制於螢幕範圍內（拖動與旋轉共用）。 */
    private fun clampToScreen(view: View, params: WindowManager.LayoutParams) {
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
    }

    /** 整卡拖動：位移直改 LayoutParams，鉗制於螢幕範圍內。關閉鈕自消費觸摸，不觸發拖動。 */
    private fun installDrag(root: View, params: WindowManager.LayoutParams) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        val touchSlop = android.view.ViewConfiguration.get(root.context).scaledTouchSlop
        var dragging = false
        root.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && kotlin.math.hypot(event.rawX - downRawX, event.rawY - downRawY) <= touchSlop) {
                        return@setOnTouchListener true
                    }
                    dragging = true
                    params.x = startX + (event.rawX - downRawX).toInt()
                    params.y = startY + (event.rawY - downRawY).toInt()
                    clampToScreen(view, params)
                    runCatching { windowManager?.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    // MARK: - 音高管線（共用引擎租約）

    private fun startPitchPipeline() {
        val graph = ServiceGraph.graph ?: return
        // 音頻焦點永久丟失：引擎已停、音高源已自停，懸浮窗自關
        // 不留假運行（暫時中斷不關，讀數斷供呈現 —，恢復自動續上）。
        // drop(1) 跳過 StateFlow 初始重播：上一輪 LostPermanent
        // 提示未清時重開懸浮窗，音高源啟動會自癒引擎並清提示，
        // 不得被舊狀態瞬間關閉。
        scope.launch {
            graph.sharedEngine.interruption.drop(1).collect { state ->
                if (state == AudioInterruptionState.LostPermanent) shutdown()
            }
        }
        settingsJob = scope.launch {
            graph.repository.state
                .map { it.tunerSettings }
                .distinctUntilChanged()
                .collect { settings -> restartPitchSource(settings) }
        }
    }

    private fun releasePitchSource() {
        val previous = pitchSource
        pitchSource = null
        if (previous is EnginePitchSource) previous.dispose() else previous?.stop()
    }

    private fun restartPitchSource(settings: TunerSettings) {
        val graph = ServiceGraph.graph ?: return
        readingsJob?.cancel()
        releasePitchSource()

        val source: PitchSource = if (graph.useFakePitchSource) {
            FakePitchSource(scope, settings.a4, settings.toleranceCents)
        } else {
            EnginePitchSource(
                shared = graph.sharedEngine,
                scope = scope,
                a4 = settings.a4,
                damping = settings.damping,
                temperament = settings.temperament.toFeatureTemperament(),
                justTonicPc = settings.justTonicPc,
                toleranceCents = settings.toleranceCents,
            )
        }
        pitchSource = source
        readingsJob = scope.launch {
            source.readings.collect { reading -> renderReading(reading) }
        }
        source.start()
    }

    private fun renderReading(reading: PitchReading?) {
        val frequency = reading?.frequency
        val targetMidi = reading?.targetMidi
        if (reading == null || frequency == null || targetMidi == null) {
            noteView?.text = "—"
            centsView?.text = "—"
            noteView?.setTextColor(Color.WHITE)
            centsView?.setTextColor(Color.WHITE)
            frequencyView?.text = ""
            centsBar?.update(cents = null, inTune = false)
            return
        }
        val noteName = NOTE_NAMES_PC[((targetMidi % 12) + 12) % 12]
        val octave = targetMidi / 12 - 1
        noteView?.text = "$noteName$octave"
        val cents = reading.cents
        centsView?.text = formatCents(cents)
        val accent = if (reading.isInTune) COLOR_IN_TUNE else Color.WHITE
        centsView?.setTextColor(accent)
        noteView?.setTextColor(accent)
        frequencyView?.text = String.format(Locale.US, "%.1f Hz", frequency)
        centsBar?.update(cents = cents, inTune = reading.isInTune)
    }

    /**
     * 音分文字與主頁一致（TunerViewModel.formatCents 同式）：一位
     * 小數、正數帶 +、零不帶號且不出現 -0.0、尾綴 " ¢"；無訊號 "—"。
     */
    private fun formatCents(cents: Double): String {
        val r = round(cents * 10) / 10
        val rounded = if (r == 0.0) 0.0 else r
        val body = String.format(Locale.US, "%.1f", rounded)
        return (if (rounded > 0) "+$body" else body) + " ¢"
    }

    // MARK: - 收尾

    private fun shutdown() {
        teardownWindowAndSource()
        stopForeground(STOP_FOREGROUND_REMOVE)
        _isRunning.value = false
        stopSelf()
    }

    private fun teardownWindowAndSource() {
        settingsJob?.cancel()
        settingsJob = null
        readingsJob?.cancel()
        readingsJob = null
        releasePitchSource()
        rootView?.let { view -> runCatching { windowManager?.removeView(view) } }
        rootView = null
        layoutParams = null
    }

    /** 音分條：−50…+50¢ 軌道、中央準音刻度、針點（準音綠、其餘白）。 */
    private class CentsBarView(context: Context) : View(context) {

        private var cents: Double? = null
        private var inTune: Boolean = false

        // 線寬與內距以 dp 換算（原寫死 px，高密度螢幕上過細／過窄）。
        private val density: Float = resources.displayMetrics.density

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(80, 255, 255, 255)
            strokeWidth = 3f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 255, 255, 255)
            strokeWidth = 3f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        fun update(cents: Double?, inTune: Boolean) {
            if (this.cents == cents && this.inTune == inTune) return
            this.cents = cents
            this.inTune = inTune
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val centerY = height / 2f
            val pad = 8f * density
            val left = pad
            val right = width - pad
            val centerX = width / 2f
            canvas.drawLine(left, centerY, right, centerY, trackPaint)
            canvas.drawLine(centerX, centerY - height * 0.32f, centerX, centerY + height * 0.32f, centerPaint)
            val value = cents ?: return
            val fraction = (value.coerceIn(-50.0, 50.0) / 50.0).toFloat()
            val needleX = centerX + fraction * (right - centerX)
            needlePaint.color = if (inTune) COLOR_IN_TUNE else Color.WHITE
            canvas.drawCircle(needleX, centerY, height * 0.30f, needlePaint)
            // 偏離越大針點越淡，給「接近中」的視覺梯度（不改判準）。
            if (!inTune && abs(value) > 25.0) {
                needlePaint.color = Color.argb(160, 255, 255, 255)
                canvas.drawCircle(needleX, centerY, height * 0.30f, needlePaint)
            }
        }
    }

    companion object {
        const val ACTION_CLOSE = "com.laurent.acousticreference.action.OVERLAY_CLOSE"

        private const val REQUEST_OPEN_APP = 2200
        private const val REQUEST_CLOSE = 2201

        /** 準音綠（與調音頁入容差變綠同義）。 */
        private val COLOR_IN_TUNE: Int = Color.rgb(48, 209, 88)

        /** 音名表（與 SettingsScreen NOTE_NAMES_PC 同值）。 */
        private val NOTE_NAMES_PC =
            listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

        private val _isRunning = MutableStateFlow(false)

        /** 懸浮窗運行狀態（設定頁開關訂閱；服務自停時同步回落）。 */
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        /** 是否已獲「顯示在其他應用上方」授權。 */
        fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

        /** 是否已獲麥克風授權（microphone 前台服務與引擎採集前提）。 */
        fun hasMicPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

        /** 跳轉系統懸浮窗授權頁（指定本 App 包名）。 */
        fun overlayPermissionIntent(context: Context): Intent =
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )

        /**
         * 啟動懸浮窗（呼叫端須先確認 overlay＋麥克風授權，見
         * 設定頁流程）。後台違規啟動例外吞下回 false。
         */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, OverlayTunerService::class.java),
            )
            true
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
            ) {
                false
            } else {
                throw e
            }
        }

        /** 關閉懸浮窗（設定頁開關呼叫；未運行時為 no-op）。 */
        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayTunerService::class.java))
            _isRunning.value = false
        }
    }
}
