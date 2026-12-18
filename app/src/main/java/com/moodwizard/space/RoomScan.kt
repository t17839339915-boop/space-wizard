package com.moodwizard.space

import android.os.SystemClock
import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.base.SemanticLabelType
import com.pico.spatial.sense.base.TrackingState
import com.pico.spatial.sense.mesh.MeshAnchor
import com.pico.spatial.sense.mesh.MeshTrackingManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val meshBusy = AtomicBoolean()
private const val CAPTURE_MS = 8000L
private const val PREVIEW_MS = 440L

/** Keep only the newest data per anchor. A late initial snapshot cannot undo a removal. */
internal class RoomUpdates<K, V : Any> {
    private var pending = LinkedHashMap<K, V?>()
    private val changed = mutableSetOf<K>()
    private var seeded = false

    @Synchronized
    fun update(key: K, value: V?) {
        if (!seeded) changed.add(key)
        pending[key] = value
    }

    @Synchronized
    fun seed(entries: Array<V>, id: (V) -> K) {
        if (seeded) return
        for (value in entries) {
            val key = id(value)
            if (key !in changed) pending[key] = value
        }
        changed.clear()
        seeded = true
    }

    @Synchronized
    fun take(): Map<K, V?> {
        if (pending.isEmpty()) return emptyMap()
        val batch = pending
        pending = LinkedHashMap()
        return batch
    }
}

/** Capture four basis points once on the main thread, then transform on a worker. */
internal class RoomBasis(
    val origin: Point3,
    val xAxis: Point3,
    val yAxis: Point3,
    val zAxis: Point3,
) {
    fun put(out: FloatArray, at: Int, x: Float, y: Float, z: Float) {
        out[at] =
            origin.x +
                (xAxis.x - origin.x) * x +
                (yAxis.x - origin.x) * y +
                (zAxis.x - origin.x) * z
        out[at + 1] =
            origin.y +
                (xAxis.y - origin.y) * x +
                (yAxis.y - origin.y) * y +
                (zAxis.y - origin.y) * z
        out[at + 2] =
            origin.z +
                (xAxis.z - origin.z) * x +
                (yAxis.z - origin.z) * y +
                (zAxis.z - origin.z) * z
    }

    fun project(x: Float, y: Float, z: Float): Point3 {
        val xyz = FloatArray(3)
        put(xyz, 0, x, y, z)
        return Point3(xyz[0], xyz[1], xyz[2])
    }
}

private fun stageToRoom(root: Entity): RoomBasis {
    fun point(x: Float, y: Float, z: Float) =
        root.convertPositionFrom(Vector3(x, y, z), null).let { Point3(it.x, it.y, it.z) }
    return RoomBasis(point(0f, 0f, 0f), point(1f, 0f, 0f), point(0f, 1f, 0f), point(0f, 0f, 1f))
}

private fun labelOf(label: SemanticLabelType?): Int =
    when (label) {
        null,
        SemanticLabelType.UNKNOWN -> RoomLabel.UNKNOWN
        SemanticLabelType.HUMAN,
        SemanticLabelType.OPENING,
        SemanticLabelType.VIRTUAL_WALL -> RoomLabel.EXCLUDED
        SemanticLabelType.FLOOR -> RoomLabel.FLOOR
        SemanticLabelType.WALL -> RoomLabel.WALL
        SemanticLabelType.CEILING -> RoomLabel.CEILING
        SemanticLabelType.DOOR -> RoomLabel.DOOR
        SemanticLabelType.WINDOW -> RoomLabel.WINDOW
        SemanticLabelType.TABLE -> RoomLabel.TABLE
        SemanticLabelType.SOFA,
        SemanticLabelType.CHAIR,
        SemanticLabelType.BED -> RoomLabel.SEAT
        SemanticLabelType.CABINET -> RoomLabel.STORAGE
        SemanticLabelType.PLANT -> RoomLabel.PLANT
        else -> RoomLabel.OTHER
    }

private fun MeshAnchor.toPatch(room: RoomBasis, eye: Point3): RoomPatch? {
    if (vertices.size !in 3..180_000 || indices.size !in 3..360_000 || indices.size % 3 != 0)
        return null
    val pose = transform
    fun axis(x: Float, y: Float, z: Float): Point3 {
        val offset =
            pose.quaternion.rotateVector(
                Vector3(x * pose.scale.x, y * pose.scale.y, z * pose.scale.z)
            )
        return room.project(
            pose.position.x + offset.x,
            pose.position.y + offset.y,
            pose.position.z + offset.z,
        )
    }
    val local = RoomBasis(axis(0f, 0f, 0f), axis(1f, 0f, 0f), axis(0f, 1f, 0f), axis(0f, 0f, 1f))
    val xyz = FloatArray(vertices.size * 3)
    val labels = IntArray(vertices.size)
    for (i in vertices.indices) {
        val v = vertices[i]
        local.put(xyz, 3 * i, v.x, v.y, v.z)
        labels[i] = labelOf(semantics.getOrNull(i))
    }
    return RoomPatch.clean(anchorUUID.toString(), xyz, indices.toIntArray(), labels, eye)
}

