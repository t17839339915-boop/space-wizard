package com.moodwizard.space

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** One upload per finish. The texture centre coincides with the triangle hit. */
internal fun roomBrush(style: RoomStyle): Bitmap {
    val pixels = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
    val stamp = RoomStamp(Canvas(pixels))
    when (style) {
        RoomStyle.JELLY -> stamp.jelly()
        RoomStyle.OIL -> stamp.oil()
        RoomStyle.CYBER -> stamp.circuit()
        RoomStyle.PORCELAIN -> stamp.porcelain()
        RoomStyle.PAPER -> stamp.paper()
    }
    return pixels
}

private class RoomStamp(private val canvas: Canvas) {
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val random = Random(5849)
    private val clamp = Shader.TileMode.CLAMP

    init {
        canvas.translate(192f, 192f)
    }

    private fun tint(rgb: Int, alpha: Int = 255) = (rgb and 0xffffff) or (alpha shl 24)

    private fun ink(rgb: Int, opacity: Int, width: Float, gradient: Shader? = null): Paint {
        paint.style = if (width > 0f) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = width
        paint.color = tint(rgb, opacity)
        paint.shader = gradient
        return paint
    }

    private fun dot(x: Float, y: Float, r: Float, color: Int, a: Int = 255, stroke: Float = 0f) {
        canvas.drawCircle(x, y, r, ink(color, a, stroke))
    }

    private fun halo(x: Float, y: Float, r: Float, color: Int, a: Int) {
        canvas.drawCircle(
            x,
            y,
            r,
            ink(0xffffff, a, 0f, RadialGradient(x, y, r, tint(color), tint(color, 0), clamp)),
        )
    }

    private inline fun pose(x: Float, y: Float, angle: Float, scale: Float = 1f, draw: () -> Unit) {
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.rotate(angle)
        canvas.scale(scale, scale)
        draw()
        canvas.restoreToCount(saved)
    }

    private fun flat(path: Path, color: Int, a: Int = 255, width: Float = 0f) =
        canvas.drawPath(path, ink(color, a, width))

    fun jelly() {
        val glaze =
            SweepGradient(
                0f,
                0f,
                intArrayOf(
                    tint(0xff747d),
                    tint(0xffdf84),
                    tint(0x74fff1),
                    tint(0xf9faff),
                    tint(0x8beaff),
                    tint(0xff85c7),
                    tint(0xff747d),
                ),
                null,
            )
        halo(0f, 0f, 125f, 0x98efff, 93)
        for ((index, r) in floatArrayOf(134f, 86f, 42f).withIndex()) {
            pose(0f, 0f, 53f * index) {
                val w = 13f - index * 2f
                dot(0f, 3f, r, 0x673179, 72, w + 2f)
                canvas.drawCircle(0f, 0f, r, ink(0xffffff, 214, w, glaze))
                canvas.drawArc(-r, -r, r, r, 189f, 78f, false, ink(0xffffff, 241, 3.7f))
                canvas.drawArc(-r, -r, r, r, 15f, 43f, false, ink(0xfffccc, 230, 2.5f))
                canvas.drawArc(
                    -r + 10f,
                    -r + 10f,
                    r - 10f,
                    r - 10f,
                    232f,
                    148f,
                    false,
                    ink(0xfffafd, 139, 2f),
                )
            }
        }
        fun bubble(x: Float, y: Float, r: Float) {
            val shell =
                RadialGradient(
                    x - .27f * r,
                    y - .32f * r,
                    1.38f * r,
                    intArrayOf(
                        tint(0xffffff, 156),
                        tint(0x40e3ff, 95),
                        tint(0xec83aa, 194),
                        tint(0xffedab, 232),
                    ),
                    floatArrayOf(0f, .47f, .84f, 1f),
                    clamp,
                )
            canvas.drawCircle(x, y, r, ink(0xffffff, 255, 0f, shell))
            dot(x, y, r, 0xffffff, 211, 1.8f)
            dot(x - r * .31f, y - r * .36f, r * .23f, 0xffffff)
            dot(x + r * .14f, y - r * .51f, r * .08f, 0xffffff)
        }
        bubble(0f, 0f, 22f)
        bubble(-102f, -65f, 20f)
        bubble(-106f, -100f, 8f)
        bubble(44f, -48f, 12f)
        bubble(95f, 63f, 18f)
        repeat(14) { i ->
            val r = 147f + random.nextFloat() * 17f
            bubble(r * cos(i * 2.4f), r * sin(i * 2.4f), 3f + random.nextFloat() * 5f)
        }
    }

