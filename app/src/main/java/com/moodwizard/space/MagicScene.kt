package com.moodwizard.space

enum class MagicScene(val label: String, val track: String) {
    FOREST("流萤秘境", "forest.m4a"),
    COAST("星光潮汐", "shore.m4a"),
    ISLAND("月汐星岛", "grove.m4a");

    fun next() = entries[(ordinal + 1) % entries.size]
}

internal enum class SceneReadiness {
    CLOSED,
    LOADING,
    READY,
    FAILED,
}

/** A request is consumed once, on a tracked frame. It is never inferred from glass brightness. */
internal data class ExploreState(
    val scene: MagicScene = MagicScene.FOREST,
    val mode: Realm = Realm.VEIL,
    val readiness: SceneReadiness = SceneReadiness.CLOSED,
    val pending: Boolean = false,
    val forestAvailable: Boolean = true,
) {
    val hasWorld
        get() = readiness == SceneReadiness.READY

    val wantsWorld
        get() = mode == Realm.SKY || pending

    val primary
        get() =
            when {
                mode == Realm.SKY -> "返回现实"
                pending -> "留在现实"
                else -> "入境"
            }

    fun available(to: MagicScene) =
        (readiness == SceneReadiness.READY || readiness == SceneReadiness.LOADING) &&
            (to != MagicScene.FOREST || forestAvailable)

    fun choose(to: MagicScene, blocked: Boolean = false): ExploreState {
        if (blocked || !available(to)) return this
        return copy(scene = to, pending = mode == Realm.VEIL)
    }

    fun stayInRoom() = copy(mode = Realm.VEIL, pending = false)

    fun withoutForest() =
        if (scene == MagicScene.FOREST) copy(forestAvailable = false, scene = MagicScene.COAST)
        else copy(forestAvailable = false)

    fun loaded() =
        if (readiness == SceneReadiness.LOADING) copy(readiness = SceneReadiness.READY) else this

    fun failed() =
        if (readiness == SceneReadiness.LOADING)
            stayInRoom().copy(readiness = SceneReadiness.FAILED)
        else this

    fun frame(tracked: Boolean, foreground: Boolean, blocked: Boolean): ExploreState {
        if (!pending || !hasWorld || !tracked || !foreground || blocked) return this
        return copy(pending = false, mode = Realm.SKY)
    }

    companion object {
        fun fromHome() = ExploreState(readiness = SceneReadiness.LOADING, pending = true)
    }
}

/** Each slice starts from its current value, also when the visitor changes their mind mid-fade. */
internal class SceneBlend(private val seconds: Float = .87f, private val stagger: Boolean = true) {
    private val slots = if (stagger) 9 else 1
    private val weights = Array(slots) { FloatArray(MagicScene.entries.size) }
    private val from = Array(slots) { FloatArray(MagicScene.entries.size) }
    var target = MagicScene.FOREST
        private set

    private var progress = 1f
    val settled
        get() = progress >= 1f

    init {
        snap(target)
    }

    fun snap(scene: MagicScene) {
        target = scene
        progress = 1f
        for (v in weights) {
            v.fill(0f)
            v[scene.ordinal] = 1f
        }
    }

    fun amount(scene: MagicScene, sector: Int = -1) = weights[sector + 1][scene.ordinal]

    fun step(scene: MagicScene, dt: Float) {
        if (target != scene) {
            for (i in weights.indices) weights[i].copyInto(from[i])
            target = scene
            progress = 0f
        }
        if (settled) return
        progress = (progress + dt.coerceAtLeast(0f) / seconds).coerceAtMost(1f)
        if (settled) {
            snap(scene)
            return
        }
        for (i in weights.indices) {
            val k =
                if (i == 0) smooth(progress)
                else smooth((progress - minOf(i - 1, 9 - i) * .058f) / .768f)
            val v = weights[i]
            for (j in v.indices) v[j] = from[i][j] * (1 - k)
            v[scene.ordinal] += k
        }
    }
}
