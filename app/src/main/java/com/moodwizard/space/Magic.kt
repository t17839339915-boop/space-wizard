package com.moodwizard.space

import android.app.Activity
import android.app.Application
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.*
import android.provider.MediaStore
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*

const val HANDS = "com.picovr.permission.HAND_TRACKING"
const val CAMERA = "android.permission.CAMERA"

object Magic {
    lateinit var app: Application
    var spell by mutableStateOf(Spell())
    internal var exploration by mutableStateOf(ExploreState())
        private set

    val mode
        get() = exploration.mode

    val scene
        get() = exploration.scene

    val worldReady
        get() = exploration.hasWorld

    val forestAvailable
        get() = exploration.forestAvailable

    val navigationBusy
        get() = busy || scanning || scanPending || armed

    fun startExploring() {
        exploration = ExploreState.fromHome()
    }

    fun stopExploring() {
        exploration = ExploreState()
    }

    fun forestUnavailable() {
        exploration = exploration.withoutForest()
        say("森林暂未就绪，可先体验其他场景")
    }

    fun readyToExplore() {
        exploration = exploration.loaded()
    }

    fun explorationFailed() {
        exploration = exploration.failed()
    }

    fun openWhenReady(tracked: Boolean, foreground: Boolean) {
        val updated = exploration.frame(tracked, foreground, navigationBusy)
        if (updated === exploration) return
        exploration = updated
        touched()
        exitReady = false
        android.util.Log.i("MoodWizard", "Space changed: SKY scene=" + scene.name)
        say(if (!forestAvailable && scene == MagicScene.COAST) "森林暂不可用，已进入海岸" else scenery, 1900)
        flare()
    }

    var spellHeld by mutableStateOf(false)
    var uiUntil = 0L
    val scenery
        get() = scene.label

    fun touched() {
        uiUntil = SystemClock.elapsedRealtime() + 295L
        spellHeld = false
    }

    fun switchScene(to: MagicScene) {
        touched()
        val before = exploration
        val updated = before.choose(to, navigationBusy)
        if (updated == before) return
        exploration = updated
        android.util.Log.i("MoodWizard", "Environment selected " + scene.name)
        if (mode == Realm.SKY) {
            say(scenery, 1500)
            flare()
        }
    }

    var armed by mutableStateOf(false)
    var hands by mutableStateOf(false)
    var camera by mutableStateOf(false)
    var holding by mutableStateOf(false)
    var exitReady by mutableStateOf(false)
    var notice by mutableStateOf("")
    private var tipUntil = 0L
    var busy by mutableStateOf(false)
    var quiet by mutableStateOf(false)
    var music by mutableStateOf(true)
    var scanning by mutableStateOf(false)
    var scanPending = false
    var surfaceCount by mutableIntStateOf(0)
    var burstAt = 0L
    var captureNow: (() -> Unit)? = null
    private var armUntil = 0L
    private var muteUntil = 0L
    private var capturedColors: List<Int>? = null
    val index
        get() = spell.kinds.first()

    fun init(context: Application) {
        app = context
        refresh()
        val settings = app.getSharedPreferences("recipes", Context.MODE_PRIVATE)
        quiet = settings.getBoolean("quiet", false)
        music = settings.getBoolean("sceneMusic", true)
    }

    fun refresh() {
        hands = has(HANDS)
        camera = has(CAMERA)
    }

    fun has(key: String) = app.checkSelfPermission(key) == PackageManager.PERMISSION_GRANTED

    fun next() {
        if (busy || armed || scanning) return
        val i = (index + 1) % effects.size
        val base = colorSets[i]
        val palette = capturedColors?.mapIndexed { j, c -> blend(c, base[j], .24f) } ?: base
        spell = Spell(mask = 1 shl i, colors = palette, source = titles[i])
        say(titles[i], 1500)
        flare()
    }

    fun say(message: String, ms: Long = 3800) {
        notice = message
        tipUntil = SystemClock.elapsedRealtime() + ms
    }

    fun tick(t: Long) {
        if (notice.isNotEmpty() && t >= tipUntil) notice = ""
        if (armed && t >= armUntil) {
            armed = false
            say("取景已收起")
        }
    }

    fun toggleMusic() {
        music = !music
        app.getSharedPreferences("recipes", Context.MODE_PRIVATE).edit {
            putBoolean("sceneMusic", music)
        }
    }

    fun silence() {
        quiet = !quiet
        app.getSharedPreferences("recipes", Context.MODE_PRIVATE).edit {
            putBoolean("quiet", quiet)
        }
        Chimes.sound(0)
    }

    fun restoreColors() {
        capturedColors = null
        spell = spell.copy(colors = colorSets[index], source = titles[index])
        say("已恢复氛围配色")
    }

    fun flare() {
        burstAt = SystemClock.elapsedRealtime()
        Chimes.sound(0)
    }

    fun setRealm(target: Realm) {
        if (target == Realm.SKY) {
            if (!navigationBusy) exploration = exploration.choose(scene)
            return
        }
        if (!exploration.wantsWorld) return
        armed = false
        exploration = exploration.stayInRoom()
        android.util.Log.i("MoodWizard", "Space changed: VEIL")
        exitReady = false
        say("现实空间 · " + titles[index], 1700)
        Chimes.sound(2)
    }

