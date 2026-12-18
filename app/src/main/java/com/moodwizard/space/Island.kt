package com.moodwizard.space

import android.graphics.Bitmap
import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.OpacityControllerComponent
import com.pico.spatial.core.ecs.PortalWorldComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PrimitiveSphereTopology
import com.pico.spatial.core.ecs.resource.SphereOption
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Vector3
import kotlin.math.*
import kotlin.random.Random
import kotlinx.coroutines.*

private class FadeNode(val node: Entity) {
    private val fade = OpacityControllerComponent(0f)
    private var last = -1f

    init {
        node.components.set(fade)
        node.enabled = false
    }

    fun amount(t: Float) {
        val a = t.coerceIn(0f, 1f)
        if (a == last) return
        last = a
        fade.opacity = a
        node.enabled = a > .001f
    }
}

/** Static star geometry in real 3D. Several depths, with parallax when the user leans. */
private fun stars(seed: Int, lib: Library): MeshResource {
    val rng = Random(seed + 885)
    val p = ArrayList<Vector3>()
    val indices = ArrayList<Int>()
    repeat(112) { i ->
        val a = (rng.nextFloat() - .5f) * .785398f
        val e = asin(rng.nextFloat() * .986f)
        val r = 4.8f + rng.nextFloat() * 1.92f
        val x = r * sin(a) * cos(e)
        val y = r * sin(e)
        val z = -r * cos(a) * cos(e)
        val size = (.003f + .014f * rng.nextFloat().pow(3)) * (if (i % 17 == 0) 2f else 1f)
        val base = p.size
        p += Vector3(x, y, z)
        repeat(8) { j ->
            val theta = j * .7853982f
            val span = size * (if (j % 2 == 0) 1f else .31f)
            val dx = cos(theta) * span
            val dy = sin(theta) * span
            p +=
                Vector3(
                    x + dx * cos(a) - dy * sin(e) * sin(a),
                    y + dy * cos(e),
                    z + dx * sin(a) + dy * sin(e) * cos(a),
                )
            indices += base
            indices += base + 1 + j
            indices += base + 1 + (j + 1) % 8
        }
    }
    return lib.own(
        MeshResource.createWithMeshModel(MeshModel(p, indices), name = "Dust star " + seed)
    )
}

internal class Island(private val root: Entity, private val lib: Library) {
    private val world = root.group("Horizon").apply { enabled = false }
    private val backdrop = world.group("Zenith")
    private val landscape = world.group("Coast and observatory")
    private val wave = Portal()
    private val viewThrough =
        root.group("Iris preview").apply {
            enabled = false
            components.set(PortalWorldComponent())
        }
    val effectWorld = viewThrough.group("Portal spells")
    val effectView
        get() = EffectView.select(useAperture, wave.source)

    private val farPreview = viewThrough.group("Portal sky")
    private val nearPreview = viewThrough.group("Portal terrain")
    private val previewCoast = mutableListOf<FadeNode>()
    private val previewIsles = mutableListOf<FadeNode>()
    private val fallbackSky = OpacityControllerComponent(1f)
    private val islands = mutableListOf<FadeNode>()
    private val coast = mutableListOf<FadeNode>()
    private lateinit var skyPaint: UnlitMaterial
    private lateinit var aperture: Aperture
    private var useAperture = false
    private var tint = 0xffffff
    private var axis = 0f

    fun probeAzimuth(degrees: Float): Float {
        val delta = (forestAxis - axis + 540f) % 360f - 180f
        return (degrees - axis - delta * forestBlend) % 360f
    }

    val coastBlend
        get() = mix

    private var settled = false
    private var ready = false
    private val dissolve = SceneBlend()
    private val forest = Forest(lib, listOf(world, viewThrough))
    private var forestY = 0f
    private var otherY = 0f
    private var forestAxis = 0f
    val forestBlend
        get() = dissolve.amount(MagicScene.FOREST)

    private var terrain: LandscapeSurface? = null
    val ground: LandingSurface?
        get() = terrain ?: forest.contact

    private val mix
        get() = dissolve.amount(MagicScene.COAST)

    private fun positionForest(eye: Point3, yaw: Float, ground: Float) {
        forestAxis = yaw
        // Preserve a sight line through the roots even on a low chair.
        forestY = eye.y - (eye.y - ground).coerceIn(1.32f, 1.81f)
        terrain?.forest?.anchor(eye, yaw)
        if (forest.ready) forest.place(eye, yaw, forestY)
    }

    var water = 0f
        private set

    val depth
        get() = if (ready) wave.weight else 0f

    val coverage
        get() = if (ready) wave.virtualFraction else 0f

