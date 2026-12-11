package com.laurent.acousticreference.platform.entry

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.TileService
import androidx.glance.appwidget.updateAll
import com.laurent.acousticreference.app.MainActivity
import com.laurent.acousticreference.platform.tile.MetronomeTileService
import com.laurent.acousticreference.platform.tile.TunerTileService
import com.laurent.acousticreference.platform.widget.AcousticWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 外部入口（快捷設置磁貼／桌面小部件／App Shortcuts）共用的路由接線。
 *
 * 路由契約與 MainActivity 既有白名單一致：intent extra "route" 只接受
 * [ROUTE_TUNER]／[ROUTE_METRONOME]，其餘值一律忽略（冷啟動落調音）。
 * 本物件是該契約在入口側的唯一真源，避免磁貼／小部件各自硬編字串漂移。
 *
 * 目前模式同步：殼層在頂層路由變化時呼叫 [recordLastRoute] 落一份輕量
 * SharedPreferences（不碰 data/ 的 DataStore 整份狀態，磁貼進程冷啟時
 * 讀取零副作用），磁貼以此判 active／inactive，小部件以此高亮目前入口。
 * 語義與殼層 appMode 回寫一致：節拍器頁為 metronome，其餘頂層頁
 * （調音／樂器庫／設定）收斂為 tuner。
 */
object RouteEntry {

    const val EXTRA_ROUTE = "route"
    const val ROUTE_TUNER = "tuner"
    const val ROUTE_METRONOME = "metronome"

    private const val PREFS_NAME = "route_entry"
    private const val KEY_LAST_ROUTE = "last_route"

    /** 從外部 intent 解析路由；不在白名單內回 null（呼叫端自行落預設）。 */
    fun routeFrom(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_ROUTE)
            ?.takeIf { it == ROUTE_TUNER || it == ROUTE_METRONOME }

    /**
     * 直達指定頁的啟動 intent。NEW_TASK 供磁貼／小部件等非 Activity
     * 情境啟動；CLEAR_TOP + MainActivity 的 singleTop 保證已開啟時
     * 走 onNewIntent 切頁，不疊第二個 Activity（及第二套音頻引擎）。
     */
    fun launchIntent(context: Context, route: String): Intent =
        Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_ROUTE, route)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

    /** 目前模式（最後記錄的頂層路由）；從未記錄時為調音（冷啟動落點）。 */
    fun lastRoute(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_ROUTE, ROUTE_TUNER)
            ?.takeIf { it == ROUTE_TUNER || it == ROUTE_METRONOME }
            ?: ROUTE_TUNER

    /**
     * 記錄目前模式並同步入口外觀：值有變才寫入，並請求系統重新綁定
     * 兩顆磁貼（onStartListening 重讀狀態）＋刷新桌面小部件高亮。
     * 磁貼未加入面板／小部件未放置時，兩者皆為無副作用的空操作。
     */
    fun recordLastRoute(context: Context, route: String) {
        if (route != ROUTE_TUNER && route != ROUTE_METRONOME) return
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_ROUTE, null) == route) return
        prefs.edit().putString(KEY_LAST_ROUTE, route).apply()

        TileService.requestListeningState(
            appContext,
            ComponentName(appContext, TunerTileService::class.java),
        )
        TileService.requestListeningState(
            appContext,
            ComponentName(appContext, MetronomeTileService::class.java),
        )
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { AcousticWidget().updateAll(appContext) }
        }
    }
}
