package com.moodwizard.space

import android.graphics.Bitmap
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.OpacityControllerComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.*
import kotlinx.coroutines.*

internal val Entity.tx: TransformComponent
    get() =
        components[TransformComponent::class.java]
            ?: TransformComponent().also { components.set(it) }

internal fun Entity.at(x: Float, y: Float, z: Float) = apply { tx.setPosition(Vector3(x, y, z)) }

internal fun Entity.turn(x: Float, y: Float, z: Float) = apply {
    tx.setEulerAngles(EulerAngles(x, y, z))
}

internal fun Entity.sized(x: Float, y: Float = x, z: Float = x) = apply {
    tx.setScaleVector(Vector3(x, y, z))
}

internal fun Entity.group(name: String) =
    Entity().also {
        it.setName(name)
        it.tx
        addChild(it)
    }

internal fun Int.ink(power: Float = 1f): Color4 {
    fun linear(v: Int) = ((v / 255f).pow(2.12f) * power).coerceAtLeast(0.002f)
    return Color4(linear(r()), linear(g()), linear(b()), 1f)
}

internal fun smooth(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2 * x)
}

internal fun rad(degrees: Float) = degrees * 0.01745329252f

internal fun degrees(r: Float) = r * 57.29578f

/** Resources are scene-owned. All disposable handles outlive the last draw. */
internal class Library {
    private val handles = ArrayList<AutoCloseable>()
    private val sources = mutableMapOf<String, Entity>()

    fun <T : AutoCloseable> own(x: T) = x.also { handles += it }

    fun dispose() {
        sources.values.forEach { runCatching { it.destroy() } }
        handles.asReversed().forEach { runCatching { it.close() } }
        handles.clear()
        sources.clear()
    }

    suspend fun model(name: String): Entity {
        val node = Entity.loadSuspend("asset://" + name + ".glb")
        if (!currentCoroutineContext().isActive) {
            node.destroy()
            throw CancellationException()
        }
        return node
    }

    suspend fun mesh(name: String): MeshResource {
        val node = model(name)
        sources[name] = node
        fun find(e: Entity): MeshResource? =
            e.components[ModelComponent::class.java]?.mesh
                ?: e.getChildren().firstNotNullOfOrNull { find(it) }
        return checkNotNull(find(node)) { "No renderable geometry in " + name }
    }

    val plane by lazy { own(MeshResource.createPlane(1f, 1f)) }
    val ringMap by lazy {
        val n = 96
        val pixels =
            IntArray(n * n) { i ->
                val x = (i % n - 47.5f) / 48f
                val y = (i / n - 47.5f) / 48f
                val d = sqrt(x * x + y * y)
                val a =
                    (exp(-((d - .80f) * 31f).pow(2)) +
                        .32f * exp(-((d - .64f) * 16f).pow(2)) +
                        .12f * exp(-d * d * 8f))
                ((a * 246).toInt().coerceIn(0, 255) shl 24) or 0xffffff
            }
        own(TextureResource.create(Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888)))
    }
    val glowMap by lazy { makeMap(false) }
    val glintMap by lazy { makeMap(true) }
    // The art generator uses a grid of 16 x 16 UV cells for the cut faces.
    // Preserve facet contrast under recoloring, including on emissive surfaces.
    val facets by lazy {
        val levels =
            intArrayOf(
                255,
                154,
                232,
                109,
                203,
                255,
                133,
                194,
                241,
                100,
                213,
                145,
                251,
                196,
                225,
                134,
            )
        val pixels =
            IntArray(64 * 64) { i ->
                val v = levels[(i % 64 / 4 + i / 256 * 5) % 16]
                rgb(v, v, v)
            }
        own(TextureResource.create(Bitmap.createBitmap(pixels, 64, 64, Bitmap.Config.ARGB_8888)))
    }

    private fun makeMap(rays: Boolean): TextureResource {
        val n = 128
        val argb =
            IntArray(n * n) { i ->
                val x = (i % n - 63.5f) / 64f
                val y = (i / n - 63.5f) / 64f
                val r = sqrt(x * x + y * y)
                val core = exp(-r * r * (if (rays) 140f else 16f))
                val halo = exp(-r * 4.4f) * max(0f, 1 - r)
                val spark = if (rays) 0.8f * exp(-abs(x * y) * 250f - r * 3.8f) else 0f
                val a =
                    ((core + halo * 0.76f + spark) * (1 - smooth((r - 0.78f) / 0.22f)) * 255f)
                        .toInt()
                        .coerceIn(0, 255)
                (a shl 24) or 0xffffff
            }
        val b = Bitmap.createBitmap(argb, n, n, Bitmap.Config.ARGB_8888)
        return own(TextureResource.create(b))
    }

    fun paint(texture: TextureResource, mode: BlendingMode = BlendingMode.ADD) =
        own(UnlitMaterial.create()).apply {
            setBaseColor(Color4.WHITE)
            setBlendingMode(mode)
            setDepthWrite(mode == BlendingMode.OPAQUE)
            setCullingMode(MaterialCullingMode.NONE)
            setBaseColorTextureParameter(MaterialTextureParameter(texture))
        }
}

