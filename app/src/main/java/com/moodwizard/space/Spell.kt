package com.moodwizard.space

import kotlin.math.*

val effects = listOf("星雨", "流星", "水滴", "雪花", "花瓣", "晶蝶")
val signs = listOf("star", "comet", "drop", "flake", "petal", "butterfly")
val titles = listOf("水晶星雨", "青焰流星", "琉璃听雨", "极夜初雪", "晚霞花信", "蝶影星河")

fun rgb(r: Int, g: Int, b: Int) =
    (255 shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

fun Int.r() = this ushr 16 and 255

fun Int.g() = this ushr 8 and 255

fun Int.b() = this and 255

fun blend(a: Int, b: Int, f: Float): Int {
    val t = f.coerceIn(0f, 1f)
    return rgb(
        (a.r() + (b.r() - a.r()) * t).roundToInt(),
        (a.g() + (b.g() - a.g()) * t).roundToInt(),
        (a.b() + (b.b() - a.b()) * t).roundToInt(),
    )
}

val colorSets =
    listOf(
            listOf(0xffbd43, 0xff518c, 0x50efe9, 0x6b9fff, 0xc57bff),
            listOf(0xffe297, 0xffa365, 0xf8607d, 0xc387fc, 0x90cdff),
            listOf(0xc3fff4, 0x60dae4, 0x628aff, 0xa99cff, 0x69edbb),
            listOf(0xf4fff9, 0xabceff, 0x86f9ff, 0xe7caff, 0xffe0bf),
            listOf(0xffe3bd, 0xffc0d8, 0xf9589b, 0xad6ad9, 0x78c3d2),
            listOf(0xe8f690, 0xbce774, 0x41c783, 0x41ced2, 0x729efc),
        )
        .map { colors -> colors.map { it or (255 shl 24) } }

data class Spell(
    val mask: Int = 1,
    val colors: List<Int> = colorSets[0],
    val density: Float = 0.81f,
    val speed: Float = 0.76f,
    val scale: Float = 1f,
    val glow: Float = 0.75f,
    val wind: Float = 0f,
    val tint: Float = 0.62f,
    val source: String = "水晶色谱",
) {
    val kinds
        get() = effects.indices.filter { mask and (1 shl it) != 0 }

    val title
        get() =
            if (kinds.size == 1) titles[kinds.first()]
            else kinds.joinToString(" · ") { effects[it] }

    fun toggle(i: Int): Spell {
        require(i in effects.indices)
        val next = mask xor (1 shl i)
        return copy(mask = if (next == 0) mask else next)
    }

    fun encode() =
        listOf(mask, colors.joinToString(","), density, speed, scale, glow, wind, tint)
            .joinToString("|")

    companion object {
        fun from(encoded: String): Spell? =
            runCatching {
                    val p = encoded.split('|')
                    require(p.size == 8)
                    val c = p[1].split(',').map { it.toInt() or (255 shl 24) }
                    val bits = p[0].toInt()
                    require(c.size == 5 && bits in 1..63)
                    fun v(i: Int, a: Float, b: Float) =
                        p[i].toFloat().also { require(it.isFinite()) }.coerceIn(a, b)
                    Spell(
                        bits,
                        c,
                        v(2, 0.12f, 1.3f),
                        v(3, 0.15f, 2f),
                        v(4, 0.45f, 1.55f),
                        v(5, 0f, 1f),
                        v(6, -1f, 1f),
                        v(7, 0f, 1f),
                        "收藏色谱",
                    )
                }
                .getOrNull()
    }
}

enum class Realm {
    VEIL,
    SKY,
}

/**
 * A small weighted quantizer. Keeps minority, saturated colors such as a warm lamp, gives the
 * center a modest bias and also works on near-monochrome frames.
 */
fun palette(width: Int, height: Int, pixel: (Int, Int) -> Int): List<Int> {
    require(width > 0 && height > 0)
    val samples = ArrayList<Pair<Int, Double>>()
    val hop = max(1, max(width, height) / 84)
    for (y in 0 until height step hop) for (x in 0 until width step hop) {
        val c = pixel(x, y)
        val hi = maxOf(c.r(), c.g(), c.b())
        val sat = hi - minOf(c.r(), c.g(), c.b())
        if ((c ushr 24) < 100 || hi < 10) continue
        val center = 1.0 - abs(x.toDouble() / width - 0.5) - abs(y.toDouble() / height - 0.5)
        val w = (0.35 + 1.5 * center * center) * (1 + sat / 75.0) * (0.4 + hi / 255.0)
        samples.add(c to w)
    }
    if (samples.isEmpty()) return List(5) { i -> rgb(60 + 39 * i, 60 + 39 * i, 78 + 36 * i) }
    fun dist(c: Int, q: Int): Double {
        val x = c.r() - q.r()
        val y = c.g() - q.g()
        val z = c.b() - q.b()
        return (x * x * 0.28 + y * y * 0.5 + z * z * 0.22)
    }
    val centers = mutableListOf(samples.maxBy { it.second }.first)
    while (centers.size < 5) centers.add(
        samples.maxBy { pair -> centers.minOf { dist(it, pair.first) } * pair.second }.first
    )
    val mass = DoubleArray(5)
    repeat(7) {
        mass.fill(0.0)
        val rs = DoubleArray(5)
        val gs = DoubleArray(5)
        val bs = DoubleArray(5)
        for ((c, w) in samples) {
            val i = centers.indices.minBy { dist(c, centers[it]) }
            rs[i] += c.r() * w
            gs[i] += c.g() * w
            bs[i] += c.b() * w
            mass[i] += w
        }
        for (i in centers.indices) if (mass[i] > 0)
            centers[i] =
                rgb(
                    (rs[i] / mass[i]).roundToInt(),
                    (gs[i] / mass[i]).roundToInt(),
                    (bs[i] / mass[i]).roundToInt(),
                )
    }
    val answer = mutableListOf<Int>()
    for (i in centers.indices.sortedByDescending { mass[it] }) {
        val c = centers[i]
        if (mass[i] <= 0.0) continue
        val m = maxOf(c.r(), c.g(), c.b()).toFloat()
        val k = min(3f, max(1f, 176f / m.coerceAtLeast(1f)))
        val t = rgb((c.r() * k).toInt(), (c.g() * k).toInt(), (c.b() * k).toInt())
        val adjusted = blend(t, 0xfffaf3, 0.07f)
        if (answer.none { dist(it, adjusted) < 140 }) answer += adjusted
    }
    val count = answer.size
    while (answer.size < 5) {
        val i = answer.size
        val end = if (i % 2 == 0) 0xfff4cc else 0x343066
        answer += blend(answer[i % count], end, 0.15f + 0.09f * i)
    }
    return answer
}

/** One seed, one trajectory. World space is right-handed, in meters. */
data class Stream(
    val phase: Float,
    val x: Float,
    val span: Float,
    val angle: Float,
    val size: Float,
    val seed: Float,
)

data class Flake(
    val x: Float,
    val y: Float,
    val z: Float,
    val rotation: Float,
    val size: Float,
    val tail: Float,
)

fun flight(k: Int, s: Stream, t: Float, wind: Float, magic: Float): Flake {
    val frequency =
        when (k) {
            1 -> 0.32f
            2 -> 0.48f
            3 -> 0.085f
            4 -> 0.104f
            5 -> 0.098f
            else -> 0.138f
        }
    val u = (t * frequency * (0.68f + s.seed * 0.67f) + s.phase) % 1f
    val acceleration = if (k == 2 || k == 1) u * (0.55f + 0.45f * u) else u
    val radius = s.span
    val fall = 3.82f * acceleration
    val theta = s.angle
    var dx = wind * (u - 0.2f) * 1.04f
    var dy = 1.73f - fall
    var dz = 0f
    val beat = t * (1.4f + s.seed) + s.phase * 6.283f
    var roll = 0f
    var scale = 0.085f
    var tail = 0.4f
    when (k) {
        0 -> {
            dx += 0.045f * sin(beat)
            roll = t * 18f + s.phase * 72f
            tail = 0.44f + s.seed * 0.51f
        }
        1 -> {
            dx += 1.88f - fall * 0.98f
            roll = -44f
            scale = 0.31f
            tail = 1.4f
        }
        2 -> {
            roll = wind * 12
            scale = 0.092f
            tail = 0.23f
        }
        3 -> {
            dx += sin(beat) * 0.18f
            dz = cos(beat) * 0.12f
            roll = beat * 29f
            scale = 0.084f
            tail = 0.04f
        }
        4 -> {
            dx += sin(beat) * 0.27f
            dz = cos(beat) * 0.21f
            roll = beat * 57f
            scale = 0.08f
            tail = 0.06f
        }
        5 -> {
            dx += sin(beat) * 0.35f
            dz = cos(beat) * 0.32f
            dy += sin(beat * 2.3f) * 0.14f
            roll = sin(beat) * 30
            scale = 0.115f
            tail = 0.055f
        }
    }
    val edge = min(1f, min(u / 0.09f, (1 - u) / 0.15f)).coerceAtLeast(0.001f)
    val w = s.x + dx
    return Flake(
        w * cos(theta) + sin(theta) * (radius + dz),
        dy,
        -cos(theta) * (radius + dz) + w * sin(theta),
        roll,
        scale * s.size * edge * (0.82f + magic * 0.25f),
        tail * edge,
    )
}
