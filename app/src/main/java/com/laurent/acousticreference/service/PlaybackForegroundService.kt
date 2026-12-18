package com.laurent.acousticreference.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.laurent.acousticreference.app.MainActivity
import com.laurent.acousticreference.data.L10n
import java.util.Locale

/**
 * B 線（2026-12-11）：節拍器／Drone 背景播放的前台服務＋通知控制。
 *
 * 規範面（Android 14+／targetSdk 35）：
 * - manifest 宣告 foregroundServiceType="mediaPlayback"（見
 *   AndroidManifest B 線段落）；權限 FOREGROUND_SERVICE 與
 *   FOREGROUND_SERVICE_MEDIA_PLAYBACK 已在 manifest 宣告。
 * - startForeground 帶 ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
 *   （三參數版 API 29 起，minSdk 29 直用）。
 * - POST_NOTIFICATIONS 運行時授權流程在設定頁 B 線卡片；未授權
 *   時服務照常運行，通知僅出現在系統前台服務管理入口。
 * - 啟動時機合規：僅由 AppGraph 播放橋樑在「使用者已於前台按下
 *   播放」後拉起（startForegroundService 的後台啟動限制不觸發）；
 *   通知動作只送回本服務自身，不從後台新建前台服務。
 *
 * 接線面：
 * - 本服務不持有播放邏輯：狀態讀 ServiceGraph.graph 的
 *   metronomePlayer.isPlaying／dronePlayer.state／節拍器 BPM；
 *   控制動作直呼同一實例的 start／stop（與 UI 同一真源）。
 * - 存亡由 AppGraph 橋樑裁決：任一播放中 → [start]（刷新通知），
 *   皆停 → [stop]。通知動作改完播放狀態後，本服務先就地刷新／
 *   自停，橋樑的後續 [start]／[stop] 為冪等重申。
 * - Drone 無「通知內啟動」動作：其啟動需音色＋目標頻率（調音側
 *   按 A4／律制算好，見 DronePlayer 契約），且 Drone UI 尚未
 *   接線，不在此臆造頻率；節拍器啟動無參數，故提供播放／停止
 *   切換（Drone 播放中可由通知起節拍器，反之不可）。
 *
 * START_NOT_STICKY：進程被回收即整體結束，不留無圖孤兒服務
 * （見 ServiceGraph 類註）。
 */
class PlaybackForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService 的時限義務：先掛前台＋通知，
        // 再處理動作（即使隨即自停也先履行，避免
        // ForegroundServiceDidNotStartInTimeException）。
        ServiceNotifications.ensureChannels(this)
        startForeground(
            ServiceNotifications.ID_PLAYBACK,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )

        val graph = ServiceGraph.graph
        if (graph == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_TOGGLE_METRONOME -> {
                if (graph.metronomePlayer.isPlaying.value) {
                    graph.metronomePlayer.stop()
                } else {
                    graph.metronomePlayer.start()
                }
            }
            ACTION_STOP_DRONE -> graph.dronePlayer.stop()
            ACTION_STOP_ALL -> {
                graph.metronomePlayer.stop()
                graph.dronePlayer.stop()
            }
            // ACTION_REFRESH／null：僅刷新通知（下方統一處理）。
        }

        val anyPlaying = graph.metronomePlayer.isPlaying.value ||
            graph.dronePlayer.state.value.isPlaying
        if (anyPlaying) {
            // 以最新狀態重掛通知（動作可能已改播放組合）。
            startForeground(
                ServiceNotifications.ID_PLAYBACK,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val graph = ServiceGraph.graph
        val metronomePlaying = graph?.metronomePlayer?.isPlaying?.value == true
        val droneState = graph?.dronePlayer?.state?.value
        val dronePlaying = droneState?.isPlaying == true

        val lines = ArrayList<String>()
        if (metronomePlaying) {
            val bpm = graph?.metronomeViewModel?.state?.value?.settings?.bpm
            var line = if (bpm != null) {
                "${L10n.t("节拍器")} · $bpm BPM"
            } else {
                L10n.t("节拍器")
            }
            // 焦點中斷暫停中：通知如實呈現暫停，不假裝在播
            // （橋樑快照含暫停欄，狀態變化即刷新本通知）。
            if (graph?.metronomePlayer?.isPausedByInterruption?.value == true) {
                line += " · ${L10n.t("音频被其他应用占用，已暂停，恢复后将自动继续")}"
            }
            lines += line
        }
        if (dronePlaying && droneState != null) {
            var line = "Drone · ${L10n.t(droneState.timbre.sourceName)} · " +
                String.format(Locale.US, "%.1f Hz", droneState.frequencyHz)
            if (droneState.isPausedByInterruption) {
                line += " · ${L10n.t("音频被其他应用占用，已暂停，恢复后将自动继续")}"
            }
            lines += line
        }
        val contentText = if (lines.isEmpty()) {
            L10n.t("正在播放")
        } else {
            lines.joinToString("　")
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, ServiceNotifications.CHANNEL_PLAYBACK)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("LAURENT · Acoustic Reference")
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        // 動作（至多三個，系統上限）：節拍器播放／停止切換、
        // Drone 停止（播放中才出現）、全部停止。
        builder.addAction(
            if (metronomePlaying) {
                android.R.drawable.ic_media_pause
            } else {
                android.R.drawable.ic_media_play
            },
            if (metronomePlaying) {
                "${L10n.t("节拍器")} · ${L10n.t("停止")}"
            } else {
                "${L10n.t("节拍器")} · ${L10n.t("播放")}"
            },
            servicePendingIntent(ACTION_TOGGLE_METRONOME, REQUEST_TOGGLE_METRONOME),
        )
        if (dronePlaying) {
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "Drone · ${L10n.t("停止")}",
                servicePendingIntent(ACTION_STOP_DRONE, REQUEST_STOP_DRONE),
            )
        }
        builder.addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            L10n.t("全部停止"),
            servicePendingIntent(ACTION_STOP_ALL, REQUEST_STOP_ALL),
        )
        return builder.build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, PlaybackForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        const val ACTION_REFRESH = "com.laurent.acousticreference.action.PLAYBACK_REFRESH"
        const val ACTION_TOGGLE_METRONOME =
            "com.laurent.acousticreference.action.PLAYBACK_TOGGLE_METRONOME"
        const val ACTION_STOP_DRONE = "com.laurent.acousticreference.action.PLAYBACK_STOP_DRONE"
        const val ACTION_STOP_ALL = "com.laurent.acousticreference.action.PLAYBACK_STOP_ALL"

        private const val REQUEST_OPEN_APP = 2100
        private const val REQUEST_TOGGLE_METRONOME = 2101
        private const val REQUEST_STOP_DRONE = 2102
        private const val REQUEST_STOP_ALL = 2103

        /**
         * 拉起／刷新前台服務（AppGraph 播放橋樑呼叫）。
         * 呼叫端須確保處於可啟動前台服務的時機（使用者前台操作
         * 觸發播放之後）；後台違規啟動會拋
         * ForegroundServiceStartNotAllowedException（API 31+），
         * 此處吞下並回 false——播放本體不受影響，僅無前台保活，
         * 不讓例外打斷橋樑收集器。
         */
        fun start(context: Context): Boolean {
            val intent = Intent(context, PlaybackForegroundService::class.java)
                .setAction(ACTION_REFRESH)
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                // 含 API 31+ 的 ForegroundServiceStartNotAllowedException
                // （其型別 API 31 起才存在，不直接引用以保 minSdk 29 編譯面）。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e.javaClass.name ==
                    "android.app.ForegroundServiceStartNotAllowedException"
                ) {
                    false
                } else {
                    throw e
                }
            }
        }

        /** 停止前台服務（皆停時由橋樑呼叫；未運行時為 no-op）。 */
        fun stop(context: Context) {
            context.stopService(Intent(context, PlaybackForegroundService::class.java))
        }
    }
}
