package com.moodwizard.space

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/** An invented room corner. Nothing captured from the headset is persisted in these tests. */
class RoomMagicTest {
    private val eye = Point3(0f, 1.5f, 0f)

    private fun wall(xmin: Float = -1f, xmax: Float = 1f, z: Float = -2f) =
        RoomPatch(
            "wall",
            floatArrayOf(xmin, 0f, z, xmin, 3f, z, xmax, 3f, z, xmax, 0f, z),
            intArrayOf(0, 1, 2, 0, 2, 3),
            IntArray(4) { RoomLabel.WALL },
        )

    private val room = RoomSurface(listOf(wall()))

    @Test
    fun allFiveFinishesAcceptButtonAndHandCasts() {
        val hand = Cast(Point3(.1f, 1.3f, -.32f), Point3(0f, .1f, -.7f), .54f, 0f, 0, 0L)
        for (style in RoomStyle.entries) for (fps in listOf(20, 60, 90)) {
            for (shot in listOf(RoomBolt.aim(style, eye, 0f, 0f), RoomBolt.fromHand(style, hand))) {
                val contacts = ArrayList<ContactHit>()
                repeat(fps * 2) { shot.advance(1f / fps, room)?.let { contacts += it } }
                val hit = contacts.single()
                assertEquals("wall", hit.kind)
                assertEquals(-2f, hit.point.z, .0005f)
                assertTrue(hit.normal.z > .99f)
                assertTrue(shot.finished)
                assertEquals(style, shot.style)
                assertTrue(shot.history.size in 2..9)
            }
        }
    }

    @Test
    fun missedShotFadesWithoutInventingAGroundPlane() {
        val spell = RoomBolt.aim(RoomStyle.JELLY, eye, 90f, 0f)
        repeat(150) { assertNull(spell.advance(.02f, room)) }
        assertTrue(spell.finished)
        assertEquals(0f, spell.strength, .0001f)
    }

    @Test
    fun strokeCannotFlyAcrossTheFurnitureEdge() {
        val small = RoomSurface(listOf(wall(0f, 1f)))
        val hit = ContactHit(Point3(.015f, 1.5f, -2f), Point3(0f, 0f, 1f), "wall")
        val mark = RoomTrace.conform(small, hit, .7f)
        assertTrue(mark.faces.size >= 3)
        assertTrue(mark.faces.all { it in mark.vertices.indices })
        assertTrue(mark.vertices.all { it.p.x in -.0001f..0.366f && abs(it.p.z + 1.994f) < .0001f })
        assertTrue(mark.vertices.all { it.u in -.0001f..1.0001f && it.v in -.0001f..1.0001f })
    }

    @Test
    fun projectionRejectsUnrelatedSurfaces() {
        val hit = ContactHit(Point3(.015f, 1.5f, -2f), Point3(0f, 0f, 1f), "wall")
        val hidden = RoomTrace.conform(RoomSurface(listOf(wall(z = -2.26f))), hit, .6f)
        assertTrue(hidden.faces.isEmpty())
    }

    @Test
    fun styleChangeNeverExposesTheWholeUnmodifiedRoom() {
        val state = RoomReveal()
        state.reset(RoomStyle.JELLY)
        repeat(90) { state.tick(.025f, true, RoomStyle.JELLY) }
        assertTrue(state.visible)
        for (k in RoomStyle.entries) {
            repeat(47) {
                state.tick(.023f, true, k)
                assertEquals(1f, state.amount, .00001f)
                assertTrue(state.progress in 0f..1f)
            }
            assertEquals(k, state.style)
            assertTrue(state.visible)
        }
        repeat(30) { state.tick(.022f, false, RoomStyle.PAPER) }
        assertEquals(0f, state.amount, 0f)
        repeat(60) { state.tick(.022f, true, RoomStyle.CYBER) }
        assertTrue(state.visible)
    }

    @Test
    fun rapidSwitchAndComparisonAlwaysRestoreLatestChoice() {
        val r = RoomReveal()
        for (i in 0..101) {
            val style = RoomStyle.entries[i % 5]
            r.tick(.04f, i % 4 != 0, style)
            assertTrue(r.amount in 0f..1f && r.change in 0f..1f)
        }
        repeat(120) { r.tick(.02f, true, RoomStyle.PORCELAIN) }
        assertTrue(r.visible)
        assertEquals(RoomStyle.PORCELAIN, r.style)
    }

    @Test
    fun revealContourLivesOnTheScannedWall() {
        val paths = LightPaths(room, Point3(-.54f, 1f, -2f), eye)
        var count = 0
        for (i in 1..80) {
            paths.contour(.05f * i) { x, y, z, xx, yy, zz ->
                assertTrue(x in -1.001f..1.001f && xx in -1.001f..1.001f)
                assertTrue(y in -.001f..3.001f && yy in -.001f..3.001f)
                assertEquals(-2f, z, .00001f)
                assertEquals(-2f, zz, .00001f)
                count++
            }
        }
        assertTrue(count > 15)
        assertTrue(paths.creases.isEmpty())
    }
}
