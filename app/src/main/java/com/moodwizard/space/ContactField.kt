package com.moodwizard.space

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.base.SemanticLabelType
import com.pico.spatial.sense.base.TrackingState
import com.pico.spatial.sense.plane.PlaneAnchor
import com.pico.spatial.sense.plane.PlaneOrientation
import com.pico.spatial.sense.plane.PlaneTrackingManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

const val CONTACT_PERMISSION = "com.picovr.permission.SPATIAL_DATA"

/** All vectors are expressed in the static Stage root's local metres, never in a rain/eye frame. */
data class ContactHit(val point: Point3, val normal: Point3, val kind: String) {
    val height: Float
        get() = point.y
}

private val vertical = Point3(0f, 1f, 0f)
private const val SCAN_MS = 4100L
private const val MAX_PLANES = 64
private const val MAX_TRIANGLES = 512
private val scanning = AtomicBoolean(false) // PlaneTrackingManager is process-wide.

private fun Point3.usable() = x.isFinite() && y.isFinite() && z.isFinite()

/** Bake the inverse XZ basis and slope once. Winding may vary among anchor providers. */
private class Face(val a: Point3, b: Point3, c: Point3) {
    private val bx = b.x - a.x
    private val bz = b.z - a.z
    private val cx = c.x - a.x
    private val cz = c.z - a.z
    private val det = bx * cz - cx * bz
    private val inv = if (abs(det) > 0.000001f) 1f / det else 0f
    private val slopeX = ((b.y - a.y) * cz - (c.y - a.y) * bz) * inv
    private val slopeZ = ((c.y - a.y) * bx - (b.y - a.y) * cx) * inv
    private val up = 1f / sqrt(1f + slopeX * slopeX + slopeZ * slopeZ)
    val normal = Point3(-slopeX * up, up, -slopeZ * up)
    val usable = inv != 0f && up >= .966f && normal.usable()
    val minY = minOf(a.y, b.y, c.y)
    val maxY = maxOf(a.y, b.y, c.y)
    val minX = minOf(a.x, b.x, c.x)
    val maxX = maxOf(a.x, b.x, c.x)
    val minZ = minOf(a.z, b.z, c.z)
    val maxZ = maxOf(a.z, b.z, c.z)

    private fun above(p: Point3) = p.y - a.y - slopeX * (p.x - a.x) - slopeZ * (p.z - a.z)

    /** Segment intersection, open at start and closed at end to avoid repeated hits at rest. */
    fun fraction(from: Point3, to: Point3): Float {
        val high = above(from)
        if (high <= 0f) return Float.NaN
        val low = above(to)
        if (low > 0f) return Float.NaN
        val t = high / (high - low)
        val x = (from.x - a.x) + t * (to.x - from.x)
        val z = (from.z - a.z) + t * (to.z - from.z)
        val u = (x * cz - z * cx) * inv
        val v = (z * bx - x * bz) * inv
        return if (u >= -.00001f && v >= -.00001f && u + v <= 1.00001f) t else Float.NaN
    }
}

/** Indexed footprints preserve cut-outs and rotated edges; a bounding box alone is never solid. */
internal class ContactPatch private constructor(val kind: String, private val faces: Array<Face>) {
    val minY = faces.minOf { it.minY }
    val maxY = faces.maxOf { it.maxY }
    val minX = faces.minOf { it.minX }
    val maxX = faces.maxOf { it.maxX }
    val minZ = faces.minOf { it.minZ }
    val maxZ = faces.maxOf { it.maxZ }

    companion object {
        fun create(kind: String, vertices: List<Point3>, indices: List<Int>): ContactPatch? {
            if (
                vertices.size !in 3..2048 ||
                    indices.size !in 3..(3 * MAX_TRIANGLES) ||
                    indices.size % 3 != 0
            )
                return null
            val valid = ArrayList<Face>(indices.size / 3)
            for (i in indices.indices step 3) {
                val a = vertices.getOrNull(indices[i]) ?: continue
                val b = vertices.getOrNull(indices[i + 1]) ?: continue
                val c = vertices.getOrNull(indices[i + 2]) ?: continue
                if (!a.usable() || !b.usable() || !c.usable()) continue
                val face = Face(a, b, c)
                if (face.usable) valid.add(face)
            }
            if (valid.isEmpty()) return null
            return ContactPatch(kind, valid.toTypedArray())
        }
    }

