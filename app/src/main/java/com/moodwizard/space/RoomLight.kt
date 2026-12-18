package com.moodwizard.space

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import kotlin.math.*

/** One advancing contour on the mesh. Intersections share sample distances on adjacent faces. */
internal class LightPaths(surface: RoomSurface, val origin: Point3, eye: Point3) {
    class Arc(val a: Point3, val b: Point3, val d: Float, val seed: Float)

    class Dot(val p: Point3, val d: Float, val seed: Float)

    private class Triangle(
        val a: Point3,
        val b: Point3,
        val c: Point3,
        val lo: Float,
        val mid: Float,
        val hi: Float,
    )

    private val bins = Array(72) { arrayListOf<Triangle>() }
    val creases = ArrayList<Arc>()
    val dots = ArrayList<Dot>()

    init {
        var ordinal = 0
        for (tile in surface.patches) {
            val n = tile.xyz.size / 3
            val p =
                Array(n) { i -> Point3(tile.xyz[i * 3], tile.xyz[i * 3 + 1], tile.xyz[i * 3 + 2]) }
            val distances = FloatArray(n) { i -> distance(p[i]) }
            val edges = HashMap<Long, Point3>()
            fun edge(a: Int, b: Int, normal: Point3) {
                val key = (min(a, b).toLong() shl 32) or max(a, b).toLong()
                val previous = edges.remove(key)
                if (previous == null) {
                    edges[key] = normal
                    return
                }
                // Do not trace the tessellation. Keep only meaningful changes of plane.
                if (previous.dotV(normal) !in -.37f..0.68f || creases.size >= 2700) return
                val delta = p[a].minusV(p[b])
                if (delta.dotV(delta) !in .0016f..2.8f) return
                creases.add(Arc(p[a], p[b], (distances[a] + distances[b]) * .5f, ordinal * 1.782f))
            }
            val idx = tile.indices
            for (k in idx.indices step 3) {
                var a = idx[k]
                var b = idx[k + 1]
                var c = idx[k + 2]
                if (distances[b] < distances[a]) {
                    val tmp = a
                    a = b
                    b = tmp
                }
                if (distances[c] < distances[b]) {
                    val tmp = b
                    b = c
                    c = tmp
                }
                if (distances[b] < distances[a]) {
                    val tmp = a
                    a = b
                    b = tmp
                }
                val low = distances[a]
                val high = distances[c]
                if (low < 7.15f && high - low > .00005f) {
                    val tri = Triangle(p[a], p[b], p[c], low, distances[b], high)
                    for (i in (low * 10f).toInt()..min(71, (high * 10f).toInt())) bins[i] += tri
                }
                val normal = p[b].minusV(p[a]).crossV(p[c].minusV(p[a])).unitV()
                val facing = if (normal.dotV(eye.minusV(p[a])) < 0) normal.timesV(-1f) else normal
                edge(a, b, facing)
                edge(b, c, facing)
                edge(c, a, facing)
                if (ordinal % max(1, surface.triangles / 540) == 0 && dots.size < 680) {
                    val point = p[a].plusV(p[b]).plusV(p[c]).timesV(1f / 3f)
                    dots += Dot(point, distance(point), ordinal * 1.513f)
                }
                ordinal++
            }
        }
    }

    private fun distance(p: Point3): Float {
        val delta = p.minusV(origin)
        return sqrt(delta.dotV(delta))
    }

    fun contour(radius: Float, emit: (Float, Float, Float, Float, Float, Float) -> Unit) {
        if (radius < 0f || radius >= 7.2f) return
        for (t in bins[(radius * 10f).toInt().coerceAtMost(71)]) {
            if (radius < t.lo || radius >= t.hi) continue
            val u = (radius - t.lo) / (t.hi - t.lo)
            val h = radius < t.mid
            val left = if (h) t.a else t.b
            val right = if (h) t.b else t.c
            val v = if (h) (radius - t.lo) / (t.mid - t.lo) else (radius - t.mid) / (t.hi - t.mid)
            emit(
                t.a.x + (t.c.x - t.a.x) * u,
                t.a.y + (t.c.y - t.a.y) * u,
                t.a.z + (t.c.z - t.a.z) * u,
                left.x + (right.x - left.x) * v,
                left.y + (right.y - left.y) * v,
                left.z + (right.z - left.z) * v,
            )
        }
    }
}

internal class RoomLight(parent: Entity, private val paths: LightPaths) : AutoCloseable {
    private val root = parent.group("Material highlights")
    private val lib = Library()
    private val wave = GlowBatch(lib, "Surface wave", 1350, true)
    private val rim = GlowBatch(lib, "Surface rims", 1400, true)
    private val jewels = GlowBatch(lib, "Surface accents", 680, true)

