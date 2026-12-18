package com.moodwizard.space

import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlin.math.sqrt

internal object Chimes {
    private var pool: SoundPool? = null
    private val soundIds = IntArray(3)
    private val strikes = IntArray(5)

    fun create() {
        if (pool != null) return
        runCatching {
            val player =
                SoundPool.Builder()
                    .setMaxStreams(3)
                    .setAudioAttributes(
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()
                    )
                    .build()
            pool = player
            strikes.indices.forEach { i ->
                runCatching {
                    Magic.app.assets.openFd("room" + i + ".wav").use { fd ->
                        strikes[i] = player.load(fd, 1)
                    }
                }
            }
            soundIds.indices.forEach { i ->
                Magic.app.assets.openFd("stardust" + i + ".wav").use { fd ->
                    soundIds[i] = player.load(fd, 1)
                }
            }
        }
    }

    fun sound(index: Int) {
        if (!Magic.quiet) pool?.play(soundIds[index], 0.45f, 0.45f, 0, 0, 1f)
    }

    fun impact(style: RoomStyle, pan: Float) {
        if (Magic.quiet) return
        val side = pan.coerceIn(-1f, 1f) * .76f
        val sound = strikes[style.ordinal]
        if (sound != 0) pool?.play(sound, .68f * sqrt(1f - side), .68f * sqrt(1f + side), 1, 0, 1f)
        else Chimes.sound(2)
    }

    fun dispose() {
        pool?.release()
        pool = null
    }
}

@Composable
private fun Label(s: String, pt: Int, lines: Int = 1) {
    PanelText(
        s,
        pt,
        weight = if (pt >= 24) FontWeight.SemiBold else FontWeight.Medium,
        lines = lines,
    )
}

@Composable
private fun Pill(text: String, bright: Boolean = false, action: () -> Unit) {
    DockAction(text, primary = bright) {
        Magic.touched()
        action()
    }
}

/** Secondary window is only for setup, alternative input and permissions. */
@Composable
internal fun Setup() {
    val m = Magic
    val nav = LocalSpatialNavigator.current
    fun close() {
        nav.closeWindowContainer("SpellLab", "primary")
    }
    fun ask(key: String) {
        m.touched()
        close()
        m.prompt(m.app, key)
    }
    Column(
        Modifier.fillMaxSize()
            .then(with(Glass) { Modifier.surface(window) })
            .background(Color(0x99101115))
            .verticalScroll(rememberScrollState())
            .padding(34.dp),
        verticalArrangement = Arrangement.spacedBy(19.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Label("星盘", 32) }
            Pill("完成", true) { close() }
        }
        Label("右手左右轻挥切换氛围，前推再收回切换空间。捏住指尖，看到光团后轻送松手。双手合拢可入境，靠近再展开可返回。", 22, lines = 4)
        if (!m.hands) Pill("启用手势", true) { ask("hands") }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.weight(1f)) { Label("声音", 24) }
            Pill(if (m.music) "关闭音乐" else "开启音乐") { m.toggleMusic() }
            Pill(if (m.quiet) "开启音效" else "关闭音效") { m.silence() }
        }
        Label("现实碰撞", 25)
        Label(
            if (m.surfaceCount > 0) "已识别 ${m.surfaceCount} 个可承接魔法的表面，离开应用后清除。"
            else "默认与地面碰撞。允许空间感知后，环顾桌面和周围家具几秒即可识别。",
            21,
            lines = 3,
        )
        Pill(if (m.surfaceCount == 0) "识别周围平面" else "重新识别") { ask("space") }
        Label("拾取此刻的颜色", 25)
        Label("仅在主动拾色时取一帧，提取五色后释放画面。平时挥手和投掷都不会拍照。", 21, lines = 3)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill("捏合拾色") { ask("arm") }
            Pill("拍一帧") { ask("now") }
            Pill("选照片") { ask("image") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill("恢复配色") { m.restoreColors() }
        }
    }
}
