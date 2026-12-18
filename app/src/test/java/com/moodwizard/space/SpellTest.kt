package com.moodwizard.space

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM only. Pixel callbacks stand in for an authorised, already decoded source. */
class SpellTest {
    private val red = 0xffff0000.toInt()
    private val blue = 0xff0000ff.toInt()
    private val white = 0xffffffff.toInt()
    private val background = 0xffadadad.toInt()
    private val stream = Stream(0.5f, 0.3f, 1.2f, 0f, 1f, 0.5f)

    private fun near(expected: Float, actual: Float, message: String = "") {
        assertEquals(message, expected, actual, 0.00005f)
    }

    private fun opaqueFive(colors: List<Int>) {
        assertEquals(5, colors.size)
        assertTrue(colors.all { it ushr 24 == 255 })
    }

    @Test
    fun colorChannelsClampAndBlendNeverInheritsTransparency() {
        assertEquals(0xff00feff.toInt(), rgb(-1, 254, 256))
        val channels = rgb(12, 128, 243)
        assertEquals(listOf(12, 128, 243), listOf(channels.r(), channels.g(), channels.b()))
        assertEquals(red, blend(0xff0000, blue, -3f))
        assertEquals(blue, blend(red, 0x0000ff, 4f))
        assertEquals(0xff800080.toInt(), blend(red, blue, 0.5f))
        assertEquals(white, blend(white, white, 0.643f))
    }

    @Test
    fun invalidImageDimensionsFailBeforeTouchingPixels() {
        for ((w, h) in listOf(0 to 1, 1 to 0, -1 to 3, 2 to -12)) {
            assertThrows(IllegalArgumentException::class.java) {
                palette(w, h) { _, _ -> throw AssertionError("invalid coordinates requested") }
            }
        }
    }

    @Test
    fun unusablePixelsGiveStableFallbackAndDoNotBiasValidOnes() {
        val empty = palette(1, 1) { _, _ -> 0 }
        opaqueFive(empty)
        assertEquals(empty, palette(13, 7) { x, _ -> if (x % 2 == 0) 0x63ffffff else rgb(9, 9, 9) })
        val onlyRed = palette(1, 1) { _, _ -> red }
        val sparse =
            palette(11, 11) { x, y ->
                when {
                    x == 0 && y == 0 -> 0x64ff0000
                    x == 5 && y == 5 -> 0x6300ff00
                    else -> rgb(0, 0, 0)
                }
            }
        assertEquals(onlyRed, sparse)
        assertNotEquals(empty, palette(1, 1) { _, _ -> rgb(0, 10, 0) })
    }

    @Test
    fun singlePixelAndFlatFramesGetFiveStableShadesWithPreservedHue() {
        for (c in listOf(red, blue, white, background, rgb(26, 10, 20))) {
            val flat = palette(123, 87) { _, _ -> c }
            opaqueFive(flat)
            assertEquals(flat, palette(1, 1) { _, _ -> c })
            assertTrue(flat.toSet().size >= 4)
        }
        val brightRed = palette(1, 1) { _, _ -> red }.first()
        assertEquals(rgb(255, 18, 17), brightRed)
        val darkRed = palette(2, 2) { _, _ -> rgb(20, 0, 0) }.first()
        assertTrue(darkRed.r() > 20 && darkRed.r() > 2 * darkRed.g())
        assertTrue(darkRed.r() < brightRed.r())
    }

    @Test
    fun darkClustersThatBrightenToSameRedCannotOccupyEverySlot() {
        val colors = palette(2, 1) { x, _ -> rgb(if (x == 0) 88 else 144, 0, 0) }
        opaqueFive(colors)
        assertEquals(rgb(182, 18, 17), colors.first())
        assertTrue(colors.toSet().size >= 4)
    }

    @Test
    fun fiveSaturatedBandsSurviveClusteringAndSerialization() {
        val bands = listOf(red, rgb(0, 255, 0), blue, rgb(255, 255, 0), rgb(0, 255, 255))
        val result = palette(100, 45) { x, _ -> bands[x / 20] }
        opaqueFive(result)
        assertEquals(bands.map { blend(it, 0xfffaf3, 0.07f) }.toSet(), result.toSet())
        val saved = Spell(mask = 0b110011, colors = result)
        assertEquals(result, Spell.from(saved.encode())?.colors)
    }

