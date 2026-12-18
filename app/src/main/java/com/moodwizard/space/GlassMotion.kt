package com.moodwizard.space

import kotlin.math.*

/**
 * Head orientation, residual translation relative to the following panel, and an independent,
 * slower response for light returning through the inner glass surface.
 */
internal class GlassMotion {
    var x = 0f
        private set

    var y = 0f
        private set

    var roll = 0f
        private set

    var delayedX = 0f
        private set

    var delayedY = 0f
        private set

    var elapsed = 0f
        private set

    var handX = 0f
        private set

    var handY = 0f
        private set

    var handEnergy = 0f
        private set

    private var started = false

    fun update(
        dt: Float,
        yaw: Float,
        pitch: Float,
        bank: Float,
        shift: Point3,
        hand: Point3?,
        charge: Float,
    ) {
        val step = dt.coerceIn(0f, .05f)
        val quick = if (started) 1f - exp(-step * 19f) else 1f
        val slow = if (started) 1f - exp(-step * 6.5f) else 1f
        elapsed += step
        val parallax = (1.44f + shift.z).coerceIn(1.10f, 1.80f)
        val tx = (yaw / 24f - 3.3f * shift.x / parallax).coerceIn(-1.2f, 1.2f)
        val ty = (pitch / 31f + 3.0f * shift.y / parallax).coerceIn(-1.12f, 1.12f)
        x += (tx - x) * quick
        y += (ty - y) * quick
        roll += (bank.coerceIn(-.65f, .65f) - roll) * quick
        delayedX += (x - delayedX) * slow
        delayedY += (y - delayedY) * slow
        val visible = hand != null && hand.z in .12f..1.66f
        if (visible) {
            val s = 2.1f / (hand.z + .4f)
            val a = if (handEnergy < .005f) 1f else quick
            handX += ((hand.x * s).coerceIn(-1.3f, 1.3f) - handX) * a
            handY += ((-hand.y * s).coerceIn(-.9f, .9f) - handY) * a
        }
        val power = if (visible) .29f + .71f * charge.coerceIn(0f, 1f) else 0f
        handEnergy += (power - handEnergy) * quick
        started = true
    }

    fun reset() {
        started = false
        handEnergy = 0f
    }
}
