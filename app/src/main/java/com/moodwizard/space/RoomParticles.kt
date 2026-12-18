package com.moodwizard.space

import kotlin.math.*

/** An immutable measured sample, independent of the provider's anchor id or triangulation. */
internal data class RoomPoint(
    val key: Long,
    val position: Point3,
    val normal: Point3,
    val born: Float,
    val delay: Float,
    val range: Float,
    val phase: Float,
    val rank: Float,
) {
    // Only a light envelope changes. Geometry is never offset along a normal or a gaze ray.
    fun growth(now: Float) = smooth((now - born - delay) / .26f)

    fun breath(now: Float): Float {
        val a = sin(phase + now * 2.3f)
        val b = sin(.76f * phase + now * 1.35f)
        val glint = .5f + .5f * a
        return .916f + .092f * a + .077f * b + .053f * glint * glint * glint * glint
    }
}

/**
 * Actual surface-area sampling in a stable metric frame. A triangle covers a jittered lattice on
 * its largest projection. Compensate for foreshortening by sampling with 1 / abs(normal[axis])
 * probability. Large walls composed of a few polygons still receive many points. Retriangulating a
 * plane preserves the lattice.
 */
internal class RoomParticles private constructor(val points: List<RoomPoint>) {
    companion object {
        const val LIVE = 11400
        private const val PITCH = .028f
        private const val MAX_CANDIDATES = 1800000
        val EMPTY = RoomParticles(emptyList())

        fun sample(
            surface: RoomSurface,
            eye: Point3,
            now: Float,
            previous: RoomParticles = EMPTY,
            check: () -> Unit = {},
        ): RoomParticles {
            val sampler = Sampler(eye, now, surface.areaM2)
            sampler.collect(surface, check)
            check()
            val measured = sampler.items.values.toMutableList()
            if (measured.size > LIVE) {
                measured.sortBy { it.rank }
                measured.subList(LIVE, measured.size).clear()
            }
            if (previous.points.isEmpty()) return RoomParticles(measured)
            val retained = HashMap<Long, RoomPoint>(previous.points.size * 4 / 3 + 1)
            for (p in previous.points) retained[p.key] = p
            for (i in measured.indices) {
                val point = measured[i]
                val old = retained[point.key] ?: continue
                val dx = point.position.x - old.position.x
                val dy = point.position.y - old.position.y
                val dz = point.position.z - old.position.z
                // Avoid breathing geometry when a sensor refines a stationary surface by
                // millimetres.
                if (dx * dx + dy * dy + dz * dz < .014f * .014f) {
                    // Keep the age but take the new coordinate, even for mm-scale corrections.
                    measured[i] = point.copy(born = old.born, delay = old.delay, phase = old.phase)
                }
            }
            check()
            return RoomParticles(measured)
        }
    }

    private class Sampler(private val eye: Point3, private val now: Float, area: Float) {
        val items = HashMap<Long, RoomPoint>(LIVE * 4 / 3)
        private val base = (LIVE * PITCH * PITCH / area.coerceAtLeast(.01f)).coerceIn(.003f, 1f)
        private val origin = floatArrayOf(eye.x, eye.y, eye.z)
        private var tested = 0

        // Reversible integer mixing supplies four independent deterministic per-cell variates.
        private fun hash(value: Int): Int {
            var x = value
            x = (x xor (x ushr 16)) * 0x7feb352d
            x = (x xor (x ushr 15)) * 0x846ca68b.toInt()
            return x xor (x ushr 16)
        }

        private fun unit(x: Int) = (x ushr 8) * (1f / 16777216f)

        fun collect(room: RoomSurface, check: () -> Unit) {
            for (tile in room.patches) {
                if (tile.distanceSquared(eye) > 36f) continue
                val xyz = tile.xyz
                val faces = tile.indices
                for (j in faces.indices step 3) {
                    if (j % 768 == 0) check()
                    if (tested >= MAX_CANDIDATES || items.size > LIVE * 2) return
                    val a = faces[j]
                    val b = faces[j + 1]
                    val c = faces[j + 2]
                    val la = tile.labels[a]
                    val lb = tile.labels[b]
                    val lc = tile.labels[c]
                    if (la < 0 || lb < 0 || lc < 0) continue
                    val label = if (lb == lc) lb else la
                    sampleFace(xyz, 3 * a, 3 * b, 3 * c, label)
                }
            }
        }

