package com.moodwizard.space

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class SurfaceLink(val start: Point3, val end: Point3)

/**
 * An axis-aligned lattice in Stage metres, cut afresh against measured faces. The display links
 * never inherit the diagonals of the provider's triangulation. A dot is emitted only at a crossing
 * of two retained lines on the same face.
 */
internal class SurfaceNet(val links: List<SurfaceLink>, val nodes: List<Point3>) {
    companion object {
        const val MAX_LINKS = 9600
        const val MAX_NODES = 2400
        val EMPTY = SurfaceNet(emptyList(), emptyList())

        fun sample(surface: RoomSurface, eye: Point3, check: () -> Unit = {}): SurfaceNet {
            check()
            if (surface.triangles == 0) return EMPTY
            return Lattice(eye, check).cut(surface)
        }
    }
}

private const val CELL = .075f
private const val BANDS = 4
private const val LEVELS = 8
// Different phases keep grid intersections away from common polygon diagonals.
private val phase = floatArrayOf(.053f, .086f, .112f)

private fun Point3.axis(i: Int) =
    when (i) {
        0 -> x
        1 -> y
        else -> z
    }

private fun Point3.dotKey(): Long {
    fun pack(value: Float) = ((value * 1000f).roundToInt() and 0x1fffff).toLong()
    return (pack(x) shl 42) or (pack(y) shl 21) or pack(z)
}

private class NetDot(val key: Long, val point: Point3, val rank: Float)

private class Lattice(private val eye: Point3, private val check: () -> Unit) {
    private val links = ArrayList<SurfaceLink>(SurfaceNet.MAX_LINKS)
    private val segments = HashSet<Long>()
    private val ids = HashSet<Long>()
    private val dots =
        PriorityQueue<NetDot>(compareByDescending<NetDot> { it.rank }.thenByDescending { it.key })
    private val costs = Array(BANDS) { IntArray(LEVELS) }
    private val level = IntArray(BANDS) { LEVELS }
    private var pairs = 0

    fun cut(surface: RoomSurface): SurfaceNet {
        // The first pass budgets complete spatial bands. A larger nearby anchor cannot
        // consume the whole budget before another room region has been considered.
        val tags = ByteArray(surface.triangles)
        var face = 0
        for (tile in surface.patches) {
            val p = tile.xyz
            val f = tile.indices
            for (k in f.indices step 3) {
                if (face % 512 == 0) check()
                val a = f[k]
                val b = f[k + 1]
                val c = f[k + 2]
                val x = tile.labels[a]
                val y = tile.labels[b]
                val z = tile.labels[c]
                val tag =
                    if (x < 0 || y < 0 || z < 0) -1
                    else classify(p, a * 3, b * 3, c * 3, if (y == z) y else x)
                tags[face++] = tag.toByte()
            }
        }
        budget()
        face = 0
        for (tile in surface.patches) {
            val p = tile.xyz
            val f = tile.indices
            for (k in f.indices step 3) {
                if (face % 256 == 0) check()
                val tag = tags[face++].toInt()
                if (tag < 0) continue
                val band = tag / 3
                val skip = tag % 3
                if (level[band] >= LEVELS) continue
                val step = 1 shl level[band]
                val a = f[k] * 3
                val b = f[k + 1] * 3
                val c = f[k + 2] * 3
                val first = links.size
                val u = (skip + 1) % 3
                val v = (skip + 2) % 3
                slices(p, a, b, c, u, step)
                val second = links.size
                slices(p, a, b, c, v, step)
                for (i in first until second) for (j in second until links.size) {
                    if (++pairs % 512 == 0) check()
                    node(links[i], links[j], u, v, band)
                }
            }
        }
        check()
        if (links.isEmpty()) return SurfaceNet.EMPTY
        return SurfaceNet(links, dots.map { it.point })
    }

    private fun classify(p: FloatArray, a: Int, b: Int, c: Int, label: Int): Int {
        val ux = p[b] - p[a]
        val uy = p[b + 1] - p[a + 1]
        val uz = p[b + 2] - p[a + 2]
        val vx = p[c] - p[a]
        val vy = p[c + 1] - p[a + 1]
        val vz = p[c + 2] - p[a + 2]
        val nx = abs(uy * vz - uz * vy)
        val ny = abs(uz * vx - ux * vz)
        val nz = abs(ux * vy - uy * vx)
        val area = maxOf(nx, ny, nz)
        if (!area.isFinite() || area < 1e-9f) return -1
        val skip = if (nx == area) 0 else if (ny == area) 1 else 2
        val x = p[a] + (ux + vx) / 3f - eye.x
        val y = p[a + 1] + (uy + vy) / 3f - eye.y
        val z = p[a + 2] + (uz + vz) / 3f - eye.z
        val distance2 = x * x + y * y + z * z
        val furnishing =
            label == RoomLabel.TABLE || label == RoomLabel.SEAT || label == RoomLabel.STORAGE
        val band =
            when {
                furnishing && distance2 <= 12.25f -> 0
                distance2 <= 4.84f && label != RoomLabel.CEILING -> 1
                distance2 <= 16f && label != RoomLabel.CEILING -> 2
                else -> 3
            }
        for (axis in 0..2) {
            if (axis == skip) continue
            val first = cell(minOf(p[a + axis], p[b + axis], p[c + axis]), axis)
            val end = cell(maxOf(p[a + axis], p[b + axis], p[c + axis]), axis)
            if (first >= end) continue
            for (l in 0 until LEVELS) {
                val step = 1 shl l
                val n = aligned(end, step) - aligned(first, step)
                costs[band][l] += n shr l
            }
        }
        return band * 3 + skip
    }

