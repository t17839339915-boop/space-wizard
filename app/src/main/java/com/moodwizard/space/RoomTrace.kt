package com.moodwizard.space

import kotlin.math.*

internal data class InkVertex(val p: Point3, val u: Float, val v: Float)

internal data class InkShape(val vertices: List<InkVertex>, val faces: List<Int>)

/**
 * Clip a mark to the captured triangles in hit-local coordinates. Never paint across an empty edge.
 */
internal object RoomTrace {
    private fun clip(
        input: List<InkVertex>,
        axis: Int,
        limit: Float,
        greater: Boolean,
    ): List<InkVertex> {
        if (input.isEmpty()) return input
        fun k(v: InkVertex) =
            when (axis) {
                0 -> v.u
                1 -> v.v
                else -> 0f
            }
        fun inside(v: InkVertex) = if (greater) k(v) >= limit else k(v) <= limit
        if (input.all { inside(it) }) return input
        val out = ArrayList<InkVertex>(5)
        var a = input.last()
        for (b in input) {
            if (inside(a) != inside(b)) {
                val t = (limit - k(a)) / (k(b) - k(a))
                out.add(
                    InkVertex(
                        a.p.plusV(b.p.minusV(a.p).timesV(t)),
                        a.u + t * (b.u - a.u),
                        a.v + t * (b.v - a.v),
                    )
                )
            }
            if (inside(b)) out.add(b)
            a = b
        }
        return out
    }

    fun conform(surface: RoomSurface, contact: ContactHit, span: Float): InkShape {
        val n = contact.normal.unitV()
        val origin = contact.point
        val u = (if (abs(n.y) > .86f) Point3(0f, 0f, -1f) else Point3(0f, 1f, 0f)).crossV(n).unitV()
        val v = n.crossV(u)
        val lift = n.timesV(.006f)
        val radius = span * .81f
        val verts = ArrayList<InkVertex>()
        val indices = ArrayList<Int>()
        fun vertex(a: Point3): InkVertex {
            val r = a.minusV(origin)
            return InkVertex(a.plusV(lift), .5f + u.dotV(r) / span, .5f - v.dotV(r) / span)
        }
        for (patch in surface.patches) {
            val f = patch.indices
            val p = patch.xyz
            fun pt(i: Int) = Point3(p[i], p[i + 1], p[i + 2])
            for (i in f.indices step 3) {
                val a = f[i] * 3
                val b = f[i + 1] * 3
                val c = f[i + 2] * 3
                if (
                    minOf(p[a], p[b], p[c]) > origin.x + radius ||
                        maxOf(p[a], p[b], p[c]) < origin.x - radius ||
                        minOf(p[a + 1], p[b + 1], p[c + 1]) > origin.y + radius ||
                        maxOf(p[a + 1], p[b + 1], p[c + 1]) < origin.y - radius ||
                        minOf(p[a + 2], p[b + 2], p[c + 2]) > origin.z + radius ||
                        maxOf(p[a + 2], p[b + 2], p[c + 2]) < origin.z - radius
                )
                    continue
                val x = pt(a)
                val y = pt(b)
                val z = pt(c)
                val normal = y.minusV(x).crossV(z.minusV(x)).unitV()
                if (abs(normal.dotV(n)) < .42f) continue
                var poly = listOf(vertex(x), vertex(y), vertex(z))
                for (axis in 0..1) {
                    poly = clip(poly, axis, 0f, true)
                    poly = clip(poly, axis, 1f, false)
                }
                if (poly.size < 3 || poly.any { abs(n.dotV(it.p.minusV(origin))) > .095f }) continue
                val k = verts.size
                if (k > 12000) return InkShape(verts, indices)
                verts += poly
                for (j in 1 until poly.lastIndex) {
                    val a0 = poly[0]
                    val b0 = poly[j]
                    val c0 = poly[j + 1]
                    val uvArea = (b0.u - a0.u) * (c0.v - a0.v) - (b0.v - a0.v) * (c0.u - a0.u)
                    if (!uvArea.isFinite() || abs(uvArea) < .000001f) continue
                    indices += k
                    indices += k + j
                    indices += k + j + 1
                }
            }
        }
        return InkShape(verts, indices)
    }
}
