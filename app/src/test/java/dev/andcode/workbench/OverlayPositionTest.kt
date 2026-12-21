package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class OverlayPositionTest {
    @Test fun topAlignedWithSystemFrameOrCutout() {
        val p = OverlayPosition("a")
        assertEquals(0, p.top(0, 900, 48))
        assertEquals(82, p.top(82, 900, 48))
        assertEquals(82, OverlayPosition.capture("a", true, -100, 82, 900, 48).top(82, 900, 48))
    }
    @Test fun rotateKeepsSideAndFractionOnlyInSameRun() {
        val position = OverlayPosition.capture("a", true, 524, 24, 1072, 48)
        val landscape = OverlayPosition.forRun("a", position)
        assertTrue(landscape.right)
        assertEquals(210, landscape.top(10, 458, 48))
        assertEquals(524, landscape.top(24, 1072, 48))
        assertEquals(OverlayPosition("b"), OverlayPosition.forRun("b", position))
    }
    @Test fun tinyFrameAndBottomCannotPushCardOffscreen() {
        val bottom = OverlayPosition.capture("a", false, 1600, 20, 1000, 48)
        assertEquals(952, bottom.top(20, 1000, 48))
        assertEquals(20, bottom.top(20, 53, 48))
    }
}