    // Called only after broad-phase rejection. No allocation for a miss.
    fun contact(from: Point3, to: Point3, limit: Float): ContactHit? {
        var best = limit
        var chosen: Face? = null
        for (f in faces) {
            if (from.y <= f.minY || to.y > f.maxY) continue
            val t = f.fraction(from, to)
            if (t > 0f && t <= best) {
                best = t
                chosen = f
            }
        }
        val f = chosen ?: return null
        return ContactHit(from.towards(to, best), f.normal, kind)
    }
}

private fun Point3.towards(to: Point3, t: Float) =
    Point3(x + (to.x - x) * t, y + (to.y - y) * t, z + (to.z - z) * t)

/** A short, explicit, foreground-only scan, followed by CPU queries on immutable geometry. */
class ContactField {
    private var patches = emptyArray<ContactPatch>()
    private var active: Job? = null
    private var originFloor = 0f
    var floorY: Float = 0f
        private set

    val surfaceCount
        get() = patches.size

    /** Does not request permission or start any provider. Call after root attachment. */
    fun setGround(root: Entity) {
        val h = root.convertPositionFrom(Vector3(0f, 0f, 0f), null).y
        if (h.isFinite()) originFloor = h
        if (patches.isEmpty()) floorY = originFloor
    }

    /** Call from the main thread on pause, reset, permission loss or Stage disposal. */
    fun clear() {
        active?.cancel()
        patches = emptyArray()
        floorY = originFloor
    }

    internal fun install(planes: List<ContactPatch>) {
        patches = planes.sortedByDescending { it.maxY }.take(MAX_PLANES).toTypedArray()
        val floor =
            patches
                .filter {
                    it.kind == "floor" && abs((it.maxY + it.minY) * .5f - originFloor) < .25f
                }
                .maxByOrNull { (it.maxX - it.minX) * (it.maxZ - it.minZ) }
        floorY = if (floor == null) originFloor else (floor.minY + floor.maxY) * .5f
    }

    /** First surface crossed while descending, including when a frame skips a narrow tabletop. */
    fun hit(previous: Point3, current: Point3): ContactHit? {
        if (!previous.usable() || !current.usable() || previous.y <= current.y) return null
        val lx = minOf(previous.x, current.x)
        val hx = maxOf(previous.x, current.x)
        val lz = minOf(previous.z, current.z)
        val hz = maxOf(previous.z, current.z)
        var result: ContactHit? = null
        for (surface in patches) {
            if (surface.maxY < current.y || surface.maxY < (result?.height ?: -Float.MAX_VALUE))
                break
            if (
                surface.minY >= previous.y ||
                    lx > surface.maxX ||
                    hx < surface.minX ||
                    lz > surface.maxZ ||
                    hz < surface.minZ
            )
                continue
            val hit = surface.contact(previous, current, 1f) ?: continue
            if (result == null || hit.height > result.height) result = hit
        }
        if (result != null) return result
        if (previous.y > floorY && current.y <= floorY) {
            val t = (previous.y - floorY) / (previous.y - current.y)
            return ContactHit(previous.towards(current, t).copy(y = floorY), vertical, "ground")
        }
        return null
    }

