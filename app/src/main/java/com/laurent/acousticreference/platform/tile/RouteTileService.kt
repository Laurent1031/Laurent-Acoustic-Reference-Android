package com.laurent.acousticreference.platform.tile

import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.laurent.acousticreference.R
import com.laurent.acousticreference.platform.entry.RouteEntry

/**
 * 快捷設置磁貼共用基底（安卓獨有項）：點擊直達對應頂層頁。
 *
 * 狀態語義（非開關型磁貼）：active＝目前模式正是本磁貼對應頁
 * （由殼層經 [RouteEntry.recordLastRoute] 同步），inactive＝目前在
 * 另一模式。點擊本身是啟動動作，不做 toggle；manifest 以
 * TOGGLEABLE_TILE=false 向無障礙服務如實宣告。
 *
 * 啟動路徑按官方遷移要求分流：API 34+ 用 PendingIntent 重載的
 * startActivityAndCollapse（Intent 重載在 Android 14 已棄用），
 * API 29–33 用 Intent 重載。PendingIntent 以路由分 requestCode、
 * FLAG_IMMUTABLE，extra 不可被外部竄改。
 */
abstract class RouteTileService : TileService() {

    protected abstract val route: String

    @get:StringRes
    protected abstract val labelRes: Int

    @get:StringRes
    protected abstract val subtitleRes: Int

    @get:DrawableRes
    protected abstract val iconRes: Int

    /** PendingIntent requestCode，兩顆磁貼必須相異以免 extra 互相覆蓋。 */
    protected abstract val requestCode: Int

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        // 先同步目前模式（磁貼即刻轉 active），再收合面板直達對應頁；
        // 殼層路由變化時會再以真值覆寫同一記錄，兩者一致。
        RouteEntry.recordLastRoute(this, route)
        refreshTile()
        val intent = RouteEntry.launchIntent(this, route)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val isCurrent = RouteEntry.lastRoute(this) == route
        tile.label = getString(labelRes)
        tile.subtitle = getString(subtitleRes)
        tile.contentDescription = getString(labelRes)
        tile.icon = android.graphics.drawable.Icon.createWithResource(this, iconRes)
        tile.state = if (isCurrent) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.stateDescription = getString(
                if (isCurrent) R.string.tile_state_current else R.string.tile_state_open,
            )
        }
        tile.updateTile()
    }
}

/** 調音磁貼：直達調音頁。 */
class TunerTileService : RouteTileService() {
    override val route: String = RouteEntry.ROUTE_TUNER
    override val labelRes: Int = R.string.tile_tuner_label
    override val subtitleRes: Int = R.string.tile_tuner_subtitle
    override val iconRes: Int = R.drawable.ic_tile_tuner
    override val requestCode: Int = 1001
}

/** 節拍器磁貼：直達節拍器頁。 */
class MetronomeTileService : RouteTileService() {
    override val route: String = RouteEntry.ROUTE_METRONOME
    override val labelRes: Int = R.string.tile_metronome_label
    override val subtitleRes: Int = R.string.tile_metronome_subtitle
    override val iconRes: Int = R.drawable.ic_tile_metronome
    override val requestCode: Int = 1002
}
