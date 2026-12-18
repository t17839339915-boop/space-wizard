package com.moodwizard.space

import kotlin.math.*
import kotlin.random.Random

private val diameters = floatArrayOf(.081f, .269f, .076f, .088f, .082f, .104f)
private val speeds = floatArrayOf(.54f, 1.68f, 2.2f, .39f, .46f, .365f)
private val weights = floatArrayOf(.20f, .7f, 1.38f, .036f, .05f, .027f)

// Stretch only the rain's natural flight by 50%. For the same path p(t * s),
// all launch velocities scale by s and gravitational acceleration scales by s².
private const val RAIN_TEMPO = 2f / 3f

internal class Drop(val id: Int) {
    var pos = Point3(0f, 0f, 0f)
    var mark: Point3? = null
    var velocity = 0f
    var vx = 0f
    var vz = 0f
    var age = -1f
    var after = 0f
    var bounces = 0
    var twinkle = 0f
    var diameter = 0f
    var angle = 0f
    var roll = 0f
    var phase = 0f
    var deflected = 0f
    var color = 0
    val end
        get() = if (bounces > 0) (1 - after / .84f).coerceIn(0f, 1f) else 1f
}

/**
 * Spawn around the headset but integrate in fixed Stage coordinates. Moving your head cannot slide
 * a previous impact across a real table. The hit point is the bottom of a drop.
 */
internal class Weather(seed: Int = 899) {
    private val rnd = Random(seed)
    val drops = List(120) { Drop(it) }
    private var previousKind = -1
    private var previousSky = false
    private var round = 0
    var surfaceHit = false
        private set

    private fun spawn(
        d: Drop,
        eye: Point3,
        kind: Int,
        floor: Float,
        initial: Boolean,
        sky: Boolean,
        field: ContactField,
        bed: LandingSurface?,
    ) {
        val ring = d.id % 5
        val a =
            d.id * 2.399963f +
                (if (initial) 0f else rnd.nextFloat() * .26f) +
                rnd.nextFloat() * .14f
        val r =
            when (ring) {
                0 -> .73f + .42f * rnd.nextFloat()
                1 -> 1.24f + .55f * rnd.nextFloat()
                else -> 1.83f + 1.52f * rnd.nextFloat()
            }
        val radius = if (sky && bed != null) min(r, bed.clearRadius - .16f) else r
        val x = eye.x + sin(a) * radius
        val z = eye.z - cos(a) * radius
        // Give each drop a little extra height for its fade-in.
        val high = eye.y + FallEnvelope.height(x - eye.x, z - eye.z) + .10f + rnd.nextFloat() * .24f
        val surface =
            if (!sky && initial && field.surfaceCount > 0)
                field.hit(Point3(x, high, z), Point3(x, floor - .5f, z))?.height ?: floor
            else if (sky && initial) bed?.worldY(x, z, floor) ?: floor else floor
        val fraction = if (initial) rnd.nextFloat() * .97f else 0f
        d.pos = Point3(x, high - (high - surface) * fraction, z)
        d.age = if (initial) 1f else 0f
        d.bounces = 0
        d.mark = null
        d.after = 0f
        d.angle = a
        d.velocity = -speeds[kind] * (.8f + .46f * rnd.nextFloat()) - weights[kind] * fraction
        d.phase = 6.283185f * rnd.nextFloat()
        d.roll = 360f * rnd.nextFloat()
        d.diameter =
            diameters[kind] * (.62f + rnd.nextFloat() * .79f) * (if (ring == 0) .57f else 1f)
        // Start near the crown and send the fall gently outwards, with six distinct profiles.
        val push = if (kind == 1) .30f else .045f + rnd.nextFloat() * .06f
        val cross = if (kind == 1) 1.47f else .027f * sin(d.phase)
        d.vx = sin(a) * push + cos(a) * cross
        d.vz = -cos(a) * push + sin(a) * cross
        if (kind == 2) {
            d.velocity *= RAIN_TEMPO
            d.vx *= RAIN_TEMPO
            d.vz *= RAIN_TEMPO
        }
        d.deflected = 0f
        d.color = (d.id + round++) % 5
        d.twinkle = 0f
    }