    /**
     * Invoke only from the user's explicit scan or refresh action in a resumed Mixed Stage. A
     * snapshot and incremental events share one ID map. A late snapshot must not resurrect a
     * removed plane or replace an updated one. No images, world anchors or disk writes.
     */
    suspend fun refresh(context: Context, root: Entity): Int =
        withContext(Dispatchers.Main.immediate) {
            ensureActive()
            check(scanning.compareAndSet(false, true)) { "正在感知环境，请稍候" }
            active = currentCoroutineContext()[Job]
            try {
                patches = emptyArray()
                setGround(root)
                fun requirePermission() {
                    if (
                        context.checkSelfPermission(CONTACT_PERMISSION) !=
                            PackageManager.PERMISSION_GRANTED
                    )
                        throw SecurityException("请先允许空间数据访问")
                }
                requirePermission()
                val last = LinkedHashMap<UUID, PlaneAnchor>()
                val changed = HashSet<UUID>()
                val updates =
                    PlaneTrackingManager.subscribeAnchorUpdate { event ->
                        val a = event.anchor
                        val id = a.anchorUUID
                        synchronized(last) {
                            if (event.event != AnchorUpdate.Event.UNKNOWN) {
                                changed.add(id)
                                if (event.event == AnchorUpdate.Event.REMOVED) last.remove(id)
                                else last[id] = a
                            }
                        }
                    }
                var ownsProvider = false
                val planes: List<PlaneAnchor>
                try {
                    val startedAt = SystemClock.elapsedRealtime()
                    if (PlaneTrackingManager.state != TrackingState.RUNNING) {
                        ownsProvider = true
                        PlaneTrackingManager.start()
                    }
                    var seeded = false
                    while (SystemClock.elapsedRealtime() - startedAt < SCAN_MS) {
                        requirePermission()
                        ensureActive()
                        val state = PlaneTrackingManager.state
                        check(state != TrackingState.INVALID) { "平面追踪服务不可用" }
                        if (!seeded && state == TrackingState.RUNNING) {
                            seeded = true
                            val snapshot =
                                try {
                                    withTimeoutOrNull(1800L) {
                                        PlaneTrackingManager.loadAllAnchors()
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: SecurityException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                } // ordered changes can still supply surfaces
                            if (snapshot != null)
                                synchronized(last) {
                                    for (a in snapshot) if (a.anchorUUID !in changed)
                                        last[a.anchorUUID] = a
                                }
                        }
                        delay(100)
                    }
                    ensureActive()
                    requirePermission()
                    check(seeded && PlaneTrackingManager.state == TrackingState.RUNNING) {
                        "尚未获得空间追踪，请在混合场景里再试"
                    }
                    planes = synchronized(last) { last.values.toList() }
                } finally {
                    try {
                        updates.cancel()
                    } finally {
                        if (ownsProvider) PlaneTrackingManager.stop()
                    }
                }
                val frame = RootFrame(root)
                val prepared =
                    withContext(Dispatchers.Default) {
                        planes.mapNotNull {
                            ensureActive()
                            it.patch(frame)
                        }
                    }
                ensureActive()
                requirePermission()
                install(prepared)
                surfaceCount
            } finally {
                active = null
                scanning.set(false)
            }
        }
}

/** Sample the Stage-to-root affine transform on the main thread, just four SDK calls. */
private class RootFrame(root: Entity) {
    private fun local(root: Entity, x: Float, y: Float, z: Float) =
        root.convertPositionFrom(Vector3(x, y, z), null).let { Point3(it.x, it.y, it.z) }

    val zero = local(root, 0f, 0f, 0f)
    val xAxis = local(root, 1f, 0f, 0f)
    val yAxis = local(root, 0f, 1f, 0f)
    val zAxis = local(root, 0f, 0f, 1f)

    fun project(x: Float, y: Float, z: Float): Point3 {
        fun component(base: Float, a: Float, b: Float, c: Float) =
            base + (a - base) * x + (b - base) * y + (c - base) * z
        return Point3(
            component(zero.x, xAxis.x, yAxis.x, zAxis.x),
            component(zero.y, xAxis.y, yAxis.y, zAxis.y),
            component(zero.z, xAxis.z, yAxis.z, zAxis.z),
        )
    }
}

private fun PlaneAnchor.patch(frame: RootFrame): ContactPatch? {
    if (planeOrientation != PlaneOrientation.HORIZONTAL_UPWARD) return null
    val kind =
        when (semantics) {
            SemanticLabelType.TABLE -> "table"
            SemanticLabelType.SOFA -> "sofa"
            SemanticLabelType.FLOOR -> "floor"
            SemanticLabelType.CHAIR -> "chair"
            SemanticLabelType.BED -> "bed"
            SemanticLabelType.CABINET -> "cabinet"
            SemanticLabelType.STAIRWAY -> "stair"
            SemanticLabelType.UNKNOWN -> "surface"
            else -> return null
        }
    if (vertices.size !in 3..2048 || indices.size !in 3..(MAX_TRIANGLES * 3)) return null
    val pose = transform
    val pts =
        vertices.map { vertex ->
            val offset =
                pose.quaternion.rotateVector(
                    Vector3(
                        vertex.x * pose.scale.x,
                        vertex.y * pose.scale.y,
                        vertex.z * pose.scale.z,
                    )
                )
            frame.project(
                pose.position.x + offset.x,
                pose.position.y + offset.y,
                pose.position.z + offset.z,
            )
        }
    val minHeight = pts.minOf { it.y } - frame.zero.y
    val maxHeight = pts.maxOf { it.y } - frame.zero.y
    if (minHeight < -.24f || maxHeight > 2.45f) return null
    if (kind == "surface" && (maxHeight > 1.6f || minHeight < -.1f)) return null
    val patch = ContactPatch.create(kind, pts, indices) ?: return null
    if (minOf(patch.maxX - patch.minX, patch.maxZ - patch.minZ) < .09f) return null
    return patch
}
