package com.moodwizard.space

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.content.AttachmentPanelStyle
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.setAccessibilityActions
import com.pico.spatial.ui.foundation.dsl.DefaultStage
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.MaterialHighlight
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlin.math.*
import kotlinx.coroutines.*

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultStage { PicoTheme { Enchantment() } }
        WindowContainer(
            id = "SpellLab",
            form = Form.Planar,
            defaultSize = WindowContainerSize(width = 690.dp, height = 818.dp),
            enableMaterialBackground = false,
        ) {
            PicoTheme { Setup() }
        }
    }

private fun Vector3.p() = Point3(x, y, z)

private fun Point3.mix(v: Point3, k: Float) =
    Point3(x + (v.x - x) * k, y + (v.y - y) * k, z + (v.z - z) * k)

private fun Point3.good() = x.isFinite() && y.isFinite() && z.isFinite()

private fun Point3.orbit(xOffset: Float, height: Float, dist: Float, heading: Float): Point3 {
    val a = rad(heading)
    return Point3(
        x + cos(a) * xOffset - sin(a) * dist,
        y + height,
        z - sin(a) * xOffset - cos(a) * dist,
    )
}

private fun Point3.relative(origin: Point3, yaw: Float): Point3 {
    val a = rad(yaw)
    return Point3(
        (x - origin.x) * cos(a) - (z - origin.z) * sin(a),
        y - origin.y,
        (z - origin.z) * cos(a) + (x - origin.x) * sin(a),
    )
}

private class Hands {
    var point: Point3? = null
    var stamp = 0L
    var charging = false
    var charge = 0f
    var launch: Cast? = null

    fun clear() {
        point = null
        stamp = 0L
        charging = false
        charge = 0f
        launch = null
        Magic.holding = false
        Magic.spellHeld = false
        Magic.exitReady = false
    }
}

private class CameraPose {
    var eye = Point3(0f, 1.48f, 0f)
    var heading = 0f
    var elevation = 0f
    var bank = 0f
    var tracked = false

    fun update(root: Entity, provider: HMDTrackingProvider?) {
        tracked = false
        val p = provider?.latestData?.hmdPose ?: return
        if (p.position.y !in 0.2f..3.4f) return
        val q = root.convertPositionFrom(p.position, null).p()
        if (!q.good()) return
        val rotation = root.convertRotationFrom(p.rotation, null)
        val dir = rotation.rotateVector(Vector3(0f, 0f, -1f))
        val up = rotation.rotateVector(Vector3(0f, 1f, 0f))
        if (dir.z * dir.z + dir.x * dir.x > 0.025f) heading = degrees(atan2(-dir.x, -dir.z))
        if (dir.y.isFinite()) elevation = degrees(asin(dir.y.coerceIn(-1f, 1f)))
        val sideways = up.x * cos(rad(heading)) - up.z * sin(rad(heading))
        if (sideways.isFinite()) bank = asin(sideways.coerceIn(-1f, 1f))
        eye = q
        tracked = true
    }
}

