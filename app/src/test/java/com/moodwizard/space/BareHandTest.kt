package com.moodwizard.space

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class BareHandTest {
    private val field = ContactField()
    private val start = Point3(.15f, 1.25f, -.48f)

    private fun shot(yaw: Float = 0f, power: Float = 1f) =
        Comet(Cast(start, Point3(.06f, .25f, -1.12f), power, yaw, 0, 1200))

    private fun floorContact(c: Comet, world: Boolean = false) {
        for (i in 0..100) {
            c.step(.02f, field, world, 0f)
            if (c.landed != null) return
        }
        fail("Flight never reached a surface")
    }

    @Test
    fun releaseFollowsGestureAndImpactsWithinOneArc() {
        val orb = shot()
        orb.step(.06f, field, false, 0f)
        assertTrue(orb.pos.z < start.z)
        assertTrue(orb.pos.y > start.y)
        floorContact(orb)
        assertEquals(.012f, orb.pos.y, .001f)
        assertTrue(orb.path.isEmpty())
        val at = orb.pos
        orb.step(.15f, field, false, 0f)
        assertEquals(at, orb.pos)
        assertEquals(.15f, orb.burst, .001f)
    }

    @Test
    fun rotateCastWithTheHead() {
        val a = shot()
        val b = shot(90f)
        floorContact(a)
        floorContact(b)
        assertEquals(a.pos.z - start.z, b.pos.x - start.x, .001f)
        assertEquals(a.pos.x - start.x, start.z - b.pos.z, .001f)
    }

    @Test
    fun higherChargeHasMoreRange() {
        val slow = shot(power = .3f)
        val fast = shot(power = 1f)
        floorContact(slow)
        floorContact(fast)
        assertTrue(fast.pos.z < slow.pos.z)
        assertTrue(fast.size > slow.size)
    }

    @Test
    fun realDeskCanCatchSpellAndMagicSeaIgnoresRealDesk() {
        val rect =
            listOf(
                Point3(-5f, .82f, -6f),
                Point3(5f, .82f, -6f),
                Point3(5f, .82f, 2f),
                Point3(-5f, .82f, 2f),
            )
        field.install(
            listOf(requireNotNull(ContactPatch.create("table", rect, listOf(0, 1, 2, 2, 3, 0))))
        )
        val a = shot()
        val b = shot()
        floorContact(a)
        floorContact(b, true)
        assertEquals(.832f, a.pos.y, .001f)
        assertEquals(.012f, b.pos.y, .001f)
    }

    @Test
    fun arcConnectedWithDesktopCurveAndMonotonic() {
        val p = Portal()
        for (i in 0..1000) {
            val t = i / 1000f
            if (i > 0) assertTrue(Portal.radius(t) >= Portal.radius(t - .001f) - .00001f)
        }
        val u = .5f
        assertEquals(1.39f * u - .17f, tan(Portal.radius(.5f)) / 1.32f, .0001f)
        p.tick(true, 63f, .7f, 17f)
        assertTrue(p.at(-63f, 17f) > p.at(-63f, -67f))
        p.tick(true, -155f, .44f)
        assertTrue(p.complete)
        assertEquals(1f, p.weight, 0f)
        p.tick(false, 20f, .56f, 8f)
        assertTrue(p.at(-20f, 8f) < p.at(-20f, 82f))
        p.tick(false, 0f, .58f)
        assertTrue(p.complete)
        assertEquals(0f, p.weight, 0f)
    }

    @Test
    fun apertureGlowGeometryIsClosedAndStable() {
        for (t in 0..40) {
            val a = Portal.corrugation(0f, t / 10f, 1f)
            val b = Portal.corrugation(2 * PI.toFloat(), t / 10f, 1f)
            assertEquals(a, b, .00001f)
            assertTrue(abs(a) < .022f)
        }
    }

    @Test
    fun freshDropsGrowWithoutClippedTrails() {
        for (i in -80..100) {
            val gap = i / 100f
            val value = FallEnvelope.reveal(gap)
            assertTrue(value in 0f..1f)
            val tail = FallEnvelope.tail(1.39f, gap)
            assertTrue(tail >= 0f)
            assertTrue(tail <= max(0f, gap))
            if (gap <= 0f) assertEquals(0f, value, 0f)
            if (gap > .26f) assertEquals(1f, value, .0001f)
        }
    }

    @Test
    fun returnToRealityAlwaysKeepsLiveFallingObjects() {
        val w = Weather()
        val eye = Point3(0f, 1.62f, 0f)
        for (i in 0..780) {
            val sky = i in 120..375
            val kind = (i / 130) % 6
            w.advance(.016f, eye, kind, field, sky, 0f, null, 100)
            val seen =
                w.drops.take(100).count { d ->
                    val gap =
                        FallEnvelope.height(d.pos.x, d.pos.z) -
                            (d.pos.y - eye.y) -
                            .85f * d.diameter
                    d.mark == null &&
                        d.velocity < 0 &&
                        d.pos.z < -.55f &&
                        abs(d.pos.x) < -d.pos.z &&
                        gap > .10f &&
                        d.age > .2f
                }
            assertTrue("empty weather at " + i, seen > 0)
        }
    }
}
