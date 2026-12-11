package com.laurent.acousticreference.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/**
 * B 線（2026-12-11）：兩個前台服務共用的通知頻道與通知 id。
 *
 * 頻道重要性 LOW：前台服務通知只作運行狀態與控制入口，不出聲、
 * 不彈橫幅。Android 13+ 未授 POST_NOTIFICATIONS 時，前台服務
 * 通知仍出現在系統「前台服務」管理入口（不進通知欄），服務
 * 本體不受影響；授權流程在設定頁 B 線卡片（SettingsScreen）。
 */
internal object ServiceNotifications {

    const val CHANNEL_PLAYBACK = "playback_foreground"
    const val CHANNEL_OVERLAY = "overlay_tuner"

    const val ID_PLAYBACK = 1001
    const val ID_OVERLAY = 1002

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_PLAYBACK) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PLAYBACK,
                    "播放控制",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "節拍器／Drone 背景播放的運行狀態與控制" },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_OVERLAY) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_OVERLAY,
                    "懸浮窗調音",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "懸浮窗調音運行狀態與關閉入口" },
            )
        }
    }
}