    fun advance(
        dt: Float,
        eye: Point3,
        kind: Int,
        field: ContactField,
        sky: Boolean,
        water: Float,
        finger: Point3?,
        count: Int,
        heading: Float = 0f,
        bed: LandingSurface? = null,
        pitch: Float = 0f,
    ) {
        val reset = previousKind != kind
        val transfer = previousSky != sky
        previousKind = kind
        previousSky = sky
        val floor = if (sky) water else field.floorY
        if (field.surfaceCount == 0) surfaceHit = false
        for (d in drops) {
            // A lower quality target stops spawning new drops. Let all visible ones finish.
            if (d.id >= count && (reset || d.age < 0f || d.after >= .84f)) {
                d.age = -1f
                continue
            }
            // Keep the original landing through a portal switch. If its support
            // vanished (e.g. a real desk), resume from there instead of popping overhead.
            if (transfer && d.mark != null && d.after < .55f) {
                val target = if (sky) bed?.worldY(d.pos.x, d.pos.z, floor) ?: floor else floor
                if (d.mark!!.y > target + .06f) {
                    d.bounces = 0
                    d.mark = null
                    d.velocity = min(d.velocity, -.35f)
                    d.after = 0f
                }
            }
            val fresh = d.age < 0f
            d.twinkle = max(0f, d.twinkle - dt)
            if (fresh || reset || d.after >= .84f) {
                spawn(d, eye, kind, floor, fresh || reset, sky, field, bed)
                if (transfer && !reset && fresh) d.age = 0f
            }
            d.age += dt
            if (d.bounces > 0) d.after += dt * if (kind == 2) (1.65f + .32f * (d.id % 5)) else 1f
            if (d.bounces >= 2) {
                if (sky && bed != null) {
                    d.pos = d.pos.copy(y = bed.worldY(d.pos.x, d.pos.z, floor) + .002f)
                    d.mark = d.pos
                }
                continue
            }
            // After repeated hand deflections, accelerate gently instead of recycling mid-air.
            if (d.age > 14f) d.velocity = min(d.velocity, -.62f)
            val old = d.pos
            d.deflected = max(0f, d.deflected - dt)
            if (d.bounces == 0 && d.age <= 14f && d.deflected <= 0f && finger != null) {
                val dx = old.x - finger.x
                val dy = old.y - finger.y
                val dz = old.z - finger.z
                if (dx * dx + dy * dy + dz * dz < .042f) {
                    d.velocity = .82f
                    d.deflected = .57f
                    d.vx = sin(d.angle) * .64f
                    d.vz = -cos(d.angle) * .64f
                }
            }
            val drift =
                if (d.bounces != 0) 0f
                else
                    when (kind) {
                        3 -> .24f * cos(d.age * 1.42f + d.phase)
                        4 -> .41f * sin(d.age * 2.6f + d.phase)
                        5 -> .46f * sin(d.age * 2.4f + d.phase)
                        else -> 0f
                    }
            val g =
                when {
                    d.bounces > 0 || d.deflected > 0 -> 4.4f
                    kind == 2 -> weights[kind] * RAIN_TEMPO * RAIN_TEMPO
                    else -> weights[kind]
                }
            val lift = if (kind == 5 && d.bounces == 0) .41f * sin(4 * d.age + d.phase) else 0f
            val dx = d.vx + drift * cos(d.angle)
            val dz = d.vz + drift * sin(d.angle)
            val drag = if (sky && bed != null) bed.travel(old.x, old.z, eye, dx, dz) else 1f
            val next =
                Point3(
                    old.x + dx * drag * dt,
                    old.y + (d.velocity + lift - .5f * g * dt) * dt,
                    old.z + dz * drag * dt,
                )
            d.velocity -= g * dt
            d.roll += dt * (if (d.bounces == 0) 22f else 138f)
            val hit =
                if (sky) {
                    virtualContact(old, next, floor, bed)?.let {
                        ContactHit(it, Point3(0f, 1f, 0f), "water")
                    }
                } else
                    field.hit(old, next)
                        ?: if (next.y <= floor) {
                            ContactHit(next.copy(y = floor), Point3(0f, 1f, 0f), "ground")
                        } else null
            if (hit == null) {
                d.pos = next
                continue
            }
            if (!sky && hit.kind != "ground" && hit.kind != "floor") surfaceHit = true
            d.pos = hit.point.copy(y = hit.height + .002f)
            if (d.mark == null) d.mark = d.pos
            if (d.bounces == 0 && (kind == 0 || kind == 1 || kind == 5)) {
                d.bounces = 1
                d.velocity = minOf(.94f, .31f - .39f * d.velocity)
                d.vx = d.vx * .23f + hit.normal.x * .5f
                d.vz = d.vz * .23f + hit.normal.z * .5f
            } else {
                d.bounces = 2
                d.velocity = 0f
            }
        }
        if (kind == 0 || kind == 1 || kind == 5) exchange(count, kind)
        if (count >= 48 && abs(pitch) < 52f)
            sustain(count, eye, heading, kind, sky, floor, field, bed)
    }

