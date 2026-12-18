package com.moodwizard.space

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** All tests use synthetic, metre-scale geometry. No spatial permission is requested. */
class RoomSurfaceTest {
    private val eye = Point3(0f, 1.6f, 0f)

    private fun wall(
        distance: Float,
        reverse: Boolean = false,
        count: Int = 1,
        label: Int = RoomLabel.WALL,
    ): RoomPatch {
        val p =
            floatArrayOf(
                -1f,
                0f,
                -distance,
                1f,
                0f,
                -distance,
                1f,
                2f,
                -distance,
                -1f,
                2f,
                -distance,
            )
        val order = if (reverse) intArrayOf(2, 1, 0, 3, 2, 0) else intArrayOf(0, 1, 2, 0, 2, 3)
        return RoomPatch(
            "wall" + distance,
            p,
            IntArray(count * 6) { order[it % 6] },
            IntArray(4) { label },
        )
    }

    @Test
    fun wallRejectsBackfaceAssumptionsAndUsesTheFirstIntersection() {
        for (reverse in listOf(false, true)) {
            val far = wall(3f, reverse)
            val near = wall(1f, !reverse, label = RoomLabel.DOOR)
            for (tiles in listOf(listOf(far, near), listOf(near, far))) {
                val room = RoomSurface(tiles)
                val end = Point3(.5f, .9f, -4f)
                val first = checkNotNull(room.hit(eye, end))
                assertEquals("door", first.kind)
                assertEquals(-1f, first.point.z, .00001f)
                assertEquals(.125f, first.point.x, .00001f)
                assertEquals(1f, first.normal.z, .00001f)
                val back = checkNotNull(room.hit(end, eye))
                assertEquals(-3f, back.point.z, .00001f)
                assertEquals(-1f, back.normal.z, .00001f)
            }
        }
    }

    @Test
    fun floorAndSlopingDeskShareTheSameFrame() {
        val desk =
            RoomPatch(
                "desk",
                floatArrayOf(-1f, .65f, -2f, 1f, .95f, -2f, 1f, .95f, 0f, -1f, .65f, 0f),
                intArrayOf(0, 1, 2, 0, 2, 3),
                IntArray(4) { RoomLabel.TABLE },
            )
        val floor =
            RoomPatch(
                "floor",
                floatArrayOf(-1f, 0f, -2f, 1f, 0f, -2f, 1f, 0f, 0f, -1f, 0f, 0f),
                intArrayOf(0, 1, 2, 0, 2, 3),
                IntArray(4) { RoomLabel.FLOOR },
            )
        val room = RoomSurface(listOf(floor, desk))
        val hit = checkNotNull(room.hit(Point3(.5f, 1.3f, -1f), Point3(.5f, -.2f, -1f)))
        assertEquals("table", hit.kind)
        assertEquals(.875f, hit.point.y, .00001f)
        assertEquals(1f / sqrt(1.0225f), hit.normal.y, .00001f)
        assertEquals(-.15f, hit.normal.x / hit.normal.y, .00001f)
        assertEquals("floor", room.hit(Point3(0f, .35f, -1f), Point3(0f, -.1f, -1f))?.kind)
        assertNotNull(room.hit(Point3(0f, .35f, -1f), Point3(0f, 1.55f, -1f)))
    }

    @Test
    fun aGapInTheMeshIsNotAContact() {
        val p = wall(2f).copy(indices = intArrayOf(0, 1, 2))
        val room = RoomSurface(listOf(p))
        assertNull(room.hit(eye, Point3(-.75f, 1.5f, -3f)))
        assertNotNull(room.hit(eye, Point3(.75f, .3f, -3f)))
        assertNull(room.hit(eye, eye))
        assertNull(room.hit(eye.copy(y = Float.NaN), Point3(0f, .8f, -4f)))
        assertNull(room.hit(eye, Point3(0f, 1f, -1f)))
    }

