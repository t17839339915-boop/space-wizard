package com.moodwizard.space

import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class LandingTest {
    private val field = ContactField()
    private val eye = Point3(0f, 1.55f, 0f)
    private val blend = SceneBlend()

    private fun grid(scene: String) =
        GroundGrid.read(File("src/main/assets/landing-" + scene + ".bin").inputStream())

    private val terrain by lazy {
        LandscapeSurface(grid("coast"), grid("island"), grid("forest"), blend)
    }

    private fun highCast() =
        Cast(Point3(0.12f, 2.35f, -0.4f), Point3(0.12f, 2.2f, -1.9f), 1f, 0f, 1, 15L)

    @Test
    fun highThrowNeverBurstsInMidairAndTrailsFadeAfterImpact() {
        val orb = Comet(highCast(), eye)
        repeat(153) { orb.step(0.01f, field, false, 0f) }
        assertNull(orb.landed)
        assertTrue(orb.pos.y > 0f)
        repeat(20) { if (orb.landed == null) orb.step(0.01f, field, false, 0f) }
        assertEquals(0.012f, orb.landed!!.y, 0.001f)
        assertEquals(1f, orb.body, 0f)
        assertTrue(orb.tail.isNotEmpty())
        orb.step(0.09f, field, false, 0f)
        assertTrue(orb.body in 0.1f..0.99f && orb.tailLight in 0.1f..0.99f)
        orb.step(0.22f, field, false, 0f)
        assertEquals(0f, orb.body, 0f)
        assertTrue(orb.tail.isEmpty())
        assertFalse(orb.complete)
        orb.step(0.60f, field, false, 0f)
        assertTrue(orb.complete)
    }

    @Test
    fun fourthLaunchAndRealmSwitchKeepEarlierShotsAlive() {
        val volley = Volley()
        var first: Comet? = null
        repeat(132) { i ->
            volley.advance(
                if (i % 40 == 0) highCast() else null,
                eye,
                0.01f,
                field,
                i in 30..90,
                0f,
                terrain,
            )
            if (i == 0) first = volley.shots.first()
            assertSame(first, volley.shots.first())
        }
        assertEquals(4, volley.shots.size)
        val all = volley.shots.toList()
        repeat(300) { volley.advance(null, eye, 0.01f, field, false, 0f, null) }
        assertTrue(all.all { it.landed != null && it.complete })
        assertTrue(volley.shots.isEmpty())
    }

    @Test
    fun fadingOutOverBudgetParticlesFinishEvenFarFromTheHead() {
        val w = Weather()
        w.advance(0f, eye, 0, field, false, 0f, null, 120)
        val d = w.drops.last()
        d.pos = Point3(0f, 1.2f, -5.2f)
        d.age = 14.1f
        d.velocity = -0.81f
        repeat(30) { w.advance(0.02f, eye, 0, field, false, 0f, null, 48) }
        assertTrue(d.age > 14f && d.pos.z < -5f && d.pos.y < 1f)
        for (i in 0..90) {
            w.advance(0.016f, eye, 0, field, false, 0f, null, 48)
            if (d.mark != null) break
        }
        assertNotNull(d.mark)
        repeat(25) { w.advance(0.02f, eye, 0, field, false, 0f, null, 48) }
        assertTrue(d.end in 0.1f..0.7f && d.age >= 0)
        repeat(30) { w.advance(0.02f, eye, 0, field, false, 0f, null, 48) }
        assertTrue(d.age < 0f)
    }

    @Test
    fun closeLandingIsVisibleWhenLookingDown() {
        val view = DropView()
        for (yaw in 0..359 step 9) {
            view.aim(yaw.toFloat(), -86f)
            assertEquals(1f, view.visibility(0.01f, -1.55f, 0.015f), 0f)
            assertEquals(1f, view.visibility(-0.28f, -1.46f, 0.41f), 0f)
            assertEquals(0f, view.visibility(0.09f, -0.07f, 0.13f), 0f)
        }
    }

    @Test
    fun sphereNeverSeparatesTheVirtualTerrainFromEffects() {
        for (fps in listOf(20, 60, 72, 90)) {
            val wave = Portal()
            for (sky in listOf(true, false, true)) {
                repeat(fps * 2) {
                    wave.tick(sky, 32f, 1f / fps, -21f)
                    val draw = EffectView.select(true, wave.source)
                    assertEquals(wave.portalVisible, draw.inside)
                    assertEquals(!wave.wholeSphere, draw.outside)
                    assertEquals(EffectView.STAGE, EffectView.select(false, wave.source))
                }
            }
        }
    }

    @Test
    fun slopeAndRootContactsMatchTheMeshesAtArbitraryYaw() {
        assertEquals(0.068f, terrain.coast.height(0f, -3f), 0.0011f)
        assertEquals(0.289f, terrain.coast.height(0f, -5f), 0.0011f)
        assertEquals(0.713f, terrain.island.height(0f, 3.92f), 0.0011f)
        assertEquals(0.537f, terrain.forest.height(0.60f, -4f), 0.0011f)
        for (scene in MagicScene.entries) {
            blend.snap(scene)
            val h = terrain.worldY(0.60f, -4f, 0f)
            val anchor = Point3(1.8f, 1.55f, -0.6f)
            for (yaw in listOf(-172f, 0f, 65f, 90f, 179f)) {
                terrain.anchor(anchor, yaw)
                val a = rad(yaw)
                val x = anchor.x + 0.60f * cos(a) - 4f * sin(a)
                val z = anchor.z - 0.60f * sin(a) - 4f * cos(a)
                assertEquals(h + 0.2f, terrain.worldY(x, z, 0.2f), 0.001f)
            }
            terrain.anchor(eye, 0f)
        }
    }

    @Test
    fun descendingSegmentCannotSkipANarrowRidge() {
        val bank =
            object : LandingSurface {
                override fun worldY(x: Float, z: Float, floor: Float) =
                    max(0f, 0.50f - abs(x - 0.081f) * 10f)
            }
        val hit =
            checkNotNull(virtualContact(Point3(0f, 0.34f, 0f), Point3(0.24f, 0.20f, 0f), 0f, bank))
        assertTrue(hit.x in 0.05f..0.08f)
        assertEquals(0.34f - (hit.x / 0.24f) * 0.14f, hit.y, 0.002f)
    }

    @Test
    fun allEffectsLandInEachWorldAtMultipleFrameRates() {
        for (scene in MagicScene.entries) for (fps in listOf(20, 72, 90)) {
            blend.snap(scene)
            val dt = 1f / fps
            for (k in 0..5) {
                val cast = Comet(highCast().copy(effect = k), eye)
                val w = Weather(100 + k)
                w.advance(0f, eye, k, field, true, 0f, null, 12, 0f, terrain)
                val touched = BooleanArray(12)
                repeat(12 * fps) {
                    if (!cast.complete) cast.step(dt, field, true, 0f, terrain)
                    w.advance(dt, eye, k, field, true, 0f, null, 12, 0f, terrain)
                    for (i in touched.indices) {
                        val d = w.drops[i]
                        val p = d.mark ?: continue
                        assertEquals(terrain.worldY(p.x, p.z, 0f) + 0.002f, p.y, 0.002f)
                        touched[i] = true
                    }
                }
                val p = checkNotNull(cast.landed)
                assertTrue(cast.complete)
                assertTrue(hypot(p.x, p.z) <= terrain.clearRadius + 0.002f)
                assertEquals(terrain.worldY(p.x, p.z, 0f) + 0.012f, p.y, 0.002f)
                assertTrue(
                    "Missing contacts for " + scene + " effect " + k + " at " + fps,
                    touched.all { it },
                )
            }
        }
    }

    @Test
    fun sameGroundDuringEntryKeepsAnExistingRipple() {
        val w = Weather()
        w.advance(0f, eye, 2, field, false, 0f, null, 1)
        val d = w.drops[0]
        d.pos = Point3(0f, 0.008f, -1.4f)
        w.advance(0.025f, eye, 2, field, false, 0f, null, 1)
        val m = checkNotNull(d.mark)
        w.advance(0.025f, eye, 2, field, true, 0f, null, 1)
        assertEquals(m, d.mark)
        assertTrue(d.after > 0f)
    }
}
