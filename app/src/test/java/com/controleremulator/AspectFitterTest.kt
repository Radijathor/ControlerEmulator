package com.controleremulator

import com.controleremulator.layout.AspectFitter
import com.controleremulator.layout.ElementType
import com.controleremulator.layout.PadElement
import com.controleremulator.layout.PadLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class AspectFitterTest {

    private val eps = 1e-5f

    private fun layout(aspect: Float = 2.0f) = PadLayout(
        id = "t",
        name = "t",
        designedAspect = aspect,
        elements = mutableListOf(
            PadElement("left", ElementType.BUTTON, cx = 0.10f, cy = 0.70f, rx = 0.05f, ry = 0.10f),
            PadElement("centre", ElementType.BUTTON, cx = 0.50f, cy = 0.10f, rx = 0.05f, ry = 0.10f),
            PadElement("right", ElementType.BUTTON, cx = 0.90f, cy = 0.70f, rx = 0.05f, ry = 0.10f),
        ),
    )

    @Test
    fun sameAspectChangesNothingAndReturnsACopy() {
        val src = layout()
        val out = AspectFitter.fit(src, 2.0f)
        assertNotSame(src, out)
        for (i in src.elements.indices) {
            assertEquals(src.elements[i].cx, out.elements[i].cx, eps)
            assertEquals(src.elements[i].rx, out.elements[i].rx, eps)
        }
    }

    @Test
    fun widerViewportPinsEdgeElementsAndKeepsCentralOnes() {
        val out = AspectFitter.fit(layout(2.0f), 2.5f) // ratio 0.8
        assertEquals(0.08f, out.elements[0].cx, eps)  // left pins: 0.1 * 0.8
        assertEquals(0.50f, out.elements[1].cx, eps)  // centre keeps relative position
        assertEquals(0.92f, out.elements[2].cx, eps)  // right pins: 1 - 0.1 * 0.8
        assertEquals(2.5f, out.designedAspect, eps)
    }

    @Test
    fun pinnedElementsKeepTheirPhysicalDistanceFromTheEdge() {
        val src = layout(2.0f)
        val out = AspectFitter.fit(src, 2.5f)
        // Physical x in height units = cx * aspect.
        assertEquals(src.elements[0].cx * 2.0f, out.elements[0].cx * 2.5f, eps)
        assertEquals((1f - src.elements[2].cx) * 2.0f, (1f - out.elements[2].cx) * 2.5f, eps)
    }

    @Test
    fun wideningKeepsPhysicalSizeSoCirclesStayRound() {
        val src = layout(2.0f)
        val out = AspectFitter.fit(src, 2.5f)
        for (i in src.elements.indices) {
            assertEquals(src.elements[i].rx * 2.0f, out.elements[i].rx * 2.5f, eps)
            assertEquals(src.elements[i].ry, out.elements[i].ry, eps)
            assertEquals(src.elements[i].cy, out.elements[i].cy, eps)
        }
    }

    @Test
    fun bandBoundariesAreInclusiveOfTheCentre() {
        val l = layout()
        l.elements.clear()
        l.elements.add(PadElement("a", ElementType.BUTTON, 0.45f, 0.5f, 0.05f, 0.05f))
        l.elements.add(PadElement("b", ElementType.BUTTON, 0.55f, 0.5f, 0.05f, 0.05f))
        l.elements.add(PadElement("c", ElementType.BUTTON, 0.449f, 0.5f, 0.05f, 0.05f))
        l.elements.add(PadElement("d", ElementType.BUTTON, 0.551f, 0.5f, 0.05f, 0.05f))
        val out = AspectFitter.fit(l, 2.5f)
        assertEquals(0.45f, out.elements[0].cx, eps)
        assertEquals(0.55f, out.elements[1].cx, eps)
        assertEquals(0.449f * 0.8f, out.elements[2].cx, eps)
        assertEquals(1f - 0.449f * 0.8f, out.elements[3].cx, eps)
    }

    @Test
    fun narrowerViewportKeepsPositionsAndShrinksHeightToStayRound() {
        val src = layout(2.0f)
        val out = AspectFitter.fit(src, 1.6f) // ratio 1.25
        for (i in src.elements.indices) {
            assertEquals(src.elements[i].cx, out.elements[i].cx, eps)
            assertEquals(src.elements[i].rx, out.elements[i].rx, eps)
            assertEquals(src.elements[i].ry * 1.6f / 2.0f, out.elements[i].ry, eps)
        }
        assertEquals(1.6f, out.designedAspect, eps)
    }

    @Test
    fun theInputLayoutIsNeverMutated() {
        val src = layout(2.0f)
        AspectFitter.fit(src, 2.5f)
        assertEquals(0.10f, src.elements[0].cx, 0f)
        assertEquals(0.05f, src.elements[0].rx, 0f)
        assertEquals(2.0f, src.designedAspect, 0f)
    }

    @Test
    fun nonsenseAspectsReturnAnUnchangedCopy() {
        val src = layout(2.0f)
        for (bad in floatArrayOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val out = AspectFitter.fit(src, bad)
            assertEquals(0.10f, out.elements[0].cx, 0f)
            assertEquals(2.0f, out.designedAspect, 0f)
        }
    }

    @Test
    fun aGroupStraddlingABandBoundaryKeepsItsPhysicalSpacing() {
        // Ungrouped, these would land in different bands and be dragged apart.
        val l = layout()
        l.elements.clear()
        for ((id, cx) in listOf("w" to 0.40f, "e" to 0.60f)) {
            l.elements.add(PadElement(id, ElementType.DPAD_BUTTON, cx, 0.5f, 0.05f, 0.1f, group = "dpad"))
        }
        val out = AspectFitter.fit(l, 2.5f) // ratio 0.8
        val w = out.findById("w")!!
        val e = out.findById("e")!!
        // Centre was 0.5 (central band), so it stays put and the pair stays symmetric about it.
        assertEquals(0.5f, (w.cx + e.cx) / 2f, eps)
        // Spacing in height units (cx * aspect) is unchanged, as are the half-extents.
        assertEquals((0.60f - 0.40f) * 2.0f, (e.cx - w.cx) * 2.5f, eps)
        assertEquals(0.05f * 2.0f, w.rx * 2.5f, eps)
    }
}
