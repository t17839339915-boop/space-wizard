package com.moodwizard.space

import android.graphics.Bitmap
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.PortalComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.PortalMaterial
import com.pico.spatial.core.ecs.resource.PrimitiveType
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.math.Vector3
import java.nio.ByteBuffer
import kotlin.math.*

/**
 * A spherical cap is a single binocular cut-out, unlike a wall of vertical wedges. The annulus and
 * opening share the same polar contour. Only vertices change.
 */
private class IrisSurface(lib: Library, private val halo: Boolean) {
    val mesh: MeshResource
    private val cols = 96
    private val rows = if (halo) 6 else 14
    private val stride = if (halo) 20 else 12
    private val data = FloatArray((cols + 1) * (rows + 1) * (stride / 4))
    private val theta = FloatArray(cols + 1) { (it % cols) * 6.2831853f / cols }
    private val cosines = FloatArray(cols + 1) { cos(theta[it]) }
    private val sines = FloatArray(cols + 1) { sin(theta[it]) }
    private val edges = FloatArray(cols + 1)

    init {
        val count = cols * rows * 6
        val desc =
            RawMeshDescriptorBuilder().use { b ->
                b.streamLayout(RawMeshStreamLayout(bufferSlot = 0, stride = stride))
                b.streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.POSITION,
                        MeshVertexAttributeType.FLOAT3,
                    )
                )
                if (halo)
                    b.streamAttribute(
                        RawMeshStreamAttribute(
                            MeshVertexAttribute.UV0,
                            MeshVertexAttributeType.FLOAT2,
                            recordByteOffset = 12,
                        )
                    )
                b.vertexCount((cols + 1) * (rows + 1))
                    .indexCount(count)
                    .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                    .isDynamic(true)
                    .boundingBox(
                        BoundingBox(
                            center = Vector3.ZERO,
                            halfExtent = Vector3(1.78f, 1.78f, 1.78f),
                        )
                    )
                    .addSubMesh(0, count, 0, "aperture", PrimitiveType.TRIANGLES)
                    .build()
            }
        shape(.3f, true, 0f, 0f)
        mesh =
            lib.own(
                desc.use { descriptor ->
                    RawMesh.create(descriptor).use { raw ->
                        check(raw.populateVertexBuffer(0, ::write))
                        check(
                            raw.populateIndicesBuffer { out ->
                                var n = 0
                                for (j in 0 until rows) for (i in 0 until cols) {
                                    val k = j * (cols + 1) + i
                                    val l = k + cols + 1
                                    out.putShort(n, l.toShort())
                                    out.putShort(n + 2, (l + 1).toShort())
                                    out.putShort(n + 4, k.toShort())
                                    out.putShort(n + 6, k.toShort())
                                    out.putShort(n + 8, (l + 1).toShort())
                                    out.putShort(n + 10, (k + 1).toShort())
                                    n += 12
                                }
                                true
                            }
                        )
                        MeshResource.createWithRawMesh(raw, if (halo) "Halo" else "Radial portal")
                    }
                }
            )
    }

    private fun write(out: ByteBuffer): Boolean {
        if (out.capacity() < data.size * 4) return false
        for (i in data.indices) out.putFloat(i * 4, data[i])
        return true
    }

    private fun shape(angle: Float, opening: Boolean, clock: Float, glow: Float) {
        for (i in 0..cols) edges[i] =
            (angle + Portal.corrugation(theta[i], clock, glow)).coerceIn(0f, PI.toFloat())
        var k = 0
        val radius = if (halo) 1.545f else 1.62f
        for (j in 0..rows) {
            val f = j.toFloat() / rows
            for (i in 0..cols) {
                val arc =
                    if (halo) (edges[i] + (f - .5f) * .148f).coerceIn(0f, PI.toFloat())
                    else if (opening) f * edges[i] else edges[i] + (PI.toFloat() - edges[i]) * f
                val span =
                    if (arc <= .000001f || arc >= PI.toFloat() - .000001f) 0f else radius * sin(arc)
                data[k++] = span * cosines[i]
                data[k++] = span * sines[i]
                data[k++] = -radius * cos(arc)
                if (halo) {
                    data[k++] = .5f
                    data[k++] = f
                }
            }
        }
    }

    fun upload(p: Portal, clock: Float) {
        shape(p.meshAngle, p.fromPole, clock, p.brightness)
        check(mesh.updateRawMeshVertexBuffer(0, ::write))
    }
}

internal class Aperture(private val root: Entity, private val hidden: Entity, lib: Library) {
    // The portal and world are siblings in the same local frame, with no translation of the scene.

    private val surface = IrisSurface(lib, false)
    private val glow = IrisSurface(lib, true)
    private val window =
        ModelEntity(surface.mesh, lib.own(PortalMaterial())).apply {
            enabled = false
            components.set(PortalComponent(hidden, true, true, false, false))
        }
    private val edge =
        lib.paint(
                lib.own(
                    TextureResource.create(
                        Bitmap.createBitmap(
                            IntArray(8 * 192) { i ->
                                val d = abs((i / 8) / 191f - .5f) * 2f
                                val alpha =
                                    (240f *
                                            (.76f * exp(-d * 5.3f) + .24f * exp(-d * d * 460f)) *
                                            (1 - d))
                                        .toInt()
                                (alpha shl 24) or (if (d < .06f) 0xfff5cf else 0xffbc64)
                            },
                            8,
                            192,
                            Bitmap.Config.ARGB_8888,
                        )
                    )
                ),
                BlendingMode.TRANSPARENT,
            )
            .apply {
                setDepthWrite(false)
                setBaseColor(0xfff1dc.ink(.92f))
                setOpacity(0f)
            }
    private val light = ModelEntity(glow.mesh, edge).apply { enabled = false }

    init {
        root.addChild(window)
        root.addChild(light)
    }

    private var full = false
    private var active = false

    fun render(p: Portal, eye: Point3, clock: Float) {
        // The normal scene never receives a visible layer. Reuse this exact portal,
        // even at 100% coverage, including the entire lead-in after the return tap.
        if (!p.portalVisible) {
            if (active) stop()
            return
        }
        window.at(eye.x, eye.y, eye.z)
        if (full && p.wholeSphere) return
        surface.upload(p, clock)
        if (!p.wholeSphere) window.turn(p.tilt, p.origin, 0f)
        if (!active) {
            hidden.enabled = true
            window.enabled = true
            active = true
        }
        full = p.wholeSphere
        if (p.rimOpacity > .0005f) {
            glow.upload(p, clock)
            light.at(eye.x, eye.y, eye.z).turn(p.tilt, p.origin, 0f)
            edge.setOpacity(p.rimOpacity)
            light.enabled = true
        } else if (light.selfEnabled) light.enabled = false
    }

    fun stop() {
        window.enabled = false
        light.enabled = false
        hidden.enabled = false
        full = false
        active = false
    }
}