    fun oil() {
        val colors = intArrayOf(0x123482, 0x116bc6, 0x47b3ca, 0xff8127, 0xffc83f, 0xffedbe)
        repeat(48) { i ->
            val r = 91f + random.nextFloat() * 73f
            val x = cos(i * 2.4f) * r
            val y = sin(i * 2.4f) * r
            val d = 1.5f + random.nextFloat() * 6f
            dot(x, y, d, colors[i % 6], 226)
            dot(x - .3f * d, y - .49f * d, d * .25f, 0xfff4cf, 206)
        }
        // Stagger individual loaded bristles along the direction of the knife.
        fun stroke(x: Float, y: Float, angle: Float, a: Int, b: Int, scale: Float) {
            pose(x, y, angle, scale) {
                val path =
                    Path().apply {
                        moveTo(-137f, 24f)
                        cubicTo(-119f, -17f, -28f, -40f, 50f, -27f)
                        lineTo(130f, -13f)
                        lineTo(110f, 2f)
                        lineTo(129f, 7f)
                        cubicTo(57f, 5f, 17f, 26f, -51f, 19f)
                        lineTo(-126f, 31f)
                        close()
                    }
                pose(1f, 4f, 0f) { flat(path, 0x391b30, 160) }
                canvas.drawPath(
                    path,
                    ink(
                        0xffffff,
                        252,
                        0f,
                        LinearGradient(-113f, 0f, 98f, 14f, tint(a), tint(b), clamp),
                    ),
                )
                repeat(32) { i ->
                    val v = random.nextFloat()
                    val sx = -144f + random.nextFloat() * 57f
                    val end = 89f + random.nextFloat() * 54f
                    val ridge =
                        Path().apply {
                            moveTo(sx, 9f + v * 27f)
                            cubicTo(-53f, -50f + v * 68f, 37f, -23f + v * 54f, end, -18f + v * 30f)
                        }
                    val width = 1.25f + random.nextFloat() * 5.3f
                    flat(ridge, if (i % 2 == 0) a else b, 138, width)
                    if (i % 3 == 0)
                        pose(0f, -width * .42f, 0f) { flat(ridge, 0xfff3b5, 158, width * .38f) }
                }
            }
        }
        stroke(-17f, -44f, -24f, 0x184399, 0x20bbdb, .86f)
        stroke(0f, 4f, -18f, 0x0944ad, 0x35acc9, 1f)
        stroke(16f, 46f, -16f, 0xe7521c, 0xffc329, .89f)
        stroke(-4f, 6f, -39f, 0xf38517, 0xffebad, .77f)
    }

    fun circuit() {
        val blue = 0x44f4ff
        val amber = 0xff9337
        fun signal(line: Path, color: Int) {
            flat(line, 0x00142a, 215, 9f)
            flat(line, color, 54, 15f)
            flat(line, color, 255, 4.3f)
            flat(line, 0xfffaff, 199, 1.25f)
        }
        for (i in 0..7) pose(0f, 0f, 45f * i) {
            val sign = if (i % 2 == 0) 1f else -1f
            val color = if (i % 3 == 0) amber else blue
            val end = if (i % 2 == 0) 154f else 133f
            val line =
                Path().apply {
                    moveTo(21f, 0f)
                    lineTo(76f, 0f)
                    lineTo(101f, 25f * sign)
                    lineTo(end, 25f * sign)
                }
            signal(line, color)
            val branch =
                Path().apply {
                    moveTo(54f, -11f * sign)
                    lineTo(94f, -11f * sign)
                    lineTo(113f, -30f * sign)
                }
            signal(branch, if (i % 2 == 0) blue else amber)
            dot(113f, -30f * sign, 4.7f, 0xffffda)
            halo(end, 25f * sign, 18f, color, 193)
            dot(end, 25f * sign, 8f, 0x07192f)
            dot(end, 25f * sign, 8f, color, 255, 3.6f)
            dot(end, 25f * sign, 3f, 0xffffff)
        }
        dot(0f, 0f, 35f, 0x081a2a)
        halo(0f, 0f, 50f, blue, 80)
        dot(0f, 0f, 24f, blue, 230, 5f)
        dot(0f, 0f, 11f, amber)
        dot(0f, 0f, 5f, 0xfff8df)
    }