/**
 * Each visible mesh always has its own local transform. No unit-sized fallback mesh exists on the
 * eye-relative parent, even while a particle group is still empty.
 */
private class ParticleLayers(val stage: Entity, val world: Entity) {
    var view = EffectView.STAGE
}

// Only the aperture transition can draw two views of the same body. Neither view
// advances physics. Both parents have identity transforms in Stage coordinates.
private class Batch(
    private val layers: ParticleLayers,
    private val name: String,
    private val make: () -> ModelEntity,
) {
    private val outside = Pool(layers.stage)
    private val inside = Pool(layers.world)

    fun put(
        x: Float,
        y: Float,
        z: Float,
        sx: Float,
        sy: Float = sx,
        sz: Float = sx,
        rx: Float = 0f,
        ry: Float = 0f,
        rz: Float = 0f,
        alpha: Float = 1f,
    ) {
        if (sx < .0001f || sy < .0001f || sz < .0001f || alpha <= .002f) return
        if (layers.view.outside) outside.add(x, y, z, sx, sy, sz, rx, ry, rz, alpha)
        if (layers.view.inside) inside.add(x, y, z, sx, sy, sz, rx, ry, rz, alpha)
    }

    fun flush() {
        outside.flush()
        inside.flush()
    }

    private class Slot(val node: Entity, val transform: TransformComponent) {
        var fade: OpacityControllerComponent? = null

        fun alpha(value: Float) {
            if (value == 1f && fade == null) return
            val controller =
                fade
                    ?: OpacityControllerComponent(value).also {
                        node.components.set(it)
                        fade = it
                    }
            controller.opacity = value
        }
    }

    private inner class Pool(val parent: Entity) {

        private val nodes = ArrayList<Slot>()
        private var used = 0
        private var visible = 0

        fun add(
            x: Float,
            y: Float,
            z: Float,
            sx: Float,
            sy: Float,
            sz: Float,
            rx: Float,
            ry: Float,
            rz: Float,
            alpha: Float,
        ) {
            val fresh = used == nodes.size
            val slot =
                if (fresh) {
                    val node = make()
                    node.enabled = false
                    node.setName(name + "_" + used)
                    Slot(node, node.tx).also { nodes.add(it) }
                } else nodes[used]
            slot.transform
                .setScaleVector(Vector3(sx, sy, sz))
                .setPosition(Vector3(x, y, z))
                .setEulerAngles(EulerAngles(rx, ry, rz))
            slot.alpha(alpha)
            if (fresh) parent.addChild(slot.node)
            if (used >= visible) slot.node.enabled = true
            used++
        }

        fun flush() {
            for (i in used until visible) nodes[i].node.enabled = false
            visible = used
            used = 0
        }
    }
}

internal class Atmosphere(val root: Entity, val lib: Library) {
    val island = Island(root, lib)
    private val rain = ParticleLayers(root.group("Veil"), island.effectWorld)
    val weather = Weather()
    private val volley = Volley()
    private val view = DropView()
    private var lastLandingView: EffectView? = null
    private var lastLandingScene: MagicScene? = null
    val crystal =
        List(5) {
            lib.own(PhysicallyBasedMaterial.create()).apply {
                setBaseColorTextureParameter(MaterialTextureParameter(lib.facets))
                setEmissiveTextureParameter(MaterialTextureParameter(lib.facets))
                setMetallic(0.51f)
                setRoughness(0.22f)
                setCullingMode(MaterialCullingMode.BACK)
            }
        }
    val auras = List(5) { lib.paint(lib.glintMap) }
    val threads = List(5) { lib.paint(lib.glowMap) }
    private val halos =
        List(5) { Batch(rain, "Scintillation" + it) { ModelEntity(lib.plane, auras[it]) } }
    private val streak =
        List(5) { Batch(rain, "Trails" + it) { ModelEntity(lib.plane, threads[it]) } }
    private val vfx = mutableListOf<List<Batch>>()
    private val ringColors = mutableListOf<UnlitMaterial>()
    private val ripples =
        List(5) { j ->
            val mat = lib.paint(lib.ringMap)
            ringColors += mat
            Batch(rain, "Landing" + j) { ModelEntity(lib.plane, mat) }
        }
    var fill = .45f
    private var hitReported = false
    var still = 0f
    private var last: Spell? = null
    private var kind = 0
    private var frameCost = 0.011f
    private var quality = 1f

