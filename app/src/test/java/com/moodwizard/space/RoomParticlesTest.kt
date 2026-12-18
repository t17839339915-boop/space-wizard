package com.moodwizard.space

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class RoomParticlesTest {
    private val eye = Point3(0f, 1.5f, 0f)

    private fun panel(
        z: Float = -2f,
        wide: Float = 1f,
        label: Int = RoomLabel.WALL,
        flip: Boolean = false,
    ): RoomPatch {
        val v = floatArrayOf(-wide, 0.5f, z, wide, 0.5f, z, wide, 2.5f, z, -wide, 2.5f, z)
        val idx = if (flip) intArrayOf(0, 3, 1, 1, 3, 2) else intArrayOf(0, 1, 2, 0, 2, 3)
        return RoomPatch("panel", v, idx, IntArray(4) { label })
    }

    @Test
    fun twoFacesAlreadyProduceAHighDensityLayerWithoutSyntheticDepth() {
        val frame = RoomParticles.sample(RoomSurface(listOf(panel())), eye, 0f)
        assertTrue(frame.points.size in 4650..5400)
        assertTrue(frame.points.all { it.range.isFinite() })
        assertEquals(frame.points.size, frame.points.distinctBy { it.key }.size)
        for (p in frame.points) {
            assertTrue(p.position.x in -1f..1f && p.position.y in 0.5f..2.5f)
            assertEquals(-2f, p.position.z, 0.00001f)
            assertEquals(1f, p.normal.z, 0.00001f)
            assertEquals(WhitePoints.RADIUS, WhitePoints.radius(1f), .000001f)
        }
    }

    @Test
    fun retriangulationAndSmallMeasurementNoiseDoNotRestartTheAnimation() {
        val a = RoomParticles.sample(RoomSurface(listOf(panel())), eye, 0f)
        val b =
            RoomParticles.sample(
                RoomSurface(listOf(panel(-2.006f, flip = true).copy(id = "other"))),
                eye,
                2f,
                a,
            )
        val originals = a.points.associateBy { it.key }
        assertTrue(b.points.count { originals[it.key]?.born == it.born } > 0.99f * a.points.size)
        assertTrue(b.points.all { abs(it.position.z + 2.006f) < .00001f })
        assertTrue(b.points.all { it.normal.z > 0f })
    }

    @Test
    fun onlyMeasuredTrianglesCanCoverTheRoom() {
        val left = panel().copy(indices = intArrayOf(0, 1, 2))
        val sample = RoomParticles.sample(RoomSurface(listOf(left)), eye, 1f)
        assertTrue(sample.points.size in 2300..2800)
        assertTrue(sample.points.all { it.position.y <= 1.501f + it.position.x })
        val face =
            RoomPatch(
                "close",
                floatArrayOf(-0.06f, 1.47f, -0.27f, 0.06f, 1.47f, -0.27f, 0f, 1.55f, -0.27f),
                intArrayOf(0, 1, 2),
                IntArray(3),
            )
        val excluded = panel(label = RoomLabel.EXCLUDED)
        for (tiles in listOf(emptyList(), listOf(face), listOf(excluded))) {
            assertTrue(RoomParticles.sample(RoomSurface(tiles), eye, 0f).points.isEmpty())
        }
    }

    @Test
    fun particlesStayOnTheDeskDuringTheWholeAnimation() {
        val desk =
            RoomPatch(
                "desk",
                floatArrayOf(-1f, 0.7f, -2f, 1f, 0.7f, -2f, 1f, 0.7f, -1f, -1f, 0.7f, -1f),
                intArrayOf(0, 1, 2, 0, 2, 3),
                IntArray(4) { RoomLabel.TABLE },
            )
        val samples = RoomParticles.sample(RoomSurface(listOf(desk)), eye, 1f).points
        assertTrue(samples.size > 2200)
        assertTrue(samples.all { it.normal.y > 0.99f && it.growth(1f) == 0f })
        for (p in samples.take(32)) {
            val first = p.position
            var lo = 2f
            var hi = 0f
            for (i in 0..780) {
                val t = 1f + i * 0.016f
                assertEquals(first, p.position)
                assertEquals(.70f, p.position.y, .00001f)
                if (t > 2.3f) {
                    assertEquals(1f, p.growth(t), 0f)
                    lo = min(lo, p.breath(t))
                    hi = max(hi, p.breath(t))
                }
            }
            assertTrue(lo > 0.65f && hi < 1.15f && hi - lo > 0.12f)
        }
    }

    @Test
    fun removedMeasurementsAreNotRenderedAndCapacityIsBounded() {
        val patches = List(8) { i -> panel(-0.85f - i * 0.51f, 2f).copy(id = i.toString()) }
        val before = RoomParticles.sample(RoomSurface(patches), eye, 0f)
        val after =
            RoomParticles.sample(
                RoomSurface(
                    patches.map { tile ->
                        tile.copy(
                            xyz =
                                FloatArray(tile.xyz.size) { i ->
                                    if (i % 3 == 2) -tile.xyz[i] else tile.xyz[i]
                                }
                        )
                    }
                ),
                eye,
                3f,
                before,
            )
        assertTrue(before.points.size in 4500..RoomParticles.LIVE)
        assertTrue(after.points.size in 4500..RoomParticles.LIVE)
        assertTrue(after.points.all { it.position.z > 0f })
        assertTrue(4 * (after.points.size + SurfaceNet.MAX_NODES) < 65536)
    }

    @Test
    fun vertexBuffersContainWhiteOpaqueBytesForEveryVertex() {
        for (n in listOf(4 * (RoomParticles.LIVE + SurfaceNet.MAX_NODES), 4 * SurfaceBeads.MAX)) {
            val data =
                java.nio.ByteBuffer.allocate(n * WhiteAttributes.STRIDE)
                    .order(java.nio.ByteOrder.nativeOrder())
            assertTrue(WhiteAttributes.fill(data, n))
            val bytes = ByteArray(n * 4)
            for (i in 0 until n) {
                val k = i * WhiteAttributes.STRIDE
                assertEquals(1f, data.getFloat(k + 8), 0f)
                for (c in 0..3) bytes[i * 4 + c] = data.get(k + 12 + c)
            }
            assertTrue(WhiteAttributes.pure(bytes, n))
            assertFalse(WhiteAttributes.fill(data, n + 1))
            bytes[bytes.lastIndex - 2] = 0
            assertFalse(WhiteAttributes.pure(bytes, n))
        }
    }

    @Test
    fun opaqueBeadsStayInTheSameWorldPositionDuringAHeadTurn() {
        val batch = WhitePoints(3)
        val p = Point3(.3f, .54f, -1.8f)
        for (view in listOf(eye, Point3(.7f, 1.2f, .3f), Point3(-.55f, 1.42f, .42f))) {
            for (gain in listOf(.48f, .78f, .98f)) {
                batch.begin()
                batch.add(p, view, gain)
                batch.finish()
                assertEquals(1, batch.count)
                fun centre(axis: Int) =
                    (0..3).sumOf { batch.positions[it * 3 + axis].toDouble() }.toFloat() * .25f
                assertEquals(p.x, centre(0), .00001f)
                assertEquals(p.y, centre(1), .00001f)
                assertEquals(p.z, centre(2), .00001f)
            }
        }
        batch.begin()
        batch.finish()
        assertTrue(batch.positions.all { it == 0f })
    }

    @Test
    fun theThreadsAreSeparateWhitePointsClippedInsideTheMeasuredSurfaces() {
        val a = SurfaceLink(Point3(-1f, 1.5f, -1.2f), Point3(-.15f, 1.50f, -1.2f))
        val b = SurfaceLink(Point3(.15f, 1.5f, -1.2f), Point3(1f, 1.50f, -1.2f))
        val beads = SurfaceBeads.sample(SurfaceNet(listOf(a, b), emptyList()), eye)
        assertTrue(beads.size in 88..94)
        assertTrue(beads.all { abs(it.x) >= .14999f && abs(it.z + 1.2f) < .00001f && it.y == 1.5f })
        val flipped =
            SurfaceBeads.sample(
                SurfaceNet(
                    listOf(SurfaceLink(a.end, a.start), SurfaceLink(b.end, b.start)),
                    emptyList(),
                ),
                eye,
            )
        assertEquals(beads.size, flipped.size)
        assertTrue(beads.zip(flipped).all { (x, y) -> abs(x.x - y.x) < .00001f })
        assertTrue(SurfaceBeads.sample(SurfaceNet.EMPTY, eye).isEmpty())
    }

    @Test
    fun allThreeGroupsUseTheSameSmallAngularCapAtAnyDistance() {
        val batch = WhitePoints(1)
        for (d in listOf(.6f, 1.2f, 2.4f, 4.8f, 6f)) for (i in 0..130) {
            val p = Point3(0f, eye.y, -d)
            batch.begin()
            batch.add(p, eye, i / 100f)
            batch.finish()
            val angle = abs(batch.positions[0]) / d
            assertTrue(angle <= .002201f)
            if (i >= 100) assertEquals(.0022f, angle, 1e-6f)
        }
    }

    @Test
    fun denseThreadsCannotOverflowShortIndexBuffersOrOccupyTheEye() {
        val mesh =
            SurfaceNet(
                List(9200) { i ->
                    SurfaceLink(Point3(-1f, i * .001f, -1f), Point3(1f, i * .001f, -1f))
                },
                emptyList(),
            )
        assertTrue(SurfaceBeads.sample(mesh, eye).size in 1..SurfaceBeads.MAX)
        assertTrue(SurfaceBeads.MAX * 4 < 65536)
        val batch = WhitePoints(1)
        batch.add(eye, eye, 1f)
        assertEquals(0, batch.count)
    }
}
