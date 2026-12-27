package com.droiddeck.launcher.input

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteSlotsTest {
    @Test fun primarySharesTheVisibleController() {
        val owners = intArrayOf(6, 7, -1, -1)
        assertEquals(0, RemoteSlots.choose(0, 0, owners))
        assertEquals(1, RemoteSlots.choose(1, 0, owners))
    }

    @Test fun secondPlayerSkipsHiddenAndOccupiedSlots() {
        val owners = intArrayOf(-1, -1, 8, -1)
        assertEquals(1, RemoteSlots.choose(0, 1, owners))
        assertEquals(3, RemoteSlots.choose(1, 1, owners))
        assertEquals(-1, RemoteSlots.choose(1, 1, intArrayOf(-1, -1, 8, 9)))
    }
}
