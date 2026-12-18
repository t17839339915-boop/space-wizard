package com.moodwizard.space

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.*

internal object Glass {
    const val dock = 37
    const val window = 44
    const val key = 25
    const val dial = 24
    private val pose = GlassMotion()
    private var redraw by mutableIntStateOf(0)
    private var last = 0L
    private var prevX = 0f
    private var prevY = 0f
    private var depth = 0f
    private var heading = 0f
    private var shore = 0f
    private var woods = 0f
    var night by mutableStateOf(false)
        private set

    val ink
        get() = if (night) Color(0xfffafafa) else Color(0xff111111)

    val secondary
        get() = if (night) Color(0xffeeeeee) else Color(0xff262626)

    fun backdrop(amount: Float, angle: Float = 0f, coast: Float = 0f, forest: Float = 0f) {
        depth = amount.coerceIn(0f, 1f)
        heading = angle / 360f
        shore = coast
        woods = forest
        if (amount > .58f) night = true else if (amount < .42f) night = false
    }

    fun reset() {
        pose.reset()
        last = 0L
        backdrop(0f)
    }

    fun light(
        now: Long,
        dt: Float,
        yaw: Float,
        pitch: Float,
        bank: Float,
        shift: Point3,
        hand: Point3?,
        power: Float,
    ) {
        pose.update(dt, yaw, pitch, bank, shift, hand, power)
        val responsive =
            abs(prevX - pose.x) + abs(prevY - pose.y) > .008f || power > 0 || depth in .001f..0.999f
        if (now - last >= (if (responsive) 15L else 32L)) {
            last = now
            prevX = pose.x
            prevY = pose.y
            redraw++
        }
    }

    /** Cache per-surface geometry and native GPU handles. Pose changes invalidate just the draw. */
    fun Modifier.surface(radius: Int, primary: Boolean = false, active: Boolean = false): Modifier {
        val small = radius == key || radius == dial
        return clip(RoundedCornerShape(radius.dp)).drawWithCache {
            val r = min(radius.dp.toPx(), size.minDimension * .5f)
            val shader =
                Specular.create(size.width, size.height, r, density, small, primary, active)
            val hair = .78.dp.toPx().coerceAtLeast(1f)
            val origin = Offset(hair * .5f, hair * .5f)
            val rect = Size(max(0f, size.width - hair), max(0f, size.height - hair))
            val corners = CornerRadius((r - hair * .5f).coerceAtLeast(0f))
            val outline = Stroke(hair)
            val edge =
                Brush.linearGradient(
                    0f to Color.White.copy(alpha = .68f),
                    .25f to Color.White.copy(alpha = .29f),
                    .49f to Color.White.copy(alpha = .035f),
                    .66f to Color.Black.copy(alpha = .08f),
                    1f to Color.White.copy(alpha = .54f),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height * 1.5f),
                )
            val shade =
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = .26f),
                    .16f to Color.White.copy(alpha = .033f),
                    .65f to Color.Transparent,
                    .90f to Color.Black.copy(alpha = .065f),
                    1f to Color.White.copy(alpha = .17f),
                )
            onDrawBehind {
                @Suppress("UNUSED_EXPRESSION") redraw
                // The system backdrop is disabled. Only the text-heavy accessory sheet
                // needs a small extra wash. The dock has no continuous backing layer.
                if (radius == window) {
                    drawRect(Color.Black.copy(alpha = .20f * depth))
                    drawRect(Color.White.copy(alpha = .20f * (1f - depth)))
                }
                if (shader?.render(this, pose, depth, heading, shore, woods) != true) {
                    fallback(r, hair, small, primary, active)
                }
                drawRect(shade, alpha = if (primary) .54f else .29f)
                drawRoundRect(edge, origin, rect, corners, style = outline)
            }
        }
    }

    /** A path-based renderer remains animated on system canvases without runtime shaders. */
    private fun DrawScope.fallback(
        r: Float,
        line: Float,
        small: Boolean,
        primary: Boolean,
        active: Boolean,
    ) {
        val w = size.width
        val h = size.height
        val x = pose.x
        val y = pose.y
        val t = pose.elapsed
        drawRect(Color.White.copy(alpha = .021f + .038f * (1f - depth) + if (active) .075f else 0f))
        drawRect(Color.Black.copy(alpha = .072f * depth))
        val phase = t * .64f + 1.65f * x - .90f * y + pose.roll
        val dx = (.47f + .17f * sin(t * .68f) + x * .36f) * w
        val slant = .30f + pose.roll * .4f
        val span = if (small) w * 1.1f else w * .67f
        val streak =
            Brush.linearGradient(
                0f to Color.Transparent,
                .34f to Color.Transparent,
                .435f to Color.White.copy(alpha = .08f),
                .49f to Color.White.copy(alpha = .23f),
                .509f to Color.Transparent,
                .535f to Color.White.copy(alpha = .09f),
                .54f to Color.Transparent,
                1f to Color.Transparent,
                start = Offset(dx - span * .5f, h * .5f - span * slant * .5f),
                end = Offset(dx + span * .5f, h * .5f + span * slant * .5f),
            )
        drawRect(streak)
        val glint =
            Brush.linearGradient(
                0f to Color.White.copy(alpha = .16f),
                .28f to Color.Transparent,
                .45f to Color.White.copy(alpha = .06f),
                .5f to Color.White.copy(alpha = .84f),
                .56f to Color.White.copy(alpha = .07f),
                .76f to Color.Transparent,
                1f to Color.White.copy(alpha = .26f),
                start = Offset(w * (cos(phase) * .62f - .15f), -h * .8f),
                end = Offset(w * (1.2f + cos(phase) * .62f), h * 1.6f),
            )
        drawRoundRect(
            glint,
            cornerRadius = CornerRadius(r),
            alpha = .42f,
            style = Stroke(12f * line),
        )
        drawRoundRect(
            glint,
            cornerRadius = CornerRadius(r),
            alpha = if (primary) .99f else .88f,
            style = Stroke(5.2f * line),
        )
        for (side in listOf(-1f, 1f)) {
            val c =
                Offset(w * (.50f + .48f * cos(phase) * side), h * (.50f + .50f * sin(phase) * side))
            val dot =
                Brush.radialGradient(
                    listOf(Color.White.copy(alpha = .88f), Color.Transparent),
                    c,
                    h * .7f,
                )
            drawRoundRect(dot, cornerRadius = CornerRadius(r), style = Stroke(7f * line))
        }
    }
}

@Composable
internal fun Modifier.glassButton(source: MutableInteractionSource, primary: Boolean): Modifier {
    val hover by source.collectIsHoveredAsState()
    val press by source.collectIsPressedAsState()
    return graphicsLayer {
            val zoom = if (press) .977f else if (hover) 1.016f else 1f
            scaleX = zoom
            scaleY = zoom
        }
        .then(with(Glass) { Modifier.surface(key, primary, hover || press) })
}