    private fun budget() {
        // Only close furniture gets the extra half-step. All coarser bands share its origin, so a
        // quality
        // change cannot shift existing lines. Restore nearby furniture detail first.
        var left = SurfaceNet.MAX_LINKS
        val priority = intArrayOf(0, 1, 2, 2)
        for (pass in LEVELS - 1 downTo -2) for (i in 0 until BANDS) {
            val desired = pass + priority[i]
            if (desired !in 0 until LEVELS || (i != 0 && desired == 0)) continue
            val old = if (level[i] < LEVELS) costs[i][level[i]] else 0
            val extra = costs[i][desired] - old
            if (extra <= left) {
                left -= extra
                level[i] = desired
            }
        }
    }

    private fun cell(p: Float, axis: Int) = ceil((p - phase[axis]) / CELL).toInt()

    private fun aligned(index: Int, step: Int) = (index + step - 1) and -step

    // Each plane intersects one long and one short edge of this triangle.
    // Half-open intervals avoid drawing both sides of a seam twice.
    private fun slices(p: FloatArray, a: Int, b: Int, c: Int, axis: Int, step: Int) {
        val x = p[a + axis]
        val y = p[b + axis]
        val z = p[c + axis]
        val low = minOf(x, y, z)
        val high = maxOf(x, y, z)
        val end = cell(high, axis)
        var n = aligned(cell(low, axis), step)
        if (n >= end || high <= low) return
        val first = if (x == low) a else if (y == low) b else c
        val last = if (x == high) a else if (y == high) b else c
        val mid = a + b + c - first - last
        val centre = p[mid + axis]
        while (n < end && links.size < SurfaceNet.MAX_LINKS) {
            val plane = (n * CELL + phase[axis]).coerceIn(low, high)
            n += step
            val cut = interpolate(p, first, last, (plane - low) / (high - low))
            val other =
                if (plane < centre || centre == high) {
                    interpolate(p, first, mid, (plane - low) / (centre - low))
                } else {
                    interpolate(p, mid, last, (plane - centre) / (high - centre))
                }
            val dx = other.x - cut.x
            val dy = other.y - cut.y
            val dz = other.z - cut.z
            val l2 = dx * dx + dy * dy + dz * dz
            if (l2 < .000001f || !l2.isFinite()) continue
            val rx = eye.x - cut.x
            val ry = eye.y - cut.y
            val rz = eye.z - cut.z
            val t = ((dx * rx + dy * ry + dz * rz) / l2).coerceIn(0f, 1f)
            val sx = rx - t * dx
            val sy = ry - t * dy
            val sz = rz - t * dz
            if (sx * sx + sy * sy + sz * sz < .36f * .36f) continue
            val from = cut.dotKey()
            val to = other.dotKey()
            val key = minOf(from, to) * -7046029254386353131L + maxOf(from, to)
            if (segments.add(key)) links.add(SurfaceLink(cut, other))
        }
    }

    private fun interpolate(p: FloatArray, a: Int, b: Int, t: Float) =
        Point3(
            p[a] + t * (p[b] - p[a]),
            p[a + 1] + t * (p[b + 1] - p[a + 1]),
            p[a + 2] + t * (p[b + 2] - p[a + 2]),
        )

    private fun node(a: SurfaceLink, b: SurfaceLink, u: Int, v: Int, band: Int) {
        val da = a.end.axis(v) - a.start.axis(v)
        val db = b.end.axis(u) - b.start.axis(u)
        if (abs(da) < 1e-7f || abs(db) < 1e-7f) return
        val t = (b.start.axis(v) - a.start.axis(v)) / da
        if (t !in 0f..1f) return
        val q = (a.start.axis(u) - b.start.axis(u)) / db
        if (q !in 0f..1f) return
        val p =
            Point3(
                a.start.x + t * (a.end.x - a.start.x),
                a.start.y + t * (a.end.y - a.start.y),
                a.start.z + t * (a.end.z - a.start.z),
            )
        val key = p.dotKey()
        if (key in ids) return
        val x = p.x - eye.x
        val y = p.y - eye.y
        val z = p.z - eye.z
        val rank = band * 10f + x * x + y * y + z * z
        if (dots.size == SurfaceNet.MAX_NODES) {
            val far = checkNotNull(dots.peek())
            if (rank > far.rank || rank == far.rank && key >= far.key) return
            ids.remove(dots.remove().key)
        }
        ids.add(key)
        dots.add(NetDot(key, p, rank))
    }
}
