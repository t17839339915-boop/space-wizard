package com.moodwizard.space

import kotlin.math.*

// The measured surface remains the seed for rescans. This object belongs to one display build.
private const val FACE_TARGET = 38_400
private val ZERO_V = Point3(0f, 0f, 0f)

private fun Point3.lengthSq() = dotV(this)

private fun Point3.limited(distance: Float): Point3 {
    val size = lengthSq()
    return if (size > distance * distance) timesV(distance / sqrt(size)) else this
}

// Mix the packed indices before java.lang.Long folds both halves into hashCode().
private fun sortedEdge(i: Int, j: Int) =
    ((min(i, j).toLong() shl 32) or max(i, j).toLong()) * -7046029254386353131L

private fun opening(role: Int) = role == RoomLabel.DOOR || role == RoomLabel.WINDOW

private fun structural(role: Int) =
    role == RoomLabel.WALL || role == RoomLabel.FLOOR || role == RoomLabel.CEILING

private class Sets(count: Int) {
    val parent = IntArray(count) { it }

    fun root(i: Int): Int {
        var k = i
        while (parent[k] != k) {
            parent[k] = parent[parent[k]]
            k = parent[k]
        }
        return k
    }

    fun join(a: Int, b: Int) {
        val x = root(a)
        val y = root(b)
        if (x != y) parent[max(x, y)] = min(x, y)
    }
}

private class Skin(val points: List<Point3>, val labels: IntArray, val faces: IntArray) {
    val size
        get() = faces.size / 3

    // Compact the referenced vertices and preserve seams across the entire room for smooth normals.
    fun surface(): RoomSurface {
        val remap = IntArray(points.size) { -1 }
        var count = 0
        val idx =
            IntArray(faces.size) { k ->
                val i = faces[k]
                if (remap[i] < 0) remap[i] = count++
                remap[i]
            }
        val xyz = FloatArray(count * 3)
        val label = IntArray(count)
        for (i in points.indices) {
            val j = remap[i]
            if (j < 0) continue
            val p = points[i]
            xyz[3 * j] = p.x
            xyz[3 * j + 1] = p.y
            xyz[3 * j + 2] = p.z
            label[j] = labels[i]
        }
        return RoomSurface(listOf(RoomPatch("refined", xyz, idx, label)))
    }

    fun triNormal(k: Int): Point3 {
        val a = points[faces[k]]
        return points[faces[k + 1]].minusV(a).crossV(points[faces[k + 2]].minusV(a))
    }
}

private fun collate(surface: RoomSurface): Skin {
    val n = surface.patches.sumOf { it.labels.size }
    val p = ArrayList<Point3>(n)
    val labels = IntArray(n)
    val faces = IntArray(surface.triangles * 3)
    var k = 0
    for (tile in surface.patches) {
        val base = p.size
        for (i in tile.labels.indices) {
            p += Point3(tile.xyz[3 * i], tile.xyz[3 * i + 1], tile.xyz[3 * i + 2])
            labels[base + i] = tile.labels[i]
        }
        for (index in tile.indices) faces[k++] = index + base
    }
    return Skin(p, labels, faces)
}

// Find coincident vertex candidates only. A single nearby point never connects two objects.
private fun Skin.vertexCandidates(): IntArray {
    val buckets = HashMap<Long, Int>()
    fun key(x: Int, y: Int, z: Int, l: Int) =
        (l.toLong() shl 57) or
            ((x.toLong() and 0x7ffffL) shl 38) or
            ((y.toLong() and 0x7ffffL) shl 19) or
            (z.toLong() and 0x7ffffL)
    val representatives = IntArray(points.size)
    for (i in points.indices) {
        val p = points[i]
        val label = labels[i]
        representatives[i] = i
        if (opening(label) || label < 0) continue
        val x = floor(p.x * 160f).toInt()
        val y = floor(p.y * 160f).toInt()
        val z = floor(p.z * 160f).toInt()
        var best = .006f * .006f
        for (a in x - 1..x + 1) for (b in y - 1..y + 1) for (c in z - 1..z + 1) {
            val j = buckets[key(a, b, c, label)] ?: continue
            val dist = points[j].minusV(p).lengthSq()
            if (dist < best) {
                representatives[i] = j
                best = dist
            }
        }
        if (representatives[i] == i) buckets[key(x, y, z, label)] = i
    }
    return representatives
}

private class Span(val a: Int, val b: Int, val opposite: Int)

