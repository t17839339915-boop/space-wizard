package com.moodwizard.space

import android.graphics.Bitmap
import android.util.Log
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.OpacityControllerComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.PrimitiveType
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import java.nio.ByteBuffer
import kotlin.math.*
import kotlin.random.Random
import kotlinx.coroutines.*

/**
 * Batches all lights of a colour in a single dynamic mesh. Positions are world-locked; only the
 * luminous discs face the viewer. Wings, trunks and banks are depth tested.
 */
internal class GlowBatch(
    lib: Library,
    name: String,
    val count: Int,
    private val room: Boolean = false,
) {
    private val vertices = FloatArray(count * 20)
    val mesh: MeshResource
    private var good = true

    init {
        for (i in 0 until count) put(i, 0f, -1f, -4f, 0f, 0f, 0f)
        val desc =
            RawMeshDescriptorBuilder().use { b ->
                b.streamLayout(RawMeshStreamLayout(bufferSlot = 0, stride = 20))
                    .streamAttribute(
                        RawMeshStreamAttribute(
                            MeshVertexAttribute.POSITION,
                            MeshVertexAttributeType.FLOAT3,
                        )
                    )
                    .streamAttribute(
                        RawMeshStreamAttribute(
                            MeshVertexAttribute.UV0,
                            MeshVertexAttributeType.FLOAT2,
                            recordByteOffset = 12,
                        )
                    )
                    .vertexCount(4 * count)
                    .indexCount(6 * count)
                    .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                    .isDynamic(true)
                    .boundingBox(
                        BoundingBox(
                            center = Vector3(0f, 2f, 0f),
                            halfExtent =
                                if (room) Vector3(40f, 40f, 40f) else Vector3(7.7f, 5.4f, 7.7f),
                        )
                    )
                    .addSubMesh(0, count * 6, 0, name, PrimitiveType.TRIANGLES)
                    .build()
            }
        mesh =
            lib.own(
                desc.use { descriptor ->
                    RawMesh.create(descriptor).use { raw ->
                        check(raw.populateVertexBuffer(0, ::write))
                        check(
                            raw.populateIndicesBuffer { out ->
                                val offsets = intArrayOf(0, 1, 2, 0, 2, 3)
                                var at = 0
                                for (i in 0 until count) for (j in offsets) {
                                    out.putShort(at, (4 * i + j).toShort())
                                    at += 2
                                }
                                true
                            }
                        )
                        MeshResource.createWithRawMesh(raw, name)
                    }
                }
            )
    }

    fun put(i: Int, x: Float, y: Float, z: Float, dx: Float, dy: Float, dz: Float) {
        var k = i * 20
        for (c in 0..3) {
            val side = if (c == 1 || c == 2) 1f else -1f
            val up = if (c >= 2) 1f else -1f
            vertices[k++] = x + dx * side
            vertices[k++] = y + dy * up
            vertices[k++] = z + dz * side
            vertices[k++] = .5f + .5f * side
            vertices[k++] = .5f + .5f * up
        }
    }

    // Flat luminous ribbon placed on the exact measured surface in the Stage frame.
    fun segment(
        i: Int,
        x: Float,
        y: Float,
        z: Float,
        xx: Float,
        yy: Float,
        zz: Float,
        eye: Point3,
        width: Float,
    ) {
        val a = xx - x
        val b = yy - y
        val c = zz - z
        val vx = eye.x - x
        val vy = eye.y - y
        val vz = eye.z - z
        val u = b * vz - c * vy
        val v = c * vx - a * vz
        val w = a * vy - b * vx
        val f = width / sqrt(u * u + v * v + w * w).coerceAtLeast(.00001f)
        val bias = .007f / sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(.3f)
        var k = i * 20
        for (j in 0..3) {
            val t = if (j == 1 || j == 2) 1f else 0f
            val h = if (j >= 2) 1f else -1f
            vertices[k++] = x + a * t + h * u * f + vx * bias
            vertices[k++] = y + b * t + h * v * f + vy * bias
            vertices[k++] = z + c * t + h * w * f + vz * bias
            vertices[k++] = .45f + t * .1f
            vertices[k++] = .5f + .5f * h
        }
    }

    fun clearFrom(i: Int) {
        vertices.fill(0f, i * 20)
    }

    private fun write(out: ByteBuffer): Boolean {
        if (out.capacity() < vertices.size * 4) return false
        out.asFloatBuffer().put(vertices)
        return true
    }

    fun upload() {
        if (good) {
            good = mesh.updateRawMeshVertexBuffer(0, ::write)
            if (!good) Log.w("MoodWizard", "Forest light upload unavailable")
        }
    }
}

