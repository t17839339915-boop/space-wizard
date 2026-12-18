package com.moodwizard.space

import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class SurfaceNetTest {
    private val eye = Point3(0f, 1.5f, 0f)

    private fun wall(left: Float = -1f, right: Float = 1f, flip: Boolean = false, z: Float = -2f) =
        RoomPatch(
            "wall",
            floatArrayOf(left, 0.5f, z, right, 0.5f, z, right, 2.5f, z, left, 2.5f, z),
            if (flip) intArrayOf(0, 3, 1, 1, 3, 2) else intArrayOf(0, 1, 2, 0, 2, 3),
            IntArray(4) { RoomLabel.WALL },
        )

    private val table =
        RoomPatch(
            "table",
            floatArrayOf(-1f, 0.5f, -2f, 1f, 1f, -2f, 1f, 1f, -1f, -1f, 0.5f, -1f),
            intArrayOf(0, 1, 2, 0, 2, 3),
            IntArray(4) { RoomLabel.TABLE },
        )

    private fun measured(vararg tiles: RoomPatch) =
        SurfaceNet.sample(RoomSurface(tiles.toList()), eye)

    private fun contains(segment: SurfaceLink, p: Point3): Boolean {
        val a = segment.start
        val b = segment.end
        fun range(value: Float, low: Float, high: Float) =
            value >= minOf(low, high) - 0.00001f && value <= maxOf(low, high) + 0.00001f
        return range(p.x, a.x, b.x) && range(p.y, a.y, b.y) && range(p.z, a.z, b.z)
    }

    @Test
    fun regularFifteenCentimetreGridContainsNoSensorDiagonals() {
        val net = measured(wall())
        assertTrue(net.links.isNotEmpty())
        val xBands = mutableSetOf<Int>()
        val yBands = mutableSetOf<Int>()
        for (s in net.links) {
            assertEquals(-2f, s.start.z, 0.00001f)
            assertEquals(-2f, s.end.z, 0.00001f)
            val vertical = abs(s.start.x - s.end.x) < 0.00001f
            val horizontal = abs(s.start.y - s.end.y) < 0.00001f
            assertTrue(vertical xor horizontal)
            if (vertical) xBands.add((s.start.x * 1000).roundToInt())
            else yBands.add((s.start.y * 1000).roundToInt())
        }
        for (bands in listOf(xBands, yBands)) {
            assertTrue(bands.size in 13..14)
            assertTrue(bands.sorted().zipWithNext().all { (a, b) -> b - a == 150 })
        }
        assertEquals(xBands.size * yBands.size, net.nodes.size)
        for (p in net.nodes) {
            val hits = net.links.filter { contains(it, p) }
            assertTrue(hits.any { abs(it.start.x - it.end.x) < 0.00001f })
            assertTrue(hits.any { abs(it.start.y - it.end.y) < 0.00001f })
        }
    }

    @Test
    fun roomCoordinatesSurviveHeadMotionAndRetriangulation() {
        fun coords(net: SurfaceNet) =
            net.nodes.map { Pair((it.x * 1000f).roundToInt(), (it.y * 1000f).roundToInt()) }.toSet()
        val baseline = measured(wall())
        val later =
            SurfaceNet.sample(RoomSurface(listOf(wall(flip = true))), Point3(0.5f, 1.33f, 0.42f))
        assertEquals(coords(baseline), coords(later))
        assertEquals(coords(baseline).size, baseline.nodes.size)
        val overlap = measured(wall(), wall().copy(id = "replaced"))
        assertEquals(baseline.links.size, overlap.links.size)
        assertEquals(baseline.nodes.size, overlap.nodes.size)
    }

    @Test
    fun nearFurnitureHasBrighterJunctionsOnTheHalfStep() {
        val panel = wall(z = -1.2f)
        val room = measured(panel)
        val table = measured(panel.copy(labels = IntArray(4) { RoomLabel.TABLE }))
        assertTrue(table.nodes.size > 3 * room.nodes.size)
        val columns = table.nodes.map { (it.x * 1000).roundToInt() }.distinct().sorted()
        assertTrue(columns.zipWithNext().all { (a, b) -> b - a == 75 })
    }

    @Test
    fun noLinksBridgeTheUnmeasuredDoorway() {
        val frame = measured(wall(right = -0.25f), wall(left = 0.25f))
        assertTrue(frame.nodes.any { it.x < -0.25f })
        assertTrue(frame.nodes.any { it.x > 0.25f })
        assertTrue(frame.nodes.none { abs(it.x) < 0.24999f })
        for (s in frame.links) {
            assertTrue(
                maxOf(s.start.x, s.end.x) <= -0.24999f || minOf(s.start.x, s.end.x) >= 0.24999f
            )
        }
    }

    @Test
    fun slopedTableSamplesRemainOnTheirSingleMeasuredTriangle() {
        val one = table.copy(indices = intArrayOf(0, 1, 2))
        val frame = measured(one)
        assertTrue(frame.links.size > 8 && frame.nodes.size > 5)
        val points = frame.nodes + frame.links.flatMap { listOf(it.start, it.end) }
        for (p in points) {
            assertEquals(0.75f + 0.25f * p.x, p.y, 0.00001f)
            assertTrue(p.x >= -1.00001f && p.x <= 1.00001f)
            assertTrue(p.z >= -2.00001f && p.z <= 0.5f * p.x - 1.49999f)
        }
    }

    @Test
    fun missingExcludedDegenerateOrNearEyeCoverageStaysEmpty() {
        assertSame(SurfaceNet.EMPTY, measured())
        assertTrue(
            measured(wall().copy(labels = IntArray(4) { RoomLabel.EXCLUDED })).links.isEmpty()
        )
        assertTrue(measured(wall().copy(indices = intArrayOf(0, 0, 0))).links.isEmpty())
        val near =
            wall(-0.06f, 0.06f, z = -0.08f)
                .copy(
                    xyz =
                        floatArrayOf(
                            -0.06f,
                            1.44f,
                            -0.08f,
                            0.06f,
                            1.44f,
                            -0.08f,
                            0.06f,
                            1.56f,
                            -0.08f,
                            -0.06f,
                            1.56f,
                            -0.08f,
                        )
                )
        assertTrue(measured(near).links.isEmpty())
    }

    private fun denseWall(): RoomPatch {
        val cols = 223
        val rows = 224
        val xyz = FloatArray((cols + 1) * (rows + 1) * 3)
        val faces = IntArray(cols * rows * 6)
        var used = 0
        for (y in 0..rows) for (x in 0..cols) {
            val a = y * (cols + 1) + x
            xyz[a * 3] = -4.6f + 9.2f * x / cols
            xyz[a * 3 + 1] = -0.5f + 4f * y / rows
            xyz[a * 3 + 2] = -3f
            if (x == cols || y == rows) continue
            val b = a + cols + 1
            faces[used++] = a
            faces[used++] = a + 1
            faces[used++] = b + 1
            faces[used++] = a
            faces[used++] = b + 1
            faces[used++] = b
        }
        return RoomPatch("dense", xyz, faces, IntArray(xyz.size / 3) { RoomLabel.WALL })
    }

    @Test
    fun largeWallCannotCrowdOutTheCloserTableOrExceedBudget() {
        val alone = measured(table)
        val frame = measured(denseWall(), table)
        assertTrue(frame.links.size in 1000..SurfaceNet.MAX_LINKS)
        assertTrue(frame.nodes.size in 1..SurfaceNet.MAX_NODES)
        assertEquals(alone.links.size, frame.links.count { it.start.z > -2.25f })
        assertEquals(alone.nodes.size, frame.nodes.count { it.z > -2.25f })
        val broad =
            measured(
                wall(-5f, 5f)
                    .copy(
                        xyz =
                            floatArrayOf(
                                -5f,
                                -3.5f,
                                -2f,
                                5f,
                                -3.5f,
                                -2f,
                                5f,
                                6.5f,
                                -2f,
                                -5f,
                                6.5f,
                                -2f,
                            )
                    )
            )
        assertEquals(SurfaceNet.MAX_NODES, broad.nodes.size)
    }

    @Test
    fun cancelledBuildIsNotPublished() {
        var calls = 0
        try {
            SurfaceNet.sample(RoomSurface(listOf(denseWall())), eye) {
                if (++calls == 4) throw CancellationException()
            }
            fail("cancelled capture must stop")
        } catch (expected: CancellationException) {
            assertEquals(4, calls)
        }
    }
}