    suspend fun start() {
        for ((i, key) in signs.withIndex()) {
            val mesh = lib.mesh(key)
            vfx +=
                List(5) { j ->
                    Batch(rain, "Prism_" + i + "_" + j) { ModelEntity(mesh, crystal[j]) }
                }
        }
    }

    private fun configure(s: Spell) {
        if (last == s) return
        last = s
        kind = s.kinds.first()
        val field = blend(s.colors[0], s.colors[3], 0.38f)
        island.tint(field)
        for (i in 0..4) {
            val hue = s.colors[i]
            ringColors[i].setBaseColor(blend(hue, 0xffffff, .32f).ink(1.9f))
            crystal[i].setBaseColor(hue.ink(1.2f))
            crystal[i].setEmissiveColor(hue.ink(0.42f + 0.86f * s.glow))
            auras[i].setBaseColor(blend(hue, 0xffffff, 0.24f).ink(1.42f))
            threads[i].setBaseColor(hue.ink(1.32f))
            auras[i].setOpacity(0.28f + 0.68f * s.glow)
            threads[i].setOpacity(0.2f + 0.72f * s.glow)
        }
    }

    fun draw(
        t: Long,
        dt: Float,
        focus: Point3,
        finger: Point3?,
        charging: Boolean,
        charge: Float,
        cast: Cast?,
        yaw: Float,
        pitch: Float,
        field: ContactField,
    ) {
        val s = Magic.spell
        configure(s)
        frameCost = frameCost * 0.973f + dt * 0.027f
        if (frameCost > 0.0215f) quality = max(0.58f, quality - dt * 0.23f)
        if (frameCost < 0.014f) quality = min(1f, quality + dt * 0.08f)
        val dream = Magic.mode == Realm.SKY
        still += dt
        island.draw(dt, still, focus, yaw, pitch, dream, field.floorY)
        // Both realms share the live simulation. No blank reset on the return journey.
        fill = min(1f, fill + dt * 3f)
        val opacity = smooth(fill)
        val depth = island.depth
        Glass.backdrop(
            island.coverage,
            island.probeAzimuth(yaw),
            island.coastBlend,
            island.forestBlend,
        )
        val visualSky = island.coverage >= .5f
        val count =
            (quality * (100f + 20 * depth - 54f * island.forestBlend * depth))
                .toInt()
                .coerceIn(48, 120)
        weather.advance(
            dt,
            focus,
            kind,
            field,
            visualSky,
            island.water,
            finger,
            count,
            yaw,
            island.ground,
            pitch,
        )
        rain.view = island.effectView
        if (!hitReported && weather.surfaceHit) {
            android.util.Log.i("MoodWizard", "First landing on sensed surface")
        }
        hitReported = weather.surfaceHit
        view.aim(yaw, pitch)
        for (d in weather.drops) {
            if (d.age < 0f) continue
            val i = d.id
            val p = d.pos
            val x = p.x - focus.x
            val z = p.z - focus.z
            val dy = p.y - focus.y
            val visibility = view.visibility(x, dy, z)
            if (visibility <= 0f) continue
            val face = degrees(atan2(-x, -z))
            val col = d.color
            val gap = FallEnvelope.height(x, z) - (p.y - focus.y) - d.diameter * .85f
            val clear = FallEnvelope.reveal(gap)
            val b =
                d.diameter *
                    (1f - .30f * island.forestBlend * depth) *
                    smooth(d.age / .23f) *
                    visibility *
                    smooth(d.end) *
                    opacity *
                    clear
            if (b < .001f) continue
            val wing = if (kind == 5) .28f + .72f * abs(sin(still * 6.3f + i)) else 1f
            val rot =
                when (kind) {
                    1 -> -42f
                    2 -> 0f
                    5 -> sin(i + still * 3f) * 31f
                    else -> d.roll
                }
            val yy = p.y + b * .48f
            val crystalSize =
                if (kind == 2 && d.mark != null) b * (1f - smooth(d.after / .27f)) else b
            if (crystalSize > .0005f) {
                vfx[kind][col].put(
                    p.x,
                    yy,
                    p.z,
                    crystalSize * wing,
                    crystalSize,
                    crystalSize,
                    if (d.bounces == 2) -73f * smooth(d.after / .20f) else 12f * sin(still + i),
                    face + 24f * cos(still + i),
                    rot,
                )
                val g =
                    crystalSize *
                        (if (kind == 1) 1.35f else 4.12f) *
                        (1 + .16f * sin(still * 3f + i) + d.twinkle * 4f)
                halos[col].put(p.x, yy, p.z, g, g, 1f, 0f, face)
            }
            if (kind < 3 && (d.velocity < 0f || d.mark != null && d.after < .17f)) {
                val length =
                    FallEnvelope.tail(
                        if (kind == 1) 1.39f else if (kind == 0) 1.03f else .47f,
                        gap,
                    ) * opacity * (1f - smooth(d.after / .17f))
                val side = if (kind == 1) length * .29f else 0f
                streak[col].put(
                    p.x - side * cos(d.angle),
                    yy + length * .35f,
                    p.z - side * sin(d.angle),
                    if (kind == 1) .065f else .019f,
                    length,
                    1f,
                    0f,
                    face,
                    if (kind == 1) 41f else 0f,
                )
            }
            val m = d.mark
            if (m != null && d.after < .74f) {
                val age = d.after / .74f
                val radius = (.06f + .42f * sqrt(age)) * opacity
                val sweep = 1 - smooth(age)
                ring(col, m, radius, 1f - smooth((age - .26f) / .74f), visualSky)
                if (
                    age > .55f &&
                        rain.view != EffectView.DUAL &&
                        (lastLandingView != rain.view || lastLandingScene != Magic.scene)
                ) {
                    lastLandingScene = Magic.scene
                    lastLandingView = rain.view
                    android.util.Log.i(
                        "MoodWizard",
                        "Landing fade: view=" +
                            rain.view +
                            " scene=" +
                            Magic.scene +
                            " terrain=" +
                            (visualSky && island.ground != null),
                    )
                }
                halos[col].put(m.x, m.y + .018f, m.z, .37f * sweep, .22f * sweep, 1f, 0f, face)
                if (kind < 3 && age < .64f) {
                    for (j in 0..2) {
                        val theta = i + j * 2.0944f
                        val h = max(0f, d.after * (.61f - 1.31f * d.after))
                        val size = .057f * sweep
                        halos[(col + j) % 5].put(
                            m.x + cos(theta) * radius * .42f,
                            m.y + h,
                            m.z + sin(theta) * radius * .42f,
                            size,
                            size,
                            1f,
                            0f,
                            face,
                        )
                    }
                }
            }
        }
        handMagic(finger, charging, charge, cast, dt, field, visualSky, yaw, focus)
        vfx.forEach { groups -> groups.forEach { it.flush() } }
        halos.forEach { it.flush() }
        streak.forEach { it.flush() }
        ripples.forEach { it.flush() }
    }