    @Test
    fun smallSaturatedLampIsNotLostInAFlatBackground() {
        val lamp = rgb(244, 91, 14)
        val colors =
            palette(64, 64) { x, y -> if (x in 30..33 && y in 30..33) lamp else background }
        opaqueFive(colors)
        assertTrue(colors.first().r() - colors.first().b() < 15)
        assertTrue(colors.take(2).any { it.r() > 225 && it.b() < 55 })
    }

    @Test
    fun centralSubjectWinsAgainstEqualAreaOfMatchingBrightness() {
        // Swap equal saturation/brightness hues, keeping the large centre weight.
        for ((central, edge) in listOf(red to blue, blue to red)) {
            val colors = palette(8, 8) { x, _ -> if (x in 2..5) central else edge }
            assertEquals(blend(central, 0xfffaf3, 0.07f), colors.first())
        }
    }

    @Test
    fun opaqueNoiseIsDeterministicAndSamplesStayInBounds() {
        fun read(w: Int, h: Int): List<Int> {
            var touched = 0
            val result =
                palette(w, h) { x, y ->
                    assertTrue(x in 0 until w && y in 0 until h)
                    touched++
                    rgb((x * 9 + y * 3) and 255, (x * 7 + y * 19) and 255, (x xor y) and 255)
                }
            assertTrue("Unexpected sample count $touched for $w x $h", touched in 1..28_000)
            opaqueFive(result)
            return result
        }
        for ((w, h) in listOf(1 to 16384, 8193 to 1, 167 to 167, 512 to 512, 4032 to 3024)) {
            assertEquals(read(w, h), read(w, h))
        }
    }

    @Test
    fun eachEffectHasAnIconNameAUniqueTitleAndUsablePreset() {
        assertEquals(6, effects.size)
        for (series in listOf(effects, signs, titles)) {
            assertEquals(effects.size, series.toSet().size)
            assertTrue(series.none { it.isBlank() })
        }
        assertEquals(effects.size, colorSets.size)
        colorSets.forEach { opaqueFive(it) }
        effects.indices.forEach { k ->
            val spell = Spell(1 shl k, colorSets[k])
            assertEquals(listOf(k), spell.kinds)
            assertEquals(titles[k], spell.title)
            assertEquals(spell, spell.toggle(k))
        }
        assertThrows(IllegalArgumentException::class.java) { Spell().toggle(-1) }
        assertThrows(IllegalArgumentException::class.java) { Spell().toggle(effects.size) }
    }

    @Test
    fun all63MixturesRemainNonEmptyAndEveryToggleIsLocal() {
        for (mask in 1..63) {
            val spell =
                Spell(mask = mask, colors = colorSets[mask % 6], wind = -0.47f, tint = 0.29f)
            val indices = effects.indices.filter { mask and (1 shl it) != 0 }
            assertEquals(indices, spell.kinds)
            if (indices.size > 1)
                assertEquals(indices.joinToString(" · ") { effects[it] }, spell.title)
            for (k in effects.indices) {
                val toggled = spell.toggle(k)
                val changed = (mask xor (1 shl k)).takeIf { it != 0 } ?: mask
                assertEquals(spell.copy(mask = changed), toggled)
                assertTrue(toggled.kinds.isNotEmpty())
                if (changed != mask) assertEquals(spell, toggled.toggle(k))
            }
            assertEquals(spell.copy(source = "收藏色谱"), Spell.from(spell.encode()))
        }
    }

    @Test
    fun savedRecipeStripsOriginalSourceWithoutChangingChannelsOrOrder() {
        val spell =
            Spell(
                mask = 0b101101,
                colors = listOf(red, white, background, blue, red),
                density = 0.12f,
                speed = 2f,
                scale = 0.45f,
                glow = 1f,
                wind = -1f,
                tint = 0f,
                source = "content://private/pictures/42|name\nnext",
            )
        val encoded = spell.encode()
        assertFalse(encoded.contains("private"))
        assertFalse(encoded.contains('\n'))
        assertEquals(8, encoded.split('|').size)
        assertEquals(encoded, spell.copy(source = "照片").encode())
        val recovered = requireNotNull(Spell.from(encoded))
        assertEquals(spell.copy(source = "收藏色谱"), recovered)
        assertEquals(encoded, recovered.encode())
    }

