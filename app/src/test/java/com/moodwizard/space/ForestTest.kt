package com.moodwizard.space

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ForestTest {
    private fun bed() =
        File("src/main/assets/forest-bed.bin").inputStream().use { ForestBed.read(it) }

    @Test
    fun fullCircuitHasNoDeadEnds() {
        for (start in MagicScene.entries) {
            val scenes = generateSequence(start) { it.next() }.take(3).toSet()
            assertEquals(MagicScene.entries.toSet(), scenes)
            assertEquals(start, start.next().next().next())
            for (s in scenes) assertTrue(File("src/main/assets/" + s.track).length() > 100000)
        }
    }

    @Test
    fun noJumpOnReversingTheFade() {
        val b = SceneBlend()
        b.step(MagicScene.COAST, .32f)
        for (s in
            listOf(MagicScene.ISLAND, MagicScene.FOREST, MagicScene.COAST, MagicScene.ISLAND)) {
            val before = MagicScene.entries.map { b.amount(it) }
            b.step(s, 0f)
            assertEquals(before, MagicScene.entries.map { b.amount(it) })
            repeat(18) {
                b.step(s, .019f)
                for (i in -1..7) {
                    val w = MagicScene.entries.map { b.amount(it, i) }
                    assertTrue(w.all { it in 0f..1f })
                    assertEquals(1f, w.sum(), .00002f)
                }
            }
        }
        b.step(MagicScene.ISLAND, 1f)
        assertTrue(b.settled)
        assertEquals(1f, b.amount(MagicScene.ISLAND), 0f)
    }

    @Test
    fun threeTrackMixIsConstantPowerAndRespectsExit() {
        val mix = MusicMix()
        repeat(48) { mix.advance(.034f, true, MagicScene.FOREST) }
        assertEquals(.44f, mix.forest, .0001f)
        for (scene in
            listOf(MagicScene.COAST, MagicScene.FOREST, MagicScene.ISLAND, MagicScene.COAST)) {
            repeat(16) {
                mix.advance(.033f, true, scene)
                val power = MagicScene.entries.sumOf { mix.gain(it).toDouble().pow(2) }
                assertEquals(.44, sqrt(power), .0001)
            }
        }
        repeat(25) { mix.advance(.033f, false, MagicScene.COAST) }
        assertEquals(0f, mix.forest + mix.grove + mix.shore, 0f)
    }

    @Test
    fun polarGridStaysContinuousAtTheSeam() {
        val b = bed()
        assertEquals(0f, b.localY(0f, 0f), .001f)
        for (i in 0..74) {
            val z = -i * .1f
            assertEquals(b.localY(-.00001f, z), b.localY(.00001f, z), .002f)
            for (deg in 0..359 step 7) {
                assertTrue(b.localY(z * cos(rad(deg.toFloat())), z * sin(rad(deg.toFloat()))) in -.1f..1.6f)
            }
        }
    }

    @Test
    fun heightsFollowTheWorldAnchorAndCrossfade() {
        val b = bed()
        b.place(Point3(4f, 1.4f, -2f), 90f)
        b.weight = 1f
        val h = b.localY(1.54f, -2.19f)
        assertEquals(1f + h, b.worldY(4f - 2.19f, -2f - 1.54f, 1f), .0001f)
        b.weight = 0f
        assertEquals(1f, b.worldY(4f - 2.19f, -2f - 1.54f, 1f), 0f)
    }

    @Test
    fun invalidMapsAreRejected() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeInt(4096)
            it.writeInt(-1)
            it.writeFloat(Float.NaN)
        }
        assertTrue(
            runCatching { ForestBed.read(ByteArrayInputStream(bytes.toByteArray())) }.isFailure
        )
    }

    @Test
    fun firefliesStayInTheMiddleAndFarDistance() {
        val rng = Random(1039)
        val bugs = List(152) { Firefly(it, rng) }
        val bins = IntArray(8)
        for (b in bugs) {
            b.fly(0f)
            bins[((atan2(b.px, -b.pz) + 2 * PI) / (PI / 4)).toInt() % 8]++
            var lo = 1f
            var hi = 0f
            for (k in 0..300) {
                b.fly(k * .071f)
                assertTrue(hypot(b.px, b.pz) in 2.3f..6.6f)
                assertTrue(b.py in .2f..3f)
                assertTrue(b.diameter in .001f..0.28f)
                lo = min(lo, b.diameter)
                hi = max(hi, b.diameter)
                val prev = Point3(b.px, b.py, b.pz)
                b.fly(k * .071f + .016f)
                assertTrue(abs(prev.x - b.px) + abs(prev.z - b.pz) + abs(prev.y - b.py) < .03f)
            }
            assertTrue(hi > lo * 2)
        }
        assertTrue(bins.all { it > 0 })
    }

    @Test
    fun thrownSpellLandsOnTheBank() {
        val b = bed().apply { weight = 1f }
        val orb = Comet(Cast(Point3(1.3f, 1.2f, -.6f), Point3(.1f, .25f, -.4f), .6f, 0f, 0, 0L))
        val field = ContactField()
        repeat(160) { orb.step(.012f, field, true, 0f, b) }
        val hit = checkNotNull(orb.landed)
        assertEquals(b.localY(hit.x, hit.z) + .012f, hit.y, .025f)
    }
}
