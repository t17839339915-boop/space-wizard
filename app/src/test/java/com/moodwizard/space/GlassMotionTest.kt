package com.moodwizard.space

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class GlassMotionTest {
    private val center = Point3(0f, 0f, 0f)
    private val pose = GlassMotion()

    private fun tick(
        x: Float = 0f,
        y: Float = 0f,
        bank: Float = 0f,
        d: Point3 = center,
        hand: Point3? = null,
        charge: Float = 0f,
        dt: Float = 1 / 90f,
    ) {
        pose.update(dt, x, y, bank, d, hand, charge)
    }

    @Test
    fun headTranslationMovesTheReflectionEvenAtConstantHeading() {
        tick()
        repeat(9) { tick(d = Point3(.08f, -.046f, 0f)) }
        assertTrue(pose.x < -.12f && pose.y < -.06f)
        assertTrue(abs(pose.delayedX) < abs(pose.x))
    }

    @Test
    fun rollAndHeadTurnAreIndependentAndDamped() {
        tick()
        tick(24f, -31f, .6f)
        assertTrue(pose.x in .10f..0.35f)
        assertTrue(pose.y in -.35f..-0.10f)
        assertTrue(pose.roll in .02f..0.2f)
        repeat(150) { tick(24f, -31f, .6f) }
        assertEquals(1f, pose.x, .0001f)
        assertEquals(.6f, pose.roll, .0001f)
        assertEquals(pose.x, pose.delayedX, .001f)
    }

    @Test
    fun stationaryHeadStillReceivesContinuousLight() {
        repeat(180) { tick() }
        assertEquals(2f, pose.elapsed, .0001f)
        assertEquals(0f, pose.x, 0f)
        tick(dt = 12f)
        assertTrue(pose.elapsed < 2.06f)
    }

    @Test
    fun positionsAndResponseAreStableAcrossFrameRates() {
        for (hz in listOf(30, 60, 72, 90, 120)) {
            pose.reset()
            tick()
            repeat(hz / 3) { tick(12f, dt = 1f / hz) }
            assertEquals(.499f, pose.x, .005f)
        }
    }

    @Test
    fun nearbyFingertipCreatesAReflectionWhichFadesOnTrackingLoss() {
        tick(hand = Point3(.13f, .2f, 1.1f), charge = 1f)
        assertTrue(pose.handX > 0f && pose.handY < 0f)
        assertEquals(1f, pose.handEnergy, 0f)
        tick()
        assertTrue(pose.handEnergy in .4f..0.99f)
        repeat(75) { tick() }
        assertTrue(pose.handEnergy < .0001f)
        tick(hand = Point3(.1f, .1f, -1.5f), charge = 1f)
        assertTrue(pose.handEnergy < .0001f)
    }

    @Test
    fun fastChangeOrResumeCannotOverdriveUniforms() {
        repeat(320) { i ->
            val n = if (i % 3 == 0) -1f else 1f
            tick(320f * n, 190f * n, 1.2f * n, Point3(n * .7f, n, -1.44f), Point3(5f, 2f, .8f), 3f)
            assertTrue(pose.x in -1.201f..1.201f)
            assertTrue(pose.y in -1.121f..1.121f)
            assertTrue(pose.roll in -.651f..0.651f)
            assertTrue(pose.handEnergy in 0f..1.00001f)
        }
        pose.reset()
        tick(0f)
        assertEquals(0f, pose.delayedX, 0f)
        assertEquals(0f, pose.handEnergy, 0f)
    }
}
