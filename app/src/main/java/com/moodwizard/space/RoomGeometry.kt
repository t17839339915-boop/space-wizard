package com.moodwizard.space

import kotlin.math.*

/**
 * Compact, CPU-side layout shared by all five looks. The X/Y/Z coordinates are already in Stage
 * root space. We never scale, translate or centre a patch by its bounds. UVs come from metres in
 * this shared frame, so neighbouring anchors and the two eyes sample the same point.
 */
internal object RoomGeometry {
    const val STRIDE = 12 // position, normal, tangent+handedness, UV
    const val MAX_VERTICES = 12288

    enum class Role {
        FLOOR,
        WALL,
        TABLE,
        SEAT,
        OBJECT,
        OPENING,
    }

    const val RINGS = 14

    fun band(r: Float) = floor(r * 2f).toInt().coerceIn(0, RINGS - 1)

    fun coverage(level: Float, band: Int): Float {
        val start = .414f * band
        val u = ((7f * level - start) / 1.6f).coerceIn(0f, 1f)
        return u * u * (3 - 2 * u)
    }

    class Piece(val role: Role, val band: Int) {
        var vertices = FloatArray(128 * STRIDE)
            private set

        var count = 0
            private set

        var minX = Float.POSITIVE_INFINITY
            private set

        var minY = Float.POSITIVE_INFINITY
            private set

        var minZ = Float.POSITIVE_INFINITY
            private set

        var maxX = Float.NEGATIVE_INFINITY
            private set

        var maxY = Float.NEGATIVE_INFINITY
            private set

        var maxZ = Float.NEGATIVE_INFINITY
            private set

        fun distance(p: Point3): Float {
            val dx = p.x - p.x.coerceIn(minX, maxX)
            val dy = p.y - p.y.coerceIn(minY, maxY)
            val dz = p.z - p.z.coerceIn(minZ, maxZ)
            return sqrt(dx * dx + dy * dy + dz * dz)
        }

        fun vertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float) {
            minX = min(minX, x)
            minY = min(minY, y)
            minZ = min(minZ, z)
            maxX = max(maxX, x)
            maxY = max(maxY, y)
            maxZ = max(maxZ, z)
            var j = count++ * STRIDE
            if (j >= vertices.size)
                vertices = vertices.copyOf(min(MAX_VERTICES * STRIDE, vertices.size * 2))
            // Continuous oblique projection. Adjacent triangles no longer pick unrelated
            // scales or axes when the sensor changes labels or surface normals.
            // UV gradients are (1,0,-.89), (.54,-1,.57). Tx is orthogonal to V and N.
            var tx = -nz - .57f * ny
            var ty = .57f * nx - .54f * nz
            var tz = .54f * ny + nx
            var len = sqrt(tx * tx + ty * ty + tz * tz)
            if (len < .001f) {
                tx = -ny
                ty = nx
                tz = 0f
                len = sqrt(tx * tx + ty * ty)
            }
            val sign = if (tx - .89f * tz < 0f) -1f else 1f
            val inv = sign / len
            val target = vertices
            target[j++] = x
            target[j++] = y
            target[j++] = z
            target[j++] = nx
            target[j++] = ny
            target[j++] = nz
            target[j++] = tx * inv
            target[j++] = ty * inv
            target[j++] = tz * inv
            target[j++] = if (sign >= 0f) 1f else -1f
            target[j++] = (x - .89f * z) * .42f
            target[j] = (.54f * x - y + .57f * z) * .42f
        }

