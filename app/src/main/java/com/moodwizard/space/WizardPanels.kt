package com.moodwizard.space

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val shadowInk = Color(0xff16161b)
private val contrastWash = Color(0x990e0e11)
private val whiteKey = Color(0xf9ffffff)
private val lightText =
    TextStyle(
        textAlign = TextAlign.Center,
        shadow = Shadow(Color(0xdc09090b), Offset(0f, 1.5f), 4f),
    )
private val darkText = TextStyle(textAlign = TextAlign.Center)

@Composable
internal fun PanelText(
    value: String,
    points: Int,
    dark: Boolean = false,
    weight: FontWeight = FontWeight.SemiBold,
    lines: Int = 1,
) {
    Text(
        text = value,
        style = if (dark) darkText else lightText,
        color = if (dark) shadowInk else Color.White,
        fontSize = points.sp,
        fontWeight = weight,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Decode each piece of artwork once per visible panel. No tracking or camera input. */
@Composable
private fun panelArt(resource: Int, downsample: Int): ImageBitmap? {
    val resources = LocalContext.current.resources
    val bitmap by
        produceState<ImageBitmap?>(null, resource, downsample, resources) {
            value =
                withContext(Dispatchers.IO) {
                    val options =
                        BitmapFactory.Options().apply {
                            inScaled = false
                            inSampleSize = downsample
                        }
                    BitmapFactory.decodeResource(resources, resource, options)?.asImageBitmap()
                }
        }
    return bitmap
}

/** The shared art sheet has 3 columns × 2 rows. Slot 0 shows the original room. */
private fun Modifier.poster(
    bitmap: ImageBitmap?,
    tile: Int? = null,
    zoom: Float = 1f,
    focalY: Float = .5f,
): Modifier = drawWithCache {
    if (bitmap == null) return@drawWithCache onDrawBehind { drawRect(contrastWash) }
    val w = bitmap.width
    val h = bitmap.height
    val col = if (tile == null) 0 else tile % 3
    val row = if (tile == null) 0 else tile / 3
    val cellW = if (tile == null) w else w / 3
    val cellH = if (tile == null) h else h / 2
    // Discard the fine border of the contact sheet, including resampling bleed.
    val pad = if (tile == null) 0 else (cellW * .019f).roundToInt() + 1
    val dw = size.width.roundToInt().coerceAtLeast(1)
    val dh = size.height.roundToInt().coerceAtLeast(1)
    val extent = min((cellW - 2 * pad) / dw.toFloat(), (cellH - 2 * pad) / dh.toFloat()) / zoom
    val sw = (extent * dw).roundToInt().coerceAtLeast(1)
    val sh = (extent * dh).roundToInt().coerceAtLeast(1)
    val x = col * cellW + (cellW - sw) / 2
    val y = row * cellH + (cellH * focalY - sh * .5f).roundToInt().coerceIn(pad, cellH - sh - pad)
    val source = IntOffset(x, y)
    val crop = IntSize(sw, sh)
    val output = IntSize(dw, dh)
    onDrawBehind { drawImage(bitmap, srcOffset = source, srcSize = crop, dstSize = output) }
}

@Composable
private fun Destination(
    title: String,
    hint: String,
    image: ImageBitmap?,
    isRoom: Boolean,
    enter: () -> Unit,
) {
    val shade = remember {
        Brush.verticalGradient(
            0f to Color.Transparent,
            .39f to Color.Transparent,
            .65f to Color(0x71090814),
            1f to Color(0xd9090814),
        )
    }
    Box(
        Modifier.size(434.dp, 286.dp)
            .then(with(Glass) { Modifier.surface(36) })
            .spatialHoverEffect()
            .clickable(role = Role.Button, onClickLabel = title, onClick = enter)
            .padding(7.dp)
    ) {
        Box(
            Modifier.fillMaxSize()
                .clip(RoundedCornerShape(29.dp))
                .poster(image, if (isRoom) 1 else null, focalY = if (isRoom) .54f else .5f)
                .background(shade)
        ) {
            if (isRoom) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(14.dp)
                        .background(contrastWash, CircleShape)
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    PanelText("效果示意", 17, weight = FontWeight.Medium)
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PanelText(title, 35)
                PanelText(hint, 21, weight = FontWeight.Medium)
            }
        }
    }
}

/** 920 × 400 dp. Only the two images are interactive. */
@Composable
internal fun WizardHome(onExplore: () -> Unit, onRoom: () -> Unit) {
    val forest = panelArt(R.drawable.wizard_forest, 2)
    val rooms = panelArt(R.drawable.wizard_room, 1)
    Column(
        Modifier.size(920.dp, 400.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.then(with(Glass) { Modifier.surface(35) })
                .background(Color(0x760d0d12), CircleShape)
                .padding(horizontal = 36.dp, vertical = 9.dp)
        ) {
            PanelText("空间魔法师", 40)
        }
        Spacer(Modifier.height(19.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Destination("探索空间", "走进森林、海岸和星岛", forest, false, onExplore)
            Destination("变化空间", "让你的房间换一种材质", rooms, true, onRoom)
        }
    }
}

@Composable
internal fun DockAction(
    label: String,
    width: Int = 0,
    primary: Boolean = false,
    enabled: Boolean = true,
    act: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Button(
        onClick = act,
        enabled = enabled,
        interactionSource = source,
        modifier =
            Modifier.then(if (width > 0) Modifier.width(width.dp) else Modifier)
                .height(if (primary) 80.dp else 62.dp)
                .glassButton(source, primary),
        shape = RoundedCornerShape(Glass.key.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = if (primary) whiteKey else contrastWash,
                contentColor = if (primary) shadowInk else Color.White,
            ),
        contentPadding = PaddingValues(horizontal = (if (width > 0) 7 else 19).dp, vertical = 3.dp),
    ) {
        PanelText(label, if (primary) 25 else 21, dark = primary)
    }
}

@Composable
private fun DockChoice(
    sheet: ImageBitmap?,
    label: String,
    current: Boolean,
    enabled: Boolean,
    action: String,
    width: Int,
    tile: Int? = null,
    onPick: () -> Unit,
) {
    val light = remember {
        Brush.radialGradient(
            0f to Color(0x00ffffff),
            .64f to Color(0x04ffffff),
            .89f to Color(0x41000000),
            1f to Color(0xb3ffffff),
            center = Offset.Unspecified,
            radius = Float.POSITIVE_INFINITY,
        )
    }
    val cap = remember {
        Brush.verticalGradient(
            0f to Color(0xbcffffff),
            .29f to Color(0x20ffffff),
            .5f to Color.Transparent,
            1f to Color(0x1e000000),
        )
    }
    Column(
        Modifier.size(width.dp, 108.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(if (current) whiteKey else Color.Transparent)
            .spatialHoverEffect(enabled = enabled)
            .semantics { selected = current }
            .clickable(
                enabled = enabled,
                onClickLabel = action,
                role = Role.Button,
                onClick = onPick,
            ),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(60.dp)
                .clip(CircleShape)
                .background(Color(0x50000000))
                .poster(
                    sheet,
                    tile,
                    zoom = if (tile == null) 1f else 1.98f,
                    focalY = if (tile == null) .50f else .60f,
                )
                .background(light)
                .background(cap)
                .border(1.6.dp, if (current) Color.White else Color(0xa8ffffff), CircleShape)
        )
        Spacer(Modifier.height(4.dp))
        PanelText(label, 21, dark = current)
    }
}

/** 952 × 210 dp. Only shown in the room mode. Current state and all actions live upstream. */
@Composable
internal fun RoomDock(
    style: RoomStyle,
    phase: RoomPhase,
    message: String,
    hasSurface: Boolean,
    hands: Boolean,
    onStyle: (RoomStyle) -> Unit,
    onPrimary: () -> Unit,
    onRescan: () -> Unit,
    onHome: () -> Unit,
    onHands: () -> Unit,
) {
    val sheet = panelArt(R.drawable.wizard_room, 2)
    val busy = phase == RoomPhase.SCANNING || phase == RoomPhase.PREPARING
    val primary =
        when (phase) {
            RoomPhase.EMPTY -> "扫描并变化"
            RoomPhase.SCANNING -> "取消扫描"
            RoomPhase.PREPARING -> "取消生成"
            RoomPhase.ACTIVE -> "查看原貌"
            RoomPhase.ORIGINAL -> "恢复变化"
        }
    val tip =
        message.ifBlank {
            when (phase) {
                RoomPhase.EMPTY -> "选一种材质，扫描后可随时切换"
                RoomPhase.SCANNING -> "慢慢看向桌面、地面和两侧墙壁"
                RoomPhase.PREPARING -> "正在铺开" + style.label + "材质…"
                RoomPhase.ACTIVE -> if (hands) "捏住轻抛 · 再点已选材质向前施法" else "再点已选材质，向正前方施法"
                RoomPhase.ORIGINAL -> "正在看原貌，点选材质继续变化"
            }
        }
    WizardDock(
        tip,
        primary,
        onHome,
        onPrimary,
        tools = {
            if (!busy && !hands) DockAction("启用手势", 125, act = onHands)
            if (!busy && hasSurface) DockAction("补扫", 96, act = onRescan)
        },
    ) {
        if (busy) {
            Box(
                Modifier.size(642.dp, 108.dp).background(contrastWash, RoundedCornerShape(29.dp)),
                contentAlignment = Alignment.Center,
            ) {
                PanelText(if (phase == RoomPhase.SCANNING) "正在扫描房间" else "正在重建空间", 24)
            }
        } else {
            for (material in RoomStyle.entries) {
                val current = style == material
                DockChoice(
                    sheet,
                    material.label,
                    current,
                    true,
                    if (current && phase == RoomPhase.ACTIVE) "向前施放" + material.label
                    else "选择" + material.label,
                    122,
                    material.ordinal + 1,
                ) {
                    onStyle(material)
                }
            }
        }
    }
}

/** One shared glass frame. Both Stage controls use the same 952 × 210 dp attachment. */
@Composable
private fun WizardDock(
    tip: String,
    primary: String,
    onHome: () -> Unit,
    onPrimary: () -> Unit,
    primaryEnabled: Boolean = true,
    tools: @Composable () -> Unit,
    choices: @Composable () -> Unit,
) {
    Column(
        Modifier.size(952.dp, 210.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            Modifier.width(892.dp).height(70.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DockAction("首页", 96, act = onHome)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.widthIn(max = 590.dp)
                        .background(contrastWash, RoundedCornerShape(26.dp))
                        .padding(horizontal = 21.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PanelText(tip, 20, weight = FontWeight.Medium, lines = 2)
                }
            }
            tools()
        }
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            Row(
                Modifier.then(with(Glass) { Modifier.surface(dock) })
                    .background(Color(0x780f0f12))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                choices()
            }
            DockAction(primary, 204, primary = true, enabled = primaryEnabled, act = onPrimary)
        }
    }
}

@Composable
internal fun ExploreDock(loading: String, onHome: () -> Unit, open: () -> Unit) {
    val m = Magic
    val state = m.exploration
    val failed = state.readiness == SceneReadiness.FAILED
    val hint =
        when {
            failed -> loading.ifBlank { "场景加载失败，请返回首页重试" }
            m.scanning -> "正在识别周围的平面…"
            m.busy -> "正在拾色…"
            m.armed -> "捏住拾色 · 点右侧取消"
            state.pending && state.hasWorld -> "定位后将进入" + state.scene.label
            state.pending -> "正在进入" + state.scene.label + "…"
            loading.isNotEmpty() -> loading
            m.spellHeld -> "轻甩手腕，松指施放"
            m.exitReady -> "向两侧拉开双手，稍停"
            m.notice.isNotEmpty() -> m.notice
            !m.hands -> "点星盘启用手势"
            state.mode == Realm.VEIL -> "点选场景直接入境"
            else -> "左右换氛围 · 前后切空间"
        }
    WizardDock(
        tip = hint,
        primary = if (failed) "返回首页" else state.primary,
        onHome = onHome,
        onPrimary = {
            m.touched()
            if (failed) onHome()
            else if (state.wantsWorld) m.setRealm(Realm.VEIL) else m.switchScene(state.scene)
        },
        primaryEnabled = failed || state.wantsWorld || !m.navigationBusy,
        tools = {
            DockAction(
                if (m.armed) "取消拾色" else "氛围 · " + titles[m.index],
                188,
                enabled = !m.busy && !m.scanning,
            ) {
                m.touched()
                if (m.armed) {
                    m.armed = false
                    m.say("已取消拾色")
                } else m.next()
            }
            DockAction("星盘", 96) {
                m.touched()
                open()
            }
        },
    ) {
        for (scene in MagicScene.entries) {
            val image =
                when (scene) {
                    MagicScene.FOREST -> R.drawable.explore_forest
                    MagicScene.COAST -> R.drawable.explore_coast
                    MagicScene.ISLAND -> R.drawable.explore_island
                }
            val selected = state.scene == scene && state.wantsWorld
            val available = state.available(scene)
            val title =
                if (scene == MagicScene.FOREST && !state.forestAvailable) "森林未就绪" else scene.label
            DockChoice(
                panelArt(image, 1),
                title,
                selected,
                available && !m.navigationBusy,
                if (selected) "当前场景" + scene.label else "进入" + scene.label,
                208,
            ) {
                m.switchScene(scene)
            }
        }
    }
}
