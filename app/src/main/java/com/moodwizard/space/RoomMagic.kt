package com.moodwizard.space

import kotlin.math.*

internal enum class WizardRoute {
    HOME,
    EXPLORE,
    ROOM,
}

internal enum class RoomPhase {
    EMPTY,
    SCANNING,
    PREPARING,
    ACTIVE,
    ORIGINAL,
}

internal enum class RoomStyle(val label: String, val rgb: Int, val trace: Int) {
    JELLY("果冻", 0xff757f, 0xfff2b3),
    OIL("油画", 0x3075ff, 0xffb433),
    CYBER("科技朋克", 0x16ddff, 0xff892a),
    PORCELAIN("青花瓷", 0x154497, 0x6dbdff),
    PAPER("纸雕", 0xfc783d, 0xffe395);

    fun next() = entries[(ordinal + 1) % entries.size]
}

internal fun Point3.plusV(q: Point3) = Point3(x + q.x, y + q.y, z + q.z)

internal fun Point3.minusV(q: Point3) = Point3(x - q.x, y - q.y, z - q.z)

internal fun Point3.timesV(s: Float) = Point3(x * s, y * s, z * s)

internal fun Point3.dotV(q: Point3) = x * q.x + y * q.y + z * q.z

internal fun Point3.crossV(q: Point3) =
    Point3(y * q.z - z * q.y, z * q.x - x * q.z, x * q.y - y * q.x)

internal fun Point3.unitV(): Point3 = timesV(1f / sqrt(dotV(this)).coerceAtLeast(.000001f))

internal fun gazeRay(yaw: Float, pitch: Float): Point3 {
    val c = cos(rad(pitch))
    return Point3(-sin(rad(yaw)) * c, sin(rad(pitch)), -cos(rad(yaw)) * c)
}

/** A short luminous flight that uses the scanned triangles, including upright walls. */
internal class RoomBolt(
    val style: RoomStyle,
    start: Point3,
    private val velocity: Point3,
    private val gravity: Float,
) {
    var tip = start
        private set

    val history = ArrayDeque<Point3>(10)
    var elapsed = 0f
        private set

    var finished = false
        private set

    private var lastTrail = -1f
    val strength
        get() = 1f - smooth((elapsed - 1.38f) / .45f)

    fun advance(dt: Float, mesh: RoomSurface): ContactHit? {
        if (finished) return null
        val before = elapsed
        elapsed += dt
        if (elapsed - lastTrail > .021f) {
            history.addFirst(tip)
            if (history.size > 9) history.removeLast()
            lastTrail = elapsed
        }
        val next =
            tip.plusV(velocity.timesV(dt))
                .plusV(Point3(0f, -gravity * (before + .5f * dt) * dt, 0f))
        val hit = mesh.hit(tip, next)
        tip = hit?.point ?: next
        finished = hit != null || elapsed >= 1.83f
        return hit
    }

    companion object {
        fun aim(style: RoomStyle, eye: Point3, yaw: Float, pitch: Float): RoomBolt {
            val ray = gazeRay(yaw, pitch)
            return RoomBolt(style, eye.plusV(ray.timesV(.19f)), ray.timesV(5.6f), 0f)
        }

        fun fromHand(style: RoomStyle, cast: Cast): RoomBolt {
            val v = cast.velocity
            val side = (v.x * 1.25f).coerceIn(-3.25f, 3.25f)
            val forward = (1.62f + cast.charge * .9f - v.z * 1.42f).coerceIn(1.65f, 5.6f)
            val lateral = Point3(cos(rad(cast.yaw)), 0f, -sin(rad(cast.yaw)))
            val lift = (.45f + 1.25f * v.y).coerceIn(-2.9f, 3.3f)
            val velocity =
                gazeRay(cast.yaw, 0f)
                    .timesV(forward)
                    .plusV(lateral.timesV(side))
                    .plusV(Point3(0f, lift, 0f))
            return RoomBolt(style, cast.start, velocity, 2.7f)
        }
    }
}

/** Time in seconds. Changing the selected surface never restarts the sensor. */
internal class RoomReveal {
    var amount = 0f
        private set

    var clock = 0f
        private set

    var style = RoomStyle.JELLY
        private set

    fun reset(to: RoomStyle) {
        amount = 0f
        style = to
        change = 1f
        clock = 0f
    }

    var change = 1f
        private set

    val visible
        get() = amount >= .999f && change >= .999f

    val progress
        get() = min(amount, change)

    fun tick(dt: Float, active: Boolean, target: RoomStyle) {
        val step = dt.coerceIn(0f, .05f)
        clock += step
        if (!active) {
            amount = max(0f, amount - step / .52f)
            if (amount <= 0f) {
                style = target
                change = 1f
            }
            return
        }
        if (style != target) {
            style = target
            change = if (amount > .35f) 0f else 1f
        }
        change = min(1f, change + step / .95f)
        amount = min(1f, amount + step / (if (clock < 1.87f) 1.80f else .91f))
    }
}