private fun requireSpatialData() {
    if (!Magic.has(CONTACT_PERMISSION)) throw SecurityException("请先允许访问空间数据")
}

/**
 * A foreground scan owns no camera or persistent geometry. The caller discards previews when this
 * job is cancelled or permission is revoked. Both live callbacks and snapshots contain anchor-local
 * coordinates. Only converted immutable tiles leave the scan.
 */
internal suspend fun scanRoom(
    root: Entity,
    eye: Point3,
    previous: RoomSurface? = null,
    onPreview: (RoomSurface) -> Unit,
): RoomSurface =
    withContext(Dispatchers.Main.immediate) {
        ensureActive()
        requireSpatialData()
        check(meshBusy.compareAndSet(false, true)) { "正在结束上一次扫描，请稍后重试" }
        try {
            val frame = stageToRoom(root)
            val updates = RoomUpdates<UUID, MeshAnchor>()
            val capture = withContext(Dispatchers.Default) { RoomCapture(previous, eye) }
            var surface = RoomSurface(emptyList())
            var previews = 0

            suspend fun consume(preview: Boolean) {
                ensureActive()
                requireSpatialData()
                val batch = updates.take()
                if (batch.isEmpty() && preview) return
                surface =
                    withContext(Dispatchers.Default) {
                        for ((id, anchor) in batch) {
                            ensureActive()
                            capture.accept(
                                id.toString(),
                                anchor?.toPatch(frame, eye),
                                (anchor?.indices?.size ?: 0) / 3,
                            )
                        }
                        capture.build(!preview)
                    }
                ensureActive()
                requireSpatialData()
                if (preview) {
                    previews++
                    onPreview(surface)
                }
            }

            var ownsProvider = false
            try {
                val subscription =
                    MeshTrackingManager.subscribeAnchorUpdate { event ->
                        val anchor = event.anchor
                        when (event.event) {
                            AnchorUpdate.Event.REMOVED -> updates.update(anchor.anchorUUID, null)
                            AnchorUpdate.Event.UNKNOWN -> Unit
                            else -> updates.update(anchor.anchorUUID, anchor)
                        }
                    }
                try {
                    val start = SystemClock.elapsedRealtime()
                    if (MeshTrackingManager.state != TrackingState.RUNNING) {
                        ownsProvider = true
                        MeshTrackingManager.start()
                    }
                    var seeded = false
                    var previewAt = start + 200L
                    while (SystemClock.elapsedRealtime() - start < CAPTURE_MS) {
                        ensureActive()
                        requireSpatialData()
                        val state = MeshTrackingManager.state
                        check(state != TrackingState.INVALID) { "空间扫描服务不可用，请检查头显追踪状态" }
                        if (state == TrackingState.RUNNING) {
                            if (!seeded) {
                                val initial =
                                    try {
                                        withTimeoutOrNull(900L) {
                                            MeshTrackingManager.loadAllAnchors()
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: SecurityException) {
                                        throw e
                                    } catch (_: Exception) {
                                        // A live delta stream can still supply surfaces.
                                        null
                                    }
                                updates.seed(initial ?: emptyArray()) { it.anchorUUID }
                                seeded = true
                            }
                            val now = SystemClock.elapsedRealtime()
                            if (now >= previewAt && now < start + CAPTURE_MS - 150L) {
                                consume(true)
                                previewAt = now + PREVIEW_MS
                            }
                        }
                        delay(65L)
                    }
                    ensureActive()
                    requireSpatialData()
                    check(seeded && MeshTrackingManager.state == TrackingState.RUNNING) {
                        "空间追踪中断，请看向明亮的房间并重试"
                    }
                } finally {
                    subscription.cancel()
                }
                // Freeze the callback stream, then copy the last complete batch while tracking is
                // live.
                // No SDK-owned data enters the returned surface.
                consume(false)
                ensureActive()
                requireSpatialData()
                check(MeshTrackingManager.state == TrackingState.RUNNING) { "空间追踪中断，请在稳定光线下重试" }
            } finally {
                if (ownsProvider) MeshTrackingManager.stop()
            }
            Log.i(
                "MoodWizard",
                "Room mesh raw=" +
                    capture.raw +
                    " valid=" +
                    capture.valid +
                    " retained=" +
                    surface.triangles +
                    " capped=" +
                    (capture.valid > RoomSurface.MAX_TRIANGLES) +
                    " tiles=" +
                    surface.patches.size +
                    " previews=" +
                    previews +
                    " updates=" +
                    capture.updates +
                    " removals=" +
                    capture.removals +
                    " reused=" +
                    capture.reused,
            )
            check(capture.updates > 0 || capture.removals > 0) { "未检测到新的空间数据，请重新环顾房间" }
            check(surface.usable) { "可用表面不足，请慢慢环顾桌面、地面和墙壁再试" }
            surface
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            throw SecurityException("请先允许访问空间数据")
        } finally {
            meshBusy.set(false)
        }
    }
