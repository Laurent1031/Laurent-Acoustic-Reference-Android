package com.laurent.acousticreference

import com.laurent.acousticreference.audio.StrobePhaseTracker
import com.laurent.acousticreference.feature.metronome.*
import com.laurent.acousticreference.feature.tuner.Temperament
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class AudioRegressionTest {
    @Test fun droppedWindowsAndSilence() {
        for (rate in listOf(44100.0, 48000.0, 96000.0)) {
            for (cents in listOf(-10.0, 0.0, 10.0)) {
                val tracker = StrobePhaseTracker(442.0, Temperament.Equal, 0)
                val hz = 442.0 * 2.0.pow(cents / 1200.0)
                var position = 0L
                fun next(span: Int, valid: Boolean = true): com.laurent.acousticreference.feature.tuner.StrobeState {
                    position += span
                    val time = position / rate
                    return tracker.process(if (valid) hz else null, 1.0,
                        2 * PI * hz * time % (2 * PI), valid, 1.0, span, 69, rate, time)
                }
                repeat(40) { next(512) }
                for (lost in listOf(1, 2, 5, 10)) {
                    val sample = next(512 * (lost + 1))
                    assertEquals(2 * PI * (hz - 442.0), sample.angularRate, 0.001)
                }
                val before = next(512)
                val silent = next(512, false)
                assertFalse(silent.hasSignal)
                assertEquals(before.phase, silent.phase, 0.0)
                assertEquals(silent.phase, next(512).phase, 0.0)
            }
        }
    }

    private class TestClock : MetronomeAudioClock {
        override val sampleRate = 48000.0
        @Volatile var position = 0L
        val events = LinkedBlockingQueue<Long>()
        override fun playheadFrames() = position
        override fun frameToNanos(frame: Long) = System.nanoTime()
        override fun scheduleClick(buffer: StereoClickBuffer, atFrame: Long) {
            events.add(atFrame)
        }
    }

    @Test fun lateWakeSkipsExpiredAudioAndPreservesGrid() {
        val clock = TestClock()
        val metro = MetronomeScheduler(MetronomeSettings(bpm = 120), NoOpBeatHaptics)
        metro.configure(clock, ClickSynth.renderAll(clock.sampleRate))
        metro.startScheduling()
        try {
            assertEquals(1920L, clock.events.poll(2, TimeUnit.SECONDS))
            clock.position = 70000L
            // Two expired clicks must not play back-to-back on wake.
            assertEquals(73920L, clock.events.poll(2, TimeUnit.SECONDS))
            clock.position = 240000L
            assertEquals(241920L, clock.events.poll(2, TimeUnit.SECONDS))
        } finally {
            metro.stopScheduling()
        }
    }

    @Test fun twentyBpmDoesNotLookLikeClockReset() {
        val clock = TestClock()
        val metro = MetronomeScheduler(MetronomeSettings(bpm = 20), NoOpBeatHaptics)
        metro.configure(clock, ClickSynth.renderAll(clock.sampleRate))
        metro.startScheduling()
        try {
            assertEquals(1920L, clock.events.poll(2, TimeUnit.SECONDS))
            assertNull(clock.events.poll(150, TimeUnit.MILLISECONDS))
            clock.position = 144000L
            assertEquals(145920L, clock.events.poll(2, TimeUnit.SECONDS))
        } finally {
            metro.stopScheduling()
        }
    }
}
