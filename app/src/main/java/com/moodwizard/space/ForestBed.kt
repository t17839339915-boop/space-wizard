package com.moodwizard.space

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.*

/** Coordinates from the same radial grid used to build forest_floor.glb. */
internal class ForestBed
private constructor(
    private val columns: Int,
    private val rows: Int,
    private val radius: Float,
    private val grid: FloatArray,
) : LandingSurface {
    private var x0 = 0f
    private var z0 = 0f
    private var c = 1f
    private var s = 0f
    var weight = 0f

    fun place(eye: Point3, yaw: Float) {
        x0 = eye.x
        z0 = eye.z
        c = cos(rad(yaw))
        s = sin(rad(yaw))
    }

    override fun worldY(x: Float, z: Float, floor: Float): Float {
        val dx = x - x0
        val dz = z - z0
        return floor + weight * localY(c * dx - s * dz, s * dx + c * dz)
    }

    fun localY(x: Float, z: Float): Float {
        val f = (hypot(x, z) * rows / radius).coerceIn(0f, rows.toFloat())
        val y = f.toInt().coerceAtMost(rows - 1)
        val v = f - y
        val a = atan2(x, -z) * columns / 6.2831853f
        val i = floor(a).toInt()
        val u = a - i
        val j = (i + columns) % columns
        val k = (j + 1) % columns
        val b = 1 + (y - 1) * columns
        val p = if (y == 0) grid[0] else grid[b + j]
        val q = if (y == 0) grid[0] else grid[b + k]
        val r = grid[b + columns + j]
        val t = grid[b + columns + k]
        return p * (1 - u) * (1 - v) + q * u * (1 - v) + r * (1 - u) * v + t * u * v
    }

    companion object {
        fun read(stream: InputStream): ForestBed =
            DataInputStream(stream.buffered()).use { d ->
                val columns = d.readInt()
                val rows = d.readInt()
                val radius = d.readFloat()
                require(columns in 3..256 && rows in 2..256 && radius in 1f..8f)
                val data =
                    FloatArray(1 + columns * rows) {
                        d.readFloat().also { require(it in -.25f..2.5f) }
                    }
                require(d.read() == -1)
                ForestBed(columns, rows, radius, data)
            }
    }
}

/** One slow flight and an independent, non-synchronous light cycle per insect. */
internal class Firefly(val id: Int, rng: kotlin.random.Random) {
    private val phase = rng.nextFloat() * 6.2831853f
    private val yaw =
        when (id % 6) {
            0,
            1 -> -.22f + (rng.nextFloat() - .5f) * .53f
            2 -> 1.0f + .61f * rng.nextFloat()
            else -> rng.nextFloat() * 6.2831853f
        }
    private val d = 2.98f + rng.nextFloat() * 2.87f
    private val y = .48f + 2.07f * rng.nextFloat().pow(1.7f)
    private val speed = .39f + .34f * rng.nextFloat()
    private val scale = .132f + .135f * rng.nextFloat()
    private val rhythm = 1.12f + 1.67f * rng.nextFloat()
    var px = 0f
        private set

    var py = 0f
        private set

    var pz = 0f
        private set

    var diameter = 0f
        private set

    fun fly(t: Float) {
        val a = t * speed + phase
        px = sin(yaw) * d + .32f * sin(a) + .107f * cos(a * 2.77f)
        pz = -cos(yaw) * d + .247f * cos(a * .87f) + .096f * sin(2.42f * a)
        py = y + .15f * sin(1.81f * a) + .093f * sin(3.17f * a + phase)
        val glow = .5f + .5f * sin(t * rhythm + phase * 3.4f + .45f * cos(a))
        diameter = scale * (.115f + .885f * glow * glow) * (.83f + .17f * sin(a * .58f + phase))
    }
}