internal class Forest(private val lib: Library, parents: List<Entity>) {
    private val layers = parents.map { it.group("Moonstream forest").apply { enabled = false } }
    private val fades =
        layers.map { e -> OpacityControllerComponent(0f).also { e.components.set(it) } }
    private val rng = Random(1039)
    private val swarm = List(152) { Firefly(it, rng) }
    private lateinit var insects: GlowBatch
    private lateinit var river: GlowBatch
    private lateinit var sparks: GlowBatch
    private lateinit var bed: ForestBed
    private var animated = false
    private var previous = -1f
    private var origin = Point3(0f, 0f, 0f)
    private var c = 1f
    private var s = 0f
    private val lamps = mutableListOf<UnlitMaterial>()
    var ready = false
        private set

    val contact
        get() = if (ready && bed.weight > .001f) bed else null

    private fun unlit(n: Entity) {
        val model = n.components[ModelComponent::class.java]
        val source = model?.materials?.get(0) as? PhysicallyBasedMaterial
        if (source != null) {
            val albedo = source.getBaseColorTextureParameter()
            model.materials[0] =
                lib.own(UnlitMaterial.create()).apply {
                    setBaseColor(Color4.WHITE)
                    setApplyToneMapping(false)
                    setCullingMode(MaterialCullingMode.NONE)
                    setBaseColorTextureParameter(albedo)
                }
        }
        n.getChildren().forEach { unlit(it) }
    }

    private fun model(mesh: MeshResource, paint: UnlitMaterial) {
        for (n in layers) n.addChild(ModelEntity(mesh, paint))
    }

    private fun softMap(kind: Int): TextureResource {
        val size = 128
        val data =
            IntArray(size * size) { i ->
                val x = (i % size - 63.5f) / 64f
                val y = (i / size - 63.5f) / 64f
                val r = hypot(x, y)
                val a =
                    when (kind) {
                        0 ->
                            (1 - smooth((r - .054f) / .050f)) +
                                .53f * exp(-r * 8) +
                                .26f * exp(-r * r * 9)
                        1 -> {
                            val dx = x + .15f * sin(y * 1.8f)
                            exp(-dx * dx * 4.2f) *
                                (1 - smooth((abs(y) - .40f) / .59f)) *
                                (.74f + .12f * sin(dx * 28f) + .10f * sin(dx * 49f + .32f * y))
                        }
                        else -> exp(-r * r * 12.5f)
                    }
                val mask =
                    if (kind == 1) 1 - smooth((abs(x) - .72f) / .26f)
                    else 1 - smooth((r - .62f) / .37f)
                val color = if (kind == 0 && r < .085f) 0xffffdf else 0xffffff
                ((a * mask * 255).toInt().coerceIn(0, 255) shl 24) or color
            }
        return lib.own(
            TextureResource.create(Bitmap.createBitmap(data, size, size, Bitmap.Config.ARGB_8888))
        )
    }

    private fun emission(tex: TextureResource, color: Int, power: Float) =
        lib.paint(tex, BlendingMode.ADD).apply {
            setBaseColor(color.ink(power))
            setApplyToneMapping(false)
            setDepthTest(true)
            setDepthWrite(false)
        }

    suspend fun load() {
        bed =
            withContext(Dispatchers.IO) { ForestBed.read(Magic.app.assets.open("forest-bed.bin")) }
        val names = listOf("forest_floor", "forest_flora") + (0..7).map { "forest_" + it }
        for (key in names) {
            val n = lib.model(key)
            layers[0].addChild(n)
            unlit(n)
            layers[1].addChild(checkNotNull(n.clone()))
            yield()
        }
        val radial = softMap(2)
        val rays = softMap(1)
        // Place pools of light behind the canopy and faint slanting shafts in the clearings.
        for (i in 0..9) {
            val theta = if (i == 0) -.195f else i * .62832f + .12f * sin(i * .92f)
            val r = if (i == 0) 6.73f else 5.4f + .93f * cos(i * 3.1f)
            val main = i == 0 || i == 4 || i == 9
            val veil = emission(radial, if (main) 0x46dcdf else 0x277ba9, .62f)
            val beam = emission(rays, if (i % 3 == 0) 0x8eedff else 0x659be0, .50f)
            lamps += veil
            lamps += beam
            for (parent in layers) {
                parent.addChild(
                    ModelEntity(lib.plane, veil)
                        .at(r * sin(theta), 1.32f, -r * cos(theta))
                        .sized(if (main) 6.5f else 5.0f, 4.2f, 1f)
                        .turn(0f, -degrees(theta), 0f)
                )
                parent.addChild(
                    ModelEntity(lib.plane, beam)
                        .at((r - .8f) * sin(theta), 2.7f, -(r - .8f) * cos(theta))
                        .sized(if (main) 1.92f else 1.15f, 6.32f, 1f)
                        .turn(0f, -degrees(theta), -14f + 5f * sin(i * 4f))
                )
            }
        }
        // Soft lights on the exposed heartwood. The rings stay behind the falling magic.
        val bark = emission(radial, 0x64d7ff, .49f).apply { setOpacity(.53f) }
        for (parent in layers) {
            for (pos in
                listOf(
                    Point3(1.1f, 1.5f, -3.78f),
                    Point3(-2.86f, .72f, -2.23f),
                    Point3(-.42f, 1.3f, 3.39f),
                )) {
                parent.addChild(
                    ModelEntity(lib.plane, bark)
                        .at(pos.x, pos.y, pos.z)
                        .turn(0f, degrees(atan2(-pos.x, -pos.z)), 0f)
                        .sized(1.75f, 3.1f, 1f)
                )
            }
        }
        try {
            val mote = softMap(0)
            insects = GlowBatch(lib, "Firefly lanterns", swarm.size)
            river = GlowBatch(lib, "Moving water", 260)
            sparks = GlowBatch(lib, "River spirits", 220)
            model(insects.mesh, emission(mote, 0xe9ff75, 1.76f))
            model(river.mesh, emission(radial, 0x7feeff, .96f))
            model(sparks.mesh, emission(mote, 0x71e9ff, 1.14f))
            animated = true
        } catch (e: Exception) {
            Log.w("MoodWizard", "Forest buffer fallback", e)
            // Fewer moving groups on renderers lacking dynamic mesh support.
            for (i in 0..5) {
                val light = emission(softMap(0), 0xefff87, 1.6f)
                val pts = swarm.slice(i * 15 until i * 15 + 15)
                for (parent in layers) {
                    val cluster = parent.group("Ember flock")
                    fallback += cluster
                    for (f in pts) {
                        f.fly(0f)
                        cluster.addChild(
                            ModelEntity(lib.plane, light)
                                .at(f.px, f.py, f.pz)
                                .turn(0f, degrees(atan2(-f.px, -f.pz)), 0f)
                                .sized(.18f)
                        )
                    }
                }
            }
        }
        ready = true
        Log.i("MoodWizard", "Forest ready: 10 models; moving swarms=" + animated)
    }

