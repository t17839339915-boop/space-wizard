package com.moodwizard.space

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

class RainTempoTest {
    private val eye = Point3(0f, 1.55f, 0f)
    private val field = ContactField()

    private fun table() {
        val vertices =
            listOf(
                Point3(-5f, .75f, -5f),
                Point3(5f, .75f, -5f),
                Point3(5f, .75f, 5f),
                Point3(-5f, .75f, 5f),
            )
        val patch = ContactPatch.create("table", vertices, listOf(0, 1, 2, 2, 3, 0))
        field.install(listOf(checkNotNull(patch)))
    }

    private fun Weather.step(dt: Float, kind: Int = 2, finger: Point3? = null) {
        advance(dt, eye, kind, field, false, 0f, finger, 1)
    }

    // Use the first fully recycled drop, not the initial population placed mid-flight.
    private fun Weather.fromTop(kind: Int = 2): Drop {
        step(0f, kind)
        drops[0].after = .84f
        step(0f, kind)
        return drops[0]
    }

    private fun averageTime(): Double =
        (899..998)
            .map { seed ->
                val sim = Weather(seed)
                val drop = sim.fromTop()
                var ticks = 0
                while (drop.mark == null && ticks < 300) {
                    sim.step(.01f)
                    ticks++
                }
                assertNotNull("No contact for seed " + seed, drop.mark)
                ticks * .01
            }
            .average()

    @Test
    fun bothPathsTakeAboutHalfAgainAsLong() {
        // 1.3.2 baseline: same 100 seeds, 10 ms sampling and eye position.
        val ground = averageTime()
        table()
        val desk = averageTime()
        assertTrue("ground: " + ground, ground / .8653 in 1.45..1.55)
        assertTrue("table: " + desk, desk / .6355 in 1.45..1.55)
    }

    @Test
    fun initialAndRecycledRainFollowTheOriginalArcAtTwoThirdsTempo() {
        val sim = Weather(899)
        sim.step(0f)
        val d = sim.drops[0]
        assertEquals(-4.0474296f / 1.5f, d.velocity, .00001f)
        d.after = .84f
        sim.step(0f)
        repeat(15) { sim.step(.02f) }
        // Original position and vertical speed at 0.20 s, now reached at 0.30 s.
        assertEquals(.05927354f, d.pos.x, .00001f)
        assertEquals(1.754264f, d.pos.y, .00001f)
        assertEquals(-.7995661f, d.pos.z, .00001f)
        assertEquals(-2.9184387f / 1.5f, d.velocity, .00001f)
    }

    @Test
    fun tableContactIsContinuousAndRippleUsesRealTime() {
        table()
        for (dt in listOf(.011f, .016f, .033f, .05f)) {
            val sim = Weather(899)
            val d = sim.fromTop()
            var t = 0f
            while (d.mark == null && t < 2f) {
                val start = d.pos
                sim.step(dt)
                t += dt
                assertTrue(d.pos.y < start.y && d.pos.y >= .75f)
            }
            assertTrue(t in .77f..(.78f + dt))
            assertTrue(sim.surfaceHit)
            assertEquals(2, d.bounces)
            val impact = checkNotNull(d.mark)
            // The original 0.52 s path ended at the same spot, even at low frame rates.
            assertEquals(.06063f, impact.x, .0001f)
            assertEquals(.752f, impact.y, .0001f)
            assertEquals(-.81592f, impact.z, .0001f)
            repeat(25) {
                sim.step(.02f)
                assertEquals(impact, d.pos)
                assertEquals(impact, d.mark)
            }
            assertEquals(.825f, d.after, .00001f)
            sim.step(.02f)
            sim.step(.02f)
            assertNull(d.mark)
            assertTrue(d.pos.y > eye.y)
        }
    }

    @Test
    fun theHandImpulseStillUsesTheNormalClock() {
        val sim = Weather()
        val d = sim.fromTop()
        sim.step(.01f, finger = d.pos)
        assertEquals(.82f - 4.4f * .01f, d.velocity, .00001f)
        assertEquals(.64f, hypot(d.vx, d.vz), .00001f)
        assertEquals(.57f, d.deflected, .00001f)
    }

    @Test
    fun minimumPopulationStillHasRainInFrontWhileRecycling() {
        val sim = Weather()
        repeat(480) {
            sim.advance(.02f, eye, 2, field, false, 0f, null, 48)
            assertTrue(
                sim.drops.take(48).any { d ->
                    val p = d.pos
                    d.mark == null &&
                        d.velocity < 0f &&
                        p.z < -.58f &&
                        abs(p.x) < -p.z &&
                        p.y in (eye.y - .41f * -p.z)..(eye.y + .68f)
                }
            )
        }
    }

    @Test
    fun otherFiveEffectsMatchTheirPreviousFlight() {
        // 1.3.2 seed 899 after 10 steps of 20 ms from the first full spawn.
        val baseline =
            mapOf(
                0 to Point3(.05927354f, 2.1766317f, -.7995661f),
                1 to Point3(.46657422f, 1.9601392f, -.7158239f),
                3 to Point3(.10627089f, 2.2159448f, -.7960874f),
                4 to Point3(.0833916f, 2.1988494f, -.7977808f),
                5 to Point3(.08446293f, 2.2573552f, -.79770166f),
            )
        for ((kind, expected) in baseline) {
            val sim = Weather(899)
            val d = sim.fromTop(kind)
            repeat(10) { sim.step(.02f, kind) }
            assertEquals(expected.x, d.pos.x, .00001f)
            assertEquals(expected.y, d.pos.y, .00001f)
            assertEquals(expected.z, d.pos.z, .00001f)
        }
    }
}