    @Test
    fun repeatedRecipeRoundTripsAreStableAcrossFractionalSettings() {
        val rng = Random(741)
        repeat(125) {
            val sample =
                Spell(
                    rng.nextInt(1, 64),
                    List(5) { rgb(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256)) },
                    0.12f + rng.nextFloat() * 1.18f,
                    0.15f + rng.nextFloat() * 1.85f,
                    0.45f + rng.nextFloat() * 1.10f,
                    rng.nextFloat(),
                    rng.nextFloat() * 2 - 1,
                    rng.nextFloat(),
                )
            val encoded = sample.encode()
            val once = requireNotNull(Spell.from(encoded))
            assertEquals(sample.copy(source = "收藏色谱"), once)
            assertEquals(encoded, once.encode())
            assertEquals(once, Spell.from(once.encode()))
        }
    }

    @Test
    fun outOfRangeFiniteSettingsAreClampedAndMissingAlphaIsMadeOpaque() {
        val colors = listOf(0, 1, -1, 0x00ff00, 0x112233).map { it or (255 shl 24) }
        fun read(v: String) = Spell.from("3|0,1,-1,65280,1122867|$v|$v|$v|$v|$v|$v")
        assertEquals(Spell(3, colors, 0.12f, 0.15f, 0.45f, 0f, -1f, 0f, "收藏色谱"), read("-999"))
        assertEquals(Spell(3, colors, 1.3f, 2f, 1.55f, 1f, 1f, 1f, "收藏色谱"), read("999"))
    }

    @Test
    fun damagedRecipesFailIndividuallyWithoutPoisoningNeighbouringOnes() {
        val a = Spell().encode()
        val b = Spell(63, colorSets[3]).encode()
        val pieces = a.split('|')
        val bad =
            mutableListOf("", " ", "invalid", a.substringBeforeLast('|'), a + "|", a + "|extra")
        fun change(index: Int, value: String) =
            pieces.toMutableList().also { it[index] = value }.joinToString("|")
        for (mask in listOf("-1", "0", "64", "128", "-73", "42.9")) bad += change(0, mask)
        for (colors in
            listOf("0", "1,2,3,4", "1,2,3,4,5,6", "1,no,3,4,5", "1,,3,4,5", "1,2,3,4,2147483648")) {
            bad += change(1, colors)
        }
        for (i in 2..7) for (v in listOf("", "NaN", "Infinity", "-Infinity", "1e120", "nil")) {
            bad += change(i, v)
        }
        for (line in bad) assertNull("Unexpectedly loaded $line", Spell.from(line))
        val shelf = (listOf(a) + bad + listOf(b)).joinToString("\n")
        assertEquals(listOf(a, b), shelf.lines().mapNotNull { Spell.from(it)?.encode() })
    }

    @Test
    fun centredDropPreservesDepthAcceleratesAndLeansWithWind() {
        val atHalf = flight(2, stream, 0f, 0f, 0f)
        near(0.3f, atHalf.x)
        near(-1.2f, atHalf.z)
        near(0.24975f, atHalf.y)
        near(0.092f * 0.82f, atHalf.size)
        near(0.23f, atHalf.tail)
        near(0f, atHalf.rotation)
        val falling =
            listOf(0.2f, 0.4f, 0.6f).map { flight(2, stream.copy(phase = it), 0f, 0f, 0f) }
        assertTrue(falling[1].y - falling[2].y > falling[0].y - falling[1].y)
        val blowing = flight(2, stream, 0f, 1f, 0f)
        near(0.312f, blowing.x - atHalf.x)
        near(12f, blowing.rotation)
        near(atHalf.y, blowing.y)
        near(atHalf.z, blowing.z)
    }

    @Test
    fun meteorKeepsItsSlopeAndHasTheLongestTail() {
        val early = flight(1, stream.copy(phase = 0.24f), 0f, 0f, 0f)
        val later = flight(1, stream.copy(phase = 0.65f), 0f, 0f, 0f)
        near(0.98f, (early.x - later.x) / (early.y - later.y))
        assertTrue(early.x > later.x && early.y > later.y)
        near(-44f, later.rotation)
        near(1.4f, later.tail)
        for (k in effects.indices.filterNot { it == 1 }) {
            assertTrue(flight(k, stream, 0f, 0f, 0f).tail < later.tail)
        }
    }

    @Test
    fun yawRotatesTheWholePathWithoutChangingFallOrSize() {
        val t = 0.923f
        for (k in effects.indices) {
            val front = flight(k, stream, t, -0.44f, 0.66f)
            for (a in listOf(0.27f, (PI / 2).toFloat(), -1.83f, PI.toFloat())) {
                val turned = flight(k, stream.copy(angle = a), t, -0.44f, 0.66f)
                near(front.x * cos(a) - front.z * sin(a), turned.x)
                near(front.x * sin(a) + front.z * cos(a), turned.z)
                near(front.y, turned.y)
                near(front.tail, turned.tail)
                near(front.size, turned.size)
                near(front.rotation, turned.rotation)
            }
        }
    }

    @Test
    fun windMovesInLocalHorizontalDirectionForAllKinds() {
        for (a in listOf(0f, 0.88f, 2.34f, -1.49f)) for (k in effects.indices) {
            val s = stream.copy(angle = a)
            val left = flight(k, s, 0f, -1f, 0.5f)
            val right = flight(k, s, 0f, 1f, 0.5f)
            near(0.624f * cos(a), right.x - left.x)
            near(0.624f * sin(a), right.z - left.z)
            near(left.y, right.y)
            near(left.size, right.size)
            near(left.tail, right.tail)
        }
    }

    @Test
    fun boostOnlyInflatesTheObjectAndDoesNotJumpItsPosition() {
        for (k in effects.indices) {
            val a = flight(k, stream, 0.15f, 0.33f, 0f)
            val b = flight(k, stream, 0.15f, 0.33f, 1f)
            assertEquals(a, b.copy(size = a.size))
            near(1.07f / 0.82f, b.size / a.size)
            val larger = flight(k, stream.copy(size = 1.5f), 0.15f, 0.33f, 0f)
            near(a.size * 1.5f, larger.size)
        }
    }

    @Test
    fun particleFadesAtBothEndsInsteadOfReappearingAtFullScale() {
        for (k in effects.indices) {
            fun sample(phase: Float) = flight(k, stream.copy(phase = phase), 0f, 0f, 1f)
            val middle = sample(0.4f)
            val first = sample(0f)
            val last = sample(0.99999f)
            val next = sample(1f)
            assertTrue(first.size > 0 && first.size < middle.size * 0.01f)
            assertTrue(last.tail > 0 && last.tail < middle.tail * 0.01f)
            near(first.size, next.size)
            near(first.tail, next.tail)
            near(middle.size * 0.5f, sample(0.045f).size)
            near(middle.tail * 0.5f, sample(0.925f).tail)
        }
    }

    @Test
    fun sixProfilesHaveDistinctDepthAndRotationBehaviour() {
        val s = stream.copy(phase = 0.32f)
        val all = effects.indices.map { flight(it, s, 0f, 0f, 0f) }
        assertEquals(6, all.toSet().size)
        for (k in 0..2) near(-s.span, all[k].z)
        assertTrue(abs(all[3].z + s.span) > 0.02f)
        assertTrue(abs(all[4].z + s.span) > abs(all[3].z + s.span))
        assertTrue(abs(all[5].z + s.span) > abs(all[4].z + s.span))
        assertTrue(all[5].rotation in -30f..30f)
        assertNotEquals(all[5].y, all[0].y)
    }

    @Test
    fun seededDropResetsAfterOneCycleAndFasterSeedArrivesEarlier() {
        val slow = stream.copy(phase = 0.11f, seed = 0f)
        val fast = slow.copy(seed = 1f)
        val slowFall = flight(2, slow, 0.6f, 0f, 0f)
        val fastFall = flight(2, fast, 0.6f, 0f, 0f)
        assertTrue(fastFall.y < slowFall.y)
        val next = flight(2, slow, 0.6f + 1f / (0.48f * 0.68f), 0f, 0f)
        near(slowFall.x, next.x)
        near(slowFall.y, next.y)
        near(slowFall.z, next.z)
        near(slowFall.size, next.size)
        near(slowFall.tail, next.tail)
    }

    @Test
    fun longSessionProducesOnlyFinitePositivePredictableParticles() {
        val random = Random(63)
        for (k in effects.indices) repeat(300) {
            val s =
                Stream(
                    random.nextFloat(),
                    random.nextFloat() * 4 - 2,
                    0.5f + random.nextFloat() * 3,
                    random.nextFloat() * 6 - 3,
                    0.45f + random.nextFloat() * 1.10f,
                    random.nextFloat(),
                )
            val time = random.nextFloat() * 7200f
            val wind = random.nextFloat() * 2 - 1
            val magic = random.nextFloat()
            val a = flight(k, s, time, wind, magic)
            assertEquals(a, flight(k, s, time, wind, magic))
            assertTrue(listOf(a.x, a.y, a.z, a.size, a.tail, a.rotation).all { it.isFinite() })
            assertTrue(a.size > 0f && a.tail > 0f)
            assertTrue(a.y in -2.24f..1.88f)
        }
    }
}
