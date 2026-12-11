package com.laurent.acousticreference.service

import com.laurent.acousticreference.app.AppGraph

/**
 * B 線（2026-12-11）：Service → AppGraph 的登記表。
 *
 * 背景：全 App 無自訂 Application 類，AppGraph 隨 MainActivity
 * 建構（組裝根既定語義，見 AppGraph 類註）；懸浮窗／前台播放
 * 兩個 Service 由系統實例化，拿不到建構參數，故以本登記表
 * 取得現行 AppGraph，進而共用同一 SharedAudioEngine（租約制，
 * 懸浮窗調音與主調音頁／節拍器／Drone 不重複開麥、不互殺）、
 * 同一 MetronomePlayer／DronePlayer 實例。
 *
 * 生命週期約定：
 * - AppGraph 建構尾段登記自身（AppGraph init 最小接線，B 線標明）；
 *   Activity 重建產生新圖時覆蓋登記，Service 後續操作自動落到
 *   新圖的播放器。
 * - Service 啟動時登記為空（進程被系統回收後僅由 Service 拉起
 *   的情形）：兩個 Service 一律 stopSelf 自行收尾，不自建第二
 *   份 AppGraph——避免雙引擎雙開麥。兩者的正常啟動路徑都源於
 *   前台 UI（設定頁開懸浮窗、播放中由 AppGraph 橋樑拉起前台
 *   服務），登記必非空；且皆 START_NOT_STICKY，進程死亡後
 *   系統不重啟它們，不存在孤兒服務需要自建圖。
 */
object ServiceGraph {

    @Volatile
    var graph: AppGraph? = null
}