    fun porcelain() {
        val cobalt = 0x123576
        val indigo = 0x2d5baf
        fun leaf(x: Float, y: Float, angle: Float, scale: Float) {
            pose(x, y, angle, scale) {
                val shape =
                    Path().apply {
                        moveTo(0f, 0f)
                        cubicTo(14f, -20f, 21f, -7f, 46f, -13f)
                        cubicTo(36f, -5f, 17f, 15f, 0f, 0f)
                    }
                canvas.drawPath(
                    shape,
                    ink(
                        0xffffff,
                        241,
                        0f,
                        LinearGradient(0f, 0f, 44f, -12f, tint(cobalt), tint(0x6088c5), clamp),
                    ),
                )
                val vein =
                    Path().apply {
                        moveTo(3f, 0f)
                        quadTo(27f, -3f, 42f, -11f)
                    }
                flat(vein, 0xd3e7ff, 190, 1.65f)
            }
        }
        fun flower(x: Float, y: Float, angle: Float, scale: Float) {
            val petal =
                Path().apply {
                    moveTo(0f, 0f)
                    cubicTo(-26f, -28f, -10f, -47f, 0f, -37f)
                    cubicTo(14f, -47f, 23f, -22f, 0f, 0f)
                }
            val glaze = LinearGradient(0f, 0f, 0f, -42f, tint(0x1b4592), tint(0xd6eaff), clamp)
            pose(x, y, angle, scale) {
                repeat(6) { k ->
                    pose(0f, 0f, 60f * k) {
                        canvas.drawPath(petal, ink(0xffffff, 254, 0f, glaze))
                        flat(petal, indigo, 220, 1.75f)
                        canvas.drawLine(1f, -5f, 5f, -29f, ink(cobalt, 132, 1.4f))
                        canvas.drawLine(-1f, -5f, -6f, -26f, ink(0xe7f6ff, 185, 1.55f))
                        dot(0f, -13f, 2.4f, 0xfff8e8)
                    }
                }
                dot(0f, 0f, 8f, cobalt)
                dot(0f, 0f, 3.6f, 0xf4fbff)
            }
        }
        val branch =
            Path().apply {
                moveTo(-143f, 77f)
                cubicTo(-101f, 51f, -56f, 103f, 0f, 0f)
                cubicTo(39f, -76f, 105f, -19f, 126f, -107f)
                moveTo(-48f, 56f)
                cubicTo(-80f, 29f, -51f, -66f, -110f, -80f)
                moveTo(34f, -37f)
                cubicTo(75f, -32f, 51f, 47f, 116f, 64f)
            }
        flat(branch, cobalt, 243, 7f)
        flat(branch, 0x5784be, 202, 2.4f)
        leaf(-115f, 68f, -65f, .98f)
        leaf(-87f, 67f, 74f, 1.04f)
        leaf(-63f, 16f, 219f, 1.02f)
        leaf(-64f, -25f, -47f, .78f)
        leaf(-13f, 20f, 67f, 1.06f)
        leaf(38f, -36f, -74f, 1.03f)
        leaf(95f, -51f, 57f, .74f)
        leaf(74f, 28f, -21f, .94f)
        leaf(94f, 53f, 93f, .82f)
        flower(-100f, -66f, -7f, .72f)
        flower(98f, -69f, 19f, .83f)
        flower(112f, 67f, 26f, .72f)
        flower(-49f, 64f, 18f, .63f)
        flower(0f, 0f, -12f, 1.15f)
        for (i in 0..15) {
            val r = 137f + 22f * sin(i * 2.8f)
            dot(cos(i * 2.38f) * r, sin(i * 2.38f) * r, 1.6f + (i % 4), indigo, 171)
        }
    }

    fun paper() {
        val left =
            Path().apply {
                moveTo(0f, 0f)
                lineTo(-43f, -81f)
                lineTo(0f, -156f)
                lineTo(0f, -55f)
                close()
            }
        val right =
            Path().apply {
                moveTo(0f, 0f)
                lineTo(43f, -81f)
                lineTo(0f, -156f)
                lineTo(0f, -55f)
                close()
            }
        val fold =
            Path().apply {
                moveTo(-43f, -81f)
                lineTo(0f, -55f)
                lineTo(43f, -81f)
                lineTo(0f, -16f)
                close()
            }
        val tiers =
            arrayOf(
                intArrayOf(0xff9152, 0xca3b22, 0x99221e),
                intArrayOf(0xffc47c, 0xff662b, 0xbe3a1e),
                intArrayOf(0xffebac, 0xffaa51, 0xed622a),
                intArrayOf(0xfff5d6, 0xffcc83, 0xf88d40),
            )
        for ((j, colors) in tiers.withIndex()) {
            val count = if (j < 2) 10 else 8
            val radius = floatArrayOf(1f, .81f, .58f, .34f)[j]
            val sun = LinearGradient(0f, -40f, 0f, -156f, tint(colors[0]), tint(0xffefcc), clamp)
            pose(0f, 0f, j * 18f, radius) {
                repeat(count) { i ->
                    pose(0f, 0f, i * 360f / count) {
                        pose(1f, 4f, 0f) {
                            flat(left, 0x561109, 91, 8f)
                            flat(right, 0x561109, 91, 8f)
                        }
                        canvas.drawPath(left, ink(0xffffff, 255, 0f, sun))
                        flat(right, colors[1])
                        flat(fold, colors[2], 211)
                        canvas.drawLine(0f, -55f, 0f, -155f, ink(0xffedce, 224, 2.4f))
                        canvas.drawLine(-43f, -81f, 0f, -155f, ink(0xfffae9, 228, 2f))
                    }
                }
            }
        }
        halo(0f, 0f, 45f, 0xffdb75, 229)
        dot(0f, 0f, 13f, 0xffecb4)
        dot(0f, 0f, 6f, 0xfffef0)
    }
}