    @Test
    fun edgeAndSharedSeamCountOnce() {
        val room = RoomSurface(listOf(wall(2f)))
        val seam = Point3(0f, 1f, -2f)
        assertNotNull(room.hit(eye, seam))
        assertNull(room.hit(seam, seam.copy(z = -2.5f)))
        assertNotNull(room.hit(eye, Point3(1f, .6f, -2f)))
        assertNull(room.hit(eye, Point3(1.002f, .6f, -2f)))
    }

    @Test
    fun invalidHumanAndNearEyeVerticesDoNotEnterTheDrawableBuffer() {
        val xyz =
            floatArrayOf(
                0f,
                0f,
                -2f,
                1f,
                0f,
                -2f,
                1f,
                1f,
                -2f,
                Float.NaN,
                1f,
                -2f,
                0f,
                1.6f,
                -.01f,
                .4f,
                .5f,
                -1f,
                0f,
                0f,
                -30f,
            )
        val indices =
            intArrayOf(1, 1, 2, 2, -1, 1, 0, 2, 99, 1, 2, 3, 1, 2, 4, 0, 1, 5, 0, 1, 6, 2, 0, 1)
        val labels = IntArray(7) { RoomLabel.WALL }.apply { this[5] = RoomLabel.EXCLUDED }
        val patch = checkNotNull(RoomPatch.clean("test", xyz, indices, labels, eye))
        assertTrue(patch.xyz.all { it.isFinite() && abs(it) <= 2f })
        assertEquals(9, patch.xyz.size)
        assertEquals(3, patch.labels.size)
        assertEquals(3, patch.indices.size)
        assertEquals(.5f, patch.areaM2, .00001f)
        assertTrue(patch.labels.all { it == RoomLabel.WALL })
        assertTrue(RoomPatch.clean("empty", xyz, intArrayOf(0, 1, 5), labels, eye) == null)
        assertNull(RoomPatch.clean("short", xyz, intArrayOf(0, 1), labels, eye))
    }

    @Test
    fun vertexLabelsAtBoundariesUseTheLargestBarycentricWeight() {
        val patch =
            wall(1f)
                .copy(
                    labels =
                        intArrayOf(
                            RoomLabel.FLOOR,
                            RoomLabel.WALL,
                            RoomLabel.DOOR,
                            RoomLabel.WINDOW,
                        )
                )
        val room = RoomSurface(listOf(patch))
        assertEquals("window", room.hit(eye, Point3(-.95f, 1.95f, -1f))?.kind)
        assertEquals("floor", room.hit(eye, Point3(-.95f, .05f, -1f))?.kind)
        assertEquals("door", room.hit(eye, Point3(.95f, 1.95f, -1f))?.kind)
    }

    @Test
    fun snapshotCannotUndoEarlierEventsEvenAfterConsumption() {
        val deltas = RoomUpdates<String, String>()
        deltas.update("a", "a-new")
        deltas.update("b", null)
        assertEquals(mapOf("a" to "a-new", "b" to null), deltas.take())
        deltas.seed(arrayOf("a-old", "b-old", "c-old")) { it.take(1) }
        assertEquals(mapOf("c" to "c-old"), deltas.take())
        deltas.update("c", "c-new")
        deltas.update("c", null)
        deltas.update("d", "d-new")
        deltas.seed(arrayOf("e-old")) { it.take(1) }
        assertEquals(mapOf("c" to null, "d" to "d-new"), deltas.take())
        assertTrue(deltas.take().isEmpty())
    }

    @Test
    fun rootFrameFollowsTranslatedRotatedStageCoordinates() {
        // Local positive X points to negative Z. Input Z points to positive X.
        val basis =
            RoomBasis(
                Point3(1f, .2f, -2f),
                Point3(1f, .2f, -3f),
                Point3(1f, 1.2f, -2f),
                Point3(2f, .2f, -2f),
            )
        val output = FloatArray(6)
        basis.put(output, 3, .5f, 1f, -2f)
        assertEquals(-1f, output[3], .00001f)
        assertEquals(1.2f, output[4], .00001f)
        assertEquals(-2.5f, output[5], .00001f)
        assertEquals(0f, output[0], .00001f)
    }

