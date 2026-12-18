package com.moodwizard.space

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Metres in a head-relative frame frozen for the whole gesture; forward is -Z. */
data class Point3(val x: Float, val y: Float, val z: Float)

enum class Cue {
    NONE,
    ENTER,
    EXIT,
    CAPTURE,
    CHANGE,
    THROW,
}

/**
 * Advance once per fresh hand sample, on one thread. Times are monotonic milliseconds. UI locks,
 * sustained tracking loss and mode changes cancel intent. A THROW's launch parameters remain
 * readable until the next THROW or reset.
 */
class GestureGate {
    private data class Sample(val t: Long, val p: Point3)

    private val wave = ArrayDeque<Sample>()
    private val flick = ArrayDeque<Sample>()
    private var previous: Long? = null
    private var lastMode = false
    private var lastArmed = false
    private var lockedUntil = Long.MIN_VALUE
    private var lastRight: Point3? = null
    private var lastLeft: Point3? = null
    private var closeAt: Long? = null
    private var closeWidth = 0f
    private var closeLatched = false
    private var prepareAt: Long? = null
    private var openingFrom: Pair<Point3, Point3>? = null
    private var openingAt = 0L
    private var crossedMidpoint = false
    private var spreadAt: Long? = null
    private var openAt: Long? = null
    private var pinchingFrom: Sample? = null
    private var releasingAt: Long? = null
    private var captured = false

    val waitingToOpen: Boolean
        get() = openingFrom != null

    var charging: Boolean = false
        private set

    var charge: Float = 0f
        private set

    var launchVelocity = Point3(0f, 0f, 0f)
        private set

    var launchCharge: Float = 0f
        private set

    private fun Point3.valid() = x.isFinite() && y.isFinite() && z.isFinite()

    private fun Point3.distance(other: Point3): Float {
        val a = x - other.x
        val b = y - other.y
        val c = z - other.z
        return sqrt(a * a + b * b + c * c)
    }

    // Hands often vanish for one sample when the thumb occludes PALM. A short
    // interruption can preserve the path, never an armed camera or a release.
    private var gapSince: Long? = null
    private var lastValidTime: Long? = null
    private var lastPinchTime: Long? = null
    private val leftHistory = ArrayDeque<Sample>()
    private var released: Sample? = null
    private var releasePower = 0f

    private fun clearRight() {
        wave.clear()
        flick.clear()
        openAt = null
        pinchingFrom = null
        releasingAt = null
        released = null
        lastPinchTime = null
        releasePower = 0f
        charging = false
        charge = 0f
    }

    private fun clearExit() {
        prepareAt = null
        openingFrom = null
        spreadAt = null
        crossedMidpoint = false
    }

    private fun breakContact() {
        closeAt = null
        lastRight = null
        lastLeft = null
        gapSince = null
        lastValidTime = null
        leftHistory.clear()
        clearExit()
        clearRight()
    }

    /** Explicit clicks and camera prompts always have priority over gestures. */
    fun lock(timeMs: Long, durationMs: Long = 480L) {
        lockedUntil = max(lockedUntil, timeMs + durationMs.coerceAtLeast(0L))
        breakContact()
    }

    fun reset() {
        breakContact()
        previous = null
        lastMode = false
        lastArmed = false
        captured = false
        closeLatched = false
        lockedUntil = Long.MIN_VALUE
        launchCharge = 0f
        launchVelocity = Point3(0f, 0f, 0f)
    }

