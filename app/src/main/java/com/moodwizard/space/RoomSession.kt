package com.moodwizard.space

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.Entity
import kotlinx.coroutines.*

/** A single foreground Stage owns the room. No camera samples or room files. */
internal class RoomSession(private val root: Entity) {
    var route by mutableStateOf(WizardRoute.HOME)
        private set

    var phase by mutableStateOf(RoomPhase.EMPTY)
        private set

    var style by mutableStateOf(RoomStyle.JELLY)
        private set

    var message by mutableStateOf("")
        private set

    var hasSurface by mutableStateOf(false)
        private set

    val working
        get() = phase == RoomPhase.SCANNING || phase == RoomPhase.PREPARING

    val changing
        get() = route == WizardRoute.ROOM

    val exploring
        get() = route == WizardRoute.EXPLORE

    var visit by mutableIntStateOf(0)
        private set

    val resumed
        get() = foreground?.isActive == true

    val active
        get() = changing && phase == RoomPhase.ACTIVE

    val inWorld
        get() = if (changing) active else Magic.mode == Realm.SKY

    private var foreground: CoroutineScope? = null
    private var operation: Job? = null
    private var request = 0
    private var askSpace = false
    private var current: PaintedRoom? = null
    private var pending: PaintedRoom? = null
    private var guide: ScanGuide? = null
    private var ink: RoomInk? = null
    private var eye = Point3(0f, 1.48f, 0f)
    private var yaw = 0f
    private var pitch = 0f
    private var lost = 0f
    private var tracking = false
    private val reveal = RoomReveal()
    private var origin = eye
    private var lastReported: RoomStyle? = null
    private var checkAt = 0L
    private var panelAt = 0L
    private var desiredDepth = 1.2f
    private var partialSurface: RoomSurface? = null

    fun panelDepth(now: Long, angle: Float): Float {
        if (now >= panelAt) {
            panelAt = now + 120
            val mesh = partialSurface ?: current?.measured
            desiredDepth = mesh?.panelDistance(eye, angle)?.coerceIn(.45f, 1.23f) ?: 1.2f
        }
        return desiredDepth
    }

    private var permissionKind: String? = null

