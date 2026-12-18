package com.moodwizard.space

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Paired deterministic synthetic replays. A positive requires exactly one expected event. An
 * ambiguous gesture must emit nothing. No camera images or device data. Run main() on the old and
 * new GestureGate implementations with the same file.
 */
class GestureReplayTest {
    private data class Scene(val name: String, val expected: Cue, val samples: List<Frame>)

    private data class Frame(
        val t: Long,
        val right: Point3?,
        val left: Point3? = null,
        val pinch: Float = .07f,
        val armed: Boolean = false,
        val sky: Boolean = false,
    )

    private data class Totals(
        var trials: Int = 0,
        var correct: Int = 0,
        var unexpected: Int = 0,
        var repeated: Int = 0,
    )

    companion object {
        private fun ease(f: Float) = .5f - .5f * cos(f.coerceIn(0f, 1f) * PI).toFloat()

        private fun cases(): Sequence<Scene> = sequence {
            val rand = Random(172061)
            fun jitter() = (rand.nextFloat() - .5f) * .004f
            val idleLeft = Point3(-.232f, -.207f, -.466f)
            for (dt in listOf(16L, 33L, 50L, 75L)) {
                // Test short, medium and full sweeps with both incoming signs. Include
                // mixed axes, a resting left hand, and one missing palm at the turn.
                for (range in listOf(.07f, .09f, .12f, .18f, .235f)) for (leg in
                    listOf(165L, 290L, 465L, 640L)) for (lean in
                    listOf(.06f, .41f, .66f)) for (dir in listOf(-1, 1)) for (kind in
                    listOf(Cue.CHANGE, Cue.ENTER, Cue.EXIT)) for (variant in 0..2) {
                    val sky = kind == Cue.EXIT
                    val frames = mutableListOf<Frame>()
                    if (sky) frames.add(Frame(0, null, sky = true))
                    for (time in 0L..(2 * leg + 350L) step dt) {
                        val f = (time - 200L).toFloat() / leg
                        val d = range * dir * ease(if (f < 1) f else 2 - f)
                        val x = .196f + jitter() + (if (kind == Cue.CHANGE) d else d * lean)
                        val y = -.18f + jitter() + d * (if (kind == Cue.CHANGE) .24f else .45f)
                        val z = -.49f + jitter() - (if (kind == Cue.CHANGE) d * lean else d)
                        val lost = variant == 2 && time in (leg + 200) until (leg + dt + 200)
                        frames +=
                            Frame(
                                time + 2000L,
                                if (lost) null else Point3(x, y, z),
                                if (variant == 1) idleLeft else null,
                                if (variant == 2) .34f else .08f,
                                sky = sky,
                            )
                    }
                    yield(Scene(kind.name, kind, frames))
                }
                for (hold in listOf(155L, 220L, 320L, 500L)) for (distance in
                    listOf(.046f, .065f, .095f, .144f)) for (flightMs in
                    listOf(90L, 160L, 215L)) for (grip in listOf(.73f, .93f)) for (variant in
                    0..3) {
                    val frames = mutableListOf<Frame>()
                    for (time in 0L..(hold + flightMs + 405L) step dt) {
                        val f = (time - 182L - hold).toFloat() / flightMs
                        val d = distance * ease(f)
                        val gripEnd = if (variant == 2) .68f else .91f
                        val strength =
                            when {
                                time < 182L -> .1f
                                f < gripEnd -> grip
                                f < 1.05f -> .37f
                                else -> .08f
                            }
                        val tip =
                            Point3(
                                .236f + .17f * d + jitter(),
                                -.22f + .43f * d + jitter(),
                                -.45f - d + jitter(),
                            )
                        val lost =
                            variant == 3 && time in (182L + hold / 2) until (182L + hold / 2 + dt)
                        frames +=
                            Frame(
                                time,
                                if (lost) null else tip,
                                if (variant == 1) idleLeft else null,
                                strength,
                            )
                    }
                    yield(Scene("THROW", Cue.THROW, frames))
                }
                // Fully scripted non-events. Cases cover random, diagonal, slow, one-way,
                // bilateral, tracking and click artefacts, both while armed and disarmed.
                for (sign in listOf(1, -1)) for (kind in 0..12) for (variant in 0..9) {
                    val frames = mutableListOf<Frame>()
                    val leg = 230f + variant * 40
                    val a = .145f + .006f * variant
                    for (time in 0L..1750L step dt) {
                        val f = (time - 150) / leg
                        val d = a * sign * ease(if (f < 1) f else 2 - f)
                        var hand = Point3(.216f + jitter(), -.206f + jitter(), -.505f + jitter())
                        var other: Point3? = null
                        var pin = .11f
                        var armed = false
                        when (kind) {
                            0 ->
                                hand =
                                    hand.copy(
                                        x = hand.x + .018f * sin(time * .049f),
                                        z = hand.z + .012f * cos(time * .050f),
                                    )
                            1 -> hand = hand.copy(x = hand.x + sign * ease(f) * a)
                            2 -> hand = hand.copy(z = hand.z - sign * ease(f) * a)
                            3 -> hand = hand.copy(y = hand.y + d)
                            4 -> hand = hand.copy(x = hand.x + d, z = hand.z + d * .95f)
                            5 -> {
                                hand = hand.copy(x = hand.x + d * .70f)
                                other = hand.copy(x = -hand.x)
                            }
                            6 -> {
                                hand = hand.copy(z = hand.z - d)
                                other = hand.copy(x = -hand.x)
                            }
                            7 -> if (time in 400L until 400 + dt) hand = hand.copy(z = hand.z + a)
                            8 -> if (time in 360L..460L) pin = .96f
                            9 -> if (time in 360L..1040L) pin = .92f
                            10 -> {
                                armed = true
                                hand = hand.copy(x = hand.x + d)
                            }
                            11 -> {
                                armed = true
                                pin = .92f
                            }
                            12 -> {
                                if (time in 300L..1400L) pin = .95f
                                hand =
                                    hand.copy(
                                        z =
                                            hand.z -
                                                sign *
                                                    .17f *
                                                    ((time - 300) / 1100f).coerceIn(0f, 1f)
                                    )
                            }
                        }
                        frames += Frame(time, hand, other, pin, armed)
                    }
                    yield(Scene("CONTROL", Cue.NONE, frames))
                }
            }
        }

        private fun run(): Map<String, Totals> {
            val result = linkedMapOf<String, Totals>()
            for (case in cases()) {
                val gate = GestureGate()
                val actual =
                    case.samples
                        .map { gate.update(it.t, it.left, it.right, it.pinch, it.armed, it.sky) }
                        .filterNot { it == Cue.NONE }
                val expected = if (case.expected == Cue.NONE) emptyList() else listOf(case.expected)
                val count = result.getOrPut(case.name) { Totals() }
                count.trials++
                if (actual == expected) count.correct++
                if (actual.any { it != case.expected }) count.unexpected++
                if (actual.size > 1) count.repeated++
            }
            return result
        }

        @JvmStatic
        fun main(args: Array<String>) {
            run().forEach { (name, total) -> println("$name $total") }
        }
    }

    @Test
    fun representativeGestureAndSafetyEnvelope() {
        val scores = run()
        for ((name, score) in scores) {
            assertEquals("$name: $score", 0, score.unexpected)
            assertEquals("$name: $score", 0, score.repeated)
            val threshold =
                when (name) {
                    "CONTROL" -> 1.0
                    "THROW" -> .60
                    else -> .78
                }
            assertTrue("$name: $score", score.correct.toDouble() / score.trials >= threshold)
        }
    }
}
