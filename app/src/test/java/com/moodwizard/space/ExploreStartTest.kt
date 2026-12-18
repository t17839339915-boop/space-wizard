package com.moodwizard.space

import org.junit.Assert.*
import org.junit.Test

class ExploreStartTest {
    private fun ExploreState.tick() = frame(tracked = true, foreground = true, blocked = false)

    @Test
    fun fromHomeWaitsForModelsAndForegroundTrackingThenEntersOnce() {
        val pending = ExploreState.fromHome()
        assertEquals(MagicScene.FOREST, pending.scene)
        assertEquals(Realm.VEIL, pending.mode)
        assertSame(pending, pending.tick())
        val ready = pending.loaded()
        assertSame(ready, ready.frame(false, true, false))
        assertSame(ready, ready.frame(true, false, false))
        assertSame(ready, ready.frame(true, true, true))
        val visible = ready.tick()
        assertEquals(MagicScene.FOREST, visible.scene)
        assertEquals(Realm.SKY, visible.mode)
        assertEquals("返回现实", visible.primary)
        assertFalse(visible.pending)
        repeat(180) { assertSame(visible, visible.tick()) }
    }

    @Test
    fun manualDestinationDuringLoadingWins() {
        val choice = ExploreState.fromHome().choose(MagicScene.ISLAND).choose(MagicScene.COAST)
        assertEquals("留在现实", choice.primary)
        val visible = choice.loaded().tick()
        assertEquals(MagicScene.COAST, visible.scene)
        assertEquals(Realm.SKY, visible.mode)
    }

    @Test
    fun cancelDuringLoadingNeverBouncesBackToTheForest() {
        val cancelled = ExploreState.fromHome().stayInRoom().loaded()
        assertEquals("入境", cancelled.primary)
        repeat(200) { assertSame(cancelled, cancelled.tick()) }
        assertEquals(Realm.VEIL, cancelled.mode)
    }

    @Test
    fun homeAlwaysResetsLastChoiceButRealityDoesNot() {
        val coast = ExploreState.fromHome().loaded().tick().choose(MagicScene.COAST)
        val real = coast.stayInRoom()
        assertFalse(real.wantsWorld)
        assertEquals(MagicScene.COAST, real.scene)
        assertEquals(Realm.SKY, real.choose(real.scene).tick().mode)
        val again = ExploreState.fromHome().loaded().tick()
        assertEquals(MagicScene.FOREST, again.scene)
        assertEquals(Realm.SKY, again.mode)
    }

    @Test
    fun allNineDirectChoicesStayInWorldAndAllowReentryFromReality() {
        for (from in MagicScene.entries) for (to in MagicScene.entries) {
            val start = ExploreState.fromHome().loaded().choose(from).tick()
            val direct = start.choose(to)
            assertEquals(to, direct.scene)
            assertEquals(Realm.SKY, direct.mode)
            assertFalse(direct.pending)
            val reentry = start.stayInRoom().choose(to).tick()
            assertEquals(direct, reentry)
        }
    }

    @Test
    fun failedForestFallsBackAndCanBeRetriedNextVisit() {
        val fallback = ExploreState.fromHome().withoutForest().loaded().tick()
        assertFalse(fallback.forestAvailable)
        assertSame(fallback, fallback.choose(MagicScene.FOREST))
        assertEquals(MagicScene.COAST, fallback.scene)
        val manual =
            ExploreState.fromHome().choose(MagicScene.ISLAND).withoutForest().loaded().tick()
        assertEquals(MagicScene.ISLAND, manual.scene)
        assertTrue(ExploreState.fromHome().forestAvailable)
    }

    @Test
    fun staleLoadFailureAndBlockedActionsCannotEnter() {
        for (state in listOf(ExploreState(), ExploreState.fromHome().failed())) {
            assertFalse(state.loaded().tick().wantsWorld)
            assertFalse(state.hasWorld)
            for (scene in MagicScene.entries) assertSame(state, state.choose(scene))
        }
        val real = ExploreState.fromHome().loaded().stayInRoom()
        for (scene in MagicScene.entries) assertSame(real, real.choose(scene, true))
    }

    @Test
    fun allThreeSceneThumbnailsArePackagedAlongsideTheirAudio() {
        for (scene in MagicScene.entries) {
            val resource = "src/main/res/drawable-nodpi/explore_" + scene.name.lowercase() + ".png"
            java.io.DataInputStream(java.io.File(resource).inputStream().buffered()).use { input ->
                assertEquals(0x89504e47.toInt(), input.readInt())
                input.skipBytes(12)
                assertEquals(256, input.readInt())
                assertEquals(256, input.readInt())
            }
            assertTrue(java.io.File("src/main/assets/" + scene.track).isFile)
        }
    }
}
