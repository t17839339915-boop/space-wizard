package com.moodwizard.space

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.OpacityControllerComponent
import com.pico.spatial.core.ecs.PointLightComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.PrimitiveType
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.TextureCreateOption
import com.pico.spatial.core.ecs.resource.TextureEncoding
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.math.Vector4
import kotlin.math.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * One scene-local paint box. Texture creation and geometry packing never run in the render loop.
 */
internal class RoomPaint(private val parent: Entity) : AutoCloseable {
    private val owned = ArrayList<AutoCloseable>()
    private val pieces = ArrayList<Tile>()
    private var disposed = false
    private var previous: RoomStyle? = null
    private var lastAmount = -1f
    private var lastLight = -1f
    private var touch: Point3? = null
    private var struck = -1f
    private var rippleTime = -1f
    private var lastChange = -1f
    private var lastEye: Point3? = null
    private var lightClock = -1f

    private class Studio(val node: Entity, val light: PointLightComponent, val power: Float)

    private val lights = mutableListOf<Studio>()

    private fun makeLight(color: Int, power: Float) {
        val node = parent.group("Softbox")
        try {
            val light = PointLightComponent(color.ink(), 0f, 4.8f)
            node.components.set(light)
            lights.add(Studio(node, light, power))
        } catch (e: Exception) {
            node.destroy()
        }
    }

    private fun lightRig(eye: Point3, depth: Float, time: Float, style: RoomStyle) {
        if (
            time - lightClock < .026f &&
                time >= lightClock &&
                depth == lastAmount &&
                previous == style
        )
            return
        val last = lastEye ?: eye
        val a = 1f - exp(-((time - lightClock) * 8f).coerceIn(0f, 1f))
        val x = last.x + a * (eye.x - last.x)
        val y = last.y + a * (eye.y - last.y)
        val z = last.z + a * (eye.z - last.z)
        lastEye = Point3(x, y, z)
        lightClock = time
        val strength =
            depth *
                when (style) {
                    RoomStyle.PORCELAIN -> .60f
                    RoomStyle.CYBER -> .66f
                    RoomStyle.OIL,
                    RoomStyle.PAPER -> .44f
                    else -> 1f
                }
        for ((i, rig) in lights.withIndex()) {
            val sign = if (i == 0) -1f else 1f
            rig.node.at(
                x + sign * .28f + .095f * sin(.43f * time),
                y + if (i == 0) .39f else .11f,
                z + .12f * cos(.37f * time),
            )
            if (depth != lastAmount || style != previous) rig.light.intensity = rig.power * strength
        }
    }

    private class Tile(
        val data: RoomGeometry.Piece,
        val node: ModelEntity,
        val mesh: MeshResource,
        var dynamic: Boolean,
    ) {
        val fade = OpacityControllerComponent(0f).also { node.components.set(it) }
        val model = checkNotNull(node.components[ModelComponent::class.java])
        var amount = 0f
        var bound = RoomStyle.JELLY
        var warped: FloatArray? = null
        var modified = false
    }

    private class Finish(val paint: PhysicallyBasedMaterial, val glow: Int, val intensity: Float)

    private val paints =
        RoomStyle.entries.associateWith { mutableMapOf<RoomGeometry.Role, Finish>() }

    private fun <T : AutoCloseable> own(item: T): T {
        check(!disposed)
        owned.add(item)
        return item
    }

    /** If cancellation wins while the result is in transit, release the unclaimed handle. */
    private suspend fun <T : AutoCloseable> prepare(build: () -> T): T {
        var pending: T? = null
        try {
            val value = withContext(Dispatchers.Default) { build().also { pending = it } }
            own(value)
            pending = null
            return value
        } finally {
            pending?.close()
        }
    }