/**
 * Join an edge only with a matching edge whose third vertex lies on the opposite side. This
 * excludes parallel layers, coincident corners and narrow windows. No new face is filled.
 */
private fun Skin.weld(): Skin {
    val repr = vertexCandidates()
    val sets = Sets(points.size)
    val edges = HashMap<Long, Span>()
    val minEdge = FloatArray(points.size) { Float.POSITIVE_INFINITY }
    for (k in faces.indices step 3) {
        for (j in 0..2) {
            val a = faces[k + j]
            val b = faces[k + (j + 1) % 3]
            val length = points[b].minusV(points[a]).lengthSq()
            minEdge[a] = min(minEdge[a], length)
            minEdge[b] = min(minEdge[b], length)
        }
    }
    for (k in faces.indices step 3) {
        for (j in 0..2) {
            val i = faces[k + j]
            val h = faces[k + (j + 1) % 3]
            if (repr[i] == repr[h]) continue
            val a = if (repr[i] < repr[h]) i else h
            val b = if (a == i) h else i
            if (opening(labels[a]) || opening(labels[b])) continue
            val c = faces[k + (j + 2) % 3]
            val key = sortedEdge(repr[a], repr[b])
            val other = edges[key]
            if (other == null) {
                edges[key] = Span(a, b, c)
                continue
            }
            if (a == other.a && b == other.b) continue
            val dx = points[a].minusV(points[other.a]).lengthSq()
            val dy = points[b].minusV(points[other.b]).lengthSq()
            if (
                max(dx, dy) > .006f * .006f ||
                    dx > .04f * min(minEdge[a], minEdge[other.a]) ||
                    dy > .04f * min(minEdge[b], minEdge[other.b])
            )
                continue
            val line = points[b].minusV(points[a])
            val n = line.crossV(points[c].minusV(points[a]))
            val m = line.crossV(points[other.opposite].minusV(points[other.a]))
            if (n.dotV(m) >= -.45f * sqrt(n.lengthSq() * m.lengthSq())) continue
            sets.join(a, other.a)
            sets.join(b, other.b)
        }
    }
    val joined = points.toMutableList()
    val count = IntArray(points.size)
    for (i in points.indices) {
        val root = sets.root(i)
        if (root != i) joined[root] = joined[root].plusV(points[i])
        count[root]++
    }
    for (i in joined.indices) if (count[i] > 1) joined[i] = joined[i].timesV(1f / count[i])
    val out = IntArray(faces.size)
    val known = HashSet<Long>()
    var at = 0
    for (k in faces.indices step 3) {
        val a = sets.root(faces[k])
        val b = sets.root(faces[k + 1])
        val c = sets.root(faces[k + 2])
        if (a == b || b == c || a == c) continue
        val lo = minOf(a, b, c)
        val hi = maxOf(a, b, c)
        val key = (lo.toLong() shl 40) or ((a + b + c - lo - hi).toLong() shl 20) or hi.toLong()
        if (!known.add(key)) continue
        val n = joined[b].minusV(joined[a]).crossV(joined[c].minusV(joined[a]))
        if (n.lengthSq() < 1e-12f) continue
        out[at++] = a
        out[at++] = b
        out[at++] = c
    }
    return Skin(joined, labels, out.copyOf(at))
}

/** Retain meaningful islands. Discard tiny, isolated specks without eroding connected detail. */
private fun Skin.removeSpecks(): Skin {
    val sets = Sets(points.size)
    for (k in faces.indices step 3) {
        sets.join(faces[k], faces[k + 1])
        sets.join(faces[k], faces[k + 2])
    }
    val area = FloatArray(points.size)
    val count = IntArray(points.size)
    var largest = 0f
    for (k in faces.indices step 3) {
        val root = sets.root(faces[k])
        count[root]++
        area[root] += .5f * sqrt(triNormal(k).lengthSq())
        largest = max(largest, area[root])
    }
    if (largest < .03f) return this
    val out = IntArray(faces.size)
    var at = 0
    for (k in faces.indices step 3) {
        val root = sets.root(faces[k])
        val role = labels[faces[k]]
        val threshold =
            when {
                structural(role) || opening(role) -> .0012f
                count[root] == 1 -> .0065f
                count[root] <= 6 -> .004f
                else -> .0008f
            }
        if (area[root] < threshold) continue
        for (j in k..k + 2) out[at++] = faces[j]
    }
    return if (at == faces.size) this else Skin(points, labels, out.copyOf(at))
}