    fun arm() {
        refresh()
        if (!camera) {
            say("请先允许单次取景，或从本机选图")
            return
        }
        setRealm(Realm.VEIL)
        armed = true
        armUntil = SystemClock.elapsedRealtime() + 20000
        muteUntil = SystemClock.elapsedRealtime() + 580
        say("松开手指，再捏住 0.35 秒拾色", 4600)
    }

    fun isListening(t: Long) = armed && t > muteUntil && !busy

    fun expose() {
        if (!camera || busy) return
        armed = false
        if (captureNow == null) {
            say("请回到主场景重试")
            return
        }
        captureNow?.invoke()
    }

    suspend fun receive(bitmap: Bitmap, source: String) {
        val colors =
            withContext(Dispatchers.Default) {
                val w = bitmap.width
                val h = bitmap.height
                val pixels = IntArray(w * h)
                try {
                    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                    palette(w, h) { x, y -> pixels[y * w + x] }
                } finally {
                    pixels.fill(0)
                }
            }
        capturedColors = colors
        spell = spell.copy(colors = colors, source = source)
        flare()
        say("已拾取眼前五色", 2500)
    }

    fun leave() {
        armed = false
        holding = false
        stopExploring()
        scanPending = false
        exitReady = false
        spellHeld = false
    }

    fun prompt(context: Context, kind: String) {
        if (busy || scanning) return
        if (exploration.pending && kind in listOf("space", "arm", "now", "image"))
            setRealm(Realm.VEIL)
        refresh()
        if (kind == "space" && has(CONTACT_PERMISSION)) {
            scanPending = true
            return
        }
        if (kind == "arm" && camera && hands) {
            arm()
            return
        }
        if (kind == "now" && camera) {
            expose()
            return
        }
        armed = false
        try {
            context.startActivity(
                Intent(context, ImportActivity::class.java)
                    .putExtra("action", kind)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            say("系统未能打开请求，可试用预设色谱")
        }
    }

    var afterPermission: String? = null

    fun checkPermissionResult() {
        refresh()
        val job = afterPermission ?: return
        afterPermission = null
        when (job) {
            "arm" ->
                if (camera && hands) arm()
                else if (camera) say("未开启手势，请按「拍一帧」") else say("相机未授权，可选用照片或色谱")
            "now" -> if (camera) expose() else say("相机未授权，仍能导入本地照片")
            "roomHands" -> say(if (hands) "可以捏住轻抛" else "可再点已选材质施法")
            "hands" -> say(if (hands) "左右换氛围，前后切空间" else "可轻点氛围名称切换")
            "space" -> if (has(CONTACT_PERMISSION)) scanPending = true else say("未启用空间权限，保留地面碰撞")
        }
    }
}

class ImportActivity : Activity() {
    private val action
        get() = intent.getStringExtra("action")

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (saved != null) return
        if (action == "image") {
            picker(1)
            return
        }
        val requested =
            when (action) {
                "arm" -> listOf(HANDS, CAMERA)
                "hands",
                "roomHands" -> listOf(HANDS)
                "space",
                "room" -> listOf(CONTACT_PERMISSION)
                "now" -> listOf(CAMERA)
                else -> {
                    finish()
                    return
                }
            }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (requested.isEmpty()) done() else requestPermissions(requested.toTypedArray(), 81)
    }

    private fun done() {
        Magic.afterPermission = action
        finish()
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code == 81) done()
    }

    private fun picker(which: Int) {
        val pick =
            when (which) {
                1 -> Intent.ACTION_OPEN_DOCUMENT
                2 -> MediaStore.ACTION_PICK_IMAGES
                else -> Intent.ACTION_GET_CONTENT
            }
        try {
            val i = Intent(pick).setType("image/*")
            if (which != 2) i.addCategory(Intent.CATEGORY_OPENABLE)
            startActivityForResult(i, which)
        } catch (_: Exception) {
            if (which < 3) picker(which + 1)
            else {
                Magic.say("未找到照片选择器，请使用镜头或预设")
                finish()
            }
        }
    }

    @Deprecated("Framework result")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data
        if (result == RESULT_OK && uri != null && uri.scheme == "content" && !Magic.busy) {
            Magic.busy = true
            val ctx = applicationContext
            CoroutineScope(Dispatchers.Main).launch {
                try {
                    val frame =
                        withContext(Dispatchers.IO) {
                            ImageDecoder.decodeBitmap(
                                ImageDecoder.createSource(ctx.contentResolver, uri)
                            ) { decoder, info, _ ->
                                val scale =
                                    minOf(1f, 1280f / maxOf(info.size.width, info.size.height))
                                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                                decoder.setTargetSize(
                                    (info.size.width * scale).toInt().coerceAtLeast(1),
                                    (info.size.height * scale).toInt().coerceAtLeast(1),
                                )
                            }
                        }
                    Magic.receive(frame, "本机照片")
                } catch (_: Exception) {
                    Magic.say("图片无法读取，请换一张照片")
                } finally {
                    Magic.busy = false
                }
            }
        }
        finish()
    }
}