    private suspend fun texture(name: String, normal: Boolean = false): MaterialTextureParameter {
        val tex = prepare {
            val options =
                BitmapFactory.Options().apply {
                    inScaled = false
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            val b =
                Magic.app.assets.open("alchemy/" + name + ".png").use {
                    checkNotNull(BitmapFactory.decodeStream(it, null, options))
                }
            val spec =
                TextureCreateOption().apply { if (normal) textureEncoding = TextureEncoding.LINEAR }
            TextureResource.create(b, spec)
        }
        tex.toGlobal()
        return MaterialTextureParameter(tex)
    }

    private data class Recipe(
        val colors: IntArray,
        val rough: Float,
        val metal: Float,
        val relief: Float,
        val lum: Float,
    )

    // Keep neighbouring material roles close in hue. In dark rooms the texture-bound
    // emission defines a luminous base, while the reflected layer follows the moving eye.
    private fun recipe(style: RoomStyle) =
        when (style) {
            RoomStyle.JELLY ->
                Recipe(
                    intArrayOf(0x80ffea, 0xff939e, 0xff9a9e, 0xff9097, 0xff949b, 0xff9ca5),
                    .315f,
                    .06f,
                    .68f,
                    1.14f,
                )
            RoomStyle.OIL ->
                Recipe(
                    intArrayOf(0xd9edff, 0xfff6e7, 0xfff5e1, 0xfff1dc, 0xfff4e0, 0xfff2da),
                    .55f,
                    .03f,
                    .97f,
                    .60f,
                )
            RoomStyle.CYBER ->
                Recipe(
                    intArrayOf(0x75ddff, 0x8bdfff, 0x8be4ff, 0x8edfff, 0x8be2ff, 0x8be1ff),
                    .375f,
                    .43f,
                    .74f,
                    1.91f,
                )
            RoomStyle.PORCELAIN ->
                Recipe(
                    intArrayOf(0xc6dcff, 0xfffcf7, 0xe7f5ff, 0xe5f1ff, 0xdef0ff, 0xfff3e6),
                    .22f,
                    .04f,
                    .40f,
                    .48f,
                )
            RoomStyle.PAPER ->
                Recipe(
                    intArrayOf(0xffdac8, 0xffedd7, 0xffe9d6, 0xffe5cb, 0xffead2, 0xffeed4),
                    .89f,
                    .01f,
                    .92f,
                    .59f,
                )
        }

    private suspend fun palette(style: RoomStyle, roles: Set<RoomGeometry.Role>) {
        val spec = recipe(style)
        val key = style.name.lowercase()
        val texture = texture(key)
        val normal = texture(key + "-n", true)
        val luminous = style == RoomStyle.JELLY || style == RoomStyle.CYBER
        val light = if (luminous) texture(key + "-e") else texture
        for (role in roles) {
            val tint = spec.colors[role.ordinal]
            val glow =
                when (style) {
                    RoomStyle.CYBER -> 0xffffff
                    RoomStyle.JELLY -> tint
                    else -> tint
                }
            val surface =
                own(PhysicallyBasedMaterial.create()).apply {
                    // Last unbind releases local SDK materials, even while Kotlin still holds them.
                    // This palette is reused on every style change and released by this room's
                    // close.
                    toGlobal()
                    setCullingMode(MaterialCullingMode.NONE)
                    setBlendingMode(BlendingMode.OPAQUE)
                    setDepthTest(true)
                    setDepthWrite(true)
                    setBaseColorTextureParameter(texture)
                    setBaseColor(tint.ink(if (style == RoomStyle.JELLY) .61f else .81f))
                    setMetallic(spec.metal)
                    setRoughness(spec.rough)
                    setNormalTextureParameter(normal)
                    setNormalScale(spec.relief)
                    setEmissiveTextureParameter(light)
                    setEmissiveColor(glow.ink(spec.lum))
                }
            paints.getValue(style)[role] = Finish(surface, glow, spec.lum)
        }
        yield()
    }

    suspend fun load(
        surface: RoomSurface,
        eye: Point3 = Point3(0f, 1.60f, 0f),
        origin: Point3 = eye,
    ) {
        check(!disposed && pieces.isEmpty())
        val batches = withContext(Dispatchers.Default) { RoomGeometry.bake(surface, eye, origin) }
        require(batches.isNotEmpty()) { "扫描尚未覆盖可用表面" }
        val roles = batches.mapTo(mutableSetOf()) { it.role }
        for (style in RoomStyle.entries) palette(style, roles)
        var dynamic = true
        for ((i, b) in batches.withIndex()) {
            currentCoroutineContext().ensureActive()
            val mesh = prepare {
                if (dynamic) {
                    try {
                        buildBuffer(b)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        dynamic = false
                        Log.w("MoodWizard", "Room using static geometry: " + e.javaClass.simpleName)
                        staticBuffer(b)
                    }
                } else staticBuffer(b)
            }
            val paint = paints.getValue(RoomStyle.JELLY).getValue(b.role).paint
            val node = ModelEntity(mesh, paint).apply { enabled = false }
            try {
                val tile = Tile(b, node, mesh, dynamic)
                check(parent.addChild(node))
                pieces.add(tile)
            } catch (e: Exception) {
                node.destroy()
                throw e
            }
            if (i % 4 == 3) yield()
        }
        makeLight(0xfff3ee, 1180f)
        makeLight(0xb2edff, 590f)
        Log.i("MoodWizard", "Room finishes ready: five, animated=" + dynamic)
    }

    private fun buildBuffer(p: RoomGeometry.Piece): MeshResource {
        val box =
            BoundingBox(
                center =
                    Vector3(
                        (p.minX + p.maxX) * .5f,
                        (p.minY + p.maxY) * .5f,
                        (p.minZ + p.maxZ) * .5f,
                    ),
                halfExtent =
                    Vector3(
                        (p.maxX - p.minX) * .5f + .05f,
                        (p.maxY - p.minY) * .5f + .05f,
                        (p.maxZ - p.minZ) * .5f + .05f,
                    ),
            )
        val descriptor =
            RawMeshDescriptorBuilder().use { d ->
                d.streamLayout(
                        RawMeshStreamLayout(bufferSlot = 0, stride = RoomGeometry.STRIDE * 4)
                    )
                    .streamAttribute(
                        RawMeshStreamAttribute(
                            MeshVertexAttribute.POSITION,
                            MeshVertexAttributeType.FLOAT3,
                        )
                    )
                    .streamAttribute(
                        RawMeshStreamAttribute(
                            MeshVertexAttribute.NORMAL,
                            MeshVertexAttributeType.FLOAT3,
                            recordByteOffset = 12,
                        )
                    )
                    .streamAttribute(
                        RawMeshStreamAttribute(
                            MeshVertexAttribute.TANGENT,
                            MeshVertexAttributeType.FLOAT4,
                            recordByteOffset = 24,
                        )
                    )
                    .streamAttribute(
                        RawMeshStreamAttribute(
                            MeshVertexAttribute.UV0,
                            MeshVertexAttributeType.FLOAT2,
                            recordByteOffset = 40,
                        )
                    )
                    .vertexCount(p.count)
                    .indexCount(p.count)
                    .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                    .isDynamic(true)
                    .boundingBox(box)
                    .addSubMesh(0, p.count, 0, "surface", PrimitiveType.TRIANGLES)
                    .build()
            }
        return descriptor.use { d ->
            RawMesh.create(d).use { raw ->
                check(
                    raw.populateVertexBuffer(0) { bytes ->
                        bytes.asFloatBuffer().put(p.vertices)
                        true
                    }
                )
                check(
                    raw.populateIndicesBuffer { bytes ->
                        val buf = bytes.asShortBuffer()
                        for (i in 0 until p.count) buf.put(i.toShort())
                        true
                    }
                )
                MeshResource.createWithRawMesh(raw, "Magic skin")
            }
        }
    }

    private fun staticBuffer(p: RoomGeometry.Piece): MeshResource {
        val a = p.vertices
        val n = RoomGeometry.STRIDE
        val positions =
            List(p.count) { i ->
                val j = i * n
                Vector3(a[j], a[j + 1], a[j + 2])
            }
        val normals =
            List(p.count) { i ->
                val j = i * n
                Vector3(a[j + 3], a[j + 4], a[j + 5])
            }
        val tangents =
            List(p.count) { i ->
                val j = i * n
                Vector4(a[j + 6], a[j + 7], a[j + 8], a[j + 9])
            }
        val uv =
            List(p.count) { i ->
                val j = i * n
                Vector2(a[j + 10], a[j + 11])
            }
        return MeshResource.createWithMeshModel(
            MeshModel(
                positions,
                List(p.count) { it },
                normals = normals,
                tangents = tangents,
                uv0 = uv,
            ),
            name = "Magic surface",
        )
    }

    fun impact(point: Point3, time: Float) {
        touch = point
        struck = time
    }

    fun draw(
        style: RoomStyle,
        amount: Float,
        origin: Point3,
        time: Float,
        eye: Point3 = origin,
        change: Float = 1f,
    ) {
        if (disposed) return
        val changed = style != previous
        val surfaces = paints.getValue(style)
        val depth = amount.coerceIn(0f, 1f)
        lightRig(eye, depth, time, style)
        if (changed || time - lastLight > .095f) {
            lastLight = time
            val cycle =
                when (style) {
                    RoomStyle.CYBER -> .06f * sin(time * 1.88f)
                    RoomStyle.JELLY -> .04f * sin(time * 1.58f)
                    RoomStyle.PAPER -> .025f * sin(time * 1.24f)
                    else -> 0f
                }
            if (cycle != 0f || changed)
                for (finish in surfaces.values) {
                    finish.paint.setEmissiveColor(finish.glow.ink(finish.intensity * (1f + cycle)))
                }
        }
        val pulse = touch?.takeIf { style == RoomStyle.JELLY && time - struck in 0f..1.12f }
        val updateWave = pulse == null || time - rippleTime >= .022f
        if (updateWave) rippleTime = time
        for (tile in pieces) {
            val b = tile.data
            if (changed || change != lastChange || depth != lastAmount) {
                val local = if (tile.bound != style) RoomGeometry.coverage(change, b.band) else 1f
                if (tile.bound != style && (local >= .44f || change >= 1f)) {
                    tile.model.materials[0] = surfaces.getValue(b.role).paint
                    tile.bound = style
                }
                val opacity = if (b.role == RoomGeometry.Role.OPENING) .92f else 1f
                val show = RoomGeometry.coverage(depth, b.band) * opacity
                if (
                    abs(show - tile.amount) > .001f ||
                        show != tile.amount && (depth == 0f || depth == 1f)
                ) {
                    tile.fade.opacity = show
                    if ((show > .001f) != (tile.amount > .001f)) tile.node.enabled = show > .001f
                    tile.amount = show
                }
            }
            if (updateWave && tile.dynamic) {
                val active =
                    tile.bound == RoomStyle.JELLY && pulse != null && b.distance(pulse) <= .82f
                if (active || tile.modified)
                    ripple(tile, if (active) pulse else null, time - struck)
            }
        }
        previous = style
        lastAmount = depth
        lastChange = change
    }

    // Limited to the illuminated patch; neighbouring copies sample exactly the same displacement.
    private fun ripple(tile: Tile, point: Point3?, dt: Float) {
        val source = tile.data.vertices
        val output =
            if (point != null) {
                val v = tile.warped ?: source.copyOf().also { tile.warped = it }
                RoomGeometry.disturb(source, v, point, dt)
                v
            } else source
        try {
            tile.dynamic =
                tile.mesh.updateRawMeshVertexBuffer(0) { out ->
                    out.asFloatBuffer().put(output)
                    true
                }
        } catch (e: Exception) {
            tile.dynamic = false
        }
        tile.modified = point != null && tile.dynamic
    }

    override fun close() {
        if (disposed) return
        disposed = true
        for (tile in pieces) runCatching { tile.node.destroy() }
        pieces.clear()
        for (rig in lights) runCatching { rig.node.destroy() }
        lights.clear()
        for (i in owned.indices.reversed()) runCatching { owned[i].close() }
        owned.clear()
        paints.values.forEach { it.clear() }
    }
}
