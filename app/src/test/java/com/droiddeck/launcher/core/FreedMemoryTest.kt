package com.droiddeck.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreedMemoryTest {
    private var held = 0L
    private var left = 0L
    private var purges = 0
    private var works = true
    private val keeper = FreedMemory.Keeper({ held }, { purges++; held = left; works })

    @Test fun `a burst's leftovers are given back once`() {
        held = 30_000
        assertFalse(keeper.check())
        held = 150_000
        left = 40_000
        assertTrue(keeper.check())
        assertFalse(keeper.check())
        assertEquals(1, purges)
    }

    @Test fun `a purge that fails is not tried again on the same memory`() {
        held = 150_000
        left = 150_000
        works = false
        repeat(5) { assertFalse(keeper.check()) }
        assertEquals(1, purges)
    }

    @Test fun `memory a purge cannot give back is not purged again and again`() {
        held = 150_000
        left = 150_000
        assertTrue(keeper.check())
        repeat(5) { assertFalse(keeper.check()) }
        held = 210_000
        assertTrue(keeper.check())
        assertEquals(2, purges)
    }
}
