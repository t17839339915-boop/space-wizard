package com.moodwizard.space

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.math.*
import kotlinx.coroutines.*

/** The squared gains sum to one, even across rapid scene selections. */
internal class MusicMix {
    private val blend = SceneBlend(.95f, false)
    private var master = 0f
    private val gains = FloatArray(MagicScene.entries.size)
    val shore
        get() = gain(MagicScene.COAST)

    val grove
        get() = gain(MagicScene.ISLAND)

    val forest
        get() = gain(MagicScene.FOREST)

    fun gain(scene: MagicScene) = gains[scene.ordinal]

    fun advance(dt: Float, active: Boolean, beach: Boolean, ducked: Boolean = false) =
        advance(dt, active, if (beach) MagicScene.COAST else MagicScene.ISLAND, ducked)

    fun advance(dt: Float, active: Boolean, scene: MagicScene, ducked: Boolean = false) {
        val seconds = dt.coerceIn(0f, .12f)
        if (master == 0f) blend.snap(scene)
        if (active) {
            blend.step(scene, seconds)
            master = min(1f, master + seconds / 1.12f)
        } else master = max(0f, master - seconds / .52f)
        val level = smooth(master) * (if (ducked) .09f else .44f)
        for (s in MagicScene.entries) gains[s.ordinal] = level * sqrt(blend.amount(s))
    }

    fun reset() {
        master = 0f
        gains.fill(0f)
    }
}

/**
 * Owns no camera or tracking resources. All players and focus callbacks live on the main thread.
 */
internal class Soundscape(private val context: Context) {
    private val attributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val mix = MusicMix()
    private var granted = false
    private var requested = false
    private var blocked = false
    private var duck = false
    private var closed = false
    private val focus =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(
                { event ->
                    if (requested && !closed)
                        when (event) {
                            AudioManager.AUDIOFOCUS_GAIN -> {
                                granted = true
                                duck = false
                            }
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> duck = true
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> stopImmediately()
                            AudioManager.AUDIOFOCUS_LOSS -> {
                                stopImmediately()
                                blocked = true
                                abandon()
                            }
                        }
                },
                Handler(Looper.getMainLooper()),
            )
            .build()

    private inner class Loop(val file: String) {
        private var player: MediaPlayer? = null
        private var ready = false
        private var playing = false
        private var volume = 0f
        private var failed = false

        fun prepare() {
            if (player != null || failed) return
            try {
                val p = MediaPlayer()
                player = p
                p.setAudioAttributes(attributes)
                context.assets.openFd(file).use { fd ->
                    p.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                }
                p.setVolume(0f, 0f)
                p.setOnPreparedListener {
                    if (player === it && !closed) {
                        it.isLooping = true
                        ready = true
                    }
                }
                p.setOnErrorListener { _, _, _ ->
                    failure()
                    true
                }
                p.prepareAsync()
            } catch (e: Exception) {
                failure()
            }
        }

        fun level(value: Float) {
            val p = player ?: return
            if (!ready || closed) return
            try {
                if (value > 0f && !playing) {
                    p.start()
                    playing = true
                    Log.i("MoodWizard", "Music started " + file)
                }
                if (abs(value - volume) > .0005f || value == 0f && volume != 0f) {
                    p.setVolume(value, value)
                    volume = value
                }
                if (value == 0f && playing) {
                    p.pause()
                    playing = false
                    Log.i("MoodWizard", "Music paused " + file)
                }
            } catch (e: IllegalStateException) {
                failure()
            }
        }

        private fun failure() {
            failed = true
            release()
            Log.w("MoodWizard", "Music unavailable " + file)
            if (!closed) Magic.say("音乐暂时无法播放")
        }

        fun release() {
            player?.let {
                it.setOnPreparedListener(null)
                it.setOnErrorListener(null)
                it.release()
            }
            ready = false
            playing = false
            player = null
            volume = 0f
        }
    }

    private val tracks = MagicScene.entries.associateWith { Loop(it.track) }

    private fun stopImmediately() {
        granted = false
        mix.reset()
        tracks.values.forEach { it.level(0f) }
    }

    private fun abandon() {
        if (requested) {
            requested = false
            audio?.abandonAudioFocusRequest(focus)
        }
        granted = false
        duck = false
    }

    suspend fun follow() {
        var previous = SystemClock.elapsedRealtime()
        try {
            while (currentCoroutineContext().isActive) {
                val time = SystemClock.elapsedRealtime()
                val active = Magic.music && Magic.mode == Realm.SKY && Magic.worldReady
                if (!active) blocked = false
                if (active && !requested && !blocked) {
                    tracks.values.forEach { it.prepare() }
                    granted =
                        audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                    requested = granted
                    if (!granted) {
                        blocked = true
                        Log.i("MoodWizard", "Music focus unavailable")
                    }
                }
                mix.advance((time - previous) / 1000f, active && granted, Magic.scene, duck)
                previous = time
                for ((key, track) in tracks) track.level(mix.gain(key))
                if (!active && mix.shore + mix.grove + mix.forest == 0f) abandon()
                delay(if (active || requested) 32L else 90L)
            }
        } finally {
            stopImmediately()
            closed = true
            abandon()
            tracks.values.forEach { it.release() }
        }
    }
}
