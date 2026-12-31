package com.laurent.acousticreference.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/** 會話使用者（與 iOS AudioSessionCoordinator.User 逐項對應）。 */
enum class SessionUser {
    TUNER,
    METRONOME,
    DRONE,
}

/** 路由變化的大類（供會話層決定是否重建流）。 */
enum class RouteKind {
    WIRED,
    BLUETOOTH,
    USB,
    BUILTIN,
    OTHER,
}

/**
 * 會話事件（主線程回調）。語義對照 iOS：
 * - [onInterruptionBegan]：中斷開始（來電、其他 App 搶佔）→ 引擎暫停；
 * - [onInterruptionEnded]：中斷結束 → 嘗試恢復（iOS 不以 shouldResume
 *   為門，調音是用戶主動開啟的監測，結束即恢復；恢復失敗由上層落回
 *   停止態並呈現錯誤，不靜默）；
 * - [onPermanentFocusLoss]：焦點永久喪失 → 停止；
 * - [onRouteChanged]：音頻設備增減（耳機／藍牙／USB 插拔）→ 流重建。
 *   已做 750ms 去抖（與 iOS 配置變更自愈同值，忽略自致抖動）。
 */
interface SessionEvents {
    fun onInterruptionBegan()
    fun onInterruptionEnded()
    fun onPermanentFocusLoss()
    fun onRouteChanged(kind: RouteKind)
}

/**
 * 音頻會話管理：焦點申請／釋放、使用者登記（acquire/release 引用計數）、
 * 路由變化監聽。是 iOS AudioSessionCoordinator＋AVAudioSession 觀察者
 * 的安卓對應物：
 * - 只有最後一個使用者退出才放棄焦點（避免一方停機誤殺另一方，
 *   與 iOS「最後退出者才 setActive(false)」同義）；
 * - 型態裁決（錄音型／播放型）在安卓以焦點屬性表達：有 TUNER 在場
 *   時保持錄音焦點，僅播放使用者時維持同一焦點不重設（安卓無
 *   category 概念，避免無謂重配置，比照 iOS applyProfile 的
 *   「與現況相同則不重設」）。
 *
 * 全部方法在主線程呼叫（回調經主線程 Handler 派發）。
 */
class AudioSessionManager(
    context: Context,
    private val events: SessionEvents,
) {

    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val activeUsers = mutableSetOf<SessionUser>()
    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false
    private var interrupted = false
    private var listening = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                interrupted = false
                // 焦點已永久喪失：focusHeld 必須同步清零，否則上層
                // 誤判仍持有焦點（假播放的來源之一）。
                focusHeld = false
                events.onPermanentFocusLoss()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // 調音不接受 duck（電平被壓低即測量失真）：一律按暫停處理。
                if (!interrupted) {
                    interrupted = true
                    events.onInterruptionBegan()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusHeld = true
                if (interrupted) {
                    interrupted = false
                    events.onInterruptionEnded()
                }
            }
        }
    }

    private var pendingRouteKind: RouteKind? = null
    private val routeDebounce = Runnable {
        val kind = pendingRouteKind
        pendingRouteKind = null
        if (kind != null && listening) events.onRouteChanged(kind)
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            classify(addedDevices)?.let { scheduleRouteChanged(it) }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            classify(removedDevices)?.let { scheduleRouteChanged(it) }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                scheduleRouteChanged(RouteKind.WIRED)
            }
        }
    }

    /**
     * 登記使用者；第一個使用者觸發焦點申請。
     * 回傳 false 表示焦點申請被拒（上層不得啟動引擎）。
     */
    fun acquire(user: SessionUser): Boolean {
        val wasEmpty = activeUsers.isEmpty()
        activeUsers.add(user)
        if (wasEmpty) {
            if (!requestFocus()) {
                activeUsers.remove(user)
                return false
            }
            startListening()
        }
        return true
    }

    /**
     * 註銷使用者；回傳 true 表示已無任何使用者（焦點已放棄，
     * 對應 iOS release 回傳 true 時呼叫方停用 session）。
     */
    fun release(user: SessionUser): Boolean {
        activeUsers.remove(user)
        if (activeUsers.isNotEmpty()) return false
        stopListening()
        abandonFocus()
        return true
    }

    fun isActive(user: SessionUser): Boolean = user in activeUsers

    /** 目前是否處於暫時中斷（焦點被搶／延遲授予待發）。上層啟動時據此入暫停態而非假播放。 */
    val isInterrupted: Boolean get() = interrupted

    /** 目前是否實際持有焦點（永久丟失／放棄後為 false）。 */
    val isFocusHeld: Boolean get() = focusHeld

    private fun requestFocus(): Boolean {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
            .setWillPauseWhenDucked(false)
            // 接受延遲授予：來電等場景下申請回 DELAYED，焦點空出
            // 時經 AUDIOFOCUS_GAIN 送達；不設此旗標則直接 FAILED。
            .setAcceptsDelayedFocusGain(true)
            .build()
        focusRequest = request
        return when (audioManager.requestAudioFocus(request)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                focusHeld = true
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                // 焦點待發：登記為中斷暫停態，acquire 視為成功，
                // 上層以 isInterrupted 入暫停、GAIN 到達自動恢復。
                // 舊實作把 DELAYED 當拒絕且不放棄請求，之後 GAIN
                // 到達無人接收、focusHeld 與系統實際持有脫節。
                focusHeld = false
                interrupted = true
                true
            }
            else -> {
                focusHeld = false
                focusRequest = null
                false
            }
        }
    }

    private fun abandonFocus() {
        val request = focusRequest ?: return
        audioManager.abandonAudioFocusRequest(request)
        focusRequest = null
        focusHeld = false
        interrupted = false
    }

    private fun startListening() {
        if (listening) return
        listening = true
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        appContext.registerReceiver(
            becomingNoisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
        )
    }

    private fun stopListening() {
        if (!listening) return
        listening = false
        mainHandler.removeCallbacks(routeDebounce)
        pendingRouteKind = null
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        runCatching { appContext.unregisterReceiver(becomingNoisyReceiver) }
    }

    private fun scheduleRouteChanged(kind: RouteKind) {
        pendingRouteKind = kind
        mainHandler.removeCallbacks(routeDebounce)
        mainHandler.postDelayed(routeDebounce, ROUTE_DEBOUNCE_MS)
    }

    private fun classify(devices: Array<out AudioDeviceInfo>): RouteKind? {
        var fallback: RouteKind? = null
        for (device in devices) {
            // 只關心輸出／輸入的實體路由設備；忽略僅供效果的類型。
            when (device.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> return RouteKind.WIRED
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER -> return RouteKind.BLUETOOTH
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_ACCESSORY -> return RouteKind.USB
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> fallback = RouteKind.BUILTIN
                else -> Unit // Keep scanning for a physical device before falling back to OTHER.
            }
        }
        return fallback ?: RouteKind.OTHER.takeIf { devices.isNotEmpty() }
    }

    companion object {
        /** 路由重建去抖（毫秒），與 iOS 配置變更自愈的 0.75s 同值。 */
        const val ROUTE_DEBOUNCE_MS = 750L
    }
}
