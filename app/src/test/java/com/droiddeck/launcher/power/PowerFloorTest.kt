package com.droiddeck.launcher.power

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class PowerFloorTest {
    private fun gpu(vararg mhz: Int) = Gpu(mhz.map { it * 1_000_000L }.sorted())

    private val nearTop = gpu(1150, 1075, 975, 900, 796, 724, 645, 515, 345, 259)
    private val adreno740 = gpu(680, 615, 550, 475, 401, 348, 295, 220, 124)
    private val context get() = RuntimeEnvironment.getApplication()
    private val path = PowerNodes.GPU_MIN_LEVEL

    private var level = 1
    private var mode = "644"
    private var writes = 0
    private var readable = true
    private var chmodWorks = true
    private var watchdogWorks = true
    private var reads = 0
    private var duringWatch: () -> Unit = {}

    private val fakeFs = object : SysFs {
        override fun read(path: String): String? {
            if (path != PowerNodes.GPU_MIN_LEVEL) return null
            reads++
            return if (readable) level.toString() else null
        }
        override fun list(path: String): List<String> = emptyList()
    }
    private val fakeWriter = object : PowerWriter {
        override val access = PowerAccess.SERVICE
        override fun exec(command: String): String = ""
        override fun run(script: String): Boolean {
            if (script.contains("ddpw")) return watchdogWorks.also { duringWatch() } // the watchdog only stores its lines
            if (script.startsWith("if [ x")) {
                val (held, found) = Regex("x(\\d+) = .*echo (\\d+) >").find(script)!!.destructured
                if (chmodWorks && level == held.toInt()) {
                    level = found.toInt().also { writes++ }
                    mode = Regex("> \\S+; chmod (\\d+)").find(script)!!.groupValues[1]
                }
                return true
            }
            Regex("echo (\\d+) > ${Regex.escape(path)}; chmod (\\d+)").findAll(script).forEach {
                writes++
                level = it.groupValues[1].toInt()
                mode = it.groupValues[2]
            }
            return true
        }
        override fun readMany(paths: List<String>, tool: String): Map<String, String?> =
            paths.associateWith { if (tool.startsWith("stat")) mode else fakeFs.read(it) }
    }

    private fun use(gpu: Gpu, found: Int) {
        level = found
        PowerManager.appContext = context
        PowerManager.fs = fakeFs
        PowerManager.writer = fakeWriter
        PowerManager.ui.hardware = Hardware(listOf(Cluster(0, "0-3", listOf(500_000, 2_000_000))), gpu)
        PowerManager.ui.config = PowerConfig(enabled = false)
        PowerManager.ui.sleep = false
        PowerManager.ui.menus = false
        PowerManager.ui.foreignPending = false
    }

    @Before
    fun setUp() {
        PowerManager.floorSettled = false
        PowerManager.sessionShown = { true }
        PowerManager.screenOnOverride = { true }
    }

    @After
    fun tearDown() {
        PowerManager.onSessionStop(context)
        PowerManager.sessionShown = { true }
        PowerManager.screenOnOverride = null
        PowerManager.writer = null
        PowerManager.fs = RealSysFs
        PowerManager.ui.hardware = null
        PowerStore.setSnapshot(context, null)
    }

    @Test
    fun onlyAFloorNearTheTopCounts() {
        assertTrue(nearTop.floorNearTop(1))
        assertFalse(nearTop.floorNearTop(nearTop.top))
        assertFalse(adreno740.floorNearTop(4))
        assertFalse(adreno740.floorNearTop(adreno740.top))
        assertFalse(gpu(1100, 1050, 967, 900, 828, 734, 660, 525, 443, 389, 300, 222, 160).floorNearTop(6))
    }

    @Test
    fun loweredWhileTheSessionRunsAndHandedBackAsFound() {
        use(nearTop, found = 1)
        PowerManager.step()
        assertEquals(9, level)
        assertEquals("444", mode)
        PowerManager.step()
        assertEquals(1, writes)

        PowerManager.onSessionStop(context)
        assertEquals(1, level)
        assertEquals("644", mode)
        assertNull(PowerStore.snapshot(context))
    }

    @Test
    fun theSnapshotRestoresTheFloorAndItsModeAlone() {
        val hw = Hardware(emptyList(), nearTop)
        val saved = Saved(Limits(emptyMap(), GpuLimit(1, GpuLimit.KEEP)), mapOf(path to "644"), null)
        val back = PowerSnapshot.decode(PowerSnapshot.encode(saved))!!
        assertTrue(back.floorOnly)
        val lines = PowerScripts.restore(hw, back)
        assertEquals(listOf("if [ x9 = x$(cat $path) ]; then chmod 666 $path; echo 1 > $path; chmod 644 $path; fi"), lines)
        assertTrue(lines.all { it.length <= PowerWriter.MAX_COMMAND })
        assertEquals(emptyMap<String, String>() to mapOf(path to "644"), PowerScripts.expected(hw, back))
        // An older version finds no ceiling to write.
        assertFalse(org.json.JSONObject(PowerSnapshot.encode(saved)).has("gpu"))
    }

    @Test
    fun otherDevicesAreNotWritten() {
        for ((table, found) in listOf(adreno740 to 4, adreno740 to adreno740.top, nearTop to nearTop.top)) {
            PowerManager.floorSettled = false
            use(table, found)
            PowerManager.step()
            assertEquals(found, level)
            val before = reads
            repeat(3) { PowerManager.step() }
            assertEquals(before, reads)
            assertNull(PowerStore.snapshot(context))
        }
        assertEquals(0, writes)
    }

    @Test
    fun handedBackWhileHiddenOrAsleepAndWhenPowerIsTurnedOn() {
        use(nearTop, found = 1)
        PowerManager.step()
        PowerManager.sessionShown = { false }
        PowerManager.step()
        assertEquals(1, level)
        assertEquals("644", mode)

        PowerManager.sessionShown = { true }
        PowerManager.screenOnOverride = { false }
        PowerManager.step()
        assertEquals(1, level)

        PowerManager.screenOnOverride = { true }
        PowerManager.step()
        assertEquals(9, level)
        PowerManager.ui.config = PowerConfig(enabled = true)
        PowerManager.step()
        assertEquals(1, level)
        assertEquals("644", mode)
    }

    @Test
    fun anotherWritersValueIsLeftForTheRestOfTheSession() {
        use(nearTop, found = 1)
        PowerManager.step()
        assertTrue(PowerManager.ui.floorHeld)
        level = 3 // locked by the other tool: the firmware would take it back otherwise
        ticksToTheNextCheck()
        PowerManager.step()
        assertEquals(3, level)
        assertEquals("444", mode)
        assertFalse(PowerManager.ui.floorHeld)
        assertNull(PowerStore.snapshot(context))
    }

    @Test
    fun aValueWrittenJustBeforeTheSessionEndsOrIsHiddenStays() {
        use(nearTop, found = 1)
        PowerManager.step()
        level = 3
        PowerManager.sessionShown = { false }
        PowerManager.step()
        assertEquals(3, level)
        assertEquals("444", mode)

        PowerManager.sessionShown = { true }
        PowerManager.step()
        assertEquals(3, level)

        PowerManager.floorSettled = false
        use(nearTop, found = 1)
        PowerManager.step()
        level = 4
        PowerManager.onSessionStop(context)
        assertEquals(4, level)
        assertEquals("444", mode)
        assertNull(PowerStore.snapshot(context))
    }

    @Test
    fun theOriginalValueWrittenByAnotherWriterCountsAsItsOwn() {
        use(nearTop, found = 1)
        PowerManager.step()
        level = 1
        PowerManager.sessionShown = { false }
        PowerManager.step()
        PowerManager.sessionShown = { true }
        PowerManager.step()
        assertEquals(1, level)
        assertEquals("444", mode)
    }

    @Test
    fun aFailedReadKeepsTheFloorAndWhatIsNeededToRestoreIt() {
        use(nearTop, found = 1)
        PowerManager.step()
        readable = false
        ticksToTheNextCheck()
        assertEquals(9, level)
        assertTrue(PowerStore.snapshot(context) != null)
        readable = true
        PowerManager.onSessionStop(context)
        assertEquals(1, level)
        assertEquals("644", mode)
    }

    private fun ticksToTheNextCheck() = repeat(PowerManager.FLOOR_CHECK_TICKS) { PowerManager.step() }

    @Test
    fun aRestoreThatCouldNotWriteIsTriedAgain() {
        use(nearTop, found = 1)
        PowerManager.step()
        chmodWorks = false
        PowerManager.onSessionStop(context)
        assertEquals(9, level)
        assertTrue(PowerStore.snapshot(context) != null)
        chmodWorks = true
        PowerManager.onSessionStop(context)
        assertEquals(1, level)
        assertEquals("644", mode)
        assertNull(PowerStore.snapshot(context))
    }

    @Test
    fun aValueWrittenWhileTheWatchdogIsSetUpStays() {
        use(nearTop, found = 1)
        duringWatch = { level = 3 }
        PowerManager.step()
        PowerManager.step()
        assertEquals(3, level)
        assertEquals("644", mode)
        assertNull(PowerStore.snapshot(context))
    }

    @Test
    fun nothingIsWrittenWhilePowerIsPausedForAnotherTool() {
        use(nearTop, found = 1)
        PowerManager.ui.paused = PowerPause.SOMETHING_ELSE
        PowerManager.step()
        assertEquals(1, level)
        assertEquals(0, writes)
        PowerManager.ui.paused = null
        PowerManager.ui.foreignPending = true // the player has not answered yet
        PowerManager.step()
        assertEquals(1, level)
        assertEquals(0, writes)
    }

    @Test
    fun aRestoreWaitsForAProbeThatFindsTheGpu() {
        use(nearTop, found = 1)
        PowerManager.step()
        PowerManager.ui.hardware = PowerManager.ui.hardware!!.copy(gpu = null)
        PowerManager.onSessionStop(context)
        assertTrue(PowerStore.snapshot(context) != null)
        PowerManager.ui.hardware = PowerManager.ui.hardware!!.copy(gpu = nearTop)
        PowerManager.onSessionStop(context)
        assertEquals(1, level)
        assertEquals("644", mode)
        assertNull(PowerStore.snapshot(context))
    }

    @Test
    fun nothingIsLoweredWithoutAWatchdog() {
        use(nearTop, found = 1)
        watchdogWorks = false
        PowerManager.step()
        assertEquals(1, level)
        assertEquals("644", mode)
        assertNull(PowerStore.snapshot(context))
    }
}
