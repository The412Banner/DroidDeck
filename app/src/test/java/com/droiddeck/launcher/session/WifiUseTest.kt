package com.droiddeck.launcher.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiUseTest {
    private var now = 1_000L
    private var packets = 5_000L
    private val use = WifiUse(now)

    private fun run(seconds: Int, perSecond: Int): Boolean {
        var awake = false
        repeat((seconds * 1000L / WifiUse.POLL_MS).toInt()) {
            now += WifiUse.POLL_MS
            packets += perSecond * WifiUse.POLL_MS / 1000
            awake = use.stayAwake(now, packets)
        }
        return awake
    }

    @Test fun theRadioStaysAwakeWhileTheSessionStarts() = assertTrue(run(57, 0))

    @Test fun aQuietSessionLetsTheRadioSave() = assertFalse(run(63, 2))

    @Test fun aStreamADownloadAndAnOnlineGameKeepItAwake() {
        assertTrue(run(600, 20))
    }

    @Test fun trafficAfterAQuietTimeWakesItAtTheNextLook() {
        assertFalse(run(120, 0))
        assertTrue(run(3, 30))
    }

    @Test fun aPauseInTheTrafficDoesNotLetItSleepAtOnce() {
        run(120, 30)
        assertTrue(run(57, 0))
        assertFalse(run(6, 0))
    }

    @Test fun aLateLookCountsTheRateAndNotTheSum() {
        run(120, 0)
        now += 100_000
        packets += 200
        assertFalse(use.stayAwake(now, packets))
    }

    @Test fun withoutACountItStaysAwake() {
        run(120, 0)
        now += WifiUse.POLL_MS
        assertTrue(use.stayAwake(now, -1))
    }

    @Test
    fun aNewRequestStartsTheQuietMinuteAgain() {
        val use = WifiUse(0)
        assertFalse(use.stayAwake(WifiUse.QUIET_MS, 0))
        use.restart(WifiUse.QUIET_MS)
        assertTrue(use.stayAwake(2 * WifiUse.QUIET_MS - 1, 0))
        assertFalse(use.stayAwake(2 * WifiUse.QUIET_MS, 0))
    }
}
