package com.laurent.acousticreference.platform.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.laurent.acousticreference.R
import com.laurent.acousticreference.app.MainActivity
import com.laurent.acousticreference.platform.entry.RouteEntry

/**
 * 桌面小部件（Glance 1.1.1，安卓獨有項）：調音／節拍器雙入口，
 * 點擊直達對應頂層頁（路由契約見 [RouteEntry]）。
 *
 * 目前模式（殼層同步記錄）對應的入口以強調邊框高亮，與磁貼
 * active 語義一致；模式變化時 [RouteEntry.recordLastRoute] 以
 * updateAll 刷新已放置的小部件。內容為靜態入口，不設週期更新
 * （appwidget-provider updatePeriodMillis=0）。
 *
 * 外觀自帶深色底（與品牌深色方案同源、冷啟動不閃白的窗口底一致），
 * 不依賴 GlanceTheme／glance-material3（依賴面維持既有宣告不擴張）。
 */
class AcousticWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val currentRoute = RouteEntry.lastRoute(context)
        provideContent {
            WidgetContent(currentRoute)
        }
    }
}

/** 小部件接收器：manifest 宣告 APPWIDGET_UPDATE＋provider meta-data。 */
class AcousticWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AcousticWidget()
}

@Composable
private fun WidgetContent(currentRoute: String) {
    val context = LocalContext.current
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ImageProvider(R.drawable.widget_background))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = context.getString(R.string.widget_title),
            style = TextStyle(
                color = ColorProvider(Color(0xFFF2F5F8)),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
        Text(
            text = context.getString(R.string.widget_subtitle),
            style = TextStyle(
                color = ColorProvider(Color(0xFF9AA7B4)),
                fontSize = 11.sp,
            ),
        )
        Spacer(modifier = GlanceModifier.height(12.dp))
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            EntryCard(
                label = context.getString(R.string.tile_tuner_label),
                iconRes = R.drawable.ic_tile_tuner,
                isCurrent = currentRoute == RouteEntry.ROUTE_TUNER,
                route = RouteEntry.ROUTE_TUNER,
                modifier = GlanceModifier.defaultWeight(),
            )
            Spacer(modifier = GlanceModifier.width(10.dp))
            EntryCard(
                label = context.getString(R.string.tile_metronome_label),
                iconRes = R.drawable.ic_tile_metronome,
                isCurrent = currentRoute == RouteEntry.ROUTE_METRONOME,
                route = RouteEntry.ROUTE_METRONOME,
                modifier = GlanceModifier.defaultWeight(),
            )
        }
    }
}

@Composable
private fun EntryCard(
    label: String,
    iconRes: Int,
    isCurrent: Boolean,
    route: String,
    modifier: GlanceModifier,
) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(
                ImageProvider(
                    if (isCurrent) R.drawable.widget_entry_active
                    else R.drawable.widget_entry_background,
                ),
            )
            // Glance 1.1.1 無 Intent 版 actionStartActivity；參數值以 key 名
            // 寫入啟動 intent 的 extra，key 即路由契約的 "route"。
            .clickable(
                actionStartActivity<MainActivity>(
                    actionParametersOf(
                        ActionParameters.Key<String>(RouteEntry.EXTRA_ROUTE) to route,
                    ),
                ),
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = label,
            modifier = GlanceModifier.size(28.dp),
        )
        Spacer(modifier = GlanceModifier.height(6.dp))
        Text(
            text = label,
            style = TextStyle(
                color = ColorProvider(Color(0xFFF2F5F8)),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}