    fun update(
        timeMs: Long,
        left: Point3?,
        right: Point3?,
        pinch: Float,
        armed: Boolean,
        immersed: Boolean,
    ): Cue {
        val oldTime = previous
        if (oldTime != null && timeMs < oldTime) reset()
        if (oldTime != null && timeMs - oldTime > 155L) breakContact()
        if (lastMode != immersed) {
            lock(timeMs, if (immersed) 1050L else 910L)
            closeLatched = !immersed
        }
        if (lastArmed != armed) {
            clearRight()
            captured = false
        }
        previous = timeMs
        lastMode = immersed
        lastArmed = armed
        if (timeMs < lockedUntil) return Cue.NONE

        val age = lastValidTime?.let { timeMs - it } ?: 0L
        if (right == null || !right.valid()) {
            clearExit()
            closeAt = null
            charging = false
            charge = 0f
            if (gapSince == null) gapSince = timeMs
            if (armed || age > 110L || released != null || releasingAt != null) breakContact()
            return Cue.NONE
        }
        if (timeMs == oldTime) return Cue.NONE
        if (gapSince != null) {
            if (age > 110L || armed || (pinchingFrom != null && !(pinch >= .56f))) {
                breakContact()
            }
            gapSince = null
        }
        val leftOK = left?.takeIf { it.valid() }
        val jump = min(.157f, .030f + .005f * age)
        if (lastRight?.let { it.distance(right) > jump } == true) breakContact()
        if (leftOK != null && lastLeft?.let { it.distance(leftOK) > jump } == true) {
            clearExit()
            closeAt = null
            leftHistory.clear()
        }
        lastValidTime = timeMs
        lastRight = right
        lastLeft = leftOK

        // An idle left hand (on a table, in view, beside the face) does not gate
        // the right. A close pair or a coordinated two-hand sweep still wins.
        val span = leftOK?.distance(right)
        if (span != null && span > .19f) closeLatched = false
        val pair =
            leftOK != null &&
                right.z in -1.12f..-0.135f &&
                leftOK.z in -1.12f..-0.135f &&
                min(leftOK.y, right.y) >= -.63f &&
                abs(leftOK.y - right.y) <= .19f &&
                abs(leftOK.z - right.z) <= .19f &&
                right.x >= leftOK.x - .04f
        if (pair && span != null) {
            if (immersed) {
                if (openBoth(timeMs, leftOK, right)) {
                    lock(timeMs, 910L)
                    return Cue.EXIT
                }
            } else if (span <= .19f) {
                clearRight()
                if (closeLatched) return Cue.NONE
                if (abs(span - closeWidth) > .065f) closeAt = null
                if (span <= .15f && closeAt == null) {
                    closeAt = timeMs
                    closeWidth = span
                }
                if (span <= .15f && closeAt?.let { timeMs - it >= 340L } == true) {
                    closeLatched = true
                    closeAt = null
                    return Cue.ENTER
                }
                return Cue.NONE
            }
        } else clearExit()
        closeAt = null

        while (leftHistory.isNotEmpty() && timeMs - leftHistory.first().t > 275L) {
            leftHistory.removeFirst()
        }
        if (leftOK != null) leftHistory.addLast(Sample(timeMs, leftOK))
        val movingTogether =
            leftOK != null &&
                abs(leftOK.y - right.y) < .27f &&
                abs(leftOK.z - right.z) < .30f &&
                leftHistory.any { it.p.distance(leftOK) > .041f }
        if (
            movingTogether ||
                waitingToOpen ||
                (pair && (span ?: 1f) < .205f) ||
                right.z !in -1.25f..-0.10f ||
                right.y < -.81f ||
                (armed && (captured || immersed))
        ) {
            clearRight()
            return Cue.NONE
        }

        // Lost confidence is not equivalent to an open hand. An unarmed wave
        // may bridge a few missing pinch samples if the palm is still tracked.
        if (pinch !in 0f..1f) {
            if (
                armed ||
                    releasingAt != null ||
                    released != null ||
                    lastPinchTime?.let { timeMs - it > 105L } != false
            )
                clearRight()
            else {
                gapSince = timeMs
                charging = false
                charge = 0f
            }
            return Cue.NONE
        }
        lastPinchTime = timeMs
        val start = pinchingFrom
        if (start != null) {
            val hold = timeMs - start.t
            if (armed) {
                // Camera capture retains strict consent, stability and dwell requirements.
                if (pinch < .65f || right.distance(start.p) > .07f) {
                    clearRight()
                } else if (hold >= 350L && pinch >= .75f) {
                    captured = true
                    lock(timeMs, 550L)
                    return Cue.CAPTURE
                }
                return Cue.NONE
            }
            return cast(timeMs, right, pinch, hold)
        }

        val openThreshold = if (armed) .30f else .46f
        if (pinch <= openThreshold) {
            if (openAt == null) openAt = timeMs
            if (!armed) {
                val event = shake(timeMs, right, immersed)
                if (event != Cue.NONE) {
                    lock(timeMs, if (event == Cue.CHANGE) 760L else 830L)
                    return event
                }
            }
        } else {
            val ready = openAt?.let { timeMs - it >= (if (armed) 100L else 40L) } == true
            if (pinch >= (if (armed) .82f else .64f) && ready) {
                wave.clear()
                val first = Sample(timeMs, right)
                pinchingFrom = first
                flick.addLast(first)
                openAt = null
            } else if (!ready) openAt = null
        }
        return Cue.NONE
    }

