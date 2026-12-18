package com.moodwizard.space

import android.util.Log
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.OpacityControllerComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import kotlin.math.*

/** Room-only casts, independent from the exploration weather and rotating sky. */
internal class RoomInk(parent: Entity) : AutoCloseable {
    private val root = parent.group("Surface spells")
    private val lib = Library()
    private val trails = ArrayList<ModelEntity>()
    private val glints = ArrayList<ModelEntity>()
    private val core = lib.paint(lib.glintMap)
    private val halo = lib.paint(lib.glowMap)
    private val prints = mutableMapOf<RoomStyle, UnlitMaterial>()
    private var a = 0
    private var b = 0
    private var style: RoomStyle? = null
    private val bolts = ArrayDeque<RoomBolt>()
    private val marks = ArrayDeque<Mark>()
    private var nextAim = -1f
    private var clock = 0f

    private class Mark(
        val hit: ContactHit,
        val born: Float,
        val style: RoomStyle,
        val mesh: MeshResource?,
        val node: ModelEntity?,
    ) : AutoCloseable {
        val alpha = node?.let { n -> OpacityControllerComponent(0f).also { n.components.set(it) } }
        val life =
            when (style) {
                RoomStyle.PORCELAIN,
                RoomStyle.OIL -> 45f
                RoomStyle.CYBER -> 3f
                RoomStyle.JELLY -> 1.27f
                RoomStyle.PAPER -> 3.4f
            }

        override fun close() {
            runCatching { node?.destroy() }
            runCatching { mesh?.close() }
        }
    }

    private fun stamp(style: RoomStyle, hit: ContactHit, surface: RoomSurface): Mark {
        val span =
            when (style) {
                RoomStyle.JELLY -> .58f
                RoomStyle.CYBER -> .82f
                RoomStyle.PORCELAIN -> .62f
                RoomStyle.OIL -> .50f
                RoomStyle.PAPER -> .46f
            }
        val decal = RoomTrace.conform(surface, hit, span)
        if (decal.faces.isEmpty()) return Mark(hit, clock, style, null, null)
        val paint =
            prints.getOrPut(style) {
                val texture = lib.own(TextureResource.create(roomBrush(style))).apply { toGlobal() }
                lib.paint(texture, BlendingMode.TRANSPARENT).apply {
                    toGlobal()
                    setApplyToneMapping(false)
                }
            }
        // Clip-generated polygons may contain zero area fans, unused vertices or a perfectly
        // flat box. Pack only used faces, clamp tiny UV round-off and pass explicit bounds.
        val coords = ArrayList<Vector3>(decal.faces.size)
        val uv = ArrayList<Vector2>(decal.faces.size)
        val normal = Vector3(hit.normal.x, hit.normal.y, hit.normal.z)
        for (i in decal.faces) {
            val v = decal.vertices[i]
            coords += Vector3(v.p.x, v.p.y, v.p.z)
            uv += Vector2(v.u.coerceIn(0f, 1f), v.v.coerceIn(0f, 1f))
        }
        val bounds =
            BoundingBox(
                center = Vector3(hit.point.x, hit.point.y, hit.point.z),
                halfExtent = Vector3(span, span, span),
            )
        val mesh =
            MeshResource.createWithMeshModel(
                MeshModel(
                    coords,
                    List(coords.size) { it },
                    normals = List(coords.size) { normal },
                    uv0 = uv,
                ),
                bounds = bounds,
                name = "Surface imprint",
            )
        try {
            val node = ModelEntity(mesh, paint)
            val mark = Mark(hit, clock, style, mesh, node)
            root.addChild(node)
            return mark
        } catch (e: Exception) {
            mesh.close()
            throw e
        }
    }

    private fun dot(pos: Point3, size: Float, face: Float, shine: Boolean = false) {
        if (size < .001f) return
        val list = if (shine) glints else trails
        val i = if (shine) b++ else a++
        if (i >= list.size) {
            val node = ModelEntity(lib.plane, if (shine) core else halo)
            node.enabled = false
            list += node
            root.addChild(node)
        }
        val node = list[i]
        node.at(pos.x, pos.y, pos.z).turn(0f, face, 0f).sized(size, size, 1f)
        if (!node.selfEnabled) node.enabled = true
    }

    fun reset() {
        for (m in marks) m.close()
        marks.clear()
        bolts.clear()
        for (n in trails) if (n.selfEnabled) n.enabled = false
        for (n in glints) if (n.selfEnabled) n.enabled = false
        nextAim = -1f
    }

    fun aim(look: RoomStyle, eye: Point3, yaw: Float, pitch: Float) {
        if (clock < nextAim) return
        nextAim = clock + .35f
        bolts += RoomBolt.aim(look, eye, yaw, pitch)
        Chimes.sound(2)
    }

