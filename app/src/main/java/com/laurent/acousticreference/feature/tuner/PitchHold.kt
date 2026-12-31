package com.laurent.acousticreference.feature.tuner

/** Confirmation needs a continuous, in-tune target. This never filters the live cents readout. */
internal class PitchHold {
    private var note: Int? = null
    private var since = 0.0
    private var last = 0.0

    fun reset() { note = null }

    fun update(target: Int?, time: Double): Boolean {
        if (target == null || !time.isFinite()) {
            reset()
            return false
        }
        if (note != target || time < last || time - last > 0.28) {
            note = target
            since = time
        }
        last = time
        return time - since >= 0.65
    }
}
