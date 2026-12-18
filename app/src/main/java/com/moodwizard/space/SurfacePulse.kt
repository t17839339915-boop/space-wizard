package com.moodwizard.space

import kotlin.math.*

/** The whole pulse travels through lighting only. The scan origin stays fixed as the head turns. */
internal object SurfacePulse {
    fun gain(p: Point3, origin: Point3, time: Float): Float {
        val x = p.x - origin.x
        val z = p.z - origin.z
        val dy = p.y - origin.y
        val path = sqrt(x * x + z * z) + .62f * (dy + 1.12f) + .10f * x
        val first = smooth((time - .12f * path.coerceIn(0f, 5.3f)) / .45f)
        val phase = path * 2.28f - time * 3.44f
        val wave = .5f + .5f * cos(phase)
        val crest = wave * wave
        return first * (.64f + .35f * crest * crest)
    }
}

/**
 * Compact six-direction depth test in the measured Stage frame. Kept in RAM only. Depth is sampled
 * at pixel centres. A small bias preserves shallow/grazing surfaces.
 */
internal class SurfaceDepth(private val eye: Point3) {
    private companion object {
        const val SIDE = 112
        const val HALF = SIDE / 2f
        const val STRIDE = SIDE * SIDE
    }

    private val inverse = FloatArray(6 * STRIDE)

    fun build(room: RoomSurface, check: () -> Unit = {}): SurfaceDepth {
        inverse.fill(0f)
        for (tile in room.patches) {
            val f = tile.indices
            val p = tile.xyz
            for (i in f.indices step 3) {
                if (i % 1536 == 0) check()
                val a = f[i] * 3
                val b = f[i + 1] * 3
                val c = f[i + 2] * 3
                if (tile.labels[f[i]] < 0 || tile.labels[f[i + 1]] < 0 || tile.labels[f[i + 2]] < 0)
                    continue
                val ax = p[a] - eye.x
                val ay = p[a + 1] - eye.y
                val az = p[a + 2] - eye.z
                val bx = p[b] - eye.x
                val by = p[b + 1] - eye.y
                val bz = p[b + 2] - eye.z
                val cx = p[c] - eye.x
                val cy = p[c + 1] - eye.y
                val cz = p[c + 2] - eye.z
                project(0, ay, az, ax, by, bz, bx, cy, cz, cx)
                project(2, az, ax, ay, bz, bx, by, cz, cx, cy)
                project(4, ax, ay, az, bx, by, bz, cx, cy, cz)
            }
        }
        return this
    }

    private fun project(
        face: Int,
        ax: Float,
        ay: Float,
        az: Float,
        bx: Float,
        by: Float,
        bz: Float,
        cx: Float,
        cy: Float,
        cz: Float,
    ) {
        val plus = az > .06f && bz > .06f && cz > .06f
        if (!plus && (az >= -.06f || bz >= -.06f || cz >= -.06f)) return
        val da = 1f / abs(az)
        val db = 1f / abs(bz)
        val dc = 1f / abs(cz)
        val x0 = HALF * (ax * da + 1f) - .5f
        val y0 = HALF * (ay * da + 1f) - .5f
        val x1 = HALF * (bx * db + 1f) - .5f
        val y1 = HALF * (by * db + 1f) - .5f
        val x2 = HALF * (cx * dc + 1f) - .5f
        val y2 = HALF * (cy * dc + 1f) - .5f
        val xmin = max(0, ceil(minOf(x0, x1, x2)).toInt())
        val xmax = min(SIDE - 1, floor(maxOf(x0, x1, x2)).toInt())
        if (xmin > xmax) return
        val ymin = max(0, ceil(minOf(y0, y1, y2)).toInt())
        val ymax = min(SIDE - 1, floor(maxOf(y0, y1, y2)).toInt())
        if (ymin > ymax) return
        val det = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if (abs(det) < .00001f) return
        val base = (face + if (plus) 0 else 1) * STRIDE
        for (y in ymin..ymax) for (x in xmin..xmax) {
            val s = ((x - x0) * (y2 - y0) - (y - y0) * (x2 - x0)) / det
            val t = ((y - y0) * (x1 - x0) - (x - x0) * (y1 - y0)) / det
            if (s < -.00001f || t < -.00001f || s + t > 1.00001f) continue
            val j = base + y * SIDE + x
            inverse[j] = max(inverse[j], da + s * (db - da) + t * (dc - da))
        }
    }

    fun visible(p: Point3) = visible(p.x, p.y, p.z)

    fun visible(x: Float, y: Float, z: Float): Boolean {
        val a = x - eye.x
        val b = y - eye.y
        val c = z - eye.z
        val r = maxOf(abs(a), abs(b), abs(c))
        if (r < .15f) return false
        return when (r) {
            abs(a) -> test(0, b, c, a, r)
            abs(b) -> test(2, c, a, b, r)
            else -> test(4, a, b, c, r)
        }
    }

    private fun test(face: Int, u: Float, v: Float, z: Float, r: Float): Boolean {
        val x = ((u / r + 1) * HALF).toInt().coerceIn(0, SIDE - 1)
        val y = ((v / r + 1) * HALF).toInt().coerceIn(0, SIDE - 1)
        val d = inverse[(face + if (z > 0) 0 else 1) * STRIDE + y * SIDE + x]
        return d * (r - .022f) < 1.024f
    }
}
