package com.dsh.launcher.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayRotationGeometryTest {
    @Test fun dragClampCanReachEveryPhysicalEdgeOnLandscapeRealScreen() {
        val screen = OverlaySize(2280, 1080)
        val window = OverlaySize(150, 250)
        val rightBottom = OverlayGeometry.clampToScreen(OverlayPoint(9000, 9000), window, screen)
        assertEquals(OverlayPoint(2130, 830), rightBottom)
        assertEquals(2280, rightBottom.x + window.width)
        assertEquals(1080, rightBottom.y + window.height)
        assertEquals(OverlayPoint(0, 0), OverlayGeometry.clampToScreen(OverlayPoint(-9000, -9000), window, screen))
    }

    @Test fun portraitBottomRightStaysAnchoredBottomRightAfterLandscapeRotation() {
        val oldScreen = OverlaySize(1080, 2280)
        val oldWindow = OverlaySize(200, 300)
        val anchor = OverlayGeometry.clampToScreen(OverlayPoint(9000, 9000), oldWindow, oldScreen, 4)
        assertEquals(OverlayPoint(876, 1976), anchor)
        val newScreen = OverlaySize(2280, 1080)
        val newWindow = OverlaySize(150, 250)
        val moved = OverlayGeometry.remapPosition(anchor, oldScreen, oldWindow, newScreen, newWindow, 4)
        assertEquals(OverlayPoint(2126, 826), moved)
        assertEquals(4, 2280 - (moved.x + newWindow.width))
        assertEquals(4, 1080 - (moved.y + newWindow.height))
    }

    @Test fun remapKeepsCornersNormalizedEdgesWithinNewAvailableBounds() {
        val oldScreen = OverlaySize(1080, 2280); val oldWindow = OverlaySize(200, 300)
        val newScreen = OverlaySize(2280, 1080); val newWindow = OverlaySize(150, 250)
        assertEquals(OverlayPoint(4, 4), OverlayGeometry.remapPosition(OverlayPoint(4, 4), oldScreen, oldWindow, newScreen, newWindow, 4))
        assertEquals(OverlayPoint(2126, 4), OverlayGeometry.remapPosition(OverlayPoint(876, 4), oldScreen, oldWindow, newScreen, newWindow, 4))
        assertEquals(OverlayPoint(4, 826), OverlayGeometry.remapPosition(OverlayPoint(4, 1976), oldScreen, oldWindow, newScreen, newWindow, 4))
        val half = OverlayGeometry.remapPosition(OverlayPoint(440, 990), oldScreen, oldWindow, newScreen, newWindow, 4)
        assertTrue("expected near center, got " + half, half.x in 1063..1067 && half.y in 413..416)
        assertTrue(half.x in 4..(newScreen.width - newWindow.width - 4))
        assertTrue(half.y in 4..(newScreen.height - newWindow.height - 4))
    }

    @Test fun invalidOldBoundsOrOversizedNewWindowStillClampSafely() {
        val newScreen = OverlaySize(2280, 1080); val newWindow = OverlaySize(150, 250)
        assertEquals(OverlayPoint(4, 4), OverlayGeometry.remapPosition(OverlayPoint(800, 800), OverlaySize(0, 0), OverlaySize(200, 300), newScreen, newWindow, 4))
        assertEquals(OverlayPoint(4, 4), OverlayGeometry.remapPosition(OverlayPoint(800, 800), OverlaySize(180, 200), OverlaySize(200, 300), newScreen, newWindow, 4))
        assertEquals(OverlayPoint(4, 4), OverlayGeometry.remapPosition(OverlayPoint(800, 800), newScreen, newWindow, newScreen, OverlaySize(3000, 2000), 4))
        assertEquals(OverlayPoint(2126, 826), OverlayGeometry.remapPosition(OverlayPoint(9000, 9000), newScreen, newWindow, newScreen, newWindow, 4))
    }

    @Test fun remappingFromLandscapeBackToPortraitRestoresRightBottomAnchor() {
        val oldScreen = OverlaySize(2280, 1080); val oldWindow = OverlaySize(150, 250)
        val landscapeAnchor = OverlayGeometry.clampToScreen(OverlayPoint(9000, 9000), oldWindow, oldScreen, 4)
        assertEquals(OverlayPoint(2126, 826), landscapeAnchor)
        val moved = OverlayGeometry.remapPosition(landscapeAnchor, oldScreen, oldWindow, OverlaySize(1080, 2280), OverlaySize(200, 300), 4)
        assertEquals(OverlayPoint(876, 1976), moved)
    }
}
