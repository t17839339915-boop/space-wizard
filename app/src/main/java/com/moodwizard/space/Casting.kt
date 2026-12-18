package com.moodwizard.space

import kotlin.math.*

/** Captured at release. Velocity is in the fixed gesture frame, positions in local Stage metres. */
internal data class Cast(
    val start: Point3,
    val velocity: Point3,
    val charge: Float,
    val yaw: Float,
    val effect: Int,
    val created: Long,
)

internal class Comet(val cast: Cast, private val eyeAtRelease: Point3 = cast.start) {
    // The trajectory is never evicted to make room for a newer throw.
    var residues: List<Point3> = emptyList()
        private set

    val tail
        get() = if (landed == null) path else residues

    val body
        get() = 1f - smooth(burst / .27f)

    val tailLight
        get() = 1f - smooth(burst / .20f)

    val complete
        get() = burst >= .88f

    val path = ArrayDeque<Point3>()
    var pos = cast.start
    var flight = 0f
    var landed: Point3? = null
    var burst = 0f
    val size = (if (cast.effect == 1) .15f else .092f) * (.64f + .67f * cast.charge)
    private val theta = cast.yaw * .01745329252f
    private val side = (cast.velocity.x * 1.23f).coerceIn(-2.7f, 2.7f)
    private val forward =
        (.98f + cast.charge * .7f - cast.velocity.z * 1.28f).coerceIn(1.05f, 4.65f)
    private val dx = side * cos(theta) - forward * sin(theta)
    private val dz = -side * sin(theta) - forward * cos(theta)
    private var vy = (.65f + cast.velocity.y * 1.15f + .66f * cast.charge).coerceIn(.28f, 2.68f)
    private var since = 0f

    fun step(
        dt: Float,
        field: ContactField,
        virtual: Boolean,
        water: Float,
        bed: LandingSurface? = null,
    ) {
        if (landed != null) {
            burst += dt
            if (burst >= .20f) residues = emptyList()
            return
        }
        since += dt
        if (since >= .021f) {
            since = 0f
            path.addFirst(pos)
            if (path.size > 10) path.removeLast()
        }
        flight += dt
        val drift =
            if (virtual && bed != null) bed.travel(pos.x, pos.z, eyeAtRelease, dx, dz) else 1f
        val p =
            Point3(
                pos.x + dx * dt * drift,
                pos.y + vy * dt - 2.65f * dt * dt,
                pos.z + dz * dt * drift,
            )
        vy -= 5.3f * dt
        val contact =
            if (virtual) virtualContact(pos, p, water, bed)
            else
                field.hit(pos, p)?.point
                    ?: if (p.y <= field.floorY) p.copy(y = field.floorY) else null
        pos = contact ?: p
        if (contact != null) {
            pos = contact.copy(y = contact.y + .012f)
            landed = pos
            residues = path.toList()
            path.clear()
        }
    }
}

/** GestureGate spaces launches by at least 390ms. Keep every live arc and afterglow. */
internal class Volley {
    private val active = ArrayDeque<Comet>(8)
    val shots: List<Comet>
        get() = active

    fun advance(
        cast: Cast?,
        eye: Point3,
        dt: Float,
        field: ContactField,
        virtual: Boolean,
        floor: Float,
        surface: LandingSurface?,
    ) {
        if (cast != null) active.addLast(Comet(cast, eye))
        for (i in active.lastIndex downTo 0) {
            val orb = active[i]
            orb.step(dt, field, virtual, floor, surface)
            if (orb.complete) active.removeAt(i)
        }
    }
}

/** Smoothly introduce particles at a consistent angular height, even when looking up. */
internal object FallEnvelope {
    fun height(x: Float, z: Float): Float {
        val range = hypot(x, z)
        return .32f + range * .365f
    }

    fun reveal(gap: Float) = smooth((gap - .012f) / .24f)

    fun tail(request: Float, gap: Float) =
        min(request, max(0f, (gap - .024f) * 1.02f)) * reveal(gap)
}