    private val fallback = mutableListOf<Entity>()

    fun place(eye: Point3, yaw: Float, floor: Float) {
        origin = eye.copy(y = floor)
        c = cos(rad(yaw))
        s = sin(rad(yaw))
        bed.place(eye, yaw)
        layers.forEach { it.at(eye.x, floor, eye.z).turn(0f, yaw, 0f) }
    }

    fun draw(t: Float, amount: Float, eye: Point3, coverage: Float) {
        if (!ready) return
        bed.weight = amount
        val a = amount * coverage
        if (a != previous) {
            previous = a
            for (i in layers.indices) {
                fades[i].opacity = a
                layers[i].enabled = a > .0001f
            }
        }
        if (a <= .0001f) return
        for (i in lamps.indices) {
            val intensity = if (i % 2 == 0) .48f else .28f
            lamps[i].setOpacity(intensity * (.92f + .08f * sin(t * .43f + i)))
        }
        if (!animated) {
            for ((i, e) in fallback.withIndex()) {
                val k = i / 2
                e.at(.099f * sin(t * .66f + k), .15f * sin(t * .71f + k), .11f * cos(t * .43f + k))
            }
            return
        }
        val dx = eye.x - origin.x
        val dz = eye.z - origin.z
        val cx = c * dx - s * dz
        val cz = s * dx + c * dz
        for (i in swarm.indices) {
            val bug = swarm[i]
            bug.fly(t)
            val x = bug.px
            val z = bug.pz
            val half = bug.diameter * .5f
            val scale = half / max(.3f, hypot(cz - z, cx - x))
            insects.put(i, x, bug.py, z, (cz - z) * scale, half, (x - cx) * scale)
        }
        insects.upload()
        for (i in 0 until river.count) {
            val q = (i * .618034f + t * .051f) % 1f
            val z = q * 11.4f - 5.7f
            val line = .76f * sin(-z * 1.14f - 1.27f) - .22f + .22f * sin(-z * 2.31f - .6f)
            val x = line + .32f * sin(i * 3.11f + t * .4f) + .22f * cos(i * 7.54f + z)
            val w =
                (.01f + .063f * smooth(.5f + .5f * sin(t * 2.25f + i))) *
                    smooth((1 - abs(q * 2 - 1)) / .19f)
            river.put(i, x, bed.localY(x, z) + .016f, z, w, .006f, .005f)
        }
        river.upload()
        for (i in 0 until sparks.count) {
            val f = (i * .27183f + t * .051f) % 1f
            val z = 5.72f - 11.44f * f
            val angle = t * .88f + i * 2.4f
            val width = .10f + .50f * sin(i * 13.3f)
            val x =
                .76f * sin(-z * 1.14f - 1.27f) - .22f +
                    .22f * sin(-z * 2.31f - .6f) +
                    width * cos(angle)
            val y =
                bed.localY(x, z) +
                    .082f +
                    .19f * (1 + sin(angle)) * (.55f + .45f * sin(i * 11.2f)) +
                    .15f * abs(sin(i + z))
            val size =
                .035f *
                    (.56f + .44f * sin(angle * .91f)) *
                    smooth((abs(z) - .75f) / 1.15f) *
                    smooth((5.72f - abs(z)) / .9f)
            sparks.put(i, x, y, z, if (z > 0) -size else size, size, 0f)
        }
        sparks.upload()
    }
}