    @Test
    fun rejectLargeTriangleCoveringTheEyes() {
        val panel = wall(.08f)
        assertNull(RoomPatch.clean(panel.id, panel.xyz, panel.indices, panel.labels, eye))
    }

    @Test
    fun largeSingleAnchorStillProvidesUsableGeometry() {
        val original = wall(2f, count = 50_005)
        val room = RoomSurface.nearby(listOf(original), eye)
        assertEquals(100_000, room.triangles)
        assertTrue(room.usable)
        assertEquals(100_010, original.indices.size / 3)
        assertNotNull(room.hit(eye, Point3(0f, 1.45f, -4f)))
    }

    @Test
    fun scanSuppressesNeedlesButKeepsMeasuredWallsAndTableEdges() {
        val xyz =
            floatArrayOf(
                -.30f,
                .80f,
                -.95f,
                .30f,
                .80f,
                -.95f,
                .30f,
                .80f,
                -1.30f,
                -.30f,
                .80f,
                -1.30f,
                .301f,
                .802f,
                -3.1f,
                .3003f,
                .802f,
                -.9503f,
            )
        val labels = IntArray(6) { RoomLabel.TABLE }
        labels[4] = RoomLabel.WALL
        val out =
            checkNotNull(
                RoomPatch.clean(
                    "test",
                    xyz,
                    intArrayOf(0, 1, 2, 0, 2, 3, 1, 2, 4, 5, 1, 4),
                    labels,
                    eye,
                )
            )
        assertEquals(6, out.indices.size)
        assertEquals(12, out.xyz.size)
        val wall = wall(1f)
        assertNotNull(RoomPatch.clean("wall", wall.xyz, wall.indices, wall.labels, eye))
    }

    @Test
    fun smoothOnlyInteriorOfFlatStructuralSurfaces() {
        val p =
            floatArrayOf(
                -.20f,
                .80f,
                -1.0f,
                .20f,
                .80f,
                -1.0f,
                .20f,
                .80f,
                -1.4f,
                -.20f,
                .80f,
                -1.4f,
                0f,
                .81f,
                -1.2f,
            )
        val f = intArrayOf(0, 1, 4, 1, 2, 4, 2, 3, 4, 3, 0, 4)
        fun output(label: Int) =
            checkNotNull(RoomPatch.clean("top", p, f.copyOf(), IntArray(5) { label }, eye))
        val table = output(RoomLabel.TABLE)
        val chair = output(RoomLabel.SEAT)
        val central = table.xyz.indices.single { it % 3 == 0 && table.xyz[it] == 0f }
        assertTrue(table.xyz[central + 1] in .803f..0.807f)
        assertEquals(.81f, chair.xyz[central + 1], .000001f)
        for (i in 0..4) if (i * 3 != central) assertEquals(.8f, table.xyz[i * 3 + 1], .000001f)
    }

    @Test
    fun panelUsesViewDepthAndIncludesObstructionsAlongItsSides() {
        val room = RoomSurface(listOf(wall(.96f)))
        assertEquals(.89f, room.panelDistance(eye, 0f), .00001f)
        assertEquals(1.32f, room.panelDistance(eye, 180f), .00001f)
        assertEquals(.45f, RoomSurface(listOf(wall(.34f))).panelDistance(eye, 0f), .00001f)
        val edge =
            RoomPatch(
                "edge",
                floatArrayOf(.29f, 1.36f, -1f, .32f, 1.36f, -1f, .29f, 1.40f, -1f),
                intArrayOf(0, 1, 2),
                IntArray(3),
            )
        assertEquals(.93f, RoomSurface(listOf(edge)).panelDistance(eye, 0f), .0001f)
        val side =
            RoomPatch(
                "side",
                floatArrayOf(-1f, 1.36f, .29f, -1f, 1.36f, .32f, -1f, 1.4f, .29f),
                intArrayOf(0, 1, 2),
                IntArray(3),
            )
        assertEquals(.93f, RoomSurface(listOf(side)).panelDistance(eye, 90f), .0001f)
        assertEquals(1.32f, RoomSurface(listOf(side)).panelDistance(eye, -90f), .0001f)
    }

