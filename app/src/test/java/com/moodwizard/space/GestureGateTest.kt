package com.moodwizard.space

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureGateTest {
    private val gate = GestureGate()

    private fun right(x: Float = 0f) = Point3(x, -0.20f, -0.5f)

    private fun span(t: Long, distance: Float, immersed: Boolean = false, armed: Boolean = false) =
        gate.update(t, right(0f), right(distance), 0.95f, armed, immersed)

    private fun hand(t: Long, value: Float, x: Float = 0f, armed: Boolean = true) =
        gate.update(t, null, right(x), value, armed, false)

    private fun open(t: Long = 0L) {
        assertEquals(Cue.NONE, hand(t, 0f))
        assertEquals(Cue.NONE, hand(t + 50, 0f))
        assertEquals(Cue.NONE, hand(t + 100, 0f))
    }

    private fun palms(t: Long, width: Float, sky: Boolean = true, y: Float = -.24f) =
        gate.update(t, Point3(-width / 2, y, -.48f), Point3(width / 2, y, -.48f), 0f, false, sky)

    @Test
    fun enterOnceAndWaitForRelease() {
        for (t in 0L..300L step 50) assertEquals(Cue.NONE, palms(t, .12f, false))
        assertEquals(Cue.ENTER, palms(340, .12f, false))
        for (t in 350L..850L step 50) assertEquals(Cue.NONE, palms(t, .12f, false))
        palms(880, .21f, false)
        for (t in 900L..1200L step 50) palms(t, .12f, false)
        assertEquals(Cue.ENTER, palms(1240, .12f, false))
    }

    @Test
    fun relaxedSeparationDuringTransitionNeverCancelsEntry() {
        for (t in 0L..4000L step 40) assertEquals(Cue.NONE, palms(t, if (t < 680) .1f else .65f))
    }

    @Test
    fun buttonEntryAlreadyOpenIsStable() {
        for (t in 0L..4200L step 30) assertEquals(Cue.NONE, palms(t, .57f))
    }

    @Test
    fun intentionalExitRequiresFreshCloseAndSymmetricPull() {
        for (t in 0L..2200L step 50) assertEquals(Cue.NONE, palms(t, .18f))
        for (t in 2250L..2450L step 50) assertEquals(
            Cue.NONE,
            palms(t, .18f + (t - 2200L) * .0016f),
        )
        for (t in 2500L..2850L step 50) assertEquals(Cue.NONE, palms(t, .58f))
        assertEquals(Cue.EXIT, palms(2880L, .58f))
        for (t in 2900L..3500L step 50) assertEquals(Cue.NONE, palms(t, .58f))
    }

    @Test
    fun droppedHandOrOcclusionCancelsPendingExit() {
        for (t in 0L..2200L step 50) palms(t, .16f)
        gate.update(2250, null, null, Float.NaN, false, true)
        palms(2300, .32f)
        for (t in 2370L..3900L step 50) assertEquals(Cue.NONE, palms(t, .55f))
    }

    @Test
    fun oneHandMovingAndTrackedJumpCannotExit() {
        for (t in 0L..2200L step 50) palms(t, .20f)
        for (t in 2250L..3450L step 50) {
            val x = .10f + minOf(.50f, (t - 2200L) * .001f)
            assertEquals(
                Cue.NONE,
                gate.update(t, Point3(-.1f, -.2f, -.48f), Point3(x, -.2f, -.48f), 0f, false, true),
            )
        }
        for (t in 3500L..4000L step 50) palms(t, .2f)
        for (t in 4050L..4800L step 50) assertEquals(Cue.NONE, palms(t, .7f))
    }

    @Test
    fun manualReturnDoesNotReenterOnClosedHands() {
        palms(0, .1f)
        for (t in 50L..2500L step 50) assertEquals(Cue.NONE, palms(t, .11f, false))
    }

    @Test
    fun shakeSwitchesOnceInEitherDirectionWithCooldown() {
        for (sign in listOf(1, -1)) {
            gate.reset()
            val events =
                (0..20).map { i ->
                    hand(i * 40L, 0f, sign * (5 - kotlin.math.abs(i % 10 - 5)) * .036f, false)
                }
            assertEquals(1, events.count { it == Cue.CHANGE })
            assertEquals(0, events.count { it == Cue.CAPTURE })
        }
    }

    @Test
    fun driftAndJitterDoNotChangeAtmosphere() {
        for (i in 0..25) assertEquals(Cue.NONE, hand(i * 35L, 0f, i * .016f, false))
        for (i in 0..52) assertEquals(Cue.NONE, hand(1200 + i * 35L, 0f, (i % 3) * .03f, false))
    }

    @Test
    fun initialControlPinchIsIgnoredEvenWhenHeld() {
        hand(0, 0.95f, armed = false)
        for (t in 40L..960L step 40) assertEquals(Cue.NONE, hand(t, 0.98f))
        open(1000)
        for (t in listOf(1150L, 1250, 1350, 1450, 1499)) assertEquals(Cue.NONE, hand(t, 0.87f))
        assertEquals(Cue.CAPTURE, hand(1500, 0.95f))
        for (t in 1550L..3100L step 50) assertEquals(Cue.NONE, hand(t, 0.97f))
    }

    @Test
    fun lostTrackingAndInvalidValuesNeverFire() {
        open()
        for (t in 150L..450L step 50) hand(t, 0.91f)
        assertEquals(Cue.NONE, gate.update(500, null, null, 1f, true, false))
        for (t in 550L..1000L step 50) assertEquals(Cue.NONE, hand(t, 0.93f))
        open(1100)
        for (t in 1250L..1550L step 50) hand(t, 0.9f)
        assertEquals(Cue.NONE, hand(1600, Float.NaN))
        assertEquals(Cue.NONE, hand(1620, 1f, Float.POSITIVE_INFINITY))
        assertEquals(Cue.NONE, hand(1650, 1f))
    }

    @Test
    fun frameGapAndClockResetDiscardPartialGesture() {
        open()
        hand(150, 1f)
        hand(250, 1f)
        hand(350, 1f)
        assertEquals(Cue.NONE, hand(620, 1f))
        assertEquals(Cue.NONE, hand(0, 1f))
        gate.reset()
        for (t in 5L..800L step 50) assertEquals(Cue.NONE, hand(t, 1f))
    }

    @Test
    fun pinchIsCancelledByDisarmingOrImmersion() {
        open()
        for (t in 150L..400L step 50) hand(t, 0.94f)
        assertEquals(Cue.NONE, hand(440, 0.94f, armed = false))
        for (t in 500L..900L step 50) assertEquals(Cue.NONE, hand(t, 0.94f))
        open(1000)
        for (t in 1150L..1350L step 50) hand(t, 1f)
        for (t in 1400L..1900L step 50) assertEquals(
            Cue.NONE,
            gate.update(t, null, right(), 1f, true, true),
        )
    }

    @Test
    fun twoHandsTakePrecedenceOverPendingPinch() {
        open()
        for (t in 150L..450L step 50) hand(t, 0.94f)
        assertEquals(Cue.NONE, span(500, 0.13f, armed = true))
        span(580, 0.13f, armed = true)
        span(660, 0.13f, armed = true)
        span(740, 0.13f, armed = true)
        assertEquals(Cue.ENTER, span(840, 0.13f, armed = true))
    }

    @Test
    fun rejectSlowMotionJitterDepthChangeAndSingleJump() {
        open()
        for (i in 1..16) assertEquals(Cue.NONE, hand(100L + 50 * i, 0f, i * 0.019f))
        for (i in 1..20) assertEquals(
            Cue.NONE,
            hand(900L + 30 * i, 0f, if (i % 2 == 0) 0.33f else 0.279f),
        )
        assertEquals(Cue.NONE, hand(1520, 0f, -0.2f))
        gate.reset()
        open()
        for (i in 1..8) assertEquals(
            Cue.NONE,
            gate.update(
                100L + 35 * i,
                null,
                Point3(i * 0.04f, 1.2f, -0.5f - i * 0.05f),
                0f,
                true,
                false,
            ),
        )
    }

    @Test
    fun palmsApproachingDoNotTriggerEarlyCapture() {
        for (t in 0L..100L step 50) {
            gate.update(t, right(-0.36f), right(0.36f), 0f, true, false)
        }
        for (i in 1..7) {
            val dx = 0.36f - i * 0.043f
            assertEquals(
                Cue.NONE,
                gate.update(100L + i * 30, right(-dx), right(dx), 0f, true, false),
            )
        }
        for (t in listOf(390L, 470L)) assertEquals(
            Cue.NONE,
            gate.update(t, right(-0.06f), right(0.06f), 0f, true, false),
        )
        gate.update(550, right(-0.06f), right(0.06f), 0f, true, false)
        assertEquals(Cue.ENTER, gate.update(650, right(-0.06f), right(0.06f), 0f, true, false))
    }

    @Test
    fun missingRightHandBreaksAnUnfinishedSwipe() {
        open()
        for (i in 1..4) assertEquals(Cue.NONE, hand(100L + i * 35, 0f, i * 0.046f))
        assertEquals(Cue.NONE, gate.update(255, null, null, 0f, true, false))
        for (i in 5..8) assertEquals(Cue.NONE, hand(100L + i * 35, 0f, i * 0.046f))
    }

    private fun sample(
        t: Long,
        x: Float = 0f,
        y: Float = -.2f,
        z: Float = -.50f,
        pinch: Float = 0f,
        sky: Boolean = false,
        arm: Boolean = false,
        left: Point3? = null,
    ) = gate.update(t, left, Point3(x, y, z), pinch, arm, sky)

    private fun wave(
        start: Long,
        dx: Float = 0f,
        dy: Float = 0f,
        dz: Float = 0f,
        interval: Long = 40L,
        sky: Boolean = false,
        arm: Boolean = false,
        left: Point3? = null,
    ) =
        (0..10)
            .map { i ->
                val u = (5 - kotlin.math.abs(i - 5)) / 5f
                sample(
                    start + i * interval,
                    dx * u,
                    -.2f + dy * u,
                    -.5f + dz * u,
                    sky = sky,
                    arm = arm,
                    left = left,
                )
            }
            .filterNot { it == Cue.NONE }

    @Test
    fun depthGesturesToggleInEitherDirectionAndCannotImmediatelyReverse() {
        for (sign in listOf(1, -1)) {
            gate.reset()
            assertEquals(listOf(Cue.ENTER), wave(0, dz = .17f * sign))
            assertTrue(wave(460, dz = -.17f * sign, sky = true).isEmpty())
            assertEquals(listOf(Cue.EXIT), wave(2400, dz = -.17f * sign, sky = true))
            assertTrue(wave(2900, dz = .17f * sign).isEmpty())
        }
    }

    @Test
    fun wavesAreRecognisedAtDifferentSampleRatesAndWithSmallCrossAxisMotion() {
        for (dt in listOf(17L, 33L, 50L, 80L)) {
            gate.reset()
            assertEquals(listOf(Cue.CHANGE), wave(0, .168f, .024f, -.053f, dt))
            gate.reset()
            assertEquals(listOf(Cue.ENTER), wave(0, -.03f, .056f, -.173f, dt))
        }
        gate.reset()
        val cues = listOf(0f, .08f, .161f, .08f, 0f).mapIndexed { i, x -> sample(i * 92L, x) }
        assertEquals(Cue.CHANGE, cues.last())
    }

    @Test
    fun horizontalWorksInSkyWithRestingLeftHand() {
        sample(0, sky = true)
        assertEquals(
            listOf(Cue.CHANGE),
            wave(1940, .18f, sky = true, left = Point3(-.45f, -.69f, -.45f)),
        )
    }

    @Test
    fun verticalAndDiagonalWavesAreUnambiguousNoOps() {
        assertTrue(wave(0, dy = .25f).isEmpty())
        assertTrue(wave(1000, .176f, dz = .156f).isEmpty())
        assertTrue(wave(2000, .16f, dy = .156f).isEmpty())
        assertTrue(wave(3000, .040f).isEmpty())
        assertTrue(wave(4000, dz = .18f, interval = 200L).isEmpty())
    }

    @Test
    fun straightReachTrackingTeleportAndLostHandDoNotChange() {
        for (i in 0..9) assertEquals(Cue.NONE, sample(i * 30L, z = -.3f - i * .041f))
        gate.reset()
        for ((i, x) in listOf(0f, 0f, .26f, .26f, .26f, 0f, 0f, 0f).withIndex()) assertEquals(
            Cue.NONE,
            sample(i * 42L, x = x),
        )
        gate.reset()
        for (i in 0..4) sample(i * 42L, x = .04f * i)
        gate.update(200, null, null, Float.NaN, false, false)
        for (i in 4 downTo 0) assertEquals(Cue.NONE, sample(320 + (4 - i) * 42L, x = .04f * i))
    }

    @Test
    fun sameHeightIdleLeftHandDoesNotBlockRightHand() {
        val left = Point3(-.37f, -.21f, -.48f)
        assertEquals(listOf(Cue.CHANGE), wave(0, .178f, left = left))
        assertEquals(listOf(Cue.ENTER), wave(1200, dz = .18f, left = left))
    }

    @Test
    fun lightSlowAndAngledWavesAreRecognised() {
        assertEquals(listOf(Cue.CHANGE), wave(0, .084f, .024f, .056f, 120L))
        gate.reset()
        assertEquals(listOf(Cue.ENTER), wave(0, .044f, .049f, -.069f, 120L))
        gate.reset()
        assertEquals(listOf(Cue.ENTER), wave(0, dz = .18f, interval = 145L))
    }

    @Test
    fun briefDropoutAtTheTurnPreservesBothAxes() {
        for (depth in listOf(false, true)) {
            gate.reset()
            val cues =
                (0..10)
                    .map { i ->
                        val offset = (5 - kotlin.math.abs(i - 5)) * .026f
                        when {
                            i == 5 -> gate.update(i * 42L, null, null, Float.NaN, false, false)
                            depth -> sample(i * 42L, z = -.52f - offset, pinch = .34f)
                            else -> sample(i * 42L, x = offset, pinch = .34f)
                        }
                    }
                    .filterNot { it == Cue.NONE }
            assertEquals(listOf(if (depth) Cue.ENTER else Cue.CHANGE), cues)
        }
    }

    @Test
    fun mirroredArmMotionDoesNotSwitchModeOrEffect() {
        for (i in 0..16) {
            val offset = (8 - kotlin.math.abs(i - 8)) * .022f
            val x = .20f + offset
            val z = -.44f - offset * .3f
            assertEquals(Cue.NONE, sample(i * 34L, x, z = z, left = Point3(-x, -.2f, z)))
        }
    }

    @Test
    fun explicitButtonLockCancelsWavesAndCannotShortenAnExistingLock() {
        gate.lock(0, 1100)
        gate.lock(420, 80)
        assertTrue(wave(480, .18f).isEmpty())
        assertEquals(listOf(Cue.CHANGE), wave(1200, .18f))
        gate.lock(1640)
        assertTrue(wave(1700, .18f).isEmpty())
    }

    @Test
    fun captureNeverFiresFromHorizontalOrDepthMotionWhileArmed() {
        assertTrue(wave(0, .2f, arm = true).isEmpty())
        assertTrue(wave(1000, dz = .21f, arm = true).isEmpty())
        assertTrue(wave(2000, .18f, arm = true).isEmpty())
    }

    @Test
    fun captureIsStableStationaryAndOneShotPerArming() {
        open()
        for (t in 150L..450L step 50) {
            assertEquals(Cue.NONE, hand(t, .91f))
            assertFalse(gate.charging)
        }
        assertEquals(Cue.CAPTURE, hand(500, .91f))
        open(1200)
        for (t in 1350L..1800L step 50) assertEquals(Cue.NONE, hand(t, 1f))
        hand(1900, 0f, armed = false)
        open(2000)
        for (t in 2150L..2450L step 50) hand(t, .91f)
        assertEquals(Cue.CAPTURE, hand(2500, .91f))
    }

    @Test
    fun movingPinchWhileArmedCannotTakeAPhotoOrLaunch() {
        open()
        for (i in 0..10) assertEquals(
            Cue.NONE,
            sample(150 + i * 40L, x = i * .023f, pinch = .95f, arm = true),
        )
        assertEquals(Cue.NONE, sample(595, x = .25f, pinch = 0f, arm = true))
        assertFalse(gate.charging)
    }

    private fun charge(start: Long = 0L, sky: Boolean = false) {
        for (t in 0L..100L step 50) assertEquals(Cue.NONE, sample(start + t, sky = sky))
        for (t in 150L..500L step 50) assertEquals(
            Cue.NONE,
            sample(start + t, pinch = .98f, sky = sky),
        )
        assertTrue(gate.charging)
        assertTrue(gate.charge in .2f..1f)
    }

    @Test
    fun aThrowHasSignedMetresPerSecondAndRetainsItsChargeAfterRelease() {
        charge()
        assertEquals(Cue.NONE, sample(540, z = -.54f, pinch = .99f))
        assertEquals(Cue.NONE, sample(580, z = -.58f, pinch = .87f))
        assertEquals(Cue.NONE, sample(620, z = -.62f, pinch = .86f))
        val energy = gate.charge
        assertEquals(Cue.THROW, sample(660, z = -.66f))
        assertTrue(gate.launchVelocity.z in -1.2f..-.65f)
        assertEquals(0f, gate.launchVelocity.x, .001f)
        assertEquals(energy, gate.launchCharge, .0001f)
        assertTrue(gate.launchCharge > 0f)
        assertFalse(gate.charging)
        assertEquals(0f, gate.charge, .0f)
        assertTrue(wave(700, .18f).isEmpty())
        assertEquals(energy, gate.launchCharge, .0001f)
        gate.reset()
        assertEquals(0f, gate.launchCharge, .0f)
        assertEquals(Point3(0f, 0f, 0f), gate.launchVelocity)
    }

    @Test
    fun throwingWorksInSkyAndAcceptsGradualRelease() {
        sample(0, sky = true)
        charge(1900, sky = true)
        for (i in 1..3) assertEquals(
            Cue.NONE,
            sample(2400 + 40L * i, x = -.036f * i, y = -.2f + .025f * i, pinch = .84f, sky = true),
        )
        assertEquals(Cue.NONE, sample(2550, x = -.14f, y = -.082f, pinch = .48f, sky = true))
        assertEquals(Cue.THROW, sample(2580, x = -.15f, y = -.06f, pinch = .12f, sky = true))
        assertTrue(gate.launchVelocity.x < 0f && gate.launchVelocity.y > 0f)
    }

    @Test
    fun longPinchCapsEnergyButStationaryReleaseIsSafe() {
        charge()
        for (t in 550L..2350L step 50) assertEquals(Cue.NONE, sample(t, pinch = .94f))
        assertEquals(1f, gate.charge, 0f)
        assertEquals(Cue.NONE, sample(2400))
        assertFalse(gate.charging)
    }

    @Test
    fun tapsSlowDragsAndReleaseOnlyJumpsAreNeverThrows() {
        sample(0)
        sample(100)
        sample(125, pinch = .98f)
        sample(170, z = -.56f, pinch = .93f)
        assertEquals(Cue.NONE, sample(208, z = -.63f))
        charge(700)
        for (i in 1..10) sample(1200L + i * 60L, z = -.50f - i * .015f, pinch = .85f)
        assertEquals(Cue.NONE, sample(1860, z = -.66f))
        charge(2300)
        assertEquals(Cue.NONE, sample(2840, z = -.62f))
        charge(3100)
        sample(3650, z = -.56f, pinch = .92f)
        sample(3700, z = -.62f, pinch = .98f)
        sample(3750, z = -.64f, pinch = .99f)
        sample(3800, z = -.64f, pinch = .99f)
        assertEquals(Cue.NONE, sample(3850, z = -.64f))
    }

    @Test
    fun losingHandSwitchingModesOrLockingCancelsCharge() {
        for (action in 0..7) {
            gate.reset()
            charge()
            sample(540, z = -.555f, pinch = .94f)
            sample(580, z = -.61f, pinch = .93f)
            val cue =
                when (action) {
                    0 -> gate.update(620, null, null, 0f, false, false)
                    1 -> sample(620, z = -.66f, arm = true)
                    2 -> sample(620, z = -.66f, sky = true)
                    3 -> sample(620, z = -.66f, pinch = Float.NaN)
                    4 -> sample(620, z = -.66f, left = Point3(-.08f, -.2f, -.66f))
                    5 -> sample(780, z = -.66f)
                    6 -> sample(620, z = -.95f)
                    else -> {
                        gate.lock(610)
                        sample(620, z = -.66f)
                    }
                }
            assertEquals("case $action", Cue.NONE, cue)
            assertFalse(gate.charging)
            assertEquals(Cue.NONE, sample(810, z = -.67f))
        }
    }

    @Test
    fun backwardsOrDownwardDropIsNotADeliberateCast() {
        for (axis in 0..1) {
            gate.reset()
            charge()
            for (i in 1..4) {
                val y = if (axis == 0) -.2f - i * .04f else -.2f
                val z = if (axis == 0) -.5f else -.5f + i * .04f
                assertEquals(
                    Cue.NONE,
                    sample(500 + i * 42L, y = y, z = z, pinch = if (i < 4) .94f else .08f),
                )
            }
        }
    }

    @Test
    fun waitingForPalmsResetsAfterTimeoutLossOrExplicitLock() {
        for (i in 0..2) {
            gate.reset()
            for (t in 0L..2200L step 50) palms(t, .17f)
            assertTrue(gate.waitingToOpen)
            when (i) {
                0 -> gate.lock(2210)
                1 -> gate.update(2250, null, null, 0f, false, true)
                else -> for (t in 2250L..5750L step 50) palms(t, .33f)
            }
            assertFalse(gate.waitingToOpen)
        }
    }

    @Test
    fun oneNoisyPeakAtLowRateCannotImpersonateAFullWave() {
        for (horizontal in listOf(false, true)) {
            gate.reset()
            for ((i, v) in listOf(0f, 0f, .145f, 0f, 0f, 0f).withIndex()) {
                val event =
                    if (horizontal) sample(i * 91L, x = v) else sample(i * 91L, z = -.5f - v)
                assertEquals(Cue.NONE, event)
            }
        }
    }

    @Test
    fun softGripAndShortArcCastWithRestingLeftHand() {
        val left = Point3(-.2f, -.22f, -.45f)
        for (i in 0..7) {
            val grip = if (i < 2) .35f else .69f
            val dz = (i - 5).coerceAtLeast(0) * .017f
            assertEquals(Cue.NONE, sample(38L * i, .21f, z = -.5f - dz, pinch = grip, left = left))
        }
        assertTrue(gate.charging)
        assertEquals(Cue.THROW, sample(304L, .21f, z = -.552f, pinch = .35f, left = left))
        assertTrue(gate.launchVelocity.z < -.30f)
        assertTrue(gate.launchCharge > 0f)
    }

    @Test
    fun releaseBeforeCompletingTheArcCanLaunchOnce() {
        charge()
        sample(535, z = -.514f, pinch = .73f)
        assertEquals(Cue.NONE, sample(570, z = -.524f, pinch = .33f))
        assertFalse(gate.charging)
        assertEquals(Cue.THROW, sample(605, z = -.558f, pinch = .1f))
        assertEquals(Cue.NONE, sample(640, z = -.597f, pinch = .1f))
        assertTrue(gate.launchVelocity.z < -.3f)
    }

    @Test
    fun gradualOpeningContributesToVelocity() {
        charge()
        sample(535, z = -.504f, pinch = .61f)
        sample(570, z = -.519f, pinch = .46f)
        sample(605, z = -.543f, pinch = .41f)
        assertEquals(Cue.THROW, sample(640, z = -.567f, pinch = .32f))
    }

    @Test
    fun shortOcclusionNeedsPositiveGripBeforeContinuingTheCast() {
        for (resume in listOf(false, true)) {
            gate.reset()
            charge()
            sample(530, z = -.522f, pinch = .81f)
            assertEquals(Cue.NONE, gate.update(560, null, null, 0f, false, false))
            assertFalse(gate.charging)
            assertEquals(Cue.NONE, sample(590, z = -.557f, pinch = if (resume) .76f else 0f))
            assertEquals(if (resume) Cue.THROW else Cue.NONE, sample(620, z = -.58f))
        }
    }

    @Test
    fun aClickThenMotionOrALateFollowThroughCannotLaunch() {
        charge()
        assertEquals(Cue.NONE, sample(540, z = -.5f))
        assertEquals(Cue.NONE, sample(580, z = -.57f))
        charge(900)
        sample(1440, z = -.515f, pinch = .71f)
        assertEquals(Cue.NONE, sample(1480, z = -.524f, pinch = .22f))
        assertEquals(Cue.NONE, sample(1590, z = -.607f))
    }

    @Test
    fun invalidPinchCannotServeAsAReleaseOrBridgeAnArmedPhoto() {
        charge()
        sample(530, z = -.54f, pinch = .93f)
        assertEquals(Cue.NONE, sample(560, z = -.56f, pinch = Float.NaN))
        assertEquals(Cue.NONE, sample(590, z = -.59f))
        open(1000)
        for (t in 1150L..1450L step 50) hand(t, .96f)
        assertEquals(Cue.NONE, hand(1480, Float.NaN))
        for (t in 1510L..2000L step 35) assertEquals(Cue.NONE, hand(t, .96f))
    }

    @Test
    fun releaseJitterDoesNotLaunchWhenPalmWasStillBeforeRelease() {
        charge()
        assertEquals(Cue.NONE, sample(540, z = -.524f))
        assertEquals(Cue.NONE, sample(580, z = -.564f))
    }

    @Test
    fun pullingHandBackBeforeReleaseDoesNotCastTheEarlierPush() {
        charge()
        sample(540, z = -.58f, pinch = .85f)
        sample(580, z = -.66f, pinch = .87f)
        sample(630, z = -.64f, pinch = .78f)
        assertEquals(Cue.NONE, sample(680, z = -.61f))
    }
}
