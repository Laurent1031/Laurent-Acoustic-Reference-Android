package com.laurent.acousticreference.feature.metronome

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 長按連調的時序協調（對照 iOS HoldRepeater／母本 addHoldRepeat）：
 * 按下 340 ms 後首發、其後每 62 ms 一次（上限 500 發 ≈31 s，防
 * 手勢取消未送達時無限連調）；340 ms 內抬手 → 由 [pressEnded]
 * 補發一次普通點按（母本的 click 吞吐語義）。
 *
 * 全部呼叫須在同一線程（UI 線程）；[scope] 注入 ViewModel scope
 * 或 Compose rememberCoroutineScope。
 */
class HoldRepeater(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var generation = 0
    private var fired = false

    var isPressing: Boolean = false
        private set

    fun pressBegan(action: () -> Unit) {
        if (job?.isActive == true) return
        isPressing = true
        fired = false
        generation += 1
        val gen = generation
        job = scope.launch {
            delay(340)
            // 睡醒先驗取消：防 pressEnded 先行補發後此處再發（雙發一步）。
            if (!isActiveJob(gen)) return@launch
            fired = true
            action()
            repeat(500) {
                delay(62)
                if (!isActiveJob(gen)) return@launch
                action()
            }
            // 自然跑完自清（以代次比對防誤清後繼按壓的 Job）。
            if (generation == gen) job = null
        }
    }

    fun pressEnded(action: () -> Unit) {
        val tap = isPressing && !fired
        cancel()
        if (tap) action()
    }

    fun cancel() {
        isPressing = false
        job?.cancel()
        job = null
        fired = false
    }

    private fun isActiveJob(gen: Int): Boolean =
        generation == gen && job?.isActive == true
}