    /**
     * Fast meteors can all cross the horizon before the next wave arrives. Reuse only off-screen,
     * airborne slots. Contacts and visible paths stay world-locked.
     */
    private fun sustain(
        count: Int,
        eye: Point3,
        heading: Float,
        kind: Int,
        sky: Boolean,
        floor: Float,
        field: ContactField,
        bed: LandingSurface?,
    ) {
        val a = rad(heading)
        val sinA = sin(a)
        val cosA = cos(a)
        var visible = 0
        for (i in 0 until count) {
            val d = drops[i]
            if (d.mark != null || d.velocity >= 0f) continue
            val x = d.pos.x - eye.x
            val z = d.pos.z - eye.z
            val depth = -x * sinA - z * cosA
            if (depth < .68f || abs(x * cosA - z * sinA) > depth * .79f) continue
            val dy = d.pos.y - eye.y
            if (dy > FallEnvelope.height(x, z) - d.diameter - .12f || dy < -.41f * depth) continue
            if (++visible >= 4) return
        }
        for (i in count - 1 downTo 0) {
            val d = drops[i]
            val x = d.pos.x - eye.x
            val z = d.pos.z - eye.z
            if (d.mark != null || d.deflected > 0f || x * sinA + z * cosA < .25f) continue
            val r = 1.86f + rnd.nextFloat() * .92f
            val theta = -a + (visible - 1.5f) * .28f + rnd.nextFloat() * .095f
            val px = sin(theta) * r
            val pz = -cos(theta) * r
            val origin = Point3(eye.x + px, eye.y + .12f + rnd.nextFloat() * .14f, eye.z + pz)
            if (
                !sky &&
                    field.surfaceCount > 0 &&
                    field.hit(origin.copy(y = origin.y + 1.1f), origin) != null
            )
                continue
            spawn(d, eye, kind, floor, false, sky, field, bed)
            d.pos = origin
            d.age = if (visible == 0) .22f else .055f
            d.angle = theta
            val cross = if (kind == 1) 1.36f else 0f
            val push = if (kind == 2) .09f * RAIN_TEMPO else .09f
            d.vx = push * sin(theta) + cross * cos(theta)
            d.vz = -push * cos(theta) + cross * sin(theta)
            if (++visible == 4) return
        }
    }

    // Bounded pool. A cheap axis pass rejects distant pairs before solving the impulse.
    private fun exchange(count: Int, kind: Int) {
        for (i in 0 until count) {
            val a = drops[i]
            if (a.bounces != 0 || a.twinkle > 0) continue
            for (j in 0 until i) {
                val b = drops[j]
                if (b.bounces != 0 || b.twinkle > 0) continue
                val r = (a.diameter + b.diameter) * (if (kind == 1) .195f else .48f)
                val x = a.pos.x - b.pos.x
                if (abs(x) > r) continue
                val y = a.pos.y - b.pos.y
                if (abs(y) > r) continue
                val z = a.pos.z - b.pos.z
                val l = x * x + y * y + z * z
                if (l >= r * r || l < .0000001f) continue
                val closing = (a.vx - b.vx) * x + (a.velocity - b.velocity) * y + (a.vz - b.vz) * z
                if (closing >= 0) continue
                val impulse = -.86f * closing / l
                a.vx += impulse * x
                b.vx -= impulse * x
                a.velocity += impulse * y
                b.velocity -= impulse * y
                a.vz += impulse * z
                b.vz -= impulse * z
                a.twinkle = .24f
                b.twinkle = .24f
                a.roll += 14f
                b.roll -= 14f
                break
            }
        }
    }
}
