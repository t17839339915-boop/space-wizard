package com.moodwizard.space

import java.io.DataInputStream
import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class RoomGeometryTest {
    private val eye = Point3(.08f, 1.60f, .2f)
    private val n = RoomGeometry.STRIDE

    private fun wall(label: Int = RoomLabel.WALL) =
        RoomPatch(
            "plaster",
            floatArrayOf(-1f, 0f, -2f, 1f, 0f, -2f, 1f, 2.4f, -2f, -1f, 2.4f, -2f),
            intArrayOf(0, 1, 2, 3, 2, 0),
            IntArray(4) { label },
        )

    @Test
    fun worldProjectionSurvivesSeparateAnchorsOppositeWindingAndEyeMotion() {
        val board = wall()
        val parts =
            RoomSurface(
                listOf(
                    board.copy(indices = intArrayOf(0, 1, 2)),
                    board.copy(id = "next", indices = intArrayOf(3, 2, 0)),
                )
            )
        val coords = HashMap<Point3, List<Float>>()
        for (view in listOf(eye, Point3(-.11f, 1.23f, -.18f), Point3(1f, .80f, -2.4f))) {
            val pieces = RoomGeometry.bake(parts, view)
            assertEquals(6, pieces.sumOf { it.count })
            for (piece in pieces) {
                assertEquals(RoomGeometry.Role.WALL, piece.role)
                val a = piece.vertices
                assertEquals(a.size, piece.count * n)
                for (i in a.indices step n) {
                    val p = Point3(a[i], a[i + 1], a[i + 2])
                    val uv = listOf(a[i + 10], a[i + 11])
                    assertEquals(coords.getOrPut(p) { uv }, uv)
                    assertEquals(if (view.z > -2f) 1f else -1f, a[i + 5], .00001f)
                }
            }
        }
        assertEquals(4, coords.size)
    }

    @Test
    fun normalAndTangentHaveUnitLengthAndMatchTheScan() {
        val table =
            RoomPatch(
                "desk",
                floatArrayOf(
                    0f,
                    .85f,
                    -.77f,
                    .8f,
                    .88f,
                    -.76f,
                    .95f,
                    .82f,
                    -1.38f,
                    0f,
                    .83f,
                    -1.32f,
                ),
                intArrayOf(0, 1, 2, 0, 2, 3),
                intArrayOf(6, 6, 6, 0),
            )
        val left =
            RoomPatch(
                "left",
                floatArrayOf(-2f, 0f, -1f, -2f, 1f, -1f, -2f, 0f, -2f),
                intArrayOf(0, 1, 2),
                intArrayOf(4, 4, 4),
            )
        val room = RoomSurface(listOf(table, left, wall(), wall(RoomLabel.SEAT)))
        val groups = RoomGeometry.bake(room, eye)
        assertEquals(room.triangles * 3, groups.sumOf { it.count })
        assertEquals(setOf("WALL", "TABLE", "SEAT", "OPENING"), groups.map { it.role.name }.toSet())
        for (batch in groups) {
            val a = batch.vertices
            assertTrue(a.all { it.isFinite() })
            for (i in a.indices step n) {
                assertEquals(1f, (3..5).sumOf { a[i + it].toDouble().pow(2) }.toFloat(), .0001f)
                assertEquals(1f, (6..8).sumOf { a[i + it].toDouble().pow(2) }.toFloat(), .0001f)
                assertEquals(
                    0f,
                    a[i + 3] * a[i + 6] + a[i + 4] * a[i + 7] + a[i + 5] * a[i + 8],
                    .0001f,
                )
                assertEquals(1f, abs(a[i + 9]), 0f)
                assertEquals(0f, batch.distance(Point3(a[i], a[i + 1], a[i + 2])), 0f)
            }
        }
    }

    @Test
    fun elasticPulseStaysLocalAndReturnsToTheCollisionPosition() {
        val surface = RoomSurface(listOf(wall()))
        val b = RoomGeometry.bake(surface, eye).first()
        val src = b.vertices
        val dest = src.copyOf()
        val touch = Point3(src[0], src[1], src[2])
        RoomGeometry.disturb(src, dest, touch, .075f)
        assertTrue(dest[2] - src[2] in 0.01f..0.033f)
        for (i in 3 until 3 * n) assertEquals(src[i], dest[i], 0f)
        RoomGeometry.disturb(src, dest, touch, 1.15f)
        assertArrayEquals(src, dest, 0f)
    }

    @Test
    fun largeSingleSemanticBatchesAreSplitOnCompleteTriangles() {
        val p = wall().copy(indices = IntArray(3 * 10001) { it % 3 })
        val pieces = RoomGeometry.bake(RoomSurface(listOf(p)), eye)
        assertEquals(30003, pieces.sumOf { it.count })
        assertTrue(pieces.all { it.count in 3..RoomGeometry.MAX_VERTICES && it.count % 3 == 0 })
    }

    @Test
    fun eachFinishHasAMipFriendlyBaseAndNormalMap() {
        for (style in RoomStyle.entries) {
            val name = style.name.lowercase()
            val maps =
                if (style == RoomStyle.JELLY || style == RoomStyle.CYBER) listOf("", "-n", "-e")
                else listOf("", "-n")
            for (suffix in maps) {
                val f = File("src/main/assets/alchemy/" + name + suffix + ".png")
                DataInputStream(f.inputStream()).use { d ->
                    assertEquals(0x89504e47.toInt(), d.readInt())
                    d.skipBytes(12)
                    val px = if (suffix.isEmpty()) 1024 else 512
                    assertEquals(px, d.readInt())
                    assertEquals(px, d.readInt())
                }
            }
        }
    }

    @Test
    fun fourteenRadialBandsOverlapAndIncludeFarWalls() {
        assertEquals(0, RoomGeometry.band(0f))
        assertEquals(13, RoomGeometry.band(12f))
        for (i in 0..13) {
            var previous = 0f
            var overlap = false
            for (j in 0..250) {
                val a = RoomGeometry.coverage(j / 250f, i)
                val b = RoomGeometry.coverage(j / 250f, min(13, i + 1))
                assertTrue(a >= previous && a in 0f..1f)
                assertTrue(b <= a && a - b < .40f)
                if (a > 0f && a < 1f && b > 0f && b < 1f) overlap = true
                previous = a
            }
            assertTrue(overlap)
            assertEquals(1f, previous, 0f)
        }
    }

    @Test
    fun projectionIsContinuousAcrossAChangeInLabelsAndNoisyNormals() {
        val left =
            RoomPatch(
                "L",
                floatArrayOf(0f, .74f, -.7f, .1f, .70f, -.7f, 0f, .82f, -.63f),
                intArrayOf(0, 1, 2),
                intArrayOf(6, 6, 6),
            )
        val right =
            RoomPatch(
                "R",
                floatArrayOf(0f, .74f, -.7f, .1f, .70f, -.7f, .1f, .83f, -.85f),
                intArrayOf(0, 1, 2),
                intArrayOf(2, 2, 2),
            )
        val batches = RoomGeometry.bake(RoomSurface(listOf(left, right)), eye)
        val old = mutableMapOf<Point3, Pair<Float, Float>>()
        var joins = 0
        for (b in batches) {
            val a = b.vertices
            for (k in a.indices step n) {
                val pos = Point3(a[k], a[k + 1], a[k + 2])
                val uv = Pair(a[k + 10], a[k + 11])
                val before = old.put(pos, uv)
                if (before != null) {
                    assertEquals(before, uv)
                    joins++
                }
            }
        }
        assertEquals(2, joins)
    }
}