        private fun sampleFace(v: FloatArray, a: Int, b: Int, c: Int, label: Int) {
            val ux = v[b] - v[a]
            val uy = v[b + 1] - v[a + 1]
            val uz = v[b + 2] - v[a + 2]
            val vx = v[c] - v[a]
            val vy = v[c + 1] - v[a + 1]
            val vz = v[c + 2] - v[a + 2]
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val norm = sqrt(nx * nx + ny * ny + nz * nz)
            if (norm < 1e-8f || !norm.isFinite()) return
            val facing = nx * (eye.x - v[a]) + ny * (eye.y - v[a + 1]) + nz * (eye.z - v[a + 2])
            val sign = if (facing < 0f) -1f / norm else 1f / norm
            nx *= sign
            ny *= sign
            nz *= sign
            val dominant = maxOf(abs(nx), abs(ny), abs(nz))
            val w = if (abs(nx) == dominant) 0 else if (abs(ny) == dominant) 1 else 2
            val i = (w + 1) % 3
            val k = (w + 2) % 3
            val si = v[b + i] - v[a + i]
            val sk = v[b + k] - v[a + k]
            val ti = v[c + i] - v[a + i]
            val tk = v[c + k] - v[a + k]
            val det = si * tk - ti * sk
            if (abs(det) < 1e-9f) return
            val oi = origin[i]
            val ok = origin[k]
            val i0 =
                floor((minOf(v[a + i], v[b + i], v[c + i]) - oi) / PITCH)
                    .toInt()
                    .coerceAtLeast(-216)
            val i1 =
                floor((maxOf(v[a + i], v[b + i], v[c + i]) - oi) / PITCH).toInt().coerceAtMost(215)
            val k0 =
                floor((minOf(v[a + k], v[b + k], v[c + k]) - ok) / PITCH)
                    .toInt()
                    .coerceAtLeast(-216)
            val k1 =
                floor((maxOf(v[a + k], v[b + k], v[c + k]) - ok) / PITCH).toInt().coerceAtMost(215)
            val furniture =
                label == RoomLabel.TABLE || label == RoomLabel.SEAT || label == RoomLabel.STORAGE
            val weight =
                when {
                    furniture -> 1.52f
                    label == RoomLabel.CEILING -> .55f
                    label == RoomLabel.WINDOW || label == RoomLabel.DOOR -> .52f
                    else -> 1f
                }
            for (row in k0..k1) for (col in i0..i1) {
                if (++tested > MAX_CANDIDATES) return
                val cell = (w shl 20) or ((row + 256) shl 10) or (col + 256)
                val seed = hash(cell)
                val di = oi + (col + .055f + .89f * unit(seed)) * PITCH - v[a + i]
                val dk = ok + (row + .055f + .89f * unit(hash(seed + 7))) * PITCH - v[a + k]
                val u = (di * tk - dk * ti) / det
                if (u < 0f || u > 1f) continue
                val t = (dk * si - di * sk) / det
                if (t < 0f || u + t > 1f) continue
                val x = v[a] + u * ux + t * vx
                val y = v[a + 1] + u * uy + t * vy
                val z = v[a + 2] + u * uz + t * vz
                val dx = eye.x - x
                val dy = eye.y - y
                val dz = eye.z - z
                val d2 = dx * dx + dy * dy + dz * dz
                if (d2 !in .23f..36f) continue
                val distance = sqrt(d2)
                val priority = weight * (1.48f - .195f * distance).coerceIn(.38f, 1.3f)
                val bucket =
                    round(
                            (when (w) {
                                0 -> dx
                                1 -> dy
                                else -> dz
                            }) * 10f
                        )
                        .toInt()
                val key = (cell.toLong() shl 8) or (bucket + 128).toLong()
                val rnd = hash(seed + bucket * 11)
                val rank = unit(rnd) * dominant / priority
                if (rank > base || items.containsKey(key)) continue
                val grain = unit(hash(rnd + 21))
                val delay =
                    .064f * distance +
                        .20f * unit(hash(seed + 139)) +
                        .054f * sin(3.2f * x + 1.7f * z)
                items[key] =
                    RoomPoint(
                        key,
                        Point3(x, y, z),
                        Point3(nx, ny, nz),
                        now,
                        delay.coerceAtLeast(0f),
                        distance,
                        6.283185f * grain + 1.9f * x + 1.23f * y + .95f * z,
                        rank,
                    )
            }
        }
    }
}