    @Test
    fun panelIsUnaffectedByCarpetCeilingOrObjectsOutOfView() {
        val carpet =
            RoomPatch(
                "floor",
                floatArrayOf(-1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, -3f),
                intArrayOf(0, 1, 2),
                IntArray(3),
            )
        val high =
            RoomPatch(
                "high",
                floatArrayOf(-1f, 2f, -.4f, 1f, 2f, -.4f, 1f, 2f, -.6f),
                intArrayOf(0, 1, 2),
                IntArray(3),
            )
        val side =
            RoomPatch(
                "side",
                floatArrayOf(.87f, 1.40f, -1f, .89f, 1.35f, -1f, .88f, 1.32f, -1f),
                intArrayOf(0, 1, 2),
                IntArray(3),
            )
        assertEquals(1.32f, RoomSurface(listOf(carpet, high, side)).panelDistance(eye, 0f), .00001f)
    }

    @Test
    fun rescanUpdatesAndRemovesTheCorrectTiles() {
        val a = wall(1.5f)
        val b = wall(2f)
        val c = wall(2.5f)
        val fresh = RoomCapture(RoomSurface(listOf(a, b, c)), eye)
        fresh.accept(a.id, wall(3f).copy(id = a.id), 2)
        fresh.accept(c.id, null, 0)
        val captured = fresh.build(true)
        assertEquals(1, fresh.reused)
        assertEquals(4, captured.triangles)
        assertEquals(-2f, captured.hit(eye, Point3(0f, 1.45f, -4f))!!.point.z, .00001f)
        fresh.accept("different", wall(2.003f).copy(id = "different"), 2)
        assertEquals(0, fresh.reused)
        assertEquals(4, fresh.build(true).triangles)
    }

    @Test
    fun seamsWeldTinyMatchingBordersWithoutClosingRealGaps() {
        val left = wall(2f)
        fun right(gap: Float): RoomPatch {
            val coords = left.xyz.copyOf()
            for (i in 0..3) coords[3 * i] += 2f + gap
            return left.copy(id = "right", xyz = coords)
        }
        fun result(gap: Float): RoomSurface {
            val capture = RoomCapture(null, eye)
            capture.accept(left.id, left, 2)
            capture.accept("right", right(gap), 2)
            return capture.build(true)
        }
        val joined = result(.002f).patches
        val right = joined.first { it.id == "right" }
        assertEquals(1.001f, right.xyz[0], .00001f)
        assertEquals(1f, left.xyz[3], 0f)
        assertEquals(1.04f, result(.04f).patches.first { it.id == "right" }.xyz[0], .00001f)
    }

    @Test
    fun sameLabelVerticalSpikeStillFailsTheDepthJumpCheck() {
        val p = floatArrayOf(.2f, 1.2f, -.72f, .2f, 1.26f, -.72f, .2f, 1.27f, -2.3f)
        assertNull(
            RoomPatch.clean("bridge", p, intArrayOf(0, 1, 2), IntArray(3) { RoomLabel.WALL }, eye)
        )
    }

    @Test
    fun largeCaptureKeepsNearbyTilesWithinBudget() {
        val close = wall(1f)
        val far = wall(5f, count = 50_000)
        val capped = RoomSurface.nearby(listOf(far, close), eye)
        assertTrue(capped.triangles <= 100_000)
        assertTrue(close in capped.patches)
        assertTrue(capped.usable)
        assertFalse(RoomSurface(emptyList()).usable)
        assertEquals(4f, RoomSurface(listOf(close)).areaM2, .00001f)
    }
}
