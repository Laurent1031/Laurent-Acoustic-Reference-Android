package com.laurent.acousticreference

import com.laurent.acousticreference.data.L10nStrings
import com.laurent.acousticreference.feature.metronome.MetronomeSettings
import com.laurent.acousticreference.feature.metronome.HoldRepeater
import com.laurent.acousticreference.feature.metronome.beatEnvelope
import com.laurent.acousticreference.feature.tuner.PitchHold
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InteractionTest {
    @Test fun everyTempoChipHasALocalizedLabel() {
        for ((bpm, name) in MetronomeSettings.tempoPresets) {
            val key = MetronomeSettings.tempoPresetKey(bpm, name)
            assertTrue(key, L10nStrings.RES_ID.containsKey(key))
        }
        assertTrue(L10nStrings.RES_ID.containsKey("未启用"))
    }

    @Test fun lockRequiresOneContinuousPitch() {
        val hold = PitchHold()
        for (time in listOf(0.0, 0.21, 0.45, 0.649)) assertFalse(hold.update(69, time))
        assertTrue(hold.update(69, 0.650))
        assertTrue(hold.update(69, 0.75))
        assertFalse(hold.update(70, 0.80))
        assertFalse(hold.update(70, 1.00))
        assertFalse(hold.update(70, 1.20))
        assertFalse(hold.update(null, 1.26))
        assertFalse(hold.update(70, 1.48))
        assertFalse(hold.update(70, 2.50))
        assertFalse(hold.update(70, 1.30))
        assertFalse(hold.update(70, Double.NaN))
        hold.reset()
        assertFalse(hold.update(70, 1.51))
    }

    @Test fun pulseStartsOnBeatAndNeverOvershoots() {
        assertEquals(1.0, beatEnvelope(-4.0, 500.0), 0.0)
        assertEquals(1.0, beatEnvelope(0.0, 500.0), 0.0)
        var previous = 1.0
        for (time in 1..520) {
            val value = beatEnvelope(time.toDouble(), 500.0)
            assertTrue(value in 0.0..previous)
            previous = value
        }
        assertEquals(0.0, previous, 0.0)
    }

    @Test fun cancelledPressNeverAddsAStep() = runBlocking {
        val repeat = HoldRepeater(this)
        var ticks = 0
        repeat.pressBegan { ticks++ }
        repeat.cancel()
        repeat.pressEnded { ticks++ }
        assertEquals(0, ticks)
        repeat.pressBegan { ticks++ }
        repeat.pressEnded { ticks++ }
        repeat.pressEnded { ticks++ }
        assertEquals(1, ticks)
    }
}
