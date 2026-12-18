package com.moodwizard.space

import kotlin.math.*

/**
 * A link is a chain of points, not a textured strip. Positions are sampled on the clipped segment
 * using the same metric phase across triangle boundaries.
 */
internal object SurfaceBeads {
    const val MAX = 15500
    private const val STEP = .01875f

    private fun axis(a: Point3, b: Point3): Int {
        val x = abs(b.x - a.x)
        val y = abs(b.y - a.y)
        val z = abs(b.z - a.z)
        return if (x >= y && x >= z) 0 else if (y >= z) 1 else 2
    }

    private fun value(p: Point3, i: Int) =
        when (i) {
            0 -> p.x
            1 -> p.y
            else -> p.z
        }

    private fun key(p: Point3): Long {
        fun k(v: Float) = (v * 1000).roundToInt().toLong() and 0x1fffff
        return (k(p.x) shl 42) or (k(p.y) shl 21) or k(p.z)
    }

    fun sample(net: SurfaceNet, eye: Point3): List<Point3> {
        if (net.links.isEmpty()) return emptyList()
        val result = ArrayList<Point3>(MAX)
        val used = HashSet<Long>()
        // Coincident junctions have their own, larger pearl.
        for (node in net.nodes) used += key(node)
        val stepSizes = FloatArray(net.links.size)
        val costs = IntArray(4)
        for ((i, line) in net.links.withIndex()) {
            val a = line.start
            val b = line.end
            val dx = (a.x + b.x) * .5f - eye.x
            val dy = (a.y + b.y) * .5f - eye.y
            val dz = (a.z + b.z) * .5f - eye.z
            val step =
                STEP *
                    when {
                        dx * dx + dy * dy + dz * dz < 5.76f -> 1f
                        dx * dx + dy * dy + dz * dz < 19.36f -> 2f
                        else -> 4f
                    }
            stepSizes[i] = step
            val u = axis(a, b)
            for (m in costs.indices) {
                val pitch = step * (1 shl m)
                val f = value(a, u) / pitch - .375f
                val g = value(b, u) / pitch - .375f
                costs[m] += abs(ceil(f).toInt() - ceil(g).toInt())
            }
        }
        val scale = 1 shl (costs.indexOfFirst { it <= MAX }.takeIf { it >= 0 } ?: costs.lastIndex)
        for ((i, line) in net.links.withIndex()) {
            val a = line.start
            val b = line.end
            val stride = stepSizes[i] * scale
            val u = axis(a, b)
            val one = value(a, u)
            val two = value(b, u)
            if (abs(one - two) < .00001f) continue
            val first = ceil(min(one, two) / stride - .375f).toInt()
            val end = ceil(max(one, two) / stride - .375f).toInt()
            for (k in first until end) {
                val t = (((k + .375f) * stride - one) / (two - one)).coerceIn(0f, 1f)
                val p = Point3(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t)
                if (used.add(key(p))) result += p
                if (result.size == MAX) return result
            }
        }
        return result
    }
}

/** Four opaque corners give a small symmetric white diamond centred on the exact scene point. */
internal class WhitePoints(val limit: Int) {
    val positions = FloatArray(limit * 12)
    var count = 0
        private set

    private var last = 0

    fun begin() {
        count = 0
    }

    fun finish() {
        if (last > count) positions.fill(0f, count * 12, last * 12)
        last = count
    }

    companion object {
        // One angular limit for sample points, intersections and every bead on a link.
        const val RADIUS = .0022f

        fun radius(gain: Float): Float =
            if (gain <= .08f) 0f
            else RADIUS * smooth(gain / .46f) * (.86f + .14f * gain.coerceIn(0f, 1f))
    }

    fun add(p: Point3, eye: Point3, gain: Float) {
        val x = eye.x - p.x
        val y = eye.y - p.y
        val z = eye.z - p.z
        val h = sqrt(x * x + z * z)
        val d = sqrt(h * h + y * y)
        if (count >= limit || d <= .38f || gain <= .08f) return
        val angular = radius(gain) * smooth((d - .38f) / .16f)
        if (angular < .0011f) return
        val size = angular * d
        val rx = if (h < .00001f) 1f else z / h
        val rz = if (h < .00001f) 0f else -x / h
        val ux = y * rz / d
        val uy = h / d
        val uz = -y * rx / d
        var i = count++ * 12
        positions[i++] = p.x - rx * size
        positions[i++] = p.y
        positions[i++] = p.z - rz * size
        positions[i++] = p.x - ux * size
        positions[i++] = p.y - uy * size
        positions[i++] = p.z - uz * size
        positions[i++] = p.x + rx * size
        positions[i++] = p.y
        positions[i++] = p.z + rz * size
        positions[i++] = p.x + ux * size
        positions[i++] = p.y + uy * size
        positions[i] = p.z + uz * size
    }
}

/**
 * A dedicated immutable stream, independent of the per-frame point positions. The runtime reads
 * normalized unsigned RGBA at byte offset twelve, after a fixed unit normal.
 */
internal object WhiteAttributes {
    const val STRIDE = 16

    fun fill(out: java.nio.ByteBuffer, count: Int): Boolean {
        if (count < 0 || count > out.capacity() / STRIDE) return false
        for (i in 0 until count) {
            val k = i * STRIDE
            out.putFloat(k, 0f)
            out.putFloat(k + 4, 0f)
            out.putFloat(k + 8, 1f)
            out.putInt(k + 12, -1)
        }
        return true
    }

    fun pure(colors: ByteArray?, count: Int) =
        colors != null && colors.size == 4 * count && colors.all { it.toInt() == -1 }
}