private suspend fun track(root: Entity, head: CameraPose, tracked: Hands, wizard: RoomSession) {
    val provider = HandTrackingProvider()
    val gate = GestureGate()
    val signal = HandSignal()
    var lastPressed: Point3? = null
    var lastPressedAt = 0L
    fun position(h: HandPose?, joint: HandJoint.Index): Point3? {
        if (h == null) return null
        val raw = h[joint].position
        if (raw.x == 0f && raw.y == 0f && raw.z == 0f) return null
        val p = root.convertPositionFrom(raw, null).p()
        return p.takeIf { it.good() }
    }
    try {
        provider.start()
        if (provider.supportState.name != "SUPPORTED") Magic.say("手势等待追踪，可直接使用按钮")
        provider.dataFlow.collect { sample ->
            val now = SystemClock.elapsedRealtime()
            val l = position(sample.left, HandJoint.Index.PALM)
            val p = position(sample.right, HandJoint.Index.PALM)
            val index = position(sample.right, HandJoint.Index.INDEX_TIP)
            val thumb = position(sample.right, HandJoint.Index.THUMB_TIP)
            val activeHand =
                signal.motion(p, position(sample.right, HandJoint.Index.MIDDLE_PROXIMAL), now)
            val pinch =
                signal.squeeze(
                    sample.rightPinch?.takeIf { it.isReady }?.pinchValue,
                    index,
                    thumb,
                    Magic.armed,
                )
            val fingertip =
                if (p == null) null
                else if (index != null && thumb != null && pinch > .42f) index.mix(thumb, .5f)
                else index ?: p
            val priorTip = tracked.point
            if (fingertip != null) {
                tracked.point = fingertip
                tracked.stamp = now
            } else if (now - tracked.stamp > 78L) {
                tracked.point = null
            }
            Magic.holding = tracked.point != null
            // A UI action must never release a spell. Arming also waits for the first open palm.
            if (
                wizard.route == WizardRoute.HOME ||
                    wizard.working ||
                    (wizard.exploring && Magic.exploration.pending) ||
                    Magic.busy ||
                    Magic.scanning ||
                    now < Magic.uiUntil ||
                    (Magic.armed && !Magic.isListening(now))
            ) {
                gate.lock(now, 65L)
                tracked.charging = false
                tracked.launch = null
                Magic.spellHeld = false
                Magic.exitReady = false
                lastPressed = null
                return@collect
            }
            val armed = Magic.isListening(now)
            if (signal.orient(now, p != null, head.eye, head.heading)) gate.lock(now, 65L)
            val refYaw = signal.heading
            val anchor = signal.origin ?: head.eye
            val cue =
                gate.update(
                    now,
                    l?.relative(anchor, refYaw),
                    activeHand?.relative(anchor, refYaw),
                    pinch,
                    armed,
                    wizard.inWorld,
                )
            if (gate.charging && fingertip != null && pinch > .4f) {
                lastPressed = fingertip
                lastPressedAt = now
            }
            tracked.charge = gate.charge
            tracked.charging = gate.charging
            Magic.spellHeld = gate.charging
            Magic.exitReady = gate.waitingToOpen
            when (cue) {
                Cue.ENTER,
                Cue.EXIT -> {
                    if (wizard.changing) wizard.toggle()
                    else Magic.setRealm(if (cue == Cue.ENTER) Realm.SKY else Realm.VEIL)
                    Log.i("MoodWizard", "Hand changed space " + cue.name)
                }
                Cue.CHANGE -> {
                    if (wizard.changing) wizard.pick(wizard.style.next(), true) else Magic.next()
                    Log.i("MoodWizard", "Hand changed effect")
                }
                Cue.CAPTURE -> Magic.expose()
                Cue.THROW -> {
                    if (wizard.changing && !wizard.active) return@collect
                    val start =
                        lastPressed?.takeIf { now - lastPressedAt < 95L }
                            ?: priorTip
                            ?: fingertip
                            ?: return@collect
                    lastPressed = null
                    if (start.relative(head.eye, head.heading).z < -.105f) {
                        tracked.launch =
                            Cast(
                                start,
                                gate.launchVelocity,
                                gate.launchCharge,
                                refYaw,
                                Magic.index,
                                now,
                            )
                        Chimes.sound(2)
                        Log.i("MoodWizard", "Fingertip cast")
                    }
                }
                Cue.NONE -> Unit
            }
        }
    } finally {
        runCatching { provider.stop() }
        tracked.clear()
        gate.reset()
    }
}

private class Rig(val head: CameraPose, val hands: Hands) {
    val field = ContactField()
    var view = Point3(0f, 1.48f, 0f)
    var panelYaw = 0f
    var roomScale = 1f
    var dockDistance = 1.20f
    var finger: Point3? = null
    var panelLift = 0f
    var frame = 0L