    private class PaintedRoom(parent: Entity, val measured: RoomSurface, val surface: RoomSurface) :
        AutoCloseable {
        val group = parent.group("Transmutation").apply { enabled = false }
        val paint = RoomPaint(group)
        var glow: RoomLight? = null
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            runCatching { group.enabled = false }
            runCatching { glow?.close() }
            runCatching { paint.close() }
            runCatching { group.destroy() }
        }
    }

    fun start(scope: CoroutineScope) {
        foreground = scope
    }

    fun background() {
        foreground = null
        if (changing) {
            forget()
            if (permissionKind == null) message = "已回到原貌，点扫描重新开始"
        }
    }

    fun leave() {
        foreground = null
        forget()
    }

    private fun clearPreview() {
        guide?.close()
        guide = null
        partialSurface = null
    }

    private fun cancelWork() {
        request++
        operation?.cancel()
        operation = null
        clearPreview()
        pending?.close()
        pending = null
    }

    private fun forget() {
        cancelWork()
        askSpace = false
        current?.close()
        current = null
        ink?.close()
        ink = null
        hasSurface = false
        phase = RoomPhase.EMPTY
        lastReported = null
        reveal.reset(style)
        if (changing) Log.i("MoodWizard", "Room phase CLEARED")
    }

    fun navigate(to: WizardRoute) {
        Magic.touched()
        if (to == route) return
        if (changing) forget()
        Magic.armed = false
        Magic.scanPending = false
        Magic.exitReady = false
        Magic.setRealm(Realm.VEIL)
        Magic.notice = ""
        permissionKind = null
        askSpace = false
        if (to == WizardRoute.EXPLORE) {
            visit++
            Magic.startExploring()
        } else Magic.stopExploring()
        route = to
        message = ""
        lost = 0f
        Glass.backdrop(0f)
        Log.i("MoodWizard", "Wizard route " + to)
    }

    fun enableHands() {
        Magic.touched()
        if (!changing || working || Magic.hands) return
        permissionKind = "roomHands"
        Magic.prompt(Magic.app, "roomHands")
    }

    fun permissionResult(kind: String) {
        if (kind != permissionKind || !changing) return
        permissionKind = null
        if (kind == "room") {
            askSpace = Magic.has(CONTACT_PERMISSION)
            message = if (askSpace) "准备扫描，请环顾四周" else "未获空间数据权限，可重试或返回首页"
        } else message = if (Magic.hands) "已开启手势，捏住轻抛施法" else "可用按钮切换和施法"
    }

    fun pick(value: RoomStyle, byHand: Boolean = false) {
        if (!changing || working) return
        Magic.touched()
        if (active && style == value && !byHand) {
            ink?.aim(value, eye, yaw, pitch)
            return
        }
        if (style != value) {
            ink?.reset()
            lastReported = null
            Log.i("MoodWizard", "Room switching " + value)
        }
        style = value
        if (phase == RoomPhase.ORIGINAL) phase = RoomPhase.ACTIVE
        message = ""
        Chimes.sound(0)
    }

    fun toggle() {
        if (!changing || working || current == null) return
        Magic.touched()
        phase = if (active) RoomPhase.ORIGINAL else RoomPhase.ACTIVE
        lastReported = null
        ink?.reset()
        message = ""
        Log.i("MoodWizard", "Room phase " + phase)
        Chimes.sound(0)
    }

    fun primary() {
        Magic.touched()
        if (!changing) return
        when (phase) {
            RoomPhase.ACTIVE,
            RoomPhase.ORIGINAL -> toggle()
            RoomPhase.SCANNING,
            RoomPhase.PREPARING -> {
                cancelWork()
                phase = if (current == null) RoomPhase.EMPTY else RoomPhase.ORIGINAL
                message = if (current == null) "已取消，可重新扫描" else "已取消，保留之前的扫描"
                Log.i("MoodWizard", "Room phase CANCELLED")
            }
            RoomPhase.EMPTY -> scan()
        }
    }

    fun scan() {
        Magic.touched()
        if (!changing || working) return
        if (!Magic.has(CONTACT_PERMISSION)) {
            permissionKind = "room"
            Magic.prompt(Magic.app, "room")
            return
        }
        if (!tracking || foreground == null) {
            askSpace = true
            message = "等待头显定位，请看向光线充足的区域"
            return
        }
        askSpace = false
        permissionKind = null
        val scope = foreground ?: return
        val token = ++request
        phase = RoomPhase.SCANNING
        message = "请慢慢环顾桌面、地面和两侧墙壁"
        ink?.reset()
        // The old view fades while the provider prepares the next sample.
        if (current == null) reveal.reset(style)
        lastReported = null
        clearPreview()
        try {
            guide = ScanGuide(root).also { it.begin(eye) }
        } catch (e: Exception) {
            Log.w("MoodWizard", "Point preview unavailable " + e.javaClass.simpleName)
        }
        Log.i("MoodWizard", "Room phase SCANNING")
        operation =
            scope.launch {
                try {
                    val measured =
                        scanRoom(root, eye, current?.measured) { partial ->
                            if (request == token && changing && Magic.has(CONTACT_PERMISSION)) {
                                message = partial.hint
                                partialSurface = partial
                                if (partial.triangles == 0) guide?.clearSamples()
                                else {
                                    try {
                                        val preview = guide ?: ScanGuide(root).also { guide = it }
                                        preview.show(partial, eye)
                                    } catch (e: Exception) {
                                        clearPreview()
                                        Log.w(
                                            "MoodWizard",
                                            "Scan guide unavailable " + e.javaClass.simpleName,
                                        )
                                    }
                                }
                            }
                        }
                    ensureActive()
                    if (request != token || !changing) return@launch
                    phase = RoomPhase.PREPARING
                    message = ""
                    Log.i("MoodWizard", "Room phase PREPARING")
                    val scanEye = eye
                    partialSurface = measured
                    guide?.show(measured, eye)
                    val refined = withContext(Dispatchers.Default) { refineRoom(measured, scanEye) }
                    ensureActive()
                    if (request != token || !changing) return@launch
                    val surface = if (refined.usable) refined else measured
                    Log.i(
                        "MoodWizard",
                        "Room reconstruction measured=" +
                            measured.triangles +
                            " render=" +
                            surface.triangles,
                    )
                    val room = PaintedRoom(root, measured, surface)
                    pending = room
                    val ray = gazeRay(yaw, pitch)
                    origin =
                        surface.hit(eye, eye.plusV(ray.timesV(8f)))?.point
                            ?: eye.plusV(ray.timesV(1.7f))
                    room.paint.load(surface, eye, origin)
                    ensureActive()
                    try {
                        val lines =
                            withContext(Dispatchers.Default) { LightPaths(surface, origin, eye) }
                        ensureActive()
                        room.glow = RoomLight(room.group, lines)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        Log.w("MoodWizard", "Room glows unavailable " + e.javaClass.simpleName)
                    }
                    ensureActive()
                    if (request != token || !changing) return@launch
                    if (!Magic.has(CONTACT_PERMISSION)) throw SecurityException()
                    if (ink == null) ink = RoomInk(root)
                    current?.close()
                    current = room
                    pending = null
                    reveal.reset(style)
                    hasSurface = true
                    phase = RoomPhase.ACTIVE
                    message = ""
                    Chimes.sound(0)
                    Log.i("MoodWizard", "Room phase ACTIVE style=" + style)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    if (token == request) {
                        Log.w("MoodWizard", "Room scan stopped " + e.javaClass.simpleName)
                        message =
                            when (e) {
                                is SecurityException -> "空间数据权限已关闭"
                                is IllegalStateException ->
                                    e.message?.takeIf { it.any { ch -> ch in '一'..'龥' } }?.take(34)
                                        ?: "未能生成表面，请环顾后重试"
                                else -> "空间扫描暂不可用，请检查追踪后重试"
                            }
                        phase = if (current == null) RoomPhase.EMPTY else RoomPhase.ORIGINAL
                    }
                } finally {
                    if (request == token) {
                        if (phase != RoomPhase.ACTIVE) clearPreview()
                        pending?.close()
                        pending = null
                        operation = null
                    }
                }
            }
    }

    fun updateHead(position: Point3, heading: Float, elevation: Float, valid: Boolean) {
        eye = position
        yaw = heading
        pitch = elevation
        tracking = valid
    }

    fun draw(now: Long, dt: Float, finger: Point3?, charging: Boolean, charge: Float, cast: Cast?) {
        if (!changing || foreground == null) return
        if (!tracking) {
            lost += dt
            if (lost > .22f && (working || current != null)) {
                forget()
                message = "定位中断，已恢复透视。请重新扫描"
            }
            return
        }
        lost = 0f
        if (askSpace) scan()
        if (now >= checkAt) {
            checkAt = now + 220
            if ((working || current != null) && !Magic.has(CONTACT_PERMISSION)) {
                forget()
                message = "空间数据权限已关闭"
                return
            }
        }
        if (guide != null) {
            val visibility =
                if (working) 1f else if (!active) 0f else 1f - smooth((reveal.amount - .06f) / .86f)
            if (visibility < .001f) clearPreview()
            else
                try {
                    guide?.tick(dt, visibility, eye)
                } catch (e: Exception) {
                    clearPreview()
                }
        }
        val room = current ?: return
        if (working && !room.group.selfEnabled) return
        try {
            reveal.tick(dt, active, style)
            if (reveal.amount <= .0001f) {
                if (room.group.selfEnabled) room.group.enabled = false
                return
            }
            room.paint.draw(reveal.style, reveal.amount, origin, reveal.clock, eye, reveal.change)
            if (guide == null && !working)
                room.glow?.let { g ->
                    try {
                        g.draw(reveal, eye)
                    } catch (e: Exception) {
                        Log.w("MoodWizard", "Room light fallback " + e.javaClass.simpleName)
                        g.close()
                        room.glow = null
                    }
                }
            if (!room.group.selfEnabled) room.group.enabled = true
            if (!active) return
            if (reveal.visible && reveal.style == style && lastReported != style) {
                Log.i("MoodWizard", "Room visible style=" + style)
                lastReported = style
            }
            try {
                ink?.draw(
                    room.surface,
                    style,
                    reveal.clock,
                    dt,
                    eye,
                    yaw,
                    finger,
                    charging,
                    charge,
                    cast,
                ) { hit ->
                    room.paint.impact(hit.point, reveal.clock)
                    room.glow?.strike(hit.point, reveal.clock)
                }
            } catch (e: Exception) {
                Log.w("MoodWizard", "Renewing spell effects " + e.javaClass.simpleName)
                runCatching { ink?.close() }
                ink = runCatching { RoomInk(root) }.getOrNull()
            }
        } catch (e: Exception) {
            val at = e.stackTrace.firstOrNull { it.className.startsWith("com.moodwizard.space") }
            Log.e(
                "MoodWizard",
                "Room draw failed " +
                    e.javaClass.simpleName +
                    " at " +
                    at?.fileName +
                    " " +
                    at?.lineNumber,
            )
            runCatching { room.group.enabled = false }
            runCatching { ink?.reset() }
            clearPreview()
            phase = RoomPhase.ORIGINAL
            reveal.reset(style)
            lastReported = null
            message = "已回到原貌，可重选材质或补扫"
        }
    }
}