private class Segment(val a: Int, val b: Int, val length: Float) {
    var normal: Point3 = ZERO_V
    var count = 0
    var smooth = true
    var clearance = Float.POSITIVE_INFINITY
    var midpoint = -1
    var score = 0f
}

/**
 * Face normals point toward the initial viewer, regardless of the sensor winding. One shared edge
 * owns each new vertex, so partial subdivision cannot open T-junctions.
 */
private class Topology(val skin: Skin, val eye: Point3) {
    val edges = LinkedHashMap<Long, Segment>()
    val normals = Array(skin.points.size) { ZERO_V }
    val boundary = BooleanArray(normals.size)
    val hard = BooleanArray(normals.size)
    val clearance = FloatArray(normals.size) { Float.POSITIVE_INFINITY }

    init {
        val p = skin.points
        val f = skin.faces
        for (k in f.indices step 3) {
            val cross = skin.triNormal(k)
            val area = sqrt(cross.lengthSq())
            val sign = if (cross.dotV(eye.minusV(p[f[k]])) >= 0f) 1f else -1f
            val n = cross.timesV(sign / max(area, 1e-8f))
            val weighted = n.timesV(sqrt(area))
            for (j in 0..2) {
                val a = f[k + j]
                val b = f[k + (j + 1) % 3]
                val key = sortedEdge(a, b)
                val edge = edges.getOrPut(key) { Segment(a, b, sqrt(p[b].minusV(p[a]).lengthSq())) }
                val altitude = area / max(edge.length, 1e-6f)
                edge.clearance = min(edge.clearance, altitude)
                val opposite = f[k + (j + 2) % 3]
                clearance[opposite] = min(clearance[opposite], altitude)
                if (edge.count == 0) edge.normal = n
                else if (n.dotV(edge.normal) < .53f) edge.smooth = false
                edge.count++
                normals[a] = normals[a].plusV(weighted)
            }
        }
        for (e in edges.values) {
            if (e.count != 2) {
                boundary[e.a] = true
                boundary[e.b] = true
            }
            if (!e.smooth || skin.labels[e.a] != skin.labels[e.b] || opening(skin.labels[e.a])) {
                hard[e.a] = true
                hard[e.b] = true
                e.smooth = false
            }
        }
        for (i in normals.indices) normals[i] = normals[i].unitV()
    }

    /**
     * One constrained normal projection. Keep silhouettes and measured creases still. A single
     * narrow needle with neighbours concentrated at its base is treated separately.
     */
    fun soften(): Skin {
        val p = skin.points
        val sum = Array(p.size) { ZERO_V }
        val energy = FloatArray(p.size)
        val count = IntArray(p.size)
        val mixed = BooleanArray(p.size)
        for (e in edges.values) {
            val d = p[e.b].minusV(p[e.a])
            sum[e.a] = sum[e.a].plusV(d)
            sum[e.b] = sum[e.b].minusV(d)
            energy[e.a] += d.lengthSq()
            energy[e.b] += d.lengthSq()
            count[e.a]++
            count[e.b]++
            if (skin.labels[e.a] != skin.labels[e.b]) {
                mixed[e.a] = true
                mixed[e.b] = true
            }
        }
        val next = p.toMutableList()
        for (i in p.indices) {
            val role = skin.labels[i]
            if (count[i] < 3 || boundary[i] || mixed[i] || opening(role)) continue
            val avg = sum[i].timesV(1f / count[i])
            val spike =
                count[i] >= 4 &&
                    avg.lengthSq() > .73f * energy[i] / count[i] &&
                    avg.lengthSq() > .0004f
            if (hard[i] && !spike) continue
            val n = normals[i]
            val move =
                when {
                    spike -> avg.timesV(.46f)
                    structural(role) || role == RoomLabel.TABLE -> n.timesV(avg.dotV(n) * .38f)
                    else -> n.timesV(avg.dotV(n) * .21f)
                }
            next[i] = p[i].plusV(move.limited(min(.011f, clearance[i] * .19f)))
        }
        return Skin(next, skin.labels, skin.faces)
    }

    /**
     * Cubic Hermite midpoint with endpoint tangents projected onto their measured tangent planes.
     */
    private fun midpoint(edge: Segment, limit: Float): Point3 {
        val a = skin.points[edge.a]
        val b = skin.points[edge.b]
        val m = a.plusV(b).timesV(.5f)
        if (edge.count != 2 || !edge.smooth || hard[edge.a] || hard[edge.b]) return m
        val na = normals[edge.a]
        val nb = normals[edge.b]
        if (na.dotV(edge.normal) < .66f || nb.dotV(edge.normal) < .66f || na.dotV(nb) < .36f)
            return m
        val chord = b.minusV(a)
        val bend = nb.timesV(nb.dotV(chord)).minusV(na.timesV(na.dotV(chord))).timesV(.125f)
        val bound = minOf(limit, edge.clearance * .105f, edge.length * .08f)
        return m.plusV(bend.limited(bound))
    }