    fun tick(
        root: Entity,
        fx: Atmosphere?,
        panels: Map<WizardRoute, Entity>,
        hmd: HMDTrackingProvider?,
        time: Long,
        wizard: RoomSession,
    ) {
        val dt = ((time - frame) * 0.001f).coerceIn(0.001f, 0.05f)
        head.update(root, hmd)
        val yaw = head.heading
        wizard.updateHead(head.eye, yaw, head.elevation, head.tracked)
        val home = wizard.route == WizardRoute.HOME
        val panel = panels[wizard.route]
        if (frame == 0L) {
            view = head.eye
            field.setGround(root)
            panelYaw = yaw
            finger = null
        }
        frame = time
        view = view.mix(head.eye, 1 - exp(-dt * 6f))
        val delta = ((yaw - panelYaw + 180f) % 360f + 360f) % 360f - 180f
        // A dead zone lets the user look at the edges without moving a target.
        if (abs(delta) > 24f) panelYaw += (delta - sign(delta) * 16f) * (1 - exp(-dt * 4.5f))
        // Track a tilted resting posture without making buttons retreat during a downward glance.
        val liftTarget = ((head.elevation - 2.5f) * 0.020f).coerceIn(0f, 0.135f)
        panelLift += (liftTarget - panelLift) * (1f - exp(-dt * 2.8f))
        val dist =
            when {
                home -> 1.55f
                wizard.changing -> {
                    val target = wizard.panelDepth(time, panelYaw)
                    if (target < dockDistance || target - dockDistance > .06f)
                        dockDistance +=
                            (target - dockDistance) *
                                (1 - exp(-dt * if (target < dockDistance) 28f else 2.0f))
                    panel?.sized(roomScale * dockDistance / 1.44f)
                    dockDistance
                }
                else -> 1.44f
            }
        val height = if (home) -.05f else (panelLift - .37f) * (dist / 1.44f)
        val p =
            (if (wizard.changing) head.eye.mix(view, .28f) else view).orbit(
                0f,
                height,
                dist,
                panelYaw,
            )
        panel?.at(p.x, p.y, p.z)?.turn(degrees(atan2(height, dist)), panelYaw, 0f)
        for ((route, node) in panels) if (node.selfEnabled != (wizard.route == route))
            node.enabled = wizard.route == route
        if (!wizard.exploring)
            Glass.backdrop(if (wizard.active && wizard.style == RoomStyle.CYBER) 1f else 0f, yaw)
        val nearby = hands.point?.takeIf { time - hands.stamp < 155L }
        val shift = head.eye.relative(view, panelYaw)
        Glass.light(
            time,
            dt,
            delta,
            head.elevation,
            head.bank,
            shift,
            nearby?.relative(p, panelYaw),
            if (hands.charging) hands.charge else 0f,
        )
        val point =
            hands.point?.takeIf { time - hands.stamp < 155 && it.relative(head.eye, yaw).z < -.13f }
        if (point == null) {
            Magic.holding = false
            Magic.spellHeld = false
            finger = null
        } else {
            finger = finger?.mix(point, 1 - exp(-dt * 49f)) ?: point
        }
        val launch = hands.launch?.takeIf { time - it.created in 0L..190L && time >= Magic.uiUntil }
        hands.launch = null
        if (wizard.changing) {
            wizard.draw(time, dt, finger, hands.charging && point != null, hands.charge, launch)
            return
        }
        if (!wizard.exploring || fx == null) return
        Magic.openWhenReady(head.tracked, wizard.resumed)
        fx.draw(
            time,
            dt,
            view,
            finger,
            hands.charging && point != null,
            hands.charge,
            launch,
            yaw,
            head.elevation,
            field,
        )
    }
}

