package com.moodwizard.space

import kotlin.math.*

/** Sensor pre-processing only. No pose is saved or replayed as a synthetic release. */
internal class HandSignal {
    private var offset: Point3? = null
    private var lastGood = -1L
    private var lastKnuckle = -1L
    private var lastDirection = 0f
    private var pivot: Point3? = null

    val heading
        get() = lastDirection

    val origin
        get() = pivot

    private fun Point3.valid() = x.isFinite() && y.isFinite() && z.isFinite()

    private fun distance(a: Point3, b: Point3) =
        sqrt((a.x - b.x).pow(2) + (a.y - b.y).pow(2) + (a.z - b.z).pow(2))

    /**
     * The proximal joint is stable when fingers open. It contributes wrist motion without treating
     * opening the index finger during a pinch as the forward part of a throw.
     */
    fun motion(palm: Point3?, knuckle: Point3?, now: Long): Point3? {
        if (palm == null || !palm.valid()) return null
        if (knuckle != null && knuckle.valid() && distance(knuckle, palm) in .009f..0.115f) {
            val o = Point3(knuckle.x - palm.x, knuckle.y - palm.y, knuckle.z - palm.z)
            val old = offset
            val weight =
                if (old == null || now - lastKnuckle > 100) 1f
                else (1 - exp(-(now - lastKnuckle).coerceAtLeast(1) * .067f))
            offset =
                if (old == null) o
                else
                    Point3(
                        old.x + (o.x - old.x) * weight,
                        old.y + (o.y - old.y) * weight,
                        old.z + (o.z - old.z) * weight,
                    )
            lastKnuckle = now
        } else if (now - lastKnuckle > 110) offset = null
        val o = offset ?: return palm
        return Point3(palm.x + o.x * .42f, palm.y + o.y * .42f, palm.z + o.z * .42f)
    }

    /**
     * Short interruptions keep the same reference. Reacquiring in a rotated frame resets the stroke
     * rather than injecting a large directional delta.
     */
    fun orient(now: Long, tracked: Boolean, eye: Point3, yaw: Float): Boolean {
        val old = pivot
        val gap = now - lastGood
        if (!tracked) {
            if (gap > 110) {
                pivot = null
                offset = null
            }
            return false
        }
        lastGood = now
        val turn = abs((lastDirection - yaw + 540f) % 360f - 180f)
        val reset =
            old == null ||
                gap > 110 ||
                turn > 25f ||
                (old.x - eye.x).pow(2) + (old.z - eye.z).pow(2) > .1225f ||
                abs(old.y - eye.y) > .22f
        if (reset) {
            pivot = eye
            lastDirection = yaw
            return old != null
        }
        return false
    }

    /**
     * Use the SDK confidence as the primary signal. When finger geometry is available, reinforce a
     * soft pinch or a clear release. Explicit camera sampling keeps the old gate.
     */
    fun squeeze(value: Float?, index: Point3?, thumb: Point3?, arming: Boolean): Float {
        val sdk = value?.takeIf { it.isFinite() && it in 0f..1f }
        val width =
            if (index != null && thumb != null && index.valid() && thumb.valid())
                distance(index, thumb)
            else Float.NaN
        if (arming)
            return sdk
                ?: if (width in .002f..0.22f) ((.053f - width) / .038f).coerceIn(0f, 1f)
                else Float.NaN
        if (width !in .002f..0.22f) return sdk ?: Float.NaN
        val geometric = ((.055f - width) / .036f).coerceIn(0f, 1f)
        if (sdk == null) return geometric
        // Preserve decisive sensor endpoints. During the release the SDK and skeleton can
        // be a few frames apart, so never wait for both to reach exactly zero.
        if (sdk >= .85f || sdk <= .15f) return sdk
        return when {
            width <= .024f -> max(sdk, geometric * .88f)
            width >= .050f -> min(sdk, geometric + .12f)
            else -> .74f * sdk + .26f * geometric
        }
    }
}
