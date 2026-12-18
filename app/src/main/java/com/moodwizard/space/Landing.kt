package com.moodwizard.space

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.*

internal interface LandingSurface {
    fun worldY(x: Float, z: Float, floor: Float): Float

    val clearRadius: Float
        get() = Float.POSITIVE_INFINITY
}

/** The same metric frame as the model, including its yaw when the user entered. */
internal class GroundGrid private constructor(private val samples: ShortArray) {
    private var x0 = 0f
    private var z0 = 0f
    private var c = 1f
    private var s = 0f

    fun anchor(eye: Point3, yaw: Float) {
        x0 = eye.x
        z0 = eye.z
        c = cos(rad(yaw))
        s = sin(rad(yaw))
    }

    fun height(x: Float, z: Float): Float {
        val dx = x - x0
        val dz = z - z0
        val col = (c * dx - s * dz) * 25f + 190f
        val row = (s * dx + c * dz) * 25f + 190f
        if (col !in 0f..380f || row !in 0f..380f) return 0f
        val i = col.toInt().coerceAtMost(379)
        val j = row.toInt().coerceAtMost(379)
        val a = col - i
        val b = row - j
        val k = i + j * SIDE
        val first = samples[k] * (1f - a) + samples[k + 1] * a
        val second = samples[k + SIDE] * (1f - a) + samples[k + SIDE + 1] * a
        return (first * (1f - b) + second * b) * .001f
    }

    companion object {
        private const val SIDE = 381

        fun read(input: InputStream) =
            DataInputStream(input.buffered()).use { stream ->
                val data = ShortArray(SIDE * SIDE) { stream.readShort() }
                require(stream.read() == -1)
                GroundGrid(data)
            }
    }
}

internal class LandscapeSurface(
    val coast: GroundGrid,
    val island: GroundGrid,
    val forest: GroundGrid,
    private val mix: SceneBlend,
) : LandingSurface {
    fun anchor(eye: Point3, yaw: Float) {
        coast.anchor(eye, yaw)
        island.anchor(eye, yaw)
        forest.anchor(eye, yaw)
    }

    override fun worldY(x: Float, z: Float, floor: Float): Float {
        val a = mix.amount(MagicScene.COAST)
        val b = mix.amount(MagicScene.ISLAND)
        val c = mix.amount(MagicScene.FOREST)
        var y = floor
        if (a > 0f) y += a * coast.height(x, z)
        if (b > 0f) y += b * island.height(x, z)
        if (c > 0f) y += c * forest.height(x, z)
        return y
    }

    // Start easing horizontal travel before it reaches the distant scenery.
    override val clearRadius
        get() =
            4.65f * mix.amount(MagicScene.COAST) +
                3.65f * mix.amount(MagicScene.ISLAND) +
                3.04f * mix.amount(MagicScene.FOREST)
}

/** Test the whole segment including a rising bank between the two endpoints. */
internal fun virtualContact(from: Point3, to: Point3, floor: Float, bed: LandingSurface?): Point3? {
    if (bed == null) {
        if (to.y > floor) return null
        val u = if (from.y > floor) (from.y - floor) / (from.y - to.y) else 0f
        return Point3(from.x + u * (to.x - from.x), floor, from.z + u * (to.z - from.z))
    }
    val dx = to.x - from.x
    val dy = to.y - from.y
    val dz = to.z - from.z
    val steps = ceil(max(abs(dx), abs(dz)) / .018f).toInt().coerceIn(1, 48)
    for (i in 1..steps) {
        var hi = i.toFloat() / steps
        if (from.y + dy * hi > bed.worldY(from.x + dx * hi, from.z + dz * hi, floor)) continue
        var lo = (i - 1).toFloat() / steps
        repeat(7) {
            val mid = (lo + hi) * .5f
            if (from.y + dy * mid > bed.worldY(from.x + dx * mid, from.z + dz * mid, floor))
                lo = mid
            else hi = mid
        }
        val x = from.x + hi * dx
        val z = from.z + hi * dz
        return Point3(x, bed.worldY(x, z, floor), z)
    }
    return null
}

/** Mild horizontal drag near the outer scenery. Never clamp or teleport the current position. */
internal fun LandingSurface.travel(x: Float, z: Float, eye: Point3, dx: Float, dz: Float): Float {
    val a = x - eye.x
    val b = z - eye.z
    if (a * dx + b * dz <= 0f) return 1f
    return ((clearRadius - hypot(a, b)) / .95f).coerceIn(0f, 1f)
}

/** Keep the same simulation in both views of a partial aperture. The hand always stays in front. */
internal enum class EffectView(val outside: Boolean, val inside: Boolean) {
    STAGE(true, false),
    DUAL(true, true),
    WORLD(false, true);

    companion object {
        fun select(native: Boolean, source: Portal.Source) =
            when {
                !native || source == Portal.Source.REAL -> STAGE
                source == Portal.Source.VIRTUAL -> WORLD
                else -> DUAL
            }
    }
}

/** Use the real view vector, including pitch. A nearby landing can be well below the chin. */
internal class DropView {
    private var fx = 0f
    private var fy = 0f
    private var fz = -1f

    fun aim(yaw: Float, pitch: Float) {
        val a = rad(yaw)
        val b = rad(pitch)
        fx = -sin(a) * cos(b)
        fy = sin(b)
        fz = -cos(a) * cos(b)
    }

    fun visibility(x: Float, y: Float, z: Float): Float {
        val distance = sqrt(x * x + y * y + z * z)
        if (distance <= .34f || x * fx + y * fy + z * fz < -.28f * distance) return 0f
        return smooth((distance - .34f) / .30f)
    }
}
