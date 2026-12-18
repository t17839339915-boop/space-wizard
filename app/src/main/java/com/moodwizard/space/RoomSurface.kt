package com.moodwizard.space

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared palette keys, independent of SDK enum ordinals. Negative labels are excluded before
 * rendering.
 */
internal object RoomLabel {
    const val UNKNOWN = 0
    const val FLOOR = 1
    const val WALL = 2
    const val CEILING = 3
    const val DOOR = 4
    const val WINDOW = 5
    const val TABLE = 6
    const val SEAT = 7
    const val STORAGE = 8
    const val PLANT = 9
    const val OTHER = 10
    const val EXCLUDED = -1

    fun name(label: Int) =
        when (label) {
            FLOOR -> "floor"
            WALL -> "wall"
            CEILING -> "ceiling"
            DOOR -> "door"
            WINDOW -> "window"
            TABLE -> "table"
            SEAT -> "seat"
            STORAGE -> "storage"
            PLANT -> "plant"
            else -> "surface"
        }
}

/**
 * One immutable anchor in the application's local coordinates. Render and collide on identical
 * faces.
 */
internal data class RoomPatch(
    val id: String,
    val xyz: FloatArray,
    val indices: IntArray,
    val labels: IntArray,
) {
    val areaM2: Float
    private val extent =
        FloatArray(6) { if (it < 3) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY }

    // A provider restart may assign a new ID to the same small tile.
    fun sameExtent(other: RoomPatch): Boolean {
        for (i in extent.indices) if (abs(extent[i] - other.extent[i]) > .026f) return false
        return true
    }

    // Small, contiguous runs of triangles allow skipping almost all faces on short throw steps.
    private val bounds = FloatArray(6 * ((indices.size + RUN - 1) / RUN))

    init {
        require(xyz.size == 3 * labels.size && indices.size % 3 == 0)
        var area = 0.0
        for (k in indices.indices step 3) {
            val a = indices[k] * 3
            val b = indices[k + 1] * 3
            val c = indices[k + 2] * 3
            val offset = (k / RUN) * 6
            for (axis in 0..2) {
                val low = minOf(xyz[a + axis], xyz[b + axis], xyz[c + axis])
                val high = maxOf(xyz[a + axis], xyz[b + axis], xyz[c + axis])
                val i = offset + axis
                if (k % RUN == 0) {
                    bounds[i] = low
                    bounds[i + 3] = high
                } else {
                    bounds[i] = min(bounds[i], low)
                    bounds[i + 3] = max(bounds[i + 3], high)
                }
            }
            area += sqrt(crossSquared(xyz, a, b, c)).toDouble() * .5
        }
        areaM2 = area.toFloat()
        for (j in bounds.indices step 6) {
            for (i in 0..2) {
                extent[i] = min(extent[i], bounds[j + i])
                extent[i + 3] = max(extent[i + 3], bounds[j + i + 3])
            }
        }
    }

    private fun distanceSquared(eye: Point3, j: Int): Float {
        val x = eye.x - eye.x.coerceIn(bounds[j], bounds[j + 3])
        val y = eye.y - eye.y.coerceIn(bounds[j + 1], bounds[j + 4])
        val z = eye.z - eye.z.coerceIn(bounds[j + 2], bounds[j + 5])
        return x * x + y * y + z * z
    }

    fun distanceSquared(eye: Point3): Float {
        var closest = Float.POSITIVE_INFINITY
        for (j in bounds.indices step 6) closest = min(closest, distanceSquared(eye, j))
        return closest
    }

    /** If the final tile is very large, retain the nearest runs that fit. */
    fun nearest(eye: Point3, remaining: Int): RoomPatch? {
        if (indices.size / 3 <= remaining) return this
        if (remaining <= 0) return null
        val selected = IntArray(remaining * 3)
        var used = 0
        for (j in (bounds.indices step 6).sortedBy { distanceSquared(eye, it) }) {
            val start = j / 6 * RUN
            val n = minOf(RUN, selected.size - used, indices.size - start)
            indices.copyInto(selected, used, start, start + n)
            used += n
            if (used == selected.size) break
        }
        return clean(id, xyz, selected, labels, eye, refine = false)
    }

    internal fun panelDepth(view: PanelCone) {
        val p = xyz
        for (j in bounds.indices step 6) {
            if (!view.intersects(bounds, j)) continue
            val start = j / 6 * RUN
            val end = min(start + RUN, indices.size)
            for (k in start until end step 3) {
                view.include(p, indices[k] * 3, indices[k + 1] * 3, indices[k + 2] * 3)
                if (view.atLimit) return
            }
        }
    }

    /** Two-sided segment test. Open at the start to avoid a second hit when leaving a surface. */
    internal fun intersect(query: RoomRay) {
        val p = xyz
        for (j in bounds.indices step 6) {
            if (
                bounds[j] > query.maxX ||
                    bounds[j + 3] < query.minX ||
                    bounds[j + 1] > query.maxY ||
                    bounds[j + 4] < query.minY ||
                    bounds[j + 2] > query.maxZ ||
                    bounds[j + 5] < query.minZ
            )
                continue
            val start = j / 6 * RUN
            val end = min(indices.size, start + RUN)
            for (k in start until end step 3) {
                val a = indices[k] * 3
                val b = indices[k + 1] * 3
                val c = indices[k + 2] * 3
                val ux = p[b] - p[a]
                val uy = p[b + 1] - p[a + 1]
                val uz = p[b + 2] - p[a + 2]
                val vx = p[c] - p[a]
                val vy = p[c + 1] - p[a + 1]
                val vz = p[c + 2] - p[a + 2]
                val hx = query.dy * vz - query.dz * vy
                val hy = query.dz * vx - query.dx * vz
                val hz = query.dx * vy - query.dy * vx
                val det = ux * hx + uy * hy + uz * hz
                if (abs(det) < 1e-10f) continue
                val ax = query.from.x - p[a]
                val ay = query.from.y - p[a + 1]
                val az = query.from.z - p[a + 2]
                val u = (ax * hx + ay * hy + az * hz) / det
                if (u < -EPS || u > 1f + EPS) continue
                val qx = ay * uz - az * uy
                val qy = az * ux - ax * uz
                val qz = ax * uy - ay * ux
                val v = (query.dx * qx + query.dy * qy + query.dz * qz) / det
                if (v < -EPS || u + v > 1f + EPS) continue
                val t = (vx * qx + vy * qy + vz * qz) / det
                if (t <= EPS || t > query.best || !t.isFinite()) continue
                val nx = uy * vz - uz * vy
                val ny = uz * vx - ux * vz
                val nz = ux * vy - uy * vx
                val inv = (if (det > 0f) 1f else -1f) / sqrt(nx * nx + ny * ny + nz * nz)
                if (!inv.isFinite()) continue
                query.best = t.coerceAtMost(1f)
                query.normal = Point3(nx * inv, ny * inv, nz * inv)
                query.label =
                    labels[
                        indices[
                            when {
                                u >= v && u >= 1f - u - v -> k + 1
                                v >= 1f - u - v -> k + 2
                                else -> k
                            }]]
            }
        }
    }

    companion object {
        private const val RUN = 64 * 3
        private const val EPS = .000001f

        private fun crossSquared(p: FloatArray, a: Int, b: Int, c: Int): Float {
            val ux = p[b] - p[a]
            val uy = p[b + 1] - p[a + 1]
            val uz = p[b + 2] - p[a + 2]
            val vx = p[c] - p[a]
            val vy = p[c + 1] - p[a + 1]
            val vz = p[c + 2] - p[a + 2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            return nx * nx + ny * ny + nz * nz
        }

        /**
         * A wide triangle could cross the wearer's face even if all three vertices are far away.
         */
        private fun nearEye(p: FloatArray, a: Int, b: Int, c: Int, eye: Point3): Boolean {
            fun gap(i: Int, e: Float): Float {
                val low = minOf(p[a + i], p[b + i], p[c + i])
                val high = maxOf(p[a + i], p[b + i], p[c + i])
                return e - e.coerceIn(low, high)
            }
            val x = gap(0, eye.x)
            if (abs(x) > .25f) return false
            val z = gap(2, eye.z)
            if (abs(z) > .25f) return false
            val y = gap(1, eye.y)
            return x * x + y * y + z * z < .0625f
        }

        /**
         * Consume a private index buffer and compact to safe faces and referenced vertices only.
         */
        fun clean(
            id: String,
            xyz: FloatArray,
            indices: IntArray,
            labels: IntArray,
            eye: Point3,
            refine: Boolean = true,
        ): RoomPatch? {
            if (
                xyz.size != 3 * labels.size ||
                    labels.size < 3 ||
                    indices.size < 3 ||
                    indices.size % 3 != 0
            )
                return null
            val map = IntArray(labels.size) { -1 }
            for (n in labels.indices) {
                val x = xyz[n * 3] - eye.x
                val y = xyz[n * 3 + 1] - eye.y
                val z = xyz[n * 3 + 2] - eye.z
                if (labels[n] < 0 || x * x + y * y + z * z !in .0625f..56.25f) map[n] = -2
            }
            var faces = 0
            var count = 0
            for (k in indices.indices step 3) {
                val a = indices[k]
                val b = indices[k + 1]
                val c = indices[k + 2]
                if (
                    a !in map.indices ||
                        b !in map.indices ||
                        c !in map.indices ||
                        map[a] == -2 ||
                        map[b] == -2 ||
                        map[c] == -2
                )
                    continue
                if (nearEye(xyz, a * 3, b * 3, c * 3, eye)) continue
                val areaSq = crossSquared(xyz, a * 3, b * 3, c * 3)
                if (areaSq !in 1e-12f..4096f) continue
                if (!RoomFinish.reliable(xyz, labels, a, b, c, eye, areaSq)) continue
                for (h in k..k + 2) {
                    val old = indices[h]
                    if (map[old] == -1) map[old] = count++
                    indices[faces++] = map[old]
                }
            }
            if (faces == 0) return null
            val p = FloatArray(3 * count)
            val l = IntArray(count)
            for (i in map.indices) {
                val dst = map[i]
                if (dst < 0) continue
                l[dst] = labels[i]
                p[3 * dst] = xyz[3 * i]
                p[3 * dst + 1] = xyz[3 * i + 1]
                p[3 * dst + 2] = xyz[3 * i + 2]
            }
            val valid = indices.copyOf(faces)
            if (refine) RoomFinish.denoise(p, l, valid)
            return RoomPatch(id, p, valid, l)
        }
    }
}

/** A rescan stays in the same Stage. New tiles replace old IDs; removals always win. */
internal class RoomCapture(previous: RoomSurface?, private val eye: Point3) {
    private val old = LinkedHashMap<String, RoomPatch>()
    private val fresh = LinkedHashMap<String, RoomPatch>()
    private val rawCounts = HashMap<String, Int>()
    var removals = 0
        private set

    var updates = 0
        private set

    val raw
        get() = rawCounts.values.sum()

    val valid
        get() = (old.values.sumOf { it.indices.size } + fresh.values.sumOf { it.indices.size }) / 3

    val reused
        get() = old.size

    init {
        previous?.patches?.forEach { patch ->
            // Re-check the near-eye guard for the current viewpoint without cumulative smoothing.
            val copy =
                RoomPatch.clean(
                    patch.id,
                    patch.xyz,
                    patch.indices.copyOf(),
                    patch.labels,
                    eye,
                    false,
                )
            if (copy != null) old[patch.id] = copy
        }
    }

    fun accept(id: String, patch: RoomPatch?, triangles: Int) {
        old.remove(id)
        if (triangles == 0) {
            removals++
            rawCounts.remove(id)
        } else {
            updates++
            rawCounts[id] = triangles
        }
        if (patch == null) {
            fresh.remove(id)
            return
        }
        if (old.isNotEmpty()) old.values.removeAll { it.sameExtent(patch) }
        fresh[id] = patch
    }

    fun build(final: Boolean): RoomSurface {
        val room = RoomSurface.nearby(fresh.values + old.values, eye)
        return if (final) RoomFinish.seams(room) else room
    }
}

/**
 * Work only with measured vertices. Never fill missing faces or move an outline to a fitted plane.
 */
private object RoomFinish {
    private fun plane(label: Int) =
        label == RoomLabel.FLOOR ||
            label == RoomLabel.CEILING ||
            label == RoomLabel.TABLE ||
            label == RoomLabel.WALL

    private fun d2(p: FloatArray, a: Int, b: Int): Float {
        val x = p[a] - p[b]
        val y = p[a + 1] - p[b + 1]
        val z = p[a + 2] - p[b + 2]
        return x * x + y * y + z * z
    }

    private fun depth(p: FloatArray, a: Int, e: Point3): Float {
        val x = p[a] - e.x
        val y = p[a + 1] - e.y
        val z = p[a + 2] - e.z
        return sqrt(x * x + y * y + z * z)
    }

    fun reliable(
        p: FloatArray,
        l: IntArray,
        i: Int,
        j: Int,
        k: Int,
        eye: Point3,
        areaSq: Float,
    ): Boolean {
        val a = i * 3
        val b = j * 3
        val c = k * 3
        val longest = maxOf(d2(p, a, b), d2(p, b, c), d2(p, c, a))
        if (longest < .0064f) return true
        // Altitude divided by the longest edge. Reject long needle-like depth discontinuities.
        val ratio2 = areaSq / (longest * longest)
        if (ratio2 < .000016f) return false
        if (longest < .0484f) return true
        val label = l[i]
        val same = label == l[j] && label == l[k]
        val normalY = (p[b + 2] - p[a + 2]) * (p[c] - p[a]) - (p[b] - p[a]) * (p[c + 2] - p[a + 2])
        val y2 = normalY * normalY / areaSq
        val flat =
            same &&
                when (label) {
                    RoomLabel.WALL -> y2 < .032f
                    RoomLabel.TABLE,
                    RoomLabel.FLOOR,
                    RoomLabel.CEILING -> y2 > .965f
                    RoomLabel.UNKNOWN -> y2 < .006f || y2 > .994f
                    else -> false
                }
        if (flat) {
            if (longest > 25f || ratio2 < .00010f) return false
            if (ratio2 > .012f || longest < .16f) return true
        } else if (longest > 2.56f || ratio2 < .0016f) return false
        val d0 = depth(p, a, eye)
        val d1 = depth(p, b, eye)
        val d2 = depth(p, c, eye)
        val jump = maxOf(d0, d1, d2) - minOf(d0, d1, d2)
        if (flat) return jump * jump <= longest * .78f
        if (jump * jump > longest * .69f && (ratio2 < .035f || !same || longest > .49f))
            return false
        return same || longest < .56f
    }

    /**
     * One normal-only pass on a closed, locally planar one-ring. Never blur across a sharp crease.
     */
    fun denoise(p: FloatArray, l: IntArray, indices: IntArray) {
        if (indices.size < 9) return
        val n = FloatArray(p.size)
        val delta = FloatArray(p.size)
        val degree = IntArray(l.size)
        val edge = IntArray(l.size)
        for (k in indices.indices step 3) {
            val a = indices[k] * 3
            val b = indices[k + 1] * 3
            val c = indices[k + 2] * 3
            val x1 = p[b] - p[a]
            val y1 = p[b + 1] - p[a + 1]
            val z1 = p[b + 2] - p[a + 2]
            val x2 = p[c] - p[a]
            val y2 = p[c + 1] - p[a + 1]
            val z2 = p[c + 2] - p[a + 2]
            val nx = y1 * z2 - z1 * y2
            val ny = z1 * x2 - x1 * z2
            val nz = x1 * y2 - y1 * x2
            val inv = 1f / sqrt(nx * nx + ny * ny + nz * nz)
            val role = l[indices[k]]
            val same = role == l[indices[k + 1]] && role == l[indices[k + 2]]
            val vertical = abs(ny * inv)
            val allow =
                same &&
                    when (role) {
                        RoomLabel.WALL -> vertical < .30f
                        RoomLabel.TABLE,
                        RoomLabel.FLOOR,
                        RoomLabel.CEILING -> vertical > .95f
                        RoomLabel.UNKNOWN -> vertical < .09f || vertical > .992f
                        else -> false
                    }
            val parity = indices[k] xor indices[k + 1] xor indices[k + 2]
            for (v in k..k + 2) {
                val i = indices[v]
                if (degree[i] < 0) continue
                if (!allow) {
                    degree[i] = -1
                    continue
                }
                val j = i * 3
                val dot = n[j] * nx + n[j + 1] * ny + n[j + 2] * nz
                val sign = if (dot < 0f) -inv else inv
                if (degree[i] > 0 && dot * sign < degree[i] * .85f) {
                    degree[i] = -1
                    continue
                }
                edge[i] = edge[i] xor parity xor i
                degree[i]++
                n[j] += nx * sign
                n[j + 1] += ny * sign
                n[j + 2] += nz * sign
                for (h in 0..2) delta[j + h] += p[a + h] + p[b + h] + p[c + h] - 3 * p[j + h]
            }
        }
        for (i in degree.indices) {
            val count = degree[i]
            if (count < 3 || edge[i] != 0) continue
            val j = i * 3
            val inv = 1f / sqrt(n[j] * n[j] + n[j + 1] * n[j + 1] + n[j + 2] * n[j + 2])
            val gap =
                (n[j] * delta[j] + n[j + 1] * delta[j + 1] + n[j + 2] * delta[j + 2]) * inv /
                    (2 * count)
            val weight = if (l[i] == RoomLabel.UNKNOWN) .25f else .56f
            if (abs(gap) > .025f) continue
            val step = (gap * weight).coerceIn(-.007f, .007f) * inv
            for (h in 0..2) p[j + h] += step * n[j + h]
        }
    }

    /**
     * Match only corresponding border samples with the same structural label within 4 mm. The
     * topology remains unchanged; a real gap is left open.
     */
    fun seams(room: RoomSurface): RoomSurface {
        if (room.patches.size < 2) return room
        val borders = HashMap<Long, Long>()
        val edits = HashMap<Int, FloatArray>()
        for ((index, tile) in room.patches.withIndex()) {
            val p = tile.xyz
            val f = tile.indices
            val edge = IntArray(tile.labels.size)
            for (k in f.indices step 3) {
                val parity = f[k] xor f[k + 1] xor f[k + 2]
                for (j in k..k + 2) edge[f[j]] = edge[f[j]] xor parity xor f[j]
            }
            for (i in edge.indices) {
                val label = tile.labels[i]
                if (edge[i] == 0 || !plane(label)) continue
                val j = i * 3
                var key = label.toLong()
                for (h in 0..2) key =
                    (key shl 18) or (kotlin.math.round(p[j + h] * 125f).toLong() and 0x3ffffL)
                val first = borders[key]
                if (first == null) {
                    borders[key] = (index.toLong() shl 32) or j.toLong()
                    continue
                }
                val other = (first ushr 32).toInt()
                if (index == other) continue
                val u = first.toInt()
                val q = room.patches[other].xyz
                val x = p[j] - q[u]
                val y = p[j + 1] - q[u + 1]
                val z = p[j + 2] - q[u + 2]
                if (x * x + y * y + z * z !in 1e-10f..0.000016f) continue
                val next = edits.getOrPut(index) { p.copyOf() }
                val prev = edits.getOrPut(other) { q.copyOf() }
                for (h in 0..2) {
                    val midpoint = (p[j + h] + q[u + h]) * .5f
                    next[j + h] = midpoint
                    prev[u + h] = midpoint
                }
                borders.remove(key)
            }
        }
        if (edits.isEmpty()) return room
        return RoomSurface(
            room.patches.mapIndexed { i, p -> edits[i]?.let { p.copy(xyz = it) } ?: p }
        )
    }
}

internal class RoomRay(val from: Point3, to: Point3) {
    val dx = to.x - from.x
    val dy = to.y - from.y
    val dz = to.z - from.z
    val minX = min(from.x, to.x)
    val minY = min(from.y, to.y)
    val minZ = min(from.z, to.z)
    val maxX = max(from.x, to.x)
    val maxY = max(from.y, to.y)
    val maxZ = max(from.z, to.z)
    var best = 1.000001f
    var normal: Point3? = null
    var label = RoomLabel.UNKNOWN

    fun result(): ContactHit? {
        val n = normal ?: return null
        return ContactHit(
            Point3(from.x + dx * best, from.y + dy * best, from.z + dz * best),
            n,
            RoomLabel.name(label),
        )
    }
}

/** Narrow, pitched control-bar cone. All bounds are projected onto the horizontal gaze basis. */
internal class PanelCone(private val eye: Point3, yaw: Float) {
    private val s = sin(yaw * .01745329252f)
    private val c = cos(yaw * .01745329252f)
    private var nearest = 1.39f
    val atLimit
        get() = nearest <= .52f

    val distance
        get() = (nearest - .07f).coerceIn(.45f, 1.32f)

    // At 1.32 m, the panel half extents are .425 by .10 m, centred 13 degrees below level.
    // Add a narrow margin for head movement between checks.
    private val width = .342f
    private val top = .137f
    private val bottom = .325f

    fun intersects(b: FloatArray, offset: Int): Boolean {
        val cx = (b[offset] + b[offset + 3]) * .5f - eye.x
        val cz = (b[offset + 2] + b[offset + 5]) * .5f - eye.z
        val dx = (b[offset + 3] - b[offset]) * .5f
        val dz = (b[offset + 5] - b[offset + 2]) * .5f
        val deep = -s * cx - c * cz
        val spread = abs(s) * dx + abs(c) * dz
        val lo = max(.10f, deep - spread)
        val hi = min(nearest, deep + spread)
        if (lo > hi || b[offset + 4] - eye.y < -hi * bottom || b[offset + 1] - eye.y > -lo * top)
            return false
        return abs(c * cx - s * cz) - (abs(c) * dx + abs(s) * dz) <= width * hi
    }

    // Reject triangles wholly outside each frustum plane. Unlike a few rays this also catches
    // narrow furniture legs and very wide faces whose corners all fall outside the bar.
    fun include(p: FloatArray, a: Int, b: Int, d: Int) {
        val da = -s * (p[a] - eye.x) - c * (p[a + 2] - eye.z)
        val db = -s * (p[b] - eye.x) - c * (p[b + 2] - eye.z)
        val dd = -s * (p[d] - eye.x) - c * (p[d + 2] - eye.z)
        if (minOf(da, db, dd) >= nearest || maxOf(da, db, dd) < .10f) return
        val ya = eye.y - p[a + 1]
        val yb = eye.y - p[b + 1]
        val yd = eye.y - p[d + 1]
        if (
            ya < top * da && yb < top * db && yd < top * dd ||
                ya > bottom * da && yb > bottom * db && yd > bottom * dd
        )
            return
        val xa = c * (p[a] - eye.x) - s * (p[a + 2] - eye.z)
        val xb = c * (p[b] - eye.x) - s * (p[b + 2] - eye.z)
        val xd = c * (p[d] - eye.x) - s * (p[d + 2] - eye.z)
        if (
            xa > width * da && xb > width * db && xd > width * dd ||
                xa < -width * da && xb < -width * db && xd < -width * dd
        )
            return
        val leastX = max(minOf(xa, xb, xd), -maxOf(xa, xb, xd)) / width
        nearest = min(nearest, maxOf(minOf(da, db, dd), leastX, minOf(ya, yb, yd) / bottom))
    }
}

internal class RoomSurface(val patches: List<RoomPatch>) {
    fun panelDistance(eye: Point3, yaw: Float): Float {
        if (!yaw.isFinite() || !eye.x.isFinite() || !eye.y.isFinite() || !eye.z.isFinite())
            return 1.32f
        val cone = PanelCone(eye, yaw)
        for (patch in patches) {
            patch.panelDepth(cone)
            if (cone.atLimit) break
        }
        return cone.distance
    }

    val triangles = patches.sumOf { it.indices.size / 3 }
    val areaM2 = patches.sumOf { it.areaM2.toDouble() }.toFloat()
    val usable = areaM2.isFinite() && areaM2 >= .30f && triangles >= 2
    val hint =
        when {
            !usable -> "慢慢环顾桌面和地面"
            areaM2 < 4f -> "已找到表面，继续看向两侧"
            else -> "已捕捉到房间，缓慢看看周围"
        }

    fun hit(from: Point3, to: Point3): ContactHit? {
        if (
            !from.x.isFinite() ||
                !from.y.isFinite() ||
                !from.z.isFinite() ||
                !to.x.isFinite() ||
                !to.y.isFinite() ||
                !to.z.isFinite()
        )
            return null
        val ray = RoomRay(from, to)
        for (patch in patches) patch.intersect(ray)
        return ray.result()
    }

    companion object {
        const val MAX_TRIANGLES = 100_000

        /**
         * Preserve complete nearby mesh tiles on a dense scan. Never invent geometry between tiles.
         */
        fun nearby(tiles: Collection<RoomPatch>, eye: Point3): RoomSurface {
            var remaining = MAX_TRIANGLES
            val ranked = tiles.map { it to it.distanceSquared(eye) }.sortedBy { it.second }
            val patches = ArrayList<RoomPatch>()
            for ((patch, _) in ranked) {
                if (remaining <= 0) break
                val included = patch.nearest(eye, remaining) ?: continue
                patches += included
                remaining -= included.indices.size / 3
            }
            return RoomSurface(patches)
        }
    }
}
