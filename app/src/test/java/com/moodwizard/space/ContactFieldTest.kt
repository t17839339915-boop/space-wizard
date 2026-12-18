package com.moodwizard.space

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic CPU geometry probes. No Android Context, camera, native tracking or emulator. */
class ContactFieldTest {
    private val field = ContactField()

    private fun patch(
        kind: String = "table",
        originY: Float = .8f,
        dx: Float = 0f,
        dz: Float = 0f,
        radius: Float = 1f,
        reverse: Boolean = false,
    ): ContactPatch {
        val vertices =
            listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).map { (i, j) ->
                val x = i * radius
                val z = j * radius
                Point3(x, originY + dx * x + dz * z, z)
            }
        val indices = listOf(0, 1, 2, 0, 2, 3)
        return requireNotNull(
            ContactPatch.create(kind, vertices, if (reverse) indices.reversed() else indices)
        )
    }

    private fun at(x: Float, z: Float, high: Float = 1.8f, low: Float = -.2f) =
        field.hit(Point3(x, high, z), Point3(x, low, z))

    @Test
    fun noPermissionOrEmptyRoomUsesOnlyStageFloor() {
        assertEquals(0, field.surfaceCount)
        assertEquals("ground", at(2f, 2f)?.kind)
        assertEquals(0f, requireNotNull(at(0f, 0f)).height, 0f)
        assertNull(at(0f, 0f, low = .15f))
    }

    @Test
    fun descendingAcrossSeveralSurfacesReturnsFirstCrossing() {
        val floor = patch("floor", .016f, radius = 3f)
        val sofa = patch("sofa", .44f, radius = 1.2f)
        val table = patch("table", .78f, radius = .5f)
        for (places in listOf(listOf(floor, sofa, table), listOf(table, floor, sofa))) {
            field.install(places)
            assertEquals(3, field.surfaceCount)
            assertEquals("table", at(0f, 0f)?.kind)
            assertEquals("sofa", at(.51f, 0f)?.kind)
            assertEquals("floor", at(1.4f, 0f)?.kind)
            assertEquals("ground", at(5f, 0f)?.kind)
            assertEquals(.016f, field.floorY, .00001f)
        }
    }

    @Test
    fun belowTableCanReachSeatButCannotCollideWithTableBehindIt() {
        field.install(listOf(patch(), patch("chair", .45f)))
        assertEquals("chair", at(0f, 0f, .62f, .30f)?.kind)
        assertNull(at(0f, 0f, .42f, .25f))
    }

    @Test
    fun endIsIncludedAndStartIsExcludedToAvoidRepeatedBounces() {
        field.install(listOf(patch()))
        assertEquals("table", at(.21f, .17f, 1.1f, .8f)?.kind)
        assertNull(at(.21f, .17f, .8f, .6f))
        assertNull(at(0f, 0f, .7f, .9f))
        assertNull(at(0f, 0f, .8f, .8f))
        assertNull(at(0f, 0f, 0f, -.1f))
    }

    @Test
    fun crossesSmallSurfaceBetweenFramesEvenWhenBothEndsAreOutside() {
        field.install(listOf(patch(originY = 1f, radius = .18f)))
        val h = requireNotNull(field.hit(Point3(-1f, 1.7f, -.7f), Point3(1f, .3f, .7f)))
        assertEquals("table", h.kind)
        assertEquals(1f, h.height, .00001f)
        assertEquals(0f, h.point.x, .00001f)
        assertEquals(0f, h.point.z, .00001f)
        assertEquals(Point3(0f, 1f, 0f).y, h.normal.y, .00001f)
    }

    @Test
    fun endpointInsideButCrossingOutsideMustNotHitEdge() {
        field.install(listOf(patch(originY = 1f, radius = .18f)))
        assertNull(field.hit(Point3(-1f, 1.1f, 0f), Point3(0f, .1f, 0f)))
        assertNotNull(at(.18f, .18f))
        assertEquals("ground", at(.1801f, .1f)?.kind)
    }

    @Test
    fun triangleIndexFootprintPreservesMissingCorner() {
        val t =
            ContactPatch.create(
                "sofa",
                listOf(Point3(-1f, .44f, -1f), Point3(1f, .44f, -1f), Point3(-1f, .44f, 1f)),
                listOf(0, 1, 2),
            )
        field.install(listOf(requireNotNull(t)))
        assertEquals("sofa", at(-.5f, -.8f)?.kind)
        assertEquals("sofa", at(0f, 0f)?.kind)
        assertEquals("ground", at(.4f, .3f)?.kind)
    }

    @Test
    fun shallowSlopeMatchesAnalyticalPlaneRegardlessOfWinding() {
        for (reverse in listOf(true, false)) {
            field.install(listOf(patch(originY = .8f, dx = .17f, dz = -.08f, reverse = reverse)))
            val h = requireNotNull(at(.5f, .25f))
            assertEquals(.865f, h.height, .00001f)
            assertTrue(h.normal.y > 0f)
            assertEquals(-.17f, h.normal.x / h.normal.y, .0001f)
            assertEquals(.08f, h.normal.z / h.normal.y, .0001f)
        }
    }

    @Test
    fun heightOrderUsesLocalIntersectionNotWholeSurfaceBounds() {
        val slanted = patch("desk", originY = .83f, dx = .18f)
        val level = patch("table", originY = .8f)
        field.install(listOf(slanted, level))
        assertEquals("table", at(-.7f, 0f)?.kind)
        assertEquals("desk", at(.7f, 0f)?.kind)
    }

    @Test
    fun relativeUpwardMotionThroughASlopeDoesNotTriggerContact() {
        field.install(listOf(patch(originY = .8f, dx = .2f)))
        assertNull(field.hit(Point3(.95f, .91f, 0f), Point3(-.95f, .69f, 0f)))
    }

    @Test
    fun noGhostFloorAfterPauseOrAfterNewSnapshot() {
        val set = listOf(patch(), patch("floor", .08f))
        field.install(set)
        field.clear()
        assertEquals(0, field.surfaceCount)
        assertEquals(0f, field.floorY, 0f)
        assertEquals("ground", at(.5f, 0f)?.kind)
        field.install(set)
        field.install(emptyList())
        assertNull(at(0f, 0f, low = .07f))
    }

    @Test
    fun rejectBadIndicesDegenerateSteepAndNonFiniteFaces() {
        val a = Point3(-1f, .7f, 0f)
        val b = Point3(0f, .7f, 1f)
        val c = Point3(1f, .7f, 0f)
        val idx = listOf(0, 1, 2)
        assertNull(ContactPatch.create("x", listOf(a, b, c), listOf(0, 1, 3)))
        assertNull(ContactPatch.create("x", listOf(a, b, c), listOf(0, 1)))
        assertNull(ContactPatch.create("x", listOf(a, b, c), listOf(0, 1, 1)))
        assertNull(ContactPatch.create("x", listOf(a, b, c.copy(y = Float.NaN)), idx))
        assertNull(ContactPatch.create("x", listOf(a, b, c.copy(y = 3.0f)), idx))
        assertNull(ContactPatch.create("x", listOf(a, b, c), List(1539) { it % 3 }))
        // A damaged index in another triangle may not destroy a good face.
        val partly = ContactPatch.create("table", listOf(a, b, c), listOf(0, 1, -1) + idx)
        field.install(listOf(requireNotNull(partly)))
        assertEquals("table", at(0f, .1f)?.kind)
    }

    @Test
    fun noContactFromNonFiniteSamples() {
        field.install(listOf(patch()))
        assertNull(at(Float.POSITIVE_INFINITY, .7f))
        assertNull(at(0f, 0f, high = Float.NaN))
        assertNull(at(0f, Float.NaN))
        assertNull(at(0f, 0f, low = Float.NEGATIVE_INFINITY))
    }

    @Test
    fun preciseSlantedInterceptDuringFastDiagonalMove() {
        field.install(listOf(patch(originY = .9f, dx = .12f, dz = -.10f)))
        val h = requireNotNull(field.hit(Point3(-.71f, 1.51f, -.42f), Point3(.2f, .38f, .66f)))
        assertEquals(.9f + .12f * h.point.x - .10f * h.point.z, h.height, .00005f)
        assertEquals((h.point.x + .71f) / .91f, (h.point.z + .42f) / 1.08f, .00005f)
    }
}
