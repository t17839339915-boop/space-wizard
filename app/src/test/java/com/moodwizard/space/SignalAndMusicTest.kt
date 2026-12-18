package com.moodwizard.space

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class SignalAndMusicTest {
    private val signal = HandSignal()
    private val eye = Point3(0f, 1.6f, 0f)
    private val palm = Point3(.20f, 1.38f, -.43f)

    @Test
    fun noPoseCannotBecomeARelease() {
        assertNull(signal.motion(null, palm, 5))
        assertTrue(signal.squeeze(null, null, null, false).isNaN())
        assertTrue(signal.squeeze(Float.NaN, eye, eye, false).isNaN())
        assertTrue(signal.squeeze(-1f, palm, null, true).isNaN())
        assertTrue(signal.squeeze(null, palm, palm.copy(x = .65f), false).isNaN())
    }

    @Test
    fun fingertipDistanceSupportsQuietPinsWithoutWeakeningCameraGate() {
        val close = palm.copy(x = .22f)
        val open = palm.copy(x = .265f)
        assertTrue(signal.squeeze(.53f, palm, close, false) > .73f)
        assertTrue(signal.squeeze(.52f, palm, open, false) < .31f)
        assertEquals(.53f, signal.squeeze(.53f, palm, close, true), 0f)
        assertEquals(.97f, signal.squeeze(.97f, palm, open, false), 0f)
        assertTrue(signal.squeeze(null, palm, close, false) > .8f)
        assertTrue(signal.squeeze(null, palm, open, false) < .1f)
    }

    @Test
    fun briefLossPreservesHeadingWithoutBridgingALongLoss() {
        signal.orient(0, true, eye, 22f)
        signal.orient(43, false, eye, 23f)
        signal.orient(83, true, eye, 28f)
        assertEquals(22f, signal.heading, 0f)
        signal.orient(250, false, eye, 32f)
        assertNull(signal.origin)
        signal.orient(310, true, eye, 44f)
        assertEquals(44f, signal.heading, 0f)
        assertTrue(signal.orient(350, true, eye, 92f))
        assertTrue(signal.orient(375, true, eye.copy(z = .4f), 92f))
    }

    @Test
    fun headYawWraparoundDoesNotBreakStroke() {
        signal.orient(0, true, eye, -179f)
        assertFalse(signal.orient(50, true, eye, 179f))
        assertEquals(-179f, signal.heading, 0f)
    }

    @Test
    fun palmTranslationSurvivesKnuckleDropout() {
        val a = requireNotNull(signal.motion(palm, palm.copy(z = -.49f), 0))
        val b = requireNotNull(signal.motion(palm.copy(z = -.52f), null, 57))
        assertEquals(.09f, a.z - b.z, .0001f)
        assertEquals(palm, signal.motion(palm, palm.copy(x = 9f), 180))
    }

    @Test
    fun seaAndGardenDoNotPlayInReality() {
        val mix = MusicMix()
        repeat(80) { mix.advance(.032f, false, true) }
        assertEquals(0f, mix.shore + mix.grove, 0f)
        repeat(80) { mix.advance(.032f, true, false) }
        assertEquals(.44f, mix.grove, .0001f)
        assertEquals(0f, mix.shore, 0f)
        repeat(20) { mix.advance(.032f, false, false) }
        assertEquals(0f, mix.shore + mix.grove, 0f)
    }

    @Test
    fun equalPowerTransitionCanBeReversedWithoutLevelJump() {
        val mix = MusicMix()
        repeat(42) { mix.advance(.032f, true, true) }
        var last = state(mix)
        for (i in 0..65) {
            mix.advance(.032f, true, i in 13..24)
            assertEquals(.44f, hypot(mix.shore, mix.grove), .0002f)
            assertTrue(abs(mix.shore - last.first) < .045f)
            assertTrue(abs(mix.grove - last.second) < .045f)
            last = state(mix)
        }
        assertEquals(.44f, mix.grove, .0001f)
        assertEquals(0f, mix.shore, 0f)
    }

    @Test
    fun focusLossSilencesAndResumeStartsFromQuiet() {
        val mix = MusicMix()
        repeat(42) { mix.advance(.032f, true, true) }
        mix.advance(.01f, true, true, true)
        assertEquals(.09f, mix.shore, .0001f)
        mix.reset()
        assertEquals(0f, mix.shore + mix.grove, 0f)
        mix.advance(.032f, true, false)
        assertTrue(mix.grove in .0001f..0.01f)
        assertEquals(0f, mix.shore, 0f)
    }

    private fun state(mix: MusicMix) = mix.shore to mix.grove
}
