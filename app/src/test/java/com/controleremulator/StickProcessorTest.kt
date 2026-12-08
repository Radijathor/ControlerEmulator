package com.controleremulator

import com.controleremulator.layout.StickOriginMode
import com.controleremulator.pad.StickProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class StickProcessorTest {

    private val eps = 1e-4f

    /** Radius 100, no saturation slack, configurable dead zone. Centre at (0,0). */
    private fun stick(
        mode: StickOriginMode = StickOriginMode.FIXED,
        deadzone: Float = 0.12f,
        saturation: Float = 1f,
        curve: Float = 1f,
        hysteresis: Float = StickProcessor.DEFAULT_HYSTERESIS,
    ) = StickProcessor(mode, 100f, deadzone, saturation, curve, hysteresis)

    @Test
    fun fullDiagonalHasMagnitudeOneNotRootTwo() {
        val s = stick()
        s.press(100f, 100f, 0f, 0f) // thumb at the corner of the bounding square
        assertEquals(1f, s.magnitude, eps)
        assertEquals(0.70710678f, s.outX, eps)
        assertEquals(0.70710678f, s.outY, eps)
        assertTrue(s.outX <= 1f && s.outY <= 1f)
    }

    @Test
    fun faraway_diagonalStillClampsToUnitCircle() {
        val s = stick()
        s.press(900f, -900f, 0f, 0f)
        assertEquals(1f, s.magnitude, eps)
        assertTrue(s.outX > 0f && s.outY < 0f)
    }

    @Test
    fun diagonalAndCardinalReachTheSameSpeed() {
        val a = stick()
        a.press(100f, 0f, 0f, 0f)
        val b = stick()
        b.press(250f, 250f, 0f, 0f)
        assertEquals(a.magnitude, b.magnitude, eps)
    }

    @Test
    fun deadZoneRescalesSoOutputStartsAtZeroAndReachesOne() {
        val s = stick(deadzone = 0.2f, hysteresis = 0f)
        s.press(0f, 0f, 0f, 0f)

        s.move(10f, 0f) // inside the dead zone
        assertEquals(0f, s.outX, eps)

        s.move(20f, 0f) // exactly the edge: no jump, still 0
        assertEquals(0f, s.outX, eps)

        s.move(60f, 0f) // (0.6 - 0.2) / 0.8
        assertEquals(0.5f, s.outX, eps)

        s.move(100f, 0f)
        assertEquals(1f, s.outX, eps)
    }

    @Test
    fun saturationReachesFullDeflectionEarly() {
        val s = stick(saturation = 0.5f, deadzone = 0f)
        s.press(50f, 0f, 0f, 0f)
        assertEquals(1f, s.outX, eps)
        s.move(25f, 0f)
        assertEquals(0.5f, s.outX, eps)
    }

    @Test
    fun curveShapesMagnitudeButKeepsDirection() {
        val s = stick(deadzone = 0f, curve = 2f)
        s.press(0f, 0f, 0f, 0f)
        s.move(0f, -60f) // up on screen
        assertEquals(0.36f, s.magnitude, eps)
        assertEquals(0f, s.outX, eps)
        assertTrue(s.outY < 0f)
    }

    @Test
    fun hysteresisKeepsStickEngagedBetweenExitAndEntry() {
        // entry 0.12, exit 0.10
        val s = stick(deadzone = 0.12f, hysteresis = 0.02f)
        s.press(0f, 0f, 0f, 0f)

        s.move(11f, 0f) // below entry, never engaged
        assertFalse(s.engaged)
        assertEquals(0f, s.outX, eps)

        s.move(13f, 0f) // crosses entry
        assertTrue(s.engaged)
        assertTrue(s.outX > 0f)

        s.move(11f, 0f) // back below entry but above exit: stays engaged
        assertTrue(s.engaged)
        assertTrue(s.outX > 0f)

        s.move(9f, 0f) // below exit: drops
        assertFalse(s.engaged)
        assertEquals(0f, s.outX, eps)

        s.move(11f, 0f) // must climb past entry again
        assertFalse(s.engaged)
    }

    @Test
    fun jitterAcrossTheBoundaryDoesNotChatter() {
        val s = stick(deadzone = 0.12f, hysteresis = 0.02f)
        s.press(0f, 0f, 0f, 0f)
        s.move(12.5f, 0f)
        assertTrue(s.engaged)
        var zeroes = 0
        val wobble = floatArrayOf(11f, 12.5f, 10.5f, 12.2f, 11.4f, 12.9f, 10.2f)
        for (x in wobble) {
            s.move(x, 0f)
            if (s.outX == 0f) zeroes++
        }
        assertEquals("output must never drop to zero while jittering inside the band", 0, zeroes)
    }

    @Test
    fun fixedOriginIsTheElementCentre() {
        val s = stick(StickOriginMode.FIXED, saturation = 0.9f)
        s.press(350f, 250f, 250f, 250f) // landed 100px right of centre
        assertEquals(250f, s.originX, eps)
        assertEquals(250f, s.originY, eps)
        assertEquals(1f, s.outX, eps) // deflected immediately
    }

    @Test
    fun floatingOriginIsTheTouchDownPoint() {
        val s = stick(StickOriginMode.FLOATING, saturation = 0.9f)
        s.press(350f, 250f, 250f, 250f)
        assertEquals(350f, s.originX, eps)
        assertEquals(250f, s.originY, eps)
        assertEquals(0f, s.magnitude, eps) // landing is zero deflection

        s.move(450f, 250f)
        assertEquals(1f, s.outX, eps)
        s.move(550f, 250f) // past the radius: origin does NOT move
        assertEquals(350f, s.originX, eps)
        assertEquals(1f, s.outX, eps)
        s.move(500f, 250f) // 150 from origin, still clamped to full
        assertEquals(1f, s.outX, eps)
    }

    @Test
    fun followingDragsOriginAndHoldsFullDeflectionPastTheRadius() {
        val s = stick(StickOriginMode.FOLLOWING, saturation = 0.9f)
        s.press(350f, 250f, 250f, 250f)
        s.move(550f, 250f) // 200 away, radius 100
        assertEquals(450f, s.originX, eps) // origin dragged to within one radius
        assertEquals(1f, s.outX, eps)

        s.move(650f, 250f) // keeps following
        assertEquals(550f, s.originX, eps)
        assertEquals(1f, s.outX, eps)

        // Because the origin followed, easing back reduces deflection right away,
        // unlike FLOATING where it would still read 1.
        s.move(600f, 250f) // 50px from the new origin
        assertTrue(s.outX < 1f)
        assertTrue(s.outX > 0f)
    }

    @Test
    fun followingDiffersFromFloatingWhenEasingBack() {
        val floating = stick(StickOriginMode.FLOATING)
        val following = stick(StickOriginMode.FOLLOWING)
        for (s in listOf(floating, following)) {
            s.press(0f, 0f, 0f, 0f)
            s.move(300f, 0f)
            s.move(200f, 0f)
        }
        assertEquals(1f, floating.outX, eps)
        assertTrue(following.outX < 1f)
    }

    @Test
    fun knobIsClampedToTheRadiusNotTheRawThumb() {
        val s = stick(StickOriginMode.FLOATING)
        s.press(0f, 0f, 0f, 0f)
        s.move(300f, 400f) // 500 away
        assertEquals(60f, s.knobX, eps)
        assertEquals(80f, s.knobY, eps)
        assertEquals(100f, hypot(s.knobX - s.originX, s.knobY - s.originY), eps)
    }

    @Test
    fun releaseSnapsToCentreImmediately() {
        val s = stick(StickOriginMode.FLOATING)
        s.press(0f, 0f, 0f, 0f)
        s.move(100f, 0f)
        assertTrue(s.magnitude > 0f)
        s.release()
        assertFalse(s.active)
        assertEquals(0f, s.outX, 0f)
        assertEquals(0f, s.outY, 0f)
        assertEquals(s.originX, s.knobX, 0f)
        s.move(100f, 0f) // moves after release are ignored
        assertEquals(0f, s.outX, 0f)
    }

    @Test
    fun yIsPositiveDownLikeScreenCoordinates() {
        val s = stick(deadzone = 0f)
        s.press(0f, 50f, 0f, 0f)
        assertTrue(s.outY > 0f)
    }
}
