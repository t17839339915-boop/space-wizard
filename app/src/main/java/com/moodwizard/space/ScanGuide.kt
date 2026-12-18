package com.moodwizard.space

import android.util.Log
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.PrimitiveType
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import kotlin.math.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CAPACITY = RoomParticles.LIVE + SurfaceNet.MAX_NODES

private fun scanMesh(data: FloatArray, eye: Point3): MeshResource {
    val sprites = data.size / 12
    require(sprites in 1..16383)
    val descriptor =
        RawMeshDescriptorBuilder().use { b ->
            b.streamLayout(RawMeshStreamLayout(bufferSlot = 0, stride = 12))
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.POSITION,
                        MeshVertexAttributeType.FLOAT3,
                    )
                )
                .streamLayout(RawMeshStreamLayout(bufferSlot = 1, stride = WhiteAttributes.STRIDE))
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.NORMAL,
                        MeshVertexAttributeType.FLOAT3,
                        streamLayoutIndex = 1,
                    )
                )
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.COLOR,
                        MeshVertexAttributeType.UBYTE4,
                        isNormalized = true,
                        recordByteOffset = 12,
                        streamLayoutIndex = 1,
                    )
                )
                .vertexCount(4 * sprites)
                .indexCount(6 * sprites)
                .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                .isDynamic(true)
                .boundingBox(
                    BoundingBox(
                        center = Vector3(eye.x, eye.y, eye.z),
                        halfExtent = Vector3(9f, 9f, 9f),
                    )
                )
                .addSubMesh(0, sprites * 6, 0, "Room samples", PrimitiveType.TRIANGLES)
                .build()
        }
    return descriptor.use { d ->
        RawMesh.create(d).use { raw ->
            check(
                raw.populateVertexBuffer(0) { out ->
                    out.asFloatBuffer().put(data)
                    true
                }
            )
            check(raw.populateVertexBuffer(1) { out -> WhiteAttributes.fill(out, 4 * sprites) })
            check(
                raw.populateIndicesBuffer { out ->
                    val indices = out.asShortBuffer()
                    val order = intArrayOf(0, 1, 2, 0, 2, 3)
                    for (i in 0 until sprites) for (j in order) indices.put((4 * i + j).toShort())
                    true
                }
            )
            MeshResource.createWithRawMesh(raw, "Survey particles").also { mesh ->
                val confirmed =
                    runCatching { WhiteAttributes.pure(mesh.getColors(), sprites * 4) }.getOrNull()
                Log.i("MoodWizard", "Room RGBA8 readback allWhite=" + confirmed)
            }
        }
    }
}

/** The two batches share the same measured Stage frame. No view-locked loading object. */
internal class ScanGuide(parent: Entity) : AutoCloseable {
    private val group = parent.group("Room particles").apply { enabled = false }
    private val lib = Library()
    private val owner = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var generating: Job? = null
    private var centre: Point3? = null
    private var current = RoomParticles.EMPTY
    private var net = SurfaceNet.EMPTY
    private var depth: SurfaceDepth? = null
    private var queued: RoomSurface? = null
    private var measured: RoomSurface? = null
    private var depthJob: Job? = null
    private var depthEye: Point3? = null
    private var viewer: Point3? = null
    private var installedAt = -1f
    private var beads: List<Point3> = emptyList()
    private val field = WhitePoints(CAPACITY)
    private val lattice = WhitePoints(SurfaceBeads.MAX)
    private var mesh: MeshResource? = null
    private var strandMesh: MeshResource? = null
    // An opaque unlit white surface and an explicit white COLOR stream, without texture sampling.
    private val material by lazy {
        lib.own(UnlitMaterial.create()).apply {
            setCullingMode(MaterialCullingMode.NONE)
            setBaseColor(Color4(1f, 1f, 1f, 1f))
            setOpacity(1f)
            setApplyToneMapping(false)
            setBlendingMode(BlendingMode.OPAQUE)
            setDepthTest(true)
            setDepthWrite(true)
        }
    }

    private class Samples(
        val dots: RoomParticles,
        val net: SurfaceNet,
        val beads: List<Point3>,
        val depth: SurfaceDepth,
    )

    private var closed = false
    private var clock = 0f
    private var sentDots = false
    private var lastUpload = -1f

    fun begin(eye: Point3) {
        if (closed || centre != null) return
        centre = eye
        try {
            val lines = lib.own(scanMesh(lattice.positions, eye))
            check(group.addChild(ModelEntity(lines, material)))
            strandMesh = lines
            val built = lib.own(scanMesh(field.positions, eye))
            val node = ModelEntity(built, material)
            if (!group.addChild(node)) {
                node.destroy()
                error("Particle preview unavailable")
            }
            mesh = built
        } catch (e: Exception) {
            Log.w("MoodWizard", "Particle preview disabled: " + e.javaClass.simpleName)
            close()
        }
    }

