package com.moodwizard.space

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class HandoffTest {
    @Test
    fun fullSphereRemainsMountedDuringExitLeadIn() {
        val p = Portal()
        p.tick(true, 0f, 1.2f)
        repeat(240) {
            p.tick(false, 20f, .001f)
            assertEquals(Portal.Source.VIRTUAL, p.source)
            assertTrue(p.portalVisible && p.wholeSphere && p.fromPole)
            assertEquals(PI.toFloat(), p.meshAngle, 0f)
            assertEquals(0f, p.rimOpacity, 0f)
            assertEquals(1f, p.virtualFraction, 0f)
            assertEquals(1f, p.at(-20f), 0f)
        }
    }

    @Test
    fun oneBackgroundAtEveryStepIncludingVariableFrameRates() {
        for (fps in listOf(20, 30, 60, 72, 90, 120, 144, 240)) {
            val p = Portal()
            for (inbound in listOf(true, false, true, false)) {
                val expected =
                    if (inbound)
                        listOf(Portal.Source.REAL, Portal.Source.PORTAL, Portal.Source.VIRTUAL)
                    else listOf(Portal.Source.VIRTUAL, Portal.Source.PORTAL, Portal.Source.REAL)
                val stages = mutableListOf(p.source)
                var fraction = p.virtualFraction
                var previousRim = p.rimOpacity
                var elapsed = 0f
                for (frame in 0..fps * 2) {
                    val dt = 1f / fps
                    p.tick(inbound, 330f - frame * 2, dt, 12f)
                    elapsed += dt
                    if (p.source != stages.last()) stages += p.source
                    val delta = p.virtualFraction - fraction
                    assertTrue(if (inbound) delta >= -.00001f else delta <= .00001f)
                    assertTrue(p.virtualFraction in 0f..1f)
                    if (p.source != Portal.Source.PORTAL) assertEquals(0f, p.rimOpacity, 0f)
                    if (p.source == Portal.Source.REAL) assertEquals(0f, p.virtualFraction, 0f)
                    if (p.source == Portal.Source.VIRTUAL) assertEquals(1f, p.virtualFraction, 0f)
                    if (!inbound) assertTrue(p.rimOpacity in 0f..0.230001f)
                    assertTrue(abs(p.rimOpacity - previousRim) < (if (inbound) 9f else 4.5f) * dt)
                    previousRim = p.rimOpacity
                    fraction = p.virtualFraction
                    if (p.complete) break
                }
                assertEquals(expected, stages)
                assertTrue(elapsed >= 1.129f && elapsed <= 1.131f + 1f / fps)
            }
        }
    }

    @Test
    fun reversingAtAnyTimeKeepsTheSameVisibleCoverageAndNoSpike() {
        for (inbound in listOf(true, false)) for (step in 1..111) {
            val p = Portal()
            if (!inbound) p.tick(true, 23f, 2f)
            p.tick(inbound, -38f, step * .01f, 12f)
            val fraction = p.virtualFraction
            val rim = p.rimOpacity
            val source = p.source
            p.tick(!inbound, 87f, 0f, -23f)
            assertEquals(source, p.source)
            assertEquals(fraction, p.virtualFraction, 0f)
            assertEquals(rim, p.rimOpacity, 0f)
            p.tick(!inbound, 0f, 2f)
            assertEquals(if (inbound) Portal.Source.REAL else Portal.Source.VIRTUAL, p.source)
        }
    }

    @Test
    fun fallbackFadesBothSkyAndSectorsMonotonically() {
        val p = Portal()
        p.tick(true, 0f, 2f)
        var last = FloatArray(32) { 1f }
        for (i in 0..350) {
            p.tick(false, 90f, .004f, 0f)
            val levels = p.strength
            for (j in last.indices) {
                assertTrue(levels[j] in 0f..1f)
                assertTrue(levels[j] <= last[j] + .00001f)
            }
            last = levels
        }
        assertTrue(last.all { it == 0f })
    }

    @Test
    fun noSecondWorldOrExitPulseAtTheTapOrDuringReturn() {
        for (step in listOf(.00694f, .01111f, .01667f, .03333f, .05f)) {
            val p = Portal()
            p.tick(true, 31f, 2f)
            val full = p.meshAngle
            var prior = p.virtualFraction
            var disabled = false
            for (i in 0..(1.5f / step).toInt()) {
                p.tick(false, 141f, step, 35f)
                if (p.wholeSphere) {
                    assertTrue(p.portalVisible)
                    assertTrue(p.fromPole)
                    assertEquals(full, p.meshAngle, 0f)
                }
                if (disabled) assertFalse(p.portalVisible)
                if (!p.portalVisible) {
                    assertEquals(0f, p.virtualFraction, 0f)
                    disabled = true
                }
                assertEquals(0f, p.rimOpacity, 0f)
                assertTrue(p.virtualFraction <= prior + .000001f)
                prior = p.virtualFraction
            }
            assertTrue(disabled)
        }
    }

    @Test
    fun openingTheFirstPixelIsNotAHardBrightnessStep() {
        for (enter in listOf(true, false)) {
            val p = Portal()
            if (!enter) p.tick(true, 0f, 2f)
            for (i in 0..1130) {
                p.tick(enter, 0f, .001f)
                if (p.source == Portal.Source.PORTAL) {
                    assertTrue(p.rimOpacity < .001f)
                    assertTrue(abs(p.virtualFraction - (if (enter) 0f else 1f)) < .001f)
                    break
                }
            }
        }
    }
}