    fun split(pass: Int): Skin {
        val p = skin.points.toMutableList()
        val labels = skin.labels.copyOf(p.size + edges.size)
        var available = FACE_TARGET - skin.size
        val minEdge = if (pass == 0) .034f else .052f
        val candidates = edges.values.filter { it.length > minEdge && it.count <= 2 }
        val order =
            if (candidates.size * 2 <= available) candidates
            else {
                for (e in candidates) {
                    val d = skin.points[e.a].minusV(eye).lengthSq()
                    e.score =
                        e.length / (.75f + sqrt(d)) * (if (e.smooth && e.count == 2) 1.24f else 1f)
                }
                candidates.sortedByDescending { it.score }
            }
        for (e in order) {
            if (available <= 0) break
            if (e.count > available) continue
            available -= e.count
            e.midpoint = p.size
            labels[p.size] =
                if (skin.labels[e.a] == skin.labels[e.b]) skin.labels[e.a] else RoomLabel.UNKNOWN
            p += midpoint(e, if (pass == 0) .008f else .004f)
        }
        if (p.size == skin.points.size) return skin
        val out = IntArray(3 * (FACE_TARGET - available))
        var at = 0
        fun face(a: Int, b: Int, c: Int) {
            out[at++] = a
            out[at++] = b
            out[at++] = c
        }
        fun two(a: Int, b: Int, c: Int, ab: Int, ca: Int) {
            face(a, ab, ca)
            // Use the shorter diagonal for the remaining quadrilateral.
            if (p[ab].minusV(p[c]).lengthSq() < p[ca].minusV(p[b]).lengthSq()) {
                face(ab, b, c)
                face(ab, c, ca)
            } else {
                face(ab, b, ca)
                face(b, c, ca)
            }
        }
        val f = skin.faces
        for (k in f.indices step 3) {
            val a = f[k]
            val b = f[k + 1]
            val c = f[k + 2]
            val ab = edges.getValue(sortedEdge(a, b)).midpoint
            val bc = edges.getValue(sortedEdge(b, c)).midpoint
            val ca = edges.getValue(sortedEdge(c, a)).midpoint
            when {
                ab >= 0 && bc >= 0 && ca >= 0 -> {
                    face(a, ab, ca)
                    face(ab, b, bc)
                    face(ca, bc, c)
                    face(ab, bc, ca)
                }
                ab >= 0 && ca >= 0 -> two(a, b, c, ab, ca)
                bc >= 0 && ab >= 0 -> two(b, c, a, bc, ab)
                ca >= 0 && bc >= 0 -> two(c, a, b, ca, bc)
                ab >= 0 -> {
                    face(a, ab, c)
                    face(ab, b, c)
                }
                bc >= 0 -> {
                    face(b, bc, a)
                    face(bc, c, a)
                }
                ca >= 0 -> {
                    face(c, ca, b)
                    face(ca, a, b)
                }
                else -> face(a, b, c)
            }
        }
        check(at == out.size)
        return Skin(p, labels.copyOf(p.size), out)
    }
}

/**
 * Build on a worker, once per scan. The original RoomSurface stays separate for rescanning. At most
 * 6 mm of alignment, 11 mm of de-spiking and 8 + 4 mm of surface interpolation. This increases
 * tessellation of the measured shape; it cannot infer unobserved objects.
 */
internal fun refineRoom(input: RoomSurface, eye: Point3): RoomSurface {
    if (
        input.triangles == 0 ||
            input.triangles >= FACE_TARGET ||
            !eye.x.isFinite() ||
            !eye.y.isFinite() ||
            !eye.z.isFinite()
    )
        return input
    val welded = collate(input).weld().removeSpecks()
    if (welded.size == 0) return input
    var mesh = Topology(welded, eye).soften()
    for (pass in 0..1) {
        if (mesh.size >= FACE_TARGET) break
        val next = Topology(mesh, eye).split(pass)
        if (next === mesh) break
        mesh = next
    }
    val result = mesh.surface()
    return if (input.usable && !result.usable) input else result
}