    private fun attach(batch: GlowBatch, spark: Boolean = false): UnlitMaterial {
        val paint =
            lib.paint(if (spark) lib.glintMap else lib.glowMap).apply {
                setApplyToneMapping(false)
                setDepthTest(true)
            }
        root.addChild(ModelEntity(batch.mesh, paint))
        return paint
    }

    private val front = attach(wave, true)
    private val outline = attach(rim)
    private val shimmer = attach(jewels, true)
    private var style: RoomStyle? = null
    private var struck = -20f
    private var center = paths.origin
    private var last = -1f
    private var frontWasDrawn = false

    fun strike(p: Point3, time: Float) {
        center = p
        struck = time
    }

    fun draw(reveal: RoomReveal, eye: Point3) {
        val k = reveal.style
        val t = reveal.clock
        val progress = smooth(reveal.progress)
        val radius = 7f * reveal.progress
        if (reveal.visible && k == style && t - last < .043f) return
        last = t
        if (style != k) {
            front.setBaseColor(0xffffff.ink(1.07f))
            outline.setBaseColor(0xffffff.ink(if (k == RoomStyle.CYBER) .54f else .24f))
            shimmer.setBaseColor(0xffffff.ink(1.02f))
            style = k
        }
        if (progress < 1f && progress > 0f) {
            var count = 0
            front.setOpacity(.83f * smooth(radius / .26f) * smooth((7f - radius) / .63f))
            // Dissolve the final cloud into the material. No continuous scan lines.
            for (band in 0..2) {
                paths.contour(radius - .145f * band) { x, y, z, xx, yy, zz ->
                    if (count < wave.count) {
                        val px = .5f * (x + xx)
                        val py = .5f * (y + yy)
                        val pz = .5f * (z + zz)
                        val dx = eye.x - px

                        val dz = eye.z - pz
                        val dist = hypot(dx, dz).coerceAtLeast(.22f)
                        val noise = sin(px * 47f + py * 28f + pz * 67f + t * 4f)
                        val w =
                            WhitePoints.RADIUS * dist * (.88f + .12f * noise) * (1f - .10f * band)
                        wave.put(count++, px, py, pz, w * dz / dist, w, -w * dx / dist)
                    }
                }
            }
            wave.clearFrom(count)
            wave.upload()
            frontWasDrawn = true
        } else if (frontWasDrawn) {
            front.setOpacity(0f)
            frontWasDrawn = false
        }
        val elapsed = t - struck
        val cyber = k == RoomStyle.CYBER
        val gel = k == RoomStyle.JELLY
        val light = if (cyber) 1f else if (gel) .62f else .27f
        val lit = if (reveal.change < 1f) 7.1f else radius
        var n = 0
        for (arc in paths.creases) {
            if (n >= rim.count) break
            val alpha = smooth((lit - arc.d) / .7f)
            if (alpha <= .001f) continue
            val travel = .5f + .5f * sin(t * 1.7f + arc.d * 2.1f)
            val thickness = light * alpha * (if (cyber) .018f else .013f) * (.47f + .53f * travel)
            val a = arc.a
            val b = arc.b
            rim.segment(n++, a.x, a.y, a.z, b.x, b.y, b.z, eye, thickness)
        }
        rim.clearFrom(n)
        rim.upload()
        var j = 0
        for (dot in paths.dots) {
            val p = dot.p
            val x = eye.x - p.x
            val z = eye.z - p.z
            val dist = max(.2f, hypot(x, z))
            val glint = max(0f, sin(dot.seed + t * 1.56f + dot.d))
            val sweep = max(0f, 1f - abs(radius - dot.d) * 1.95f)
            val pulse =
                if (elapsed in 0f..1.65f) {
                    val dx = p.x - center.x
                    val dy = p.y - center.y
                    val dz = p.z - center.z
                    max(0f, 1f - abs(sqrt(dx * dx + dy * dy + dz * dz) - elapsed * 2.4f) * 4f) *
                        (1f - elapsed / 1.65f)
                } else 0f
            val r =
                (glint.pow(10) * light * .046f * smooth((lit - dot.d) / .55f) +
                    sweep * .014f +
                    pulse * .083f) * smooth((dist - .28f) / .48f)
            val small = min(r, WhitePoints.RADIUS * dist)
            if (small < .0007f) continue
            jewels.put(j++, p.x, p.y, p.z, small * z / dist, small, -small * x / dist)
        }
        jewels.clearFrom(j)
        jewels.upload()
    }

    override fun close() {
        runCatching { root.destroy() }
        lib.dispose()
    }
}