    private fun cast(t: Long, p: Point3, pinch: Float, heldMs: Long): Cue {
        val pending = released
        if (pending != null) {
            // A light toss often opens the fingers slightly before the palm
            // finishes its arc. Accept only a continuing, short follow-through.
            if (t - pending.t > 100L || pinch > .54f) {
                clearRight()
                return Cue.NONE
            }
            val v = velocity(t, p)
            if (v != null) return launch(t, v, releasePower)
            return Cue.NONE
        }

        if (pinch < .48f) {
            if (releasingAt == null) releasingAt = t
            if (t - checkNotNull(releasingAt) > 205L) {
                clearRight()
                return Cue.NONE
            }
            if (pinch <= .38f) {
                val duration = (releasingAt ?: t) - checkNotNull(pinchingFrom).t
                if (!charging || duration < 155L) {
                    lock(t, 85L)
                    return Cue.NONE
                }
                val v = velocity(t, p)
                if (v != null) return launch(t, v, charge)
                // Do not turn a stationary click followed by incidental movement
                // into a throw. There must already be motion before finger opening.
                val lastGrip = flick.last().p
                val confirmedMove =
                    lastGrip.distance(p) < .064f &&
                        flick.any {
                            t - it.t <= 155 &&
                                it.p.distance(p) >= .016f &&
                                it.p.distance(lastGrip) > .007f
                        }
                if (!confirmedMove) {
                    lock(t, 85L)
                    return Cue.NONE
                }
                released = Sample(t, p)
                flick.addLast(checkNotNull(released))
                releasePower = charge
                charging = false
                charge = 0f
                return Cue.NONE
            }
        } else {
            releasingAt = null
            charging = heldMs >= 110L
            charge = if (charging) (.14f + heldMs / 1000f).coerceIn(0f, 1f) else 0f
        }
        // Keep movement through the opening dead-band, which is often the
        // fastest part of a throw. Never convert an absent sample to zero pinch.
        flick.addLast(Sample(t, p))
        while (t - flick.first().t > 265L) flick.removeFirst()
        return Cue.NONE
    }

    private fun launch(t: Long, v: Point3, strength: Float): Cue {
        launchVelocity = v
        launchCharge = strength
        lock(t, 390L)
        return Cue.THROW
    }

    /** A symmetric opening must pass through an intermediate width after a fresh close. */
    private fun openBoth(t: Long, l: Point3, r: Point3): Boolean {
        val width = r.x - l.x
        if (width < .275f) {
            if (prepareAt == null) prepareAt = t
            if (t - checkNotNull(prepareAt) >= 250L) {
                openingFrom = l to r
                openingAt = t
            }
            spreadAt = null
            crossedMidpoint = false
            return false
        }
        val start = openingFrom
        if (start == null || t - openingAt > 3300L) {
            clearExit()
            return false
        }
        if (width in 0.285f..0.49f) crossedMidpoint = true
        if (
            !crossedMidpoint ||
                width < .53f ||
                start.first.x - l.x < .095f ||
                r.x - start.second.x < .095f ||
                abs((start.first.y + start.second.y) - (l.y + r.y)) > .49f
        ) {
            spreadAt = null
            return false
        }
        if (spreadAt == null) spreadAt = t
        return t - checkNotNull(spreadAt) >= 430L
    }

