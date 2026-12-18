package com.moodwizard.space

import kotlin.math.*

/**
 * The desktop shader uses 1.39*smooth(t)-.17 as a fraction of the half diagonal. Continue the open
 * curve behind the wearer instead of clipping it at the screen edge.
 */
internal class Portal {
    enum class Source {
        REAL,
        PORTAL,
        VIRTUAL,
    }

    /**
     * The virtual scene stays in the same renderer. These are aperture coverage states, not
     * different scene hierarchies.
     */
    val source: Source
        get() =
            when {
                complete -> if (requested) Source.VIRTUAL else Source.REAL
                angle <= .003f -> if (outward) Source.REAL else Source.VIRTUAL
                angle >= PI.toFloat() - .003f -> if (outward) Source.VIRTUAL else Source.REAL
                else -> Source.PORTAL
            }

    val rimOpacity: Float
        get() = if (outward) brightness * .48f else 0f

    val portalVisible
        get() = source != Source.REAL

    val wholeSphere
        get() = source == Source.VIRTUAL

    val meshAngle
        get() = if (wholeSphere) PI.toFloat() else angle

    val fromPole
        get() = wholeSphere || outward

    // Solid angle of the visible virtual cap. Also drives the fallback sky fade.
    val virtualFraction: Float
        get() =
            when (source) {
                Source.VIRTUAL -> 1f
                Source.REAL -> 0f
                Source.PORTAL -> {
                    val inside = .5f - .5f * cos(angle)
                    if (outward) inside else 1f - inside
                }
            }

    var origin = 0f
        private set

    var tilt = 0f
        private set

    var outward = true
        private set

    var phase = 0f
        private set

    private var requested = false
    var complete = true
        private set

    val weight
        get() = if (outward) smooth(phase) else 1f - smooth(phase)

    val angle
        get() = radius(phase)

    val strength
        get() = FloatArray(32) { at(it * 11.25f) }

    val brightness: Float
        get() {
            if (source != Source.PORTAL) return 0f
            val start = smooth((angle - .003f) / .30f)
            val end = smooth((PI.toFloat() - .003f - angle) / .43f)
            return 4f * weight * (1f - weight) * start * end
        }

    fun tick(sky: Boolean, yaw: Float, dt: Float, pitch: Float = 0f) {
        if (complete && requested == sky) return
        if (complete) {
            origin = yaw
            tilt = pitch.coerceIn(-76f, 76f)
            outward = sky
            phase = 0f
            complete = false
        }
        requested = sky
        val direction = if (outward == sky) 1f else -1f
        phase = (phase + direction * dt / 1.13f).coerceIn(0f, 1f)
        complete = if (direction > 0) phase >= 1f else phase <= 0f
    }

    fun at(bearing: Float, pitch: Float = 0f): Float {
        if (source != Source.PORTAL) return virtualFraction
        val distance =
            acos(
                (cos(rad(bearing + origin)) * cos(rad(tilt)) * cos(rad(pitch)) +
                        sin(rad(tilt)) * sin(rad(pitch)))
                    .coerceIn(-1f, 1f)
            )
        val a = smooth(.5f + (angle - distance) / .30f) * smooth((angle - .003f) / .15f)
        val eased = 1f - (1f - a) * smooth((PI.toFloat() - .003f - angle) / .15f)
        return if (outward) eased else 1f - eased
    }

    companion object {
        fun radius(time: Float): Float {
            val p = smooth(time)
            val edge = 1.39f * p - .17f
            val rear = ((p - .715f) / .285f).coerceIn(0f, 1f)
            return atan(max(0f, edge) * 1.32f) + rear * rear * (PI.toFloat() - atan(1.22f * 1.32f))
        }

        fun corrugation(theta: Float, time: Float, glow: Float): Float =
            .016f * glow * (sin(9 * theta + time * 2.9f) + .35f * sin(17 * theta - time * 2f))
    }
}