    private fun ground(x: Float, z: Float) =
        island.ground?.worldY(x, z, island.water) ?: island.water

    // Use a local tangent for the ring so the uphill half does not sink into the bank.
    private fun ring(index: Int, p: Point3, size: Float, alpha: Float, virtual: Boolean) {
        if (alpha <= .002f) return
        var tilt = 0f
        var roll = 0f
        var y = p.y + .009f
        if (virtual) {
            val r = (size * .36f).coerceIn(.045f, .17f)
            val sx = (ground(p.x + r, p.z) - ground(p.x - r, p.z)) / (2 * r)
            val sz = (ground(p.x, p.z + r) - ground(p.x, p.z - r)) / (2 * r)
            tilt = -degrees(atan(sz)).coerceIn(-46f, 46f)
            roll = degrees(atan(sx)).coerceIn(-46f, 46f)
            y = max(y, ground(p.x, p.z) + .016f)
        }
        ripples[index].put(p.x, y, p.z, size, size, 1f, -90f + tilt, 0f, roll, alpha)
    }

    suspend fun scenery() {
        island.load()
    }

    private val trace = ArrayDeque<Point3>()
    private var recorded = 0f

    private fun handMagic(
        finger: Point3?,
        charging: Boolean,
        charge: Float,
        cast: Cast?,
        dt: Float,
        field: ContactField,
        dream: Boolean,
        yaw: Float,
        eye: Point3,
    ) {
        // Finger, charge halo and hand trace share the near layer with the UI.
        rain.view = EffectView.STAGE
        if (finger == null) trace.clear()
        else {
            val p = finger
            val gap = trace.firstOrNull()
            if (gap != null && abs(p.x - gap.x) + abs(p.y - gap.y) + abs(p.z - gap.z) > .32f)
                trace.clear()
            recorded += dt
            if (recorded > .019f) {
                recorded = 0f
                trace.addFirst(p)
                if (trace.size > 12) trace.removeLast()
            }
            trace.forEachIndexed { i, past ->
                val d = (1 - i / 12f) * (if (charging) .039f else .019f)
                halos[(i / 3) % 5].put(past.x, past.y, past.z, d, d, 1f, 0f, yaw)
            }
            val a = rad(yaw)
            val lifted = if (charging) .035f + .028f * charge else .012f
            val y = p.y + lifted
            val x = p.x - .019f * sin(a)
            val z = p.z - .019f * cos(a)
            val glow = if (charging) .154f + .128f * charge else if (Magic.armed) .132f else .067f
            halos[0].put(x, y, z, glow, glow, 1f, 0f, yaw, still * 50f)
            if (charging) {
                val size = (.026f + .020f * charge) * (if (kind == 1) 1.35f else 1f)
                vfx[kind][0].put(
                    x,
                    y,
                    z,
                    size,
                    size,
                    size,
                    15f,
                    yaw + 18f * sin(5 * still),
                    still * 72,
                )
                val span = .076f + .087f * charge
                ripples[3].put(x, y, z, span, span, 1f, 0f, yaw)
                for (j in 0..7) {
                    val u = j * .7853982f + still * (4f + charge * 3)
                    val r = span * .43f
                    val s = .012f + .015f * charge
                    halos[j % 5].put(
                        x + r * cos(a) * cos(u),
                        y + r * sin(u),
                        z - r * sin(a) * cos(u),
                        s,
                        s,
                        1f,
                        0f,
                        yaw,
                    )
                }
            }
        }
        rain.view = island.effectView
        volley.advance(cast, eye, dt, field, dream, island.water, island.ground)
        for (orb in volley.shots) {
            val p = orb.pos
            val face = degrees(atan2(eye.x - p.x, eye.z - p.z))
            val k = orb.cast.effect
            val scale = orb.size
            if (orb.body > 0f) {
                val size = scale * (.47f + .53f * smooth(orb.flight / .16f)) * orb.body
                val bodyY = p.y + if (orb.landed != null) size * .41f else 0f
                vfx[k][0].put(
                    p.x,
                    bodyY,
                    p.z,
                    size,
                    size,
                    size,
                    (orb.flight + orb.burst) * 194f,
                    face,
                    (orb.flight + orb.burst) * 218f,
                )
                val light = scale * 3.45f * orb.body
                halos[1].put(p.x, bodyY, p.z, light, light, 1f, 0f, face)
                orb.tail.forEachIndexed { i, pt ->
                    val s = scale * orb.tailLight * (1.13f - i * .107f)
                    halos[(i / 2) % 5].put(pt.x, pt.y, pt.z, s, s, 1f, 0f, face)
                }
            }
            if (orb.landed != null) {
                val t = orb.burst
                if (t == 0f) android.util.Log.i("MoodWizard", "Cast impact: view=" + rain.view)
                if (t >= .80f && t - dt < .80f)
                    android.util.Log.i("MoodWizard", "Cast fade: view=" + rain.view)
                val f = 1f - smooth(t / .88f)
                val radius = (.15f + 1.27f * sqrt(t)) * (.7f + .3f * orb.cast.charge)
                ring(1, p, radius, 1f - smooth((t - .19f) / .53f), dream)
                if (t > .11f) ring(0, p, radius * .64f, smooth((t - .11f) / .085f) * f, dream)
                val flare = .82f * f * f
                halos[0].put(p.x, p.y + .025f, p.z, flare, flare * .65f, 1f, 0f, face)
                for (j in 0..15) {
                    val u = j * 2.399963f
                    val w = sin(j * 11.13f)
                    val r = t * (.39f + .3f * w + .3f * orb.cast.charge)
                    val x = p.x + r * cos(u)
                    val z = p.z + r * sin(u)
                    val base = if (dream) max(p.y, ground(x, z) + .012f) else p.y
                    val y = base + max(0f, t * (1.26f + .62f * cos(3.42f * j) - 2.35f * t))
                    val s = .09f * f * (1f + w * .38f)
                    halos[j % 5].put(x, y, z, s, s, 1f, 0f, face)
                    if (j % 2 == 0)
                        vfx[k][j % 5].put(
                            x,
                            y,
                            z,
                            s * .39f,
                            s * .39f,
                            s * .39f,
                            t * 215f,
                            face,
                            j * 43f + t * 228f,
                        )
                }
            }
        }
    }
}