    fun draw(
        surface: RoomSurface,
        look: RoomStyle,
        time: Float,
        dt: Float,
        eye: Point3,
        yaw: Float,
        finger: Point3?,
        charging: Boolean,
        charge: Float,
        cast: Cast?,
        onStrike: (ContactHit) -> Unit,
    ) {
        clock = time
        a = 0
        b = 0
        val priorA = trails.size
        val priorB = glints.size
        if (style != look) {
            core.setBaseColor(0xffffff.ink(1.85f))
            halo.setBaseColor(0xffffff.ink(1.45f))
            style = look
        }
        if (finger != null) {
            val pt = finger.plusV(Point3(0f, if (charging) .041f else .014f, 0f))
            dot(pt, if (charging) .15f + charge * .10f else .048f, yaw, true)
            if (charging)
                for (i in 0..6) {
                    val d = clock * 4f + i * .8976f
                    val r = .032f + .039f * charge
                    dot(
                        pt.plusV(
                            Point3(
                                cos(rad(yaw)) * cos(d) * r,
                                sin(d) * r,
                                -sin(rad(yaw)) * cos(d) * r,
                            )
                        ),
                        .034f,
                        yaw,
                    )
                }
        }
        if (cast != null) bolts += RoomBolt.fromHand(look, cast)
        for (i in bolts.lastIndex downTo 0) {
            val ball = bolts[i]
            val hit = ball.advance(dt, surface)
            val face = degrees(atan2(eye.x - ball.tip.x, eye.z - ball.tip.z))
            val s = ball.strength * smooth((ball.elapsed + .022f) / .11f)
            dot(ball.tip, .26f * s, face, true)
            dot(ball.tip, .135f * s, face)
            ball.history.forEachIndexed { j, p -> dot(p, .076f * s * (1f - j * .103f), face) }
            if (hit != null) {
                if (marks.size >= 8) marks.removeFirst().close()
                val mark =
                    try {
                        stamp(look, hit, surface)
                    } catch (e: Exception) {
                        Log.w("MoodWizard", "Imprint fallback " + e.javaClass.simpleName)
                        Mark(hit, clock, look, null, null)
                    }
                marks.addLast(mark)
                onStrike(hit)
                val d = hit.point.minusV(eye).unitV()
                Chimes.impact(look, d.x * cos(rad(yaw)) - d.z * sin(rad(yaw)))
                Log.i("MoodWizard", "Room impact style=" + look + " stamp=" + (mark.node != null))
            }
            if (ball.finished) bolts.removeAt(i)
        }
        for (i in marks.lastIndex downTo 0) {
            val m = marks[i]
            val t = clock - m.born
            if (t > m.life) {
                marks.removeAt(i).close()
                continue
            }
            val fade = smooth(t / .18f) * smooth((m.life - t) / min(1f, m.life * .65f))
            val n = m.hit.normal
            val p = m.hit.point
            val centre = p.plusV(n.timesV(.013f))
            if (t < .23f || t > m.life - 1.1f) m.alpha?.opacity = fade
            if (t >= 1.14f) continue
            val right =
                (if (abs(n.y) > .87f) Point3(0f, 0f, -1f) else Point3(0f, 1f, 0f)).crossV(n).unitV()
            val up = n.crossV(right)
            val face = degrees(atan2(eye.x - p.x, eye.z - p.z))
            val f = 1f - smooth(t / 1.14f)
            dot(centre, .28f * f * f, face, true)
            for (j in 0..17) {
                val phase = j * .349066f
                val radius =
                    when (look) {
                        RoomStyle.JELLY -> .40f * (1f - (1f - t).pow(2))
                        RoomStyle.CYBER -> (.16f + .20f * t) / max(abs(cos(phase)), abs(sin(phase)))
                        RoomStyle.PAPER -> (.17f + .048f * sin(6f * phase)) * smooth(t / .45f)
                        RoomStyle.OIL -> .29f * t * (1f + .47f * cos(5f * phase))
                        RoomStyle.PORCELAIN -> .22f * sqrt(t)
                    }
                val h =
                    when (look) {
                        RoomStyle.JELLY -> .046f * abs(sin(t * 7.1f)) * f
                        RoomStyle.PAPER -> .14f * max(0f, sin(t * 3.3f))
                        else -> .024f * f * (1f + cos(phase * 7f))
                    }
                val pt =
                    centre
                        .plusV(right.timesV(radius * cos(phase)))
                        .plusV(up.timesV(radius * sin(phase)))
                        .plusV(n.timesV(h))
                dot(pt, (.04f + .045f * abs(cos(5f * phase + time * 3f))) * f, face, j % 3 == 0)
            }
        }
        for (i in a until priorA) if (trails[i].selfEnabled) trails[i].enabled = false
        for (i in b until priorB) if (glints[i].selfEnabled) glints[i].enabled = false
    }

    override fun close() {
        reset()
        runCatching { root.destroy() }
        lib.dispose()
        prints.clear()
        trails.clear()
        glints.clear()
    }
}