        fun shrink() {
            if (count * STRIDE < vertices.size) vertices = vertices.copyOf(count * STRIDE)
        }
    }

    private fun semantic(a: Int, b: Int, c: Int, ny: Float, y: Float, eye: Point3): Role {
        val label =
            when {
                a == b || a == c -> a
                b == c -> b
                else -> RoomLabel.UNKNOWN
            }
        return when (label) {
            RoomLabel.WALL,
            RoomLabel.CEILING -> Role.WALL
            RoomLabel.FLOOR -> Role.FLOOR
            RoomLabel.TABLE -> Role.TABLE
            RoomLabel.SEAT -> Role.SEAT
            RoomLabel.WINDOW,
            RoomLabel.DOOR -> Role.OPENING
            RoomLabel.UNKNOWN -> if (y < eye.y - 1.1f && ny > .63f) Role.FLOOR else Role.OBJECT
            else -> Role.OBJECT
        }
    }

    private class Node {
        var x = 0f
        var y = 0f
        var z = 0f
        val weights = FloatArray(Role.entries.size)
        var votes = 0f

        fun vote(role: Role, w: Float) {
            weights[role.ordinal] += w
            votes += w
        }
    }

    private fun key(x: Float, y: Float, z: Float, scale: Float): Long {
        val a = (x * scale).roundToInt().toLong() and 0x1fffffL
        val b = (y * scale).roundToInt().toLong() and 0x1fffffL
        val c = (z * scale).roundToInt().toLong() and 0x1fffffL
        return (a shl 42) or (b shl 21) or c
    }

    private fun roleAt(cells: Map<Long, Node>, x: Float, y: Float, z: Float, original: Role): Role {
        val cell = cells[key(x, y, z, 4f)] ?: return original
        var best = original
        for (r in Role.entries) if (cell.weights[r.ordinal] > cell.weights[best.ordinal]) best = r
        // Scattered semantic outliers no longer produce coloured shards.
        return if (cell.weights[best.ordinal] > .57f * cell.votes) best else original
    }

    // Choose one supported horizontal band so a single noisy label cannot recolour a chair.
    private fun floorHeight(surface: RoomSurface, eye: Point3): Float? {
        val votes = HashMap<Int, Float>()
        for (tile in surface.patches) {
            val q = tile.xyz
            val f = tile.indices
            for (i in f.indices step 3) {
                val a = f[i] * 3
                val b = f[i + 1] * 3
                val c = f[i + 2] * 3
                val y = (q[a + 1] + q[b + 1] + q[c + 1]) / 3f
                if (
                    y > eye.y - .6f ||
                        maxOf(q[a + 1], q[b + 1], q[c + 1]) - minOf(q[a + 1], q[b + 1], q[c + 1]) >
                            .075f
                )
                    continue
                val labelled =
                    tile.labels[f[i]] == RoomLabel.FLOOR && tile.labels[f[i + 1]] == RoomLabel.FLOOR
                if (!labelled && y > eye.y - 1.15f) continue
                val area =
                    .5f *
                        abs(
                            (q[a] - q[b]) * (q[c + 2] - q[b + 2]) -
                                (q[a + 2] - q[b + 2]) * (q[c] - q[b])
                        )
                val band = (y * 16f).roundToInt()
                votes[band] = (votes[band] ?: 0f) + area * (if (labelled) 3f else 1f)
            }
        }
        return votes.maxByOrNull { it.value }?.takeIf { it.value > .25f }?.key?.div(16f)
    }

    fun bake(surface: RoomSurface, eye: Point3, origin: Point3 = eye): List<Piece> {
        val floorHeight = floorHeight(surface, eye)
        val parts = mutableListOf<Piece>()
        val bins = arrayOfNulls<Piece>(Role.entries.size * RINGS)
        val cells = HashMap<Long, Node>()
        for (p in surface.patches) {
            val v = p.xyz
            for (j in p.labels.indices) {
                val x = v[j * 3]
                val y = v[j * 3 + 1]
                val z = v[j * 3 + 2]
                val label = p.labels[j]
                if (label == RoomLabel.UNKNOWN) continue
                val r = semantic(label, label, label, 0f, y, eye)
                cells.getOrPut(key(x, y, z, 4f)) { Node() }.vote(r, 1f)
            }
        }
        for (p in surface.patches) {
            val xyz = p.xyz
            val f = p.indices
            val normals = FloatArray(xyz.size)
            val faces = FloatArray(f.size)
            val flip = BooleanArray(f.size / 3)
            for (k in f.indices step 3) {
                val a = f[k] * 3
                val b = f[k + 1] * 3
                val c = f[k + 2] * 3
                val ux = xyz[b] - xyz[a]
                val uy = xyz[b + 1] - xyz[a + 1]
                val uz = xyz[b + 2] - xyz[a + 2]
                val vx = xyz[c] - xyz[a]
                val vy = xyz[c + 1] - xyz[a + 1]
                val vz = xyz[c + 2] - xyz[a + 2]
                val x = uy * vz - uz * vy
                val y = uz * vx - ux * vz
                val z = ux * vy - uy * vx
                val area = sqrt(x * x + y * y + z * z)
                if (!area.isFinite() || area <= 1e-8f) continue
                // Orientation at scan time. Back-face culling is disabled so a small head
                // movement can reveal an edge without holes, even if sensor winding flips.
                val reverse =
                    x * (eye.x - xyz[a]) + y * (eye.y - xyz[a + 1]) + z * (eye.z - xyz[a + 2]) < 0f
                flip[k / 3] = reverse
                val scale = (if (reverse) -1f else 1f) / area
                faces[k] = x * scale
                faces[k + 1] = y * scale
                faces[k + 2] = z * scale
                val weight = sqrt(area)
                for (i in k..k + 2) {
                    val q = f[i] * 3
                    normals[q] += faces[k] * weight
                    normals[q + 1] += faces[k + 1] * weight
                    normals[q + 2] += faces[k + 2] * weight
                }
            }
            // Diffuse normals over a second one-ring neighbourhood, preserving corners.
            val smoothed = normals.copyOf()
            for (k in f.indices step 3) {
                for (i in 0..2) {
                    val a = f[k + i] * 3
                    val b = f[k + (i + 1) % 3] * 3
                    if (
                        normals[a] * normals[b] +
                            normals[a + 1] * normals[b + 1] +
                            normals[a + 2] * normals[b + 2] > 0f
                    ) {
                        for (d in 0..2) {
                            smoothed[a + d] += .27f * normals[b + d]
                            smoothed[b + d] += .27f * normals[a + d]
                        }
                    }
                }
            }
            for (k in f.indices step 3) {
                val nx = faces[k]
                val ny = faces[k + 1]
                val nz = faces[k + 2]
                if (nx == 0f && ny == 0f && nz == 0f) continue
                val a = f[k] * 3
                val b = f[k + 1] * 3
                val c = f[k + 2] * 3
                val x = (xyz[a] + xyz[b] + xyz[c]) / 3
                val y = (xyz[a + 1] + xyz[b + 1] + xyz[c + 1]) / 3
                val z = (xyz[a + 2] + xyz[b + 2] + xyz[c + 2]) / 3
                val candidate =
                    semantic(p.labels[f[k]], p.labels[f[k + 1]], p.labels[f[k + 2]], ny, y, eye)
                val voted = roleAt(cells, x, y, z, candidate)
                val role =
                    when {
                        floorHeight != null && abs(y - floorHeight) < .075f && ny > .76f ->
                            Role.FLOOR
                        voted == Role.FLOOR -> Role.OBJECT
                        else -> voted
                    }
                val dx = x - origin.x
                val dy = y - origin.y
                val dz = z - origin.z
                val radius = band(sqrt(dx * dx + dy * dy + dz * dz))
                val cell = radius * Role.entries.size + role.ordinal
                val batch =
                    bins[cell]?.takeIf { it.count + 3 <= MAX_VERTICES }
                        ?: Piece(role, radius).also {
                            parts.add(it)
                            bins[cell] = it
                        }
                for (n in 0..2) {
                    val j = f[k + if (flip[k / 3] && n != 0) 3 - n else n] * 3
                    var sx = smoothed[j]
                    var sy = smoothed[j + 1]
                    var sz = smoothed[j + 2]
                    val len = sqrt(sx * sx + sy * sy + sz * sz)
                    if (len <= 1e-7f || sx * nx + sy * ny + sz * nz < .35f * len) {
                        sx = nx
                        sy = ny
                        sz = nz
                    } else {
                        sx = sx / len
                        sy = sy / len
                        sz = sz / len
                    }
                    val inv = 1f / sqrt(sx * sx + sy * sy + sz * sz)
                    batch.vertex(xyz[j], xyz[j + 1], xyz[j + 2], sx * inv, sy * inv, sz * inv)
                }
            }
        }
        parts.forEach { it.shrink() }
        return parts
    }

    /** Elastic displacement in metres. Keep UV/normal streams and the collision mesh unchanged. */
    fun disturb(src: FloatArray, dest: FloatArray, point: Point3, dt: Float) {
        val envelope = (1f - dt / 1.12f).coerceIn(0f, 1f)
        for (k in src.indices step STRIDE) {
            val dx = src[k] - point.x
            val dy = src[k + 1] - point.y
            val dz = src[k + 2] - point.z
            val r2 = dx * dx + dy * dy + dz * dz
            var displacement = 0f
            if (r2 < .64f && envelope > 0f) {
                val r = sqrt(r2)
                val t = dt - .67f * r
                if (t > 0f)
                    displacement = .032f * sin(t * 22f) * envelope * envelope * (1f - r / .8f)
            }
            for (i in 0..2) dest[k + i] = src[k + i] + src[k + i + 3] * displacement
        }
    }
}