    fun clearSamples() {
        queued = null
        generating?.cancel()
        generating = null
        depthJob?.cancel()
        depthJob = null
        depth = null
        measured = null
        current = RoomParticles.EMPTY
        net = SurfaceNet.EMPTY
        beads = emptyList()
        installedAt = -1f
        group.enabled = false
    }

    fun show(surface: RoomSurface, eye: Point3) {
        if (closed) return
        if (surface.triangles == 0) {
            clearSamples()
            return
        }
        begin(eye)
        if (closed) return
        val origin = centre ?: return
        viewer = eye
        queued = surface
        // Coalesce sensor updates without starving rendering on a dense scan.
        if (generating?.isActive == true) return
        generating =
            owner.launch {
                while (queued != null && !closed) {
                    val next = queued ?: break
                    queued = null
                    val at = clock
                    val previous = current
                    val pose = viewer ?: origin
                    try {
                        val result =
                            withContext(Dispatchers.Default) {
                                val task = currentCoroutineContext()
                                val check: () -> Unit = { task.ensureActive() }
                                val points = RoomParticles.sample(next, origin, at, previous, check)
                                val connections = SurfaceNet.sample(next, origin, check)
                                val beads = SurfaceBeads.sample(connections, origin)
                                check()
                                Samples(
                                    points,
                                    connections,
                                    beads,
                                    SurfaceDepth(pose).build(next, check),
                                )
                            }
                        ensureActive()
                        if (closed) return@launch
                        depthJob?.cancel()
                        current = result.dots
                        net = result.net
                        beads = result.beads
                        depth = result.depth
                        depthEye = pose
                        measured = next
                        if (installedAt < 0f) installedAt = clock
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        Log.w("MoodWizard", "Surface sample skipped " + e.javaClass.simpleName)
                    }
                }
            }
    }

    private fun updateDepth(eye: Point3) {
        val source = measured ?: return
        val old = depthEye ?: return
        val delta = eye.minusV(old)
        if (delta.dotV(delta) < .0049f || depthJob?.isActive == true) return
        depthJob =
            owner.launch {
                val fresh =
                    withContext(Dispatchers.Default) {
                        val task = currentCoroutineContext()
                        SurfaceDepth(eye).build(source) { task.ensureActive() }
                    }
                if (!closed && measured === source) {
                    depth = fresh
                    depthEye = eye
                }
            }
    }

    private fun upload(mesh: MeshResource, batch: WhitePoints) {
        batch.finish()
        check(
            mesh.updateRawMeshVertexBuffer(0) { out ->
                out.asFloatBuffer().put(batch.positions)
                true
            }
        )
    }

    fun tick(dt: Float, visibility: Float = 1f, viewer: Point3? = null) {
        if (closed) return
        val origin = centre ?: return
        val body = mesh ?: return
        val strands = strandMesh ?: return
        val eye = viewer ?: origin
        this.viewer = eye
        try {
            clock += dt.coerceIn(0f, .06f)
            if (visibility < .001f) {
                group.enabled = false
                return
            }
            if (clock - lastUpload < .027f) return
            val mask = depth ?: return
            lastUpload = clock
            updateDepth(eye)
            val elapsed = clock - installedAt
            field.begin()
            lattice.begin()
            // Vary footprint rather than blending a white texture against coloured passthrough.
            val amount = sqrt(visibility.coerceIn(0f, 1f))
            for (point in current.points) {
                val p = point.position
                if (!mask.visible(p)) continue
                val glow = SurfacePulse.gain(p, origin, elapsed)
                val gain = amount * point.growth(clock) * sqrt(glow) * point.breath(clock)
                field.add(p, eye, gain)
            }
            for (p in net.nodes) if (mask.visible(p)) {
                val gain = amount * sqrt(SurfacePulse.gain(p, origin, elapsed - .075f))
                field.add(p, eye, gain)
            }
            for (p in beads) if (mask.visible(p)) {
                val gain = amount * sqrt(SurfacePulse.gain(p, origin, elapsed - .15f))
                lattice.add(p, eye, gain)
            }
            if (field.count == 0 && lattice.count == 0) {
                group.enabled = false
                return
            }
            upload(body, field)
            upload(strands, lattice)
            if (!sentDots && field.count > 0 && lattice.count > 0) {
                sentDots = true
                Log.i(
                    "MoodWizard",
                    "Room surface pearls live opaque=true uniformSmall=true dots=" +
                        field.count +
                        " beads=" +
                        lattice.count,
                )
            }
            if (!group.selfEnabled) group.enabled = true
        } catch (e: Exception) {
            Log.w("MoodWizard", "Particle draw stopped: " + e.javaClass.simpleName)
            close()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        owner.cancel()
        generating = null
        depthJob = null
        queued = null
        measured = null
        net = SurfaceNet.EMPTY
        beads = emptyList()
        depth = null
        strandMesh = null
        lattice.positions.fill(0f)
        current = RoomParticles.EMPTY
        field.positions.fill(0f)
        runCatching { group.enabled = false }
        runCatching { group.destroy() }
        lib.dispose()
        mesh = null
        centre = null
    }
}