    /** Match two opposite legs on a single dominant axis. A one-way reach is never a cue. */
    private fun shake(t: Long, p: Point3, immersed: Boolean): Cue {
        if (wave.isNotEmpty() && t - wave.last().t > 155L) wave.clear()
        while (wave.isNotEmpty() && t - wave.first().t > 1440L) wave.removeFirst()
        wave.addLast(Sample(t, p))
        if (wave.size < 5) return Cue.NONE

        var xmax = p.x
        var xmin = p.x
        var zmax = p.z
        var zmin = p.z
        var ymax = p.y
        var ymin = p.y
        var txMax = t
        var txMin = t
        var tzMax = t
        var tzMin = t
        var pathX = 0f
        var pathZ = 0f
        var last = p
        for (i in wave.lastIndex - 1 downTo 0) {
            val sample = wave[i]
            val q = sample.p
            val s = sample.t
            pathX += max(0f, abs(q.x - last.x) - .002f)
            pathZ += max(0f, abs(q.z - last.z) - .002f)
            last = q
            if (q.x > xmax) {
                xmax = q.x
                txMax = s
            }
            if (q.x < xmin) {
                xmin = q.x
                txMin = s
            }
            if (q.z > zmax) {
                zmax = q.z
                tzMax = s
            }
            if (q.z < zmin) {
                zmin = q.z
                tzMin = s
            }
            ymax = max(ymax, q.y)
            ymin = min(ymin, q.y)
            val xRange = xmax - xmin
            val zRange = zmax - zmin
            val yRange = ymax - ymin
            if (yRange > .19f) break
            if (wave.size - i < 5 || t - s < 100L) continue
            if (
                xRange > zRange * 1.23f &&
                    xRange > yRange * 1.19f &&
                    (leg(t, s, txMax, xmax - q.x, xmax - p.x, pathX, xmax, true) ||
                        leg(t, s, txMin, q.x - xmin, p.x - xmin, pathX, xmin, true))
            )
                return Cue.CHANGE
            if (
                zRange > xRange * 1.19f &&
                    zRange > yRange * .93f &&
                    (leg(t, s, tzMax, zmax - q.z, zmax - p.z, pathZ, zmax, false) ||
                        leg(t, s, tzMin, q.z - zmin, p.z - zmin, pathZ, zmin, false))
            )
                return if (immersed) Cue.EXIT else Cue.ENTER
        }
        return Cue.NONE
    }

    private fun leg(
        t: Long,
        s: Long,
        peak: Long,
        out: Float,
        back: Float,
        path: Float,
        end: Float,
        horizontal: Boolean,
    ): Boolean {
        val reach = if (horizontal) .065f else .059f
        val returnDistance = if (horizontal) .049f else .043f
        if (
            out < reach ||
                back < returnDistance ||
                t - peak !in 48L..720L ||
                peak - s !in 48L..720L ||
                path > (out + back) * 1.40f
        )
            return false
        // A single erroneous peak on a low-FPS stream can mimic both durations.
        // Require a genuine intermediate position on *each* side of the extremum.
        var outward = false
        for (samp in wave) {
            if (samp.t <= s || samp.t >= t) continue
            val d = abs(end - if (horizontal) samp.p.x else samp.p.z)
            if (samp.t < peak && d > .12f * out && d < .88f * out) outward = true
            if (outward && samp.t > peak && d > .12f * back && d < .88f * back) return true
        }
        return false
    }

    /** Measure the final short arc in local metres/second, not the entire hold. */
    private fun velocity(t: Long, release: Point3): Point3? {
        val end = flick.lastOrNull() ?: return null
        if (t - end.t > 155L) return null
        val recent = flick.firstOrNull { t - it.t <= 108L } ?: end
        if (t - recent.t >= 35L && recent.p.distance(release) < .012f) return null
        var best = 0f
        var result: Point3? = null
        for (sample in flick) {
            val elapsed = t - sample.t
            if (elapsed !in 45L..235L) continue
            // Release alone (or a single tracking jump) cannot supply the motion.
            if (end.p.distance(sample.p) < .014f) continue
            val dx = release.x - sample.p.x
            val dy = release.y - sample.p.y
            val dz = release.z - sample.p.z
            val travel = release.distance(sample.p)
            if (travel < .040f || dz > .024f || dy < -.06f || dy < -.78f * travel) continue
            // An earlier push followed by a retreat is not a forward toss.
            val forward =
                dx * (release.x - recent.p.x) +
                    dy * (release.y - recent.p.y) +
                    dz * (release.z - recent.p.z)
            if (forward < 0f) continue
            val speed = travel * 1000f / elapsed
            if (speed < .295f || speed <= best) continue
            best = speed
            val rate = min(1000f / elapsed, 3.8f / travel)
            result = Point3(dx * rate, dy * rate, dz * rate)
        }
        return result
    }
}
