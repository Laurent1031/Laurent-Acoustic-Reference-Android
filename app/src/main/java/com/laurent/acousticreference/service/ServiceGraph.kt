package com.laurent.acousticreference.service

import android.app.Application
import android.content.Context
import com.laurent.acousticreference.app.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
* Service → AppGraph 的登記表＋全 App 單一持有者（B 線
* 2026-12-11 立；2026-12-19 節拍器背景雙實例修復擴為單例門）。
*
* 背景：全 App 無自訂 Application 類；懸浮窗／前台播放兩個
* Service 由系統實例化，拿不到建構參數，故以本登記表取得現行
* AppGraph，進而共用同一 SharedAudioEngine（租約制，懸浮窗調音
* 與主調音頁／節拍器／Drone 不重複開麥、不互殺）、同一
* MetronomePlayer／DronePlayer 實例。UI（MetronomeViewModel）與
* PlaybackForegroundService 本就共用 graph.metronomePlayer，
* 雙實例不在 VM／Service 之間，而在 AppGraph 本身：
*
* 此前 AppGraph 隨 MainActivity.onCreate 建構、建構尾段
* 覆蓋登記，舊圖從不收尾。configChanges 雖攔下旋轉重建，但
* Activity 仍可被系統銷毀而進程存活（前台播放服務保活期間記憶
* 體回收 Activity、「不保留活動」、多視窗等），回前景重建
* Activity 即產生第二套 AppGraph／引擎／AudioMetronomePlayer；
* 舊節拍器的調度執行緒是獨立 daemon 線程、不隨舊 lifecycleScope
* 取消，舊排程照常出聲，與新實例雙擊聲；Service 亦被改指向新圖，
* 舊實例再無人能停。
*
* [getOrCreate] 為唯一建構入口：進程內只建一份 AppGraph，
* Activity 重建只重新綁定同一圖（UI 只綁定、不新建播放引擎）；
* 圖的 scope 改進程級（SupervisorJob＋Main），橋樑收集不隨
* Activity 銷毀而斷，背景播放／中斷協調持續有效。進程死亡即
* 整體結束，下一進程重新建圖，無跨進程殘留。
*
* 生命週期約定：
* - Service 啟動時登記為空（進程被系統回收後僅由 Service 拉起
* 的情形）：兩個 Service 一律 stopSelf 自行收尾，不自建第二
* 份 AppGraph——避免雙引擎雙開麥。兩者的正常啟動路徑都源於
* 前台 UI（設定頁開懸浮窗、播放中由 AppGraph 橋樑拉起前台
* 服務），登記必非空；且皆 START_NOT_STICKY，進程死亡後
* 系統不重啟它們，不存在孤兒服務需要自建圖。
*/
object ServiceGraph {

@Volatile
var graph: AppGraph? = null
private set

/** 進程級 scope：AppGraph 橋樑／音高源收集的生命週期與進程一致。 */
private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/**
* 取得（或首次建構）全 App 唯一 AppGraph。MainActivity 呼叫；
* 已存在時直接回傳同一實例，播放引擎／調度不重建。
*/
@Synchronized
fun getOrCreate(context: Context, application: Application): AppGraph {
graph?.let { return it}
val created = AppGraph(
context = context.applicationContext,
application = application,
scope = processScope,
)
graph = created
return created
}

/** AppGraph 建構尾段登記自身（與 [getOrCreate] 同一實例，重申冪等）。 */
@Synchronized
fun register(created: AppGraph) {
if (graph == null) graph = created
}
}
