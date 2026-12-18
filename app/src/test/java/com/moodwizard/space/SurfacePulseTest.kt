package com.moodwizard.space

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class SurfacePulseTest {
    private val eye = Point3(0f, 0f, 0f)

    private fun panel(i: Int, sign: Float): RoomPatch {
        val coords = FloatArray(12)
        for (k in 0..3) {
            coords[k * 3 + i] = 1.2f * sign
            coords[k * 3 + (i + 1) % 3] = if (k == 1 || k == 2) .42f else -.42f
            coords[k * 3 + (i + 2) % 3] = if (k >= 2) .42f else -.42f
        }
        return RoomPatch(
            "table",
            coords,
            intArrayOf(0, 1, 2, 0, 2, 3),
            IntArray(4) { RoomLabel.TABLE },
        )
    }

    @Test
    fun frontSurfaceHidesFarParticlesAcrossEveryFacingDirection() {
        for (i in 0..2) for (direction in listOf(-1f, 1f)) {
            val z = SurfaceDepth(eye).build(RoomSurface(listOf(panel(i, direction))))
            fun point(distance: Float, offset: Float): Point3 {
                val a = FloatArray(3)
                a[i] = distance * direction
                a[(i + 1) % 3] = offset
                return Point3(a[0], a[1], a[2])
            }
            assertTrue(z.visible(point(1.2f, .15f)))
            assertTrue(z.visible(point(.7f, .03f)))
            assertFalse(z.visible(point(2.4f, .03f)))
            assertTrue(z.visible(point(2f, 1.1f)))
            assertTrue(z.visible(point(-2f, 0f)))
        }
    }

    @Test
    fun lateralHeadMotionChangesOcclusionNotTheMeasuredPoints() {
        val scene = RoomSurface(listOf(panel(2, -1f)))
        val point = Point3(.32f, 0f, -2.4f)
        assertFalse(SurfaceDepth(eye).build(scene).visible(point))
        assertTrue(SurfaceDepth(Point3(.83f, 0f, 0f)).build(scene).visible(point))
        assertEquals(Point3(.32f, 0f, -2.4f), point)
    }

    @Test
    fun animatedLightLeavesPointLocationsOnTheSurface() {
        val p = Point3(.25f, .19f, -1.2f)
        var min = 1f
        var max = 0f
        var previous = 0f
        for (k in 0..600) {
            val b = SurfacePulse.gain(p, eye, k / 60f)
            assertTrue(b in 0f..1f)
            if (k > 90) {
                min = minOf(b, min)
                max = maxOf(b, max)
            }
            assertTrue(abs(previous - b) < .07f)
            previous = b
        }
        assertTrue(max - min > .25f)
        assertEquals(p, Point3(.25f, .19f, -1.2f))
    }

    @Test
    fun eachStripAndPointBatchFitsItsOwnUnsignedShortIndexBuffer() {
        assertTrue(4 * SurfaceNet.MAX_LINKS < 65536)
        assertTrue(4 * (RoomParticles.LIVE + SurfaceNet.MAX_NODES) < 65536)
    }
}
