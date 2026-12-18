package com.moodwizard.space

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class WeatherTest {
    private val eye = Point3(2f, 1.55f, -1f)
    private val field = ContactField()
    private val sim = Weather()

    private fun tick(
        dt: Float = .02f,
        which: Int = 0,
        sky: Boolean = false,
        where: Point3 = eye,
        tip: Point3? = null,
    ) {
        sim.advance(dt, where, which, field, sky, 0f, tip, 120)
    }

    private fun table() {
        val rect =
            listOf(
                Point3(-5f, .77f, -5f),
                Point3(7f, .77f, -5f),
                Point3(7f, .77f, 5f),
                Point3(-5f, .77f, 5f),
            )
        field.install(
            listOf(requireNotNull(ContactPatch.create("table", rect, listOf(0, 1, 2, 2, 3, 0))))
        )
    }

    @Test
    fun starContactSeparatesWithOnePulseAndPreservesHorizontalMomentum() {
        sim.advance(.01f, eye, 0, field, false, 0f, null, 2)
        val a = sim.drops[0]
        val b = sim.drops[1]
        for (d in listOf(a, b)) {
            d.pos = Point3(1f + d.id * .093f, 1.2f, -1f)
            d.diameter = .11f
            d.velocity = -.28f
            d.vx = if (d.id == 0) .4f else -.4f
            d.vz = 0f
            d.bounces = 0
            d.twinkle = 0f
        }
        sim.advance(.01f, eye, 0, field, false, 0f, null, 2)
        assertTrue(a.vx < 0 && b.vx > 0)
        assertEquals(0f, a.vx + b.vx, .0001f)
        assertTrue(a.twinkle > 0)
        val flash = a.twinkle
        sim.advance(.01f, eye, 0, field, false, 0f, null, 2)
        assertTrue(a.twinkle < flash)
    }

    @Test
    fun populationSurroundsOffsetHeadWithClearCentre() {
        tick()
        val bins = IntArray(12)
        sim.drops.forEach {
            val x = it.pos.x - eye.x
            val z = it.pos.z - eye.z
            assertTrue(hypot(x, z) in .68f..3.45f)
            val theta = atan2(x, -z)
            bins[((theta + PI) * 6 / PI).toInt() % 12]++
        }
        assertTrue(bins.all { it >= 6 })
    }

    @Test
    fun previousFallStaysFixedWhenMovingHead() {
        tick()
        val before = sim.drops.map { it.pos }
        tick(where = eye.copy(x = eye.x + .8f))
        sim.drops.forEachIndexed { i, d -> assertTrue(abs(d.pos.x - before[i].x) < .01f) }
    }

    @Test
    fun eachAtmosphereContactsAndRecycles() {
        for (i in 0..5) {
            var hits = 0
            repeat(500) {
                tick(.04f, i)
                for (d in sim.drops) {
                    if (d.mark != null && d.after == 0f) hits++
                    assertTrue(d.pos.y >= -.001f && d.pos.y.isFinite())
                }
            }
            assertTrue("No landings for effect " + i, hits > 100)
        }
    }

    @Test
    fun dropletHitsRealSurfaceButIgnoresTableInSky() {
        table()
        tick(which = 2)
        val d = sim.drops.first()
        d.pos = Point3(1f, .79f, 1f)
        d.velocity = -3f
        tick(.05f, 2)
        assertEquals(.772f, d.mark!!.y, .001f)
        assertEquals(2, d.bounces)
        tick(which = 2, sky = true)
        d.pos = Point3(1f, .79f, 1f)
        d.velocity = -3f
        tick(.05f, 2, true)
        assertNull(d.mark)
        assertTrue(d.pos.y < .77f)
    }

    @Test
    fun starBouncesThenSettlesOnFirstSurface() {
        table()
        tick()
        val d = sim.drops.first()
        d.pos = Point3(1f, .79f, 1f)
        d.velocity = -2f
        tick(.04f)
        assertTrue(d.velocity > 0)
        val mark = d.mark
        repeat(15) { tick(.04f) }
        assertEquals(2, d.bounces)
        assertEquals(mark, d.mark)
        assertEquals(.772f, d.pos.y, .001f)
    }

    @Test
    fun deflectionReversesFallWithoutSpuriousLanding() {
        tick()
        val d = sim.drops.first()
        d.pos = Point3(1f, 1.5f, 1f)
        tick(tip = d.pos)
        assertTrue(d.velocity > 0)
        assertNull(d.mark)
    }

    @Test
    fun waveHasFixedForwardOriginBothWays() {
        val p = Portal()
        p.tick(true, 90f, .55f)
        assertTrue(p.at(-90f) > .98f)
        assertEquals(0f, p.at(90f), 0f)
        p.tick(true, 0f, .21f)
        assertEquals(90f, p.origin, 0f)
        assertTrue(p.at(-90f) > p.at(0f))
        p.tick(true, 0f, 1.5f)
        assertTrue(p.strength.all { it == 1f })
        p.tick(false, -90f, .4f)
        assertTrue(p.at(90f) < .01f)
        assertEquals(1f, p.at(-90f), 0f)
        p.tick(false, 0f, 1.5f)
        assertTrue(p.strength.all { it == 0f })
    }

    @Test
    fun reversingMidwayDoesNotJump() {
        val p = Portal()
        p.tick(true, 0f, .8f)
        val start = p.strength.copyOf()
        p.tick(false, -115f, 0f)
        assertArrayEquals(start, p.strength, 0f)
        p.tick(false, -115f, 2f)
        assertEquals(0f, p.weight, 0f)
    }
}