    suspend fun load() {
        terrain =
            withContext(Dispatchers.IO) {
                fun grid(name: String) =
                    GroundGrid.read(Magic.app.assets.open("landing-" + name + ".bin"))
                try {
                    LandscapeSurface(grid("coast"), grid("island"), grid("forest"), dissolve)
                } catch (e: java.io.IOException) {
                    Log.w("MoodWizard", "Terrain fallback", e)
                    null
                } catch (e: IllegalArgumentException) {
                    Log.w("MoodWizard", "Invalid terrain", e)
                    null
                }
            }
        val pixels =
            IntArray(4 * 256) { i ->
                val d = abs((i / 4) / 255f - .5f) * 2f
                blend(
                    blend(0xffb393b0.toInt(), 0xff345694.toInt(), smooth(d / .135f)),
                    0xff071941.toInt(),
                    smooth(d / .57f),
                )
            }
        val ramp =
            lib.own(
                TextureResource.create(Bitmap.createBitmap(pixels, 4, 256, Bitmap.Config.ARGB_8888))
            )
        skyPaint = lib.paint(ramp, BlendingMode.OPAQUE)
        val globe =
            lib.own(
                MeshResource.createSphere(
                    SphereOption(7.7f).setTopology(PrimitiveSphereTopology.LATLON)
                )
            )
        backdrop.components.set(fallbackSky)
        backdrop.addChild(ModelEntity(globe, skyPaint))
        farPreview.addChild(ModelEntity(globe, skyPaint))
        val light =
            lib.own(UnlitMaterial.create()).apply {
                setBaseColor(0xffeddd.ink(1.82f))
                setCullingMode(MaterialCullingMode.NONE)
            }
        for (i in 0..7) {
            val old = landscape.group("Island " + i)
            val new = landscape.group("Starlit shore " + i)
            islands += FadeNode(old)
            coast += FadeNode(new)
            val grove = lib.model("world_" + i)
            val beach = lib.model("tide_" + i)
            val duplicateGrove = nearPreview.group("Preview grove " + i)
            val duplicateBeach = nearPreview.group("Preview coast " + i)
            duplicateGrove.addChild(checkNotNull(grove.clone()))
            duplicateBeach.addChild(checkNotNull(beach.clone()))
            previewIsles += FadeNode(duplicateGrove)
            previewCoast += FadeNode(duplicateBeach)
            old.addChild(grove)
            new.addChild(beach)
            val points = stars(i, lib)
            for (parent in listOf(landscape, nearPreview)) {
                parent.addChild(ModelEntity(points, light).turn(0f, -45f * i, 0f).at(0f, 1.44f, 0f))
            }
            yield()
        }
        try {
            forest.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("MoodWizard", "Forest unavailable", e)
            Magic.forestUnavailable()
        }
        try {
            aperture = Aperture(root, viewThrough, lib)
            useAperture = true
        } catch (e: Exception) {
            Log.w("MoodWizard", "Portal unavailable: " + e.javaClass.simpleName)
        }
        ready = true
        applyTint()
    }

    fun tint(color: Int) {
        tint = color
        if (ready) applyTint()
    }

    private fun applyTint() {
        val base = blend(0xffe6d5, 0x5195ff, mix)
        skyPaint.setBaseColor(blend(blend(base, tint, .14f), 0x33b2af, forestBlend).ink(1.20f))
    }

    fun draw(
        dt: Float,
        clock: Float,
        eye: Point3,
        yaw: Float,
        pitch: Float,
        sky: Boolean,
        floor: Float,
    ) {
        if (!ready) return
        if (!sky && wave.complete && !settled) return
        if (sky && !settled && wave.complete) {
            axis = yaw
            water = floor
            otherY = floor
            terrain?.anchor(eye, yaw)
            dissolve.snap(Magic.scene)
            positionForest(eye, yaw, floor)
            landscape.at(eye.x, water, eye.z).turn(0f, axis, 0f)
            nearPreview.at(eye.x, water, eye.z).turn(0f, axis, 0f)
            applyTint()
        }
        backdrop.at(eye.x, eye.y, eye.z).turn(0f, axis, 0f)
        val wasChanging = !dissolve.settled || dissolve.target != Magic.scene
        if (dissolve.target != Magic.scene) {
            if (Magic.scene == MagicScene.FOREST && forestBlend < .001f)
                positionForest(eye, yaw, floor)
            Log.i("MoodWizard", "Scene dissolve started")
        }
        dissolve.step(Magic.scene, dt)
        if (wasChanging) {
            applyTint()
            if (dissolve.settled)
                Log.i(
                    "MoodWizard",
                    "Scene dissolve completed scene=" + dissolve.target.name + " virtual=" + sky,
                )
        }
        water = otherY + (forestY - otherY) * forestBlend
        val animating = !wave.complete || settled != sky
        wave.tick(sky, yaw, dt, pitch)
        for (i in 0..7) {
            val a = dissolve.amount(MagicScene.COAST, i)
            val b = dissolve.amount(MagicScene.ISLAND, i)
            val coverage = if (useAperture) 1f else wave.at(i * 45f - axis)
            coast[i].amount(a * coverage)
            islands[i].amount(b * coverage)
            if (useAperture) {
                previewCoast[i].amount(a)
                previewIsles[i].amount(b)
            }
        }
        forest.draw(clock, forestBlend, eye, if (useAperture) 1f else wave.virtualFraction)
        farPreview.at(eye.x, eye.y, eye.z).turn(0f, axis, 0f)
        if (useAperture) {
            try {
                aperture.render(wave, eye, clock)
            } catch (e: Exception) {
                Log.w("MoodWizard", "Portal fallback: " + e.javaClass.simpleName)
                aperture.stop()
                useAperture = false
            }
        }
        if (!useAperture) {
            fallbackSky.opacity = wave.virtualFraction
            world.enabled = wave.source != Portal.Source.REAL
        }
        if (animating && wave.complete) {
            settled = sky
            Log.i(
                "MoodWizard",
                "Iris finished virtual=" +
                    sky +
                    " scene=" +
                    dissolve.target.name +
                    " native=" +
                    useAperture,
            )
        }
    }
}
