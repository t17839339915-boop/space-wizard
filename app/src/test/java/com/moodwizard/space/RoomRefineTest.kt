package com.moodwizard.space

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

/** Fixtures are constructed analytically. No room captures are used. */
class RoomRefineTest {
    private val eye = Point3(0f, 1.50f, 0f)

    private fun grid(
        name: String,
        nx: Int,
        ny: Int,
        role: Int = RoomLabel.SEAT,
        fn: (Int, Int) -> Point3,
    ): RoomPatch {
        val n = (nx + 1) * (ny + 1)
        val xyz = FloatArray(n * 3)
        val f = IntArray(nx * ny * 6)
        var j = 0
        for (y in 0..ny) for (x in 0..nx) {
            val p = fn(x, y)
            val k = y * (nx + 1) + x
            xyz[k * 3] = p.x
            xyz[k * 3 + 1] = p.y
            xyz[k * 3 + 2] = p.z
            if (x < nx && y < ny) {
                val i = k + nx + 1
                f[j++] = k
                f[j++] = k + 1
                f[j++] = i + 1
                f[j++] = k
                f[j++] = i + 1
                f[j++] = i
            }
        }
        return RoomPatch(name, xyz, f, IntArray(n) { role })
    }

    private fun plane(name: String, x0: Float, x1: Float, role: Int = RoomLabel.WALL) =
        grid(name, 1, 1, role) { x, y -> Point3(if (x == 0) x0 else x1, y * 2f, -2f) }

    private fun depth(room: RoomSurface, x: Float, y: Float) =
        room.hit(Point3(x, y, 0f), Point3(x, y, -4f))?.point?.z

    @Test
    fun planeStaysFixedFromAllViewpoints() {
        val patch = plane("wall", -1f, 1f)
        val saved = patch.xyz.copyOf()
        val room = refineRoom(RoomSurface(listOf(patch)), eye)
        assertEquals(32, room.triangles)
        assertEquals(4f, room.areaM2, .0001f)
        assertArrayEquals(saved, patch.xyz, 0f)
        for (x in -24..24) for (y in 1..49) assertEquals(
            -2f,
            depth(room, x * .04f, y * .04f)!!,
            .0001f,
        )
        assertNull(depth(room, 1.01f, 1.3f))
    }

    @Test
    fun measuredGapRemainsOpenAndTinySeamsCanWeld() {
        val a = plane("left", -1f, 0f)
        val b = plane("right", .003f, 1f)
        val joined = refineRoom(RoomSurface(listOf(a, b)), eye)
        assertNotNull(depth(joined, .0015f, 1.4f))
        val opening = refineRoom(RoomSurface(listOf(a, plane("right", .09f, 1f))), eye)
        assertNull(depth(opening, .04f, 1.4f))
        for (label in listOf(RoomLabel.DOOR, RoomLabel.WINDOW)) {
            val pane = plane("glass", .003f, 1f, label)
            val separated = refineRoom(RoomSurface(listOf(a, pane)), eye)
            assertNull(depth(separated, .0015f, 1.1f))
        }
    }

    @Test
    fun removesOnlySmallDetachedFragments() {
        val main = plane("main", -1f, 1f)
        val shard = grid("floating", 1, 1) { x, y -> Point3(.015f * x, .01f * y + 1f, -.6f) }
        val big = grid("chair", 1, 1) { x, y -> Point3(.4f + .21f * x, .2f * y + 1f, -1.2f) }
        val room = refineRoom(RoomSurface(listOf(main, shard, big)), eye)
        assertEquals(-2f, depth(room, .01f, 1.006f)!!, .0001f)
        assertEquals(-1.2f, depth(room, .52f, 1.058f)!!, .0001f)
    }

    @Test
    fun trueCurvatureIsAddedBetweenMeasuredVertices() {
        // Coarse cylindrical cushion with radius 0.55m. A straight chord is visibly too flat.
        val cushion =
            grid("cushion", 6, 4) { i, j ->
                val x = (i - 3) * .15f
                Point3(x, 1f + j * .2f, -2f + sqrt(.55f * .55f - x * x))
            }
        val before = RoomSurface(listOf(cushion))
        val after = refineRoom(before, eye)
        val source = depth(before, .075f, 1.31f)!!
        val result = depth(after, .075f, 1.31f)!!
        val ideal = -2f + sqrt(.55f * .55f - .075f * .075f)
        assertTrue(
            "raw=$source refined=$result ideal=$ideal",
            abs(result - ideal) < abs(source - ideal),
        )
        for (x in -43..43) for (y in 101..178) {
            val base = depth(before, x * .01f, y * .01f)!!
            val cooked = depth(after, x * .01f, y * .01f)!!
            assertTrue(abs(cooked - base) < .03f)
        }
    }

    @Test
    fun spikeIsReducedWithoutShavingTheWholeSeat() {
        val seat =
            grid("seat", 4, 4) { i, j ->
                Point3((i - 2) * .05f, 1f + j * .05f, if (i == 2 && j == 2) -1.85f else -2f)
            }
        val refined = refineRoom(RoomSurface(listOf(seat)), eye)
        val peak = depth(refined, 0f, 1.10f)!!
        assertTrue("tip $peak", peak in -1.88f..-1.851f)
        assertEquals(-2f, depth(refined, -.1f, 1.05f)!!, .0001f)
    }

    @Test
    fun retainRightAngleBetweenWallAndTop() {
        val part =
            grid("corner", 2, 3) { i, j ->
                Point3(if (i == 0) -.6f else 0f, 1f + j * .2f, if (i == 2) -2.6f else -2f)
            }
        val result = refineRoom(RoomSurface(listOf(part)), eye)
        val tile = result.patches.single()
        for (i in tile.labels.indices) {
            val x = tile.xyz[3 * i]
            val z = tile.xyz[3 * i + 2]
            assertTrue(abs(x) < .0001f || abs(z + 2f) < .0001f)
        }
    }

    @Test
    fun typicalSparseScanIsBoundedAndConformingOnPartialSplits() {
        val wall = grid("large", 51, 26) { i, j -> Point3((i - 25) * .122f, j * .13f, -2.4f) }
        val source = RoomSurface(listOf(wall))
        val room = refineRoom(source, eye)
        assertEquals(2652, source.triangles)
        assertTrue(room.triangles in 20000..38400)
        assertEquals(source.areaM2, room.areaM2, .004f)
        val p = room.patches.single()
        val counts = mutableMapOf<Long, Int>()
        for (k in p.indices.indices step 3) {
            for (j in 0..2) {
                val a = p.indices[k + j]
                val b = p.indices[k + (j + 1) % 3]
                val key = (minOf(a, b).toLong() shl 20) or maxOf(a, b).toLong()
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        for ((key, value) in counts) {
            assertTrue(value in 1..2)
            if (value == 2) continue
            val a = (key ushr 20).toInt() * 3
            val b = (key and 0xfffffL).toInt() * 3
            val x = p.xyz[a]
            val y = p.xyz[a + 1]
            assertTrue(
                x == p.xyz[b] && (x == -25 * .122f || x == 26 * .122f) ||
                    y == p.xyz[b + 1] && (y == 0f || y == 26 * .13f)
            )
        }
    }
}