@Composable
private fun Enchantment() {
    val nav = LocalSpatialNavigator.current
    val life = LocalLifecycleOwner.current.lifecycle
    val converter = LocalPhysicalLengthConverter.current
    val rig = remember { Rig(CameraPose(), Hands()) }
    val root = remember { Entity().apply { setName("MoodWizardStage") } }
    var ready by remember { mutableStateOf(false) }
    val wizard = remember(root) { RoomSession(root) }
    val controls = remember(root) { mutableMapOf<WizardRoute, Entity>() }
    val home: () -> Unit = {
        runCatching { nav.closeWindowContainer("SpellLab", "primary") }
        wizard.navigate(WizardRoute.HOME)
        rig.hands.clear()
        rig.field.clear()
        Magic.surfaceCount = 0
    }
    var loading by remember { mutableStateOf("") }
    val open: () -> Unit = {
        Magic.armed = false
        runCatching { nav.openWindowContainer("SpellLab", "primary") }
            .onFailure { Magic.say("星盘暂未打开") }
    }
    val opener by rememberUpdatedState(open)
    SpatialView(
        modifier = Modifier.size(1.dp),
        initial = { content, panels ->
            content.addEntity(root)
            fun register(key: String, route: WizardRoute, width: Int, span: Float, label: String) {
                val desk = panels.entity(key) ?: return
                desk.enabled = false
                desk.components.set(
                    AccessibilityComponent(label = label, value = label).apply {
                        isAccessibilityElement = true
                    }
                )
                desk.at(0f, 1.03f, -1.44f)
                val meters = converter.dpToLength(width.dp, LengthUnit.Meters)
                if (meters > .01f) {
                    val scale = (span / meters).coerceIn(.32f, 3.5f)
                    if (route == WizardRoute.ROOM) rig.roomScale = scale
                    desk.sized(scale)
                }
                root.addChild(desk)
                content.setAccessibilityActions(
                    desk,
                    if (route == WizardRoute.EXPLORE) "chroma.tools"
                    else "wizard." + route.name.lowercase(),
                ) {}
                controls[route] = desk
            }
            register("hand-controls", WizardRoute.EXPLORE, 952, 1.22f, "探索空间与场景切换")
            register("wizard-home", WizardRoute.HOME, 920, 1.24f, "探索空间或变化空间")
            register("room-controls", WizardRoute.ROOM, 952, 1.22f, "房间材质与扫描")
            ready = true
        },
        attachments = {
            AttachmentPanel(
                id = "hand-controls",
                style =
                    AttachmentPanelStyle(
                        backgroundMaterial = Material.None,
                        cornerRadius = 0.dp,
                        highlight = MaterialHighlight.Hidden,
                    ),
            ) {
                ExploreDock(loading, home) { opener() }
            }
            AttachmentPanel(
                id = "wizard-home",
                style =
                    AttachmentPanelStyle(
                        backgroundMaterial = Material.None,
                        cornerRadius = 0.dp,
                        highlight = MaterialHighlight.Hidden,
                    ),
            ) {
                WizardHome(
                    onExplore = { wizard.navigate(WizardRoute.EXPLORE) },
                    onRoom = { wizard.navigate(WizardRoute.ROOM) },
                )
            }
            AttachmentPanel(
                id = "room-controls",
                style =
                    AttachmentPanelStyle(
                        backgroundMaterial = Material.None,
                        cornerRadius = 0.dp,
                        highlight = MaterialHighlight.Hidden,
                    ),
            ) {
                RoomDock(
                    wizard.style,
                    wizard.phase,
                    wizard.message,
                    wizard.hasSurface,
                    Magic.hands,
                    onStyle = { wizard.pick(it) },
                    onPrimary = wizard::primary,
                    onRescan = wizard::scan,
                    onHome = home,
                    onHands = wizard::enableHands,
                )
            }
        },
    )
    DisposableEffect(root) {
        Chimes.create()
        onDispose {
            wizard.leave()
            Chimes.dispose()
            Magic.captureNow = null
            Glass.reset()
            Magic.leave()
            runCatching { root.destroy() }
        }
    }
    LaunchedEffect(ready, life) {
        if (!ready) return@LaunchedEffect
        life.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                Soundscape(Magic.app).follow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MoodWizard", "Audio disabled " + e.javaClass.simpleName)
            }
        }
    }
    var fx by remember { mutableStateOf<Atmosphere?>(null) }
    val visit = wizard.visit
    LaunchedEffect(ready, wizard.exploring, visit) {
        if (!ready || !wizard.exploring) return@LaunchedEffect
        val lib = Library()
        val layer = root.group("Magic").apply { enabled = false }
        loading = "正在准备魔法…"
        try {
            try {
                val scene = Atmosphere(layer, lib)
                scene.start()
                ensureActive()
                if (!wizard.exploring || wizard.visit != visit) return@LaunchedEffect
                fx = scene
                loading = ""
                scene.scenery()
                ensureActive()
                if (!wizard.exploring || wizard.visit != visit) return@LaunchedEffect
                Magic.readyToExplore()
                loading = ""
                Log.i("MoodWizard", "Scene ready: hands and three worlds")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                if (!wizard.exploring || wizard.visit != visit) return@LaunchedEffect
                Magic.explorationFailed()
                Log.e("MoodWizard", "Cannot load sky", e)
                loading = if (fx == null) "加载失败，请返回首页重试" else "虚拟场景不可用 · 保留现实特效"
            }
            awaitCancellation()
        } finally {
            if (wizard.visit == visit && !wizard.exploring) Magic.stopExploring()
            fx = null
            runCatching { layer.destroy() }
            lib.dispose()
        }
    }
    LaunchedEffect(ready, life) {
        if (!ready) return@LaunchedEffect
        life.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val hmd = runCatching { HMDTrackingProvider().also { it.start() } }.getOrNull()
            rig.frame = 0
            var first = true
            try {
                while (isActive) withFrameNanos {
                    val t = SystemClock.elapsedRealtime()
                    Magic.tick(t)
                    rig.tick(root, fx, controls, hmd, t, wizard)
                    fx?.let { scene ->
                        if (wizard.exploring && !scene.root.selfEnabled) scene.root.enabled = true
                    }
                    if (first) {
                        Log.i(
                            "MoodWizard",
                            "First draw: tracked=" +
                                rig.head.tracked +
                                ", panels=" +
                                controls.size +
                                " route=" +
                                wizard.route,
                        )
                        first = false
                    }
                }
            } finally {
                runCatching { hmd?.stop() }
            }
        }
    }
    LaunchedEffect(ready, life) {
        if (!ready) return@LaunchedEffect
        life.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            wizard.start(this)
            Magic.captureNow = {
                if (!Magic.busy) {
                    Magic.busy = true
                    launch {
                        try {
                            Magic.say("只取一帧，正在拾光…", 12000)
                            val frame = captureView(Magic.app)
                            ensureActive()
                            Magic.receive(frame, "眼前一帧")
                        } catch (e: CancellationException) {
                            Magic.notice = ""
                            throw e
                        } catch (e: Exception) {
                            Magic.say((e.message ?: "取色失败") + " · 可改用照片", 5500)
                        } finally {
                            Magic.busy = false
                        }
                    }
                }
            }
            try {
                var tracking: Job? = null
                var mapping: Job? = null
                while (isActive) {
                    val after = Magic.afterPermission
                    if (after == "room" || after == "roomHands") {
                        Magic.afterPermission = null
                        Magic.refresh()
                        wizard.permissionResult(after)
                    }
                    Magic.checkPermissionResult()
                    if (!wizard.exploring && mapping?.isActive == true) {
                        mapping.cancelAndJoin()
                        rig.field.clear()
                        Magic.surfaceCount = 0
                    }
                    if (wizard.exploring && Magic.scanPending && mapping?.isActive != true) {
                        Magic.scanPending = false
                        Magic.armed = false
                        Magic.setRealm(Realm.VEIL)
                        Magic.surfaceCount = 0
                        mapping = launch {
                            Magic.scanning = true
                            try {
                                val n = rig.field.refresh(Magic.app, root)
                                Magic.surfaceCount = n
                                Magic.say(if (n > 0) "已识别 ${n} 个平面" else "未发现平面，保留地面碰撞")
                                Log.i("MoodWizard", "Plane count=" + n)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Magic.surfaceCount = 0
                                Magic.say("平面暂不可用，保留地面碰撞")
                                Log.w("MoodWizard", "Plane refresh " + e.javaClass.simpleName)
                            } finally {
                                Magic.scanning = false
                            }
                        }
                    }
                    if (!Magic.has(CONTACT_PERMISSION) && Magic.surfaceCount > 0) {
                        rig.field.clear()
                        Magic.surfaceCount = 0
                    }
                    if (Magic.hands && tracking == null && wizard.route != WizardRoute.HOME) {
                        tracking = launch {
                            try {
                                track(root, rig.head, rig.hands, wizard)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("MoodWizard", "hands", e)
                                Magic.say("手势暂时不可用，可使用按钮")
                            }
                        }
                    }
                    if ((!Magic.hands || wizard.route == WizardRoute.HOME) && tracking != null) {
                        tracking.cancelAndJoin()
                        tracking = null
                        Magic.armed = false
                    }
                    if (!Magic.camera) Magic.armed = false
                    delay(450)
                }
            } finally {
                wizard.background()
                Magic.armed = false
                Magic.captureNow = null
                rig.hands.clear()
                Magic.scanPending = false
                rig.field.clear()
                Magic.surfaceCount = 0
            }
        }
    }
}
