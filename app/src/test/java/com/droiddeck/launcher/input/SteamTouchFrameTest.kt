package com.droiddeck.launcher.input

import org.junit.Assert.assertEquals
import org.junit.Test

class SteamTouchFrameTest {
    private val letterboxed = SteamTouchFrame.resolve(0f, 270f, 1920f, 810f, 1920f, 1080f)

    @Test
    fun letterboxedFrameRoundTrips() {
        val x = SteamTouchFrame.toX(letterboxed, 0.25f)
        val y = SteamTouchFrame.toY(letterboxed, 0.75f)
        assertEquals(0.25f, SteamTouchFrame.normalizeX(letterboxed, x), 1e-6f)
        assertEquals(0.75f, SteamTouchFrame.normalizeY(letterboxed, y), 1e-6f)
    }

    @Test
    fun savedCoordinatesArePictureRelative() {
        assertEquals(0f, SteamTouchFrame.normalizeY(letterboxed, 270f), 1e-6f)
        assertEquals(1f, SteamTouchFrame.normalizeY(letterboxed, 810f), 1e-6f)
        assertEquals(0.5f, SteamTouchFrame.normalizeY(letterboxed, 540f), 1e-6f)
    }

    private val pillarboxed = SteamTouchFrame.resolve(330f, 0f, 2070f, 1080f, 2400f, 1080f)

    @Test
    fun controlDraggedIntoABarStaysThere() {
        for (x in listOf(100f, 2300f)) {
            val saved = SteamTouchFrame.dragX(pillarboxed, x, 2400f)
            assertEquals(x, SteamTouchFrame.placeX(pillarboxed, saved, 2400f), 1e-3f)
        }
        val saved = SteamTouchFrame.dragY(letterboxed, 100f, 1080f)
        assertEquals(100f, SteamTouchFrame.placeY(letterboxed, saved, 1080f), 1e-3f)
    }

    @Test
    fun dragStopsAtTheViewEdges() {
        assertEquals(0f, SteamTouchFrame.placeX(pillarboxed, SteamTouchFrame.dragX(pillarboxed, -50f, 2400f), 2400f), 1e-3f)
        assertEquals(2400f, SteamTouchFrame.placeX(pillarboxed, SteamTouchFrame.dragX(pillarboxed, 2500f, 2400f), 2400f), 1e-3f)
        assertEquals(1080f, SteamTouchFrame.placeY(letterboxed, SteamTouchFrame.dragY(letterboxed, 1200f, 1080f), 1080f), 1e-3f)
    }

    @Test
    fun barPositionIsPulledIntoAViewWithoutBars() {
        val saved = SteamTouchFrame.dragX(pillarboxed, 100f, 2400f)
        val full = SteamTouchFrame.resolve(null, null, null, null, 1920f, 1080f)
        assertEquals(0f, SteamTouchFrame.placeX(full, saved, 1920f), 0f)
        assertEquals(1920f, SteamTouchFrame.placeX(full, 1.15f, 1920f), 0f)
    }

    @Test
    fun withoutBarsDragStaysInUnitRange() {
        val full = SteamTouchFrame.resolve(null, null, null, null, 1920f, 1080f)
        assertEquals(0f, SteamTouchFrame.dragX(full, -10f, 1920f), 0f)
        assertEquals(1f, SteamTouchFrame.dragY(full, 2000f, 1080f), 0f)
    }

    @Test
    fun missingFrameUsesView() {
        val b = SteamTouchFrame.resolve(null, null, null, null, 1920f, 1080f)
        assertEquals(0.5f, SteamTouchFrame.normalizeX(b, 960f), 1e-6f)
        assertEquals(0.5f, SteamTouchFrame.normalizeY(b, 540f), 1e-6f)
    }

    @Test
    fun emptyFrameUsesView() {
        val b = SteamTouchFrame.resolve(10f, 10f, 10f, 10f, 1920f, 1080f)
        assertEquals(1920f, b.width, 0f)
        assertEquals(1080f, b.height, 0f)
    }

    @Test
    fun zoomedFrameBeyondViewUsesView() {
        val b = SteamTouchFrame.resolve(-960f, -540f, 2880f, 1620f, 1920f, 1080f)
        assertEquals(0f, b.left, 0f)
        assertEquals(1920f, b.width, 0f)
    }
}
